package dev.chronoforge.job;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

/**
 * Write-side + claim access to the jobs table, via JdbcTemplate.
 *
 * <p>The claim is the heart of the system: a single atomic
 * {@code UPDATE ... WHERE id = (SELECT ... FOR UPDATE SKIP LOCKED LIMIT 1) RETURNING *}.
 * {@code SKIP LOCKED} lets many workers each grab a different row with no blocking and no
 * double-claim. Completion writes are fenced on the held lease (status + locked_by + locked_until)
 * so a worker whose lease expired and was reclaimed cannot clobber the new owner. The reaper
 * reclaims rows whose visibility lock expired (a crashed worker) and dead-letters them once attempts
 * are exhausted, so a poison job that kills its worker still terminates.
 */
@Repository
public class JobStore {

    private static final String COLUMNS = """
            id, idempotency_key, type, status, payload, result, error,
            attempts, max_attempts, run_after, locked_until, locked_by,
            created_at, updated_at, started_at, completed_at
            """;

    // A completion only applies if THIS worker still holds a live lease on the row.
    private static final String LEASE_GUARD =
            " AND status = 'RUNNING' AND locked_by = ? AND locked_until > now()";

    private static final String INSERT_SQL = """
            INSERT INTO jobs
              (id, idempotency_key, type, status, payload, attempts, max_attempts, run_after, created_at, updated_at)
            VALUES
              (?, ?, ?, 'PENDING', ?::jsonb, 0, ?, ?, now(), now())
            ON CONFLICT (idempotency_key) DO NOTHING
            """;

    private static final String CLAIM_SQL = """
            UPDATE jobs
            SET status = 'RUNNING',
                locked_by = ?,
                locked_until = now() + make_interval(secs => ?),
                attempts = attempts + 1,
                started_at = now(),
                updated_at = now()
            WHERE id = (
                SELECT id FROM jobs
                WHERE status = 'PENDING' AND run_after <= now()
                ORDER BY run_after
                FOR UPDATE SKIP LOCKED
                LIMIT 1
            )
            RETURNING %s
            """.formatted(COLUMNS);

    // Reaper: reclaim crashed workers' jobs. Dead-letter once attempts are exhausted (so a poison
    // job that repeatedly kills its worker still terminates), otherwise re-arm with a backoff so it
    // is not instantly re-claimable (no tight crash loop, no starvation of other jobs).
    private static final String REAP_SQL = """
            UPDATE jobs
            SET status = CASE WHEN attempts >= max_attempts THEN 'DEAD_LETTERED' ELSE 'PENDING' END,
                run_after = CASE WHEN attempts >= max_attempts
                                 THEN run_after ELSE now() + make_interval(secs => ?) END,
                completed_at = CASE WHEN attempts >= max_attempts THEN now() ELSE completed_at END,
                error = CASE WHEN attempts >= max_attempts
                             THEN 'reaped: worker crashed, max attempts exhausted' ELSE error END,
                locked_until = NULL, locked_by = NULL, updated_at = now()
            WHERE status = 'RUNNING' AND locked_until < now()
            """;

    private static final String MARK_SUCCESS_SQL = """
            UPDATE jobs
            SET status = 'SUCCESS', result = ?::jsonb, completed_at = now(), updated_at = now(),
                locked_until = NULL, locked_by = NULL
            WHERE id = ?""" + LEASE_GUARD;

    private static final String MARK_RETRY_SQL = """
            UPDATE jobs
            SET status = 'PENDING', run_after = now() + make_interval(secs => ?),
                error = ?, updated_at = now(), locked_until = NULL, locked_by = NULL
            WHERE id = ?""" + LEASE_GUARD;

    private static final String MARK_TERMINAL_SQL = """
            UPDATE jobs
            SET status = ?, error = ?, completed_at = now(), updated_at = now(),
                locked_until = NULL, locked_by = NULL
            WHERE id = ?""" + LEASE_GUARD;

    private static final String FIND_BY_ID_SQL = "SELECT " + COLUMNS + " FROM jobs WHERE id = ?";

    private static final String REQUEUE_SQL = """
            UPDATE jobs
            SET status = 'PENDING', attempts = 0, error = NULL, run_after = now(),
                completed_at = NULL, locked_until = NULL, locked_by = NULL, updated_at = now()
            WHERE id = ? AND status IN ('FAILED', 'DEAD_LETTERED')
            """;

    private static final String PENDING_DEPTH_SQL =
            "SELECT count(*) FROM jobs WHERE status = 'PENDING' AND run_after <= now()";

    private static final RowMapper<Job> ROW_MAPPER = JobStore::mapRow;

    private final JdbcTemplate jdbc;

    public JobStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Insert a new job. If the job carries an idempotency key that already exists, nothing is
     * inserted (ON CONFLICT DO NOTHING). Returns true iff a row was inserted.
     */
    public boolean insertIfAbsent(Job job) {
        Instant runAfter = job.getRunAfter() != null ? job.getRunAfter() : Instant.now();
        int rows = jdbc.update(INSERT_SQL,
                job.getId(),
                job.getIdempotencyKey(),
                job.getType(),
                job.getPayload(),
                job.getMaxAttempts(),
                Timestamp.from(runAfter));
        return rows == 1;
    }

    /** Atomically claim the next runnable job (SKIP LOCKED). Empty if none is available. */
    public Optional<Job> claimNext(String workerId, int visibilitySeconds) {
        List<Job> claimed = jdbc.query(CLAIM_SQL, ROW_MAPPER, workerId, visibilitySeconds);
        return claimed.stream().findFirst();
    }

    /**
     * Reclaim jobs stuck in RUNNING past their visibility lock (crashed workers). Re-armed jobs get
     * {@code run_after = now() + requeueBackoffSeconds}; jobs at the attempt cap are dead-lettered.
     * Returns the number of rows reclaimed.
     */
    public int reapExpired(int requeueBackoffSeconds) {
        return jdbc.update(REAP_SQL, requeueBackoffSeconds);
    }

    /** Mark SUCCESS, only if {@code workerId} still holds the lease. Returns true iff it applied. */
    public boolean markSuccess(UUID id, String workerId, String resultJson) {
        return jdbc.update(MARK_SUCCESS_SQL, resultJson, id, workerId) == 1;
    }

    /** Reschedule for retry, only if {@code workerId} still holds the lease. */
    public boolean markForRetry(UUID id, String workerId, long delayMillis, String error) {
        return jdbc.update(MARK_RETRY_SQL, delayMillis / 1000.0, error, id, workerId) == 1;
    }

    /** Mark a terminal failure (FAILED/DEAD_LETTERED), only if {@code workerId} holds the lease. */
    public boolean markTerminalFailure(UUID id, String workerId, JobStatus status, String error) {
        return jdbc.update(MARK_TERMINAL_SQL, status.name(), error, id, workerId) == 1;
    }

    public Optional<Job> findById(UUID id) {
        return jdbc.query(FIND_BY_ID_SQL, ROW_MAPPER, id).stream().findFirst();
    }

    /** Re-enqueue a FAILED or DEAD_LETTERED job. Returns true iff it was requeueable. */
    public boolean requeue(UUID id) {
        return jdbc.update(REQUEUE_SQL, id) == 1;
    }

    /** Number of jobs ready to run right now (PENDING and due). Exposed as a gauge. */
    public long pendingDepth() {
        Long n = jdbc.queryForObject(PENDING_DEPTH_SQL, Long.class);
        return n == null ? 0L : n;
    }

    private static Job mapRow(ResultSet rs, int rowNum) throws SQLException {
        Job job = new Job();
        job.setId(rs.getObject("id", UUID.class));
        job.setIdempotencyKey(rs.getString("idempotency_key"));
        job.setType(rs.getString("type"));
        job.setStatus(JobStatus.valueOf(rs.getString("status")));
        job.setPayload(rs.getString("payload"));
        job.setResult(rs.getString("result"));
        job.setError(rs.getString("error"));
        job.setAttempts(rs.getInt("attempts"));
        job.setMaxAttempts(rs.getInt("max_attempts"));
        job.setRunAfter(instant(rs, "run_after"));
        job.setLockedUntil(instant(rs, "locked_until"));
        job.setLockedBy(rs.getString("locked_by"));
        job.setCreatedAt(instant(rs, "created_at"));
        job.setUpdatedAt(instant(rs, "updated_at"));
        job.setStartedAt(instant(rs, "started_at"));
        job.setCompletedAt(instant(rs, "completed_at"));
        return job;
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime odt = rs.getObject(column, OffsetDateTime.class);
        return odt == null ? null : odt.toInstant();
    }
}

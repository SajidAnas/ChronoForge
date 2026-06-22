package dev.chronoforge.job;

import static org.assertj.core.api.Assertions.assertThat;

import dev.chronoforge.TestcontainersConfiguration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Integration tests for the claim engine against a real Postgres (Testcontainers).
 * The headline test is {@link #concurrentClaimsAreExactlyOnce()}: it proves SKIP LOCKED
 * lets many workers drain a queue with zero double-processing.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = "chronoforge.role=api")
class JobStoreIT {

    @Autowired
    JobStore store;

    @Autowired
    JdbcTemplate jdbc;

    @BeforeEach
    void clean() {
        jdbc.execute("TRUNCATE TABLE jobs");
    }

    private Job newJob() {
        Job j = new Job();
        j.setId(UUID.randomUUID());
        j.setType("email");
        j.setPayload("{\"to\":\"a@b.com\"}");
        j.setMaxAttempts(3);
        j.setRunAfter(Instant.now());
        return j;
    }

    @Test
    void claimMarksRunningAndIncrementsAttempts() {
        Job j = newJob();
        store.insertIfAbsent(j);

        Optional<Job> claimed = store.claimNext("worker-1", 30);

        assertThat(claimed).isPresent();
        assertThat(claimed.get().getId()).isEqualTo(j.getId());
        assertThat(claimed.get().getStatus()).isEqualTo(JobStatus.RUNNING);
        assertThat(claimed.get().getAttempts()).isEqualTo(1);
        assertThat(claimed.get().getLockedBy()).isEqualTo("worker-1");
        assertThat(claimed.get().getLockedUntil()).isAfter(Instant.now());
    }

    @Test
    void claimReturnsEmptyWhenNoPending() {
        assertThat(store.claimNext("w", 30)).isEmpty();
    }

    @Test
    void claimSkipsJobsScheduledForTheFuture() {
        Job j = newJob();
        j.setRunAfter(Instant.now().plus(1, ChronoUnit.HOURS));
        store.insertIfAbsent(j);

        assertThat(store.claimNext("w", 30)).isEmpty();
    }

    @Test
    void concurrentClaimsAreExactlyOnce() throws InterruptedException {
        int jobCount = 300;
        for (int i = 0; i < jobCount; i++) {
            store.insertIfAbsent(newJob());
        }

        int threads = 12;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        Set<UUID> claimed = ConcurrentHashMap.newKeySet();
        AtomicInteger duplicates = new AtomicInteger();
        CountDownLatch start = new CountDownLatch(1);

        for (int t = 0; t < threads; t++) {
            String wid = "worker-" + t;
            pool.submit(() -> {
                try {
                    start.await();
                    Optional<Job> j;
                    while ((j = store.claimNext(wid, 30)).isPresent()) {
                        if (!claimed.add(j.get().getId())) {
                            duplicates.incrementAndGet();
                        }
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
        }
        start.countDown();
        pool.shutdown();
        assertThat(pool.awaitTermination(60, TimeUnit.SECONDS)).isTrue();

        // Final sequential drain catches rows that were locked in-flight when a thread exited.
        Optional<Job> j;
        while ((j = store.claimNext("drain", 30)).isPresent()) {
            if (!claimed.add(j.get().getId())) {
                duplicates.incrementAndGet();
            }
        }

        assertThat(claimed).hasSize(jobCount);
        assertThat(duplicates.get()).isZero();
    }

    @Test
    void reaperReclaimsOnlyExpiredLocks() {
        store.insertIfAbsent(newJob());
        store.insertIfAbsent(newJob());

        // One job claimed with a negative visibility (lock already in the past) -> expired.
        // The other with a healthy 60s visibility -> not expired.
        Optional<Job> expired = store.claimNext("w", -1);
        Optional<Job> healthy = store.claimNext("w", 60);
        assertThat(expired).isPresent();
        assertThat(healthy).isPresent();

        int reclaimed = store.reapExpired(0);

        assertThat(reclaimed).isEqualTo(1);
        assertThat(store.findById(expired.get().getId()).orElseThrow().getStatus())
                .isEqualTo(JobStatus.PENDING);
        assertThat(store.findById(healthy.get().getId()).orElseThrow().getStatus())
                .isEqualTo(JobStatus.RUNNING);
    }

    @Test
    void markSuccessSetsResultAndClearsLock() {
        Job j = newJob();
        store.insertIfAbsent(j);
        store.claimNext("w", 30);

        store.markSuccess(j.getId(), "w", "{\"ok\":true}");

        Job saved = store.findById(j.getId()).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(JobStatus.SUCCESS);
        assertThat(saved.getResult()).contains("ok");
        assertThat(saved.getLockedBy()).isNull();
        assertThat(saved.getCompletedAt()).isNotNull();
    }

    @Test
    void markForRetryReschedulesInTheFuture() {
        Job j = newJob();
        store.insertIfAbsent(j);
        store.claimNext("w", 30);

        store.markForRetry(j.getId(), "w", 5000, "boom");

        Job saved = store.findById(j.getId()).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(JobStatus.PENDING);
        assertThat(saved.getError()).isEqualTo("boom");
        assertThat(saved.getRunAfter()).isAfter(Instant.now().plusSeconds(3));
        assertThat(saved.getLockedBy()).isNull();
    }

    @Test
    void markTerminalFailureSetsDeadLettered() {
        Job j = newJob();
        store.insertIfAbsent(j);
        store.claimNext("w", 30);

        store.markTerminalFailure(j.getId(), "w", JobStatus.DEAD_LETTERED, "permanent");

        Job saved = store.findById(j.getId()).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(JobStatus.DEAD_LETTERED);
        assertThat(saved.getError()).isEqualTo("permanent");
    }

    @Test
    void insertIfAbsentIsIdempotentOnKey() {
        Job a = newJob();
        a.setIdempotencyKey("dup-key");
        Job b = newJob();
        b.setIdempotencyKey("dup-key");

        assertThat(store.insertIfAbsent(a)).isTrue();
        assertThat(store.insertIfAbsent(b)).isFalse();

        Integer count = jdbc.queryForObject(
                "SELECT count(*) FROM jobs WHERE idempotency_key = 'dup-key'", Integer.class);
        assertThat(count).isEqualTo(1);
    }

    @Test
    void markSuccessRequiresLeaseOwnership() {
        Job j = newJob();
        store.insertIfAbsent(j);
        store.claimNext("A", 30);

        // A different worker cannot complete a job it does not hold the lease on.
        assertThat(store.markSuccess(j.getId(), "B", "{\"ok\":1}")).isFalse();
        assertThat(store.findById(j.getId()).orElseThrow().getStatus()).isEqualTo(JobStatus.RUNNING);

        // The lease holder can.
        assertThat(store.markSuccess(j.getId(), "A", "{\"ok\":1}")).isTrue();
        assertThat(store.findById(j.getId()).orElseThrow().getStatus()).isEqualTo(JobStatus.SUCCESS);
    }

    @Test
    void staleWorkerCannotClobberReclaimedJob() {
        Job j = newJob();
        j.setMaxAttempts(5);
        store.insertIfAbsent(j);
        store.claimNext("A", 30);

        // A's lease expires; the reaper requeues the job and worker B claims it.
        jdbc.update("UPDATE jobs SET locked_until = now() - interval '1 second' WHERE id = ?", j.getId());
        store.reapExpired(0);
        store.claimNext("B", 30);

        // A returns late and must NOT clobber B's in-flight job.
        assertThat(store.markSuccess(j.getId(), "A", "{\"stale\":1}")).isFalse();
        assertThat(store.findById(j.getId()).orElseThrow().getStatus()).isEqualTo(JobStatus.RUNNING);
    }
}

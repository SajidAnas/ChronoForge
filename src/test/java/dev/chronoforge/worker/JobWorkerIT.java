package dev.chronoforge.worker;

import static org.assertj.core.api.Assertions.assertThat;

import dev.chronoforge.TestcontainersConfiguration;
import dev.chronoforge.job.Job;
import dev.chronoforge.job.JobStatus;
import dev.chronoforge.job.JobStore;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * End-to-end worker tests via {@link JobWorker#processOne}. Role is "api" so background poll loops
 * stay off and each case is deterministic. job-timeout is 1s so the "slow" handler (2s) times out.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {"chronoforge.role=api", "chronoforge.worker.job-timeout-seconds=1"})
class JobWorkerIT {

    @Autowired
    JobWorker worker;

    @Autowired
    JobStore store;

    @Autowired
    JdbcTemplate jdbc;

    @BeforeEach
    void clean() {
        jdbc.execute("TRUNCATE TABLE jobs");
    }

    private Job job(String type, String payload, int maxAttempts) {
        Job j = new Job();
        j.setId(UUID.randomUUID());
        j.setType(type);
        j.setPayload(payload);
        j.setMaxAttempts(maxAttempts);
        j.setRunAfter(Instant.now());
        return j;
    }

    @Test
    void successfulJobReachesSuccess() {
        Job j = job("email", "{\"ok\":1}", 3);
        store.insertIfAbsent(j);

        assertThat(worker.processOne("w")).isTrue();

        Job saved = store.findById(j.getId()).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(JobStatus.SUCCESS);
        assertThat(saved.getResult()).contains("ok");
        assertThat(saved.getCompletedAt()).isNotNull();
    }

    @Test
    void permanentFailureGoesToFailed() {
        Job j = job("email", "{\"mode\":\"fail\"}", 3);
        store.insertIfAbsent(j);

        worker.processOne("w");

        assertThat(store.findById(j.getId()).orElseThrow().getStatus()).isEqualTo(JobStatus.FAILED);
    }

    @Test
    void retryableFailureWithAttemptsLeftReschedules() {
        Job j = job("email", "{\"mode\":\"flaky\"}", 3);
        store.insertIfAbsent(j);

        worker.processOne("w");

        Job saved = store.findById(j.getId()).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(JobStatus.PENDING);
        assertThat(saved.getAttempts()).isEqualTo(1);
        assertThat(saved.getRunAfter()).isAfter(Instant.now());
        assertThat(saved.getError()).contains("transient");
    }

    @Test
    void retryableFailureExhaustedIsDeadLettered() {
        Job j = job("email", "{\"mode\":\"flaky\"}", 1);
        store.insertIfAbsent(j);

        worker.processOne("w");

        assertThat(store.findById(j.getId()).orElseThrow().getStatus())
                .isEqualTo(JobStatus.DEAD_LETTERED);
    }

    @Test
    void unknownTypeFails() {
        Job j = job("nope", "{}", 3);
        store.insertIfAbsent(j);

        worker.processOne("w");

        Job saved = store.findById(j.getId()).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(JobStatus.FAILED);
        assertThat(saved.getError()).contains("no handler");
    }

    @Test
    void slowJobTimesOutAndIsTreatedAsRetryable() {
        Job j = job("email", "{\"mode\":\"slow\"}", 1);
        store.insertIfAbsent(j);

        worker.processOne("w");

        // job-timeout 1s < 2s sleep -> timeout -> retryable -> exhausted (maxAttempts 1) -> dead-letter
        assertThat(store.findById(j.getId()).orElseThrow().getStatus())
                .isEqualTo(JobStatus.DEAD_LETTERED);
    }

    @Test
    void processOneReturnsFalseWhenQueueEmpty() {
        assertThat(worker.processOne("w")).isFalse();
    }
}

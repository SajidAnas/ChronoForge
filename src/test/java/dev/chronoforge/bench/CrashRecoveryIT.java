package dev.chronoforge.bench;

import static org.assertj.core.api.Assertions.assertThat;

import dev.chronoforge.TestcontainersConfiguration;
import dev.chronoforge.job.Job;
import dev.chronoforge.job.JobStatus;
import dev.chronoforge.job.JobStore;
import dev.chronoforge.worker.JobWorker;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Crash-safety proof: simulate workers that claim jobs and die mid-flight (claim with a 1s
 * visibility, never complete). After the lock expires the reaper reclaims them and a healthy
 * worker finishes them — proving zero acknowledged jobs are lost.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = "chronoforge.role=api")
class CrashRecoveryIT {

    private static final Logger log = LoggerFactory.getLogger(CrashRecoveryIT.class);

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

    @Test
    void noJobLostAcrossSimulatedCrashes() throws InterruptedException {
        int jobCount = 50;
        for (int i = 0; i < jobCount; i++) {
            Job j = new Job();
            j.setId(UUID.randomUUID());
            j.setType("email");
            j.setPayload("{\"i\":" + i + "}");
            j.setMaxAttempts(5);
            j.setRunAfter(Instant.now());
            store.insertIfAbsent(j);
        }

        // Each call claims one job with a 1s visibility, then we abandon it (the worker "crashed").
        for (int i = 0; i < jobCount; i++) {
            assertThat(store.claimNext("crashing-worker", 1)).isPresent();
        }

        // Wait for the visibility locks to expire, then the reaper reclaims them all.
        Thread.sleep(1500);
        int reclaimed = store.reapExpired(0);
        assertThat(reclaimed).isEqualTo(jobCount);

        // A healthy worker drains the recovered jobs.
        while (worker.processOne("healthy")) {
            // drain
        }

        Integer success = jdbc.queryForObject(
                "SELECT count(*) FROM jobs WHERE status = 'SUCCESS'", Integer.class);
        Integer lost = jdbc.queryForObject(
                "SELECT count(*) FROM jobs WHERE status <> 'SUCCESS'", Integer.class);

        log.info("BENCHMARK crash-recovery simulated_crashes={} reclaimed={} success={} lost={}",
                jobCount, reclaimed, success, lost);

        assertThat(success).isEqualTo(jobCount);
        assertThat(lost).isZero();
    }

    @Test
    void reaperDeadLettersPoisonJobAtAttemptCap() {
        Job j = new Job();
        j.setId(UUID.randomUUID());
        j.setType("email");
        j.setPayload("{}");
        j.setMaxAttempts(1);
        j.setRunAfter(Instant.now());
        store.insertIfAbsent(j);

        // Claim with an already-expired lock (attempts -> 1 == max_attempts), then never complete it
        // (models a payload that kills its worker every time). The reaper must dead-letter it.
        assertThat(store.claimNext("crasher", -1)).isPresent();
        int reclaimed = store.reapExpired(0);

        assertThat(reclaimed).isEqualTo(1);
        assertThat(store.findById(j.getId()).orElseThrow().getStatus())
                .isEqualTo(JobStatus.DEAD_LETTERED);
    }
}

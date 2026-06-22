package dev.chronoforge.bench;

import static org.assertj.core.api.Assertions.assertThat;

import dev.chronoforge.TestcontainersConfiguration;
import dev.chronoforge.job.Job;
import dev.chronoforge.worker.JobWorker;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Throughput + exactly-once benchmark: drains a queue with many concurrent workers and proves no
 * job is processed twice. Logs a BENCHMARK line with the measured numbers.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = "chronoforge.role=api")
class BenchmarkIT {

    private static final Logger log = LoggerFactory.getLogger(BenchmarkIT.class);

    @Autowired
    JobWorker worker;

    @Autowired
    dev.chronoforge.job.JobStore store;

    @Autowired
    JdbcTemplate jdbc;

    @BeforeEach
    void clean() {
        jdbc.execute("TRUNCATE TABLE jobs");
    }

    @Test
    void throughputAndExactlyOnce() throws InterruptedException {
        int jobCount = 2000;
        int concurrency = 16;

        for (int i = 0; i < jobCount; i++) {
            Job j = new Job();
            j.setId(UUID.randomUUID());
            j.setType("email");
            j.setPayload("{\"i\":" + i + "}");
            j.setMaxAttempts(3);
            j.setRunAfter(java.time.Instant.now());
            store.insertIfAbsent(j);
        }

        ExecutorService pool = Executors.newFixedThreadPool(concurrency);
        Queue<Long> latencyMicros = new ConcurrentLinkedQueue<>();
        AtomicInteger processed = new AtomicInteger();
        CountDownLatch start = new CountDownLatch(1);

        for (int c = 0; c < concurrency; c++) {
            String wid = "bench-" + c;
            pool.submit(() -> {
                try {
                    start.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
                while (true) {
                    long s = System.nanoTime();
                    boolean did = worker.processOne(wid);
                    long e = System.nanoTime();
                    if (!did) {
                        break;
                    }
                    latencyMicros.add((e - s) / 1000);
                    processed.incrementAndGet();
                }
            });
        }

        long begin = System.nanoTime();
        start.countDown();
        pool.shutdown();
        assertThat(pool.awaitTermination(120, TimeUnit.SECONDS)).isTrue();
        while (worker.processOne("drain")) {
            processed.incrementAndGet();
        }
        long end = System.nanoTime();

        double seconds = (end - begin) / 1_000_000_000.0;
        double throughput = jobCount / seconds;

        List<Long> sorted = new ArrayList<>(latencyMicros);
        Collections.sort(sorted);
        long p50 = percentile(sorted, 50);
        long p99 = percentile(sorted, 99);

        Integer successCount = jdbc.queryForObject(
                "SELECT count(*) FROM jobs WHERE status = 'SUCCESS'", Integer.class);
        Integer doubleProcessed = jdbc.queryForObject(
                "SELECT count(*) FROM jobs WHERE attempts > 1", Integer.class);

        log.info("BENCHMARK throughput jobs={} workers={} wall={}s throughput={}/s "
                        + "process_p50={}us process_p99={}us success={} double_processed={}",
                jobCount, concurrency, String.format("%.2f", seconds),
                Math.round(throughput), p50, p99, successCount, doubleProcessed);

        assertThat(successCount).isEqualTo(jobCount);
        assertThat(doubleProcessed).isZero();
    }

    private static long percentile(List<Long> sorted, double p) {
        if (sorted.isEmpty()) {
            return 0;
        }
        int idx = (int) Math.ceil(p / 100.0 * sorted.size()) - 1;
        idx = Math.max(0, Math.min(idx, sorted.size() - 1));
        return sorted.get(idx);
    }
}

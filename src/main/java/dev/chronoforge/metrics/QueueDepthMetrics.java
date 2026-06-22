package dev.chronoforge.metrics;

import dev.chronoforge.job.JobStore;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Component;

/** Publishes {@code chronoforge.queue.depth} — the number of ready-to-run jobs — as a gauge. */
@Component
public class QueueDepthMetrics {

    private final JobStore store;
    private final MeterRegistry meters;

    public QueueDepthMetrics(JobStore store, MeterRegistry meters) {
        this.store = store;
        this.meters = meters;
    }

    @PostConstruct
    void register() {
        Gauge.builder("chronoforge.queue.depth", store, JobStore::pendingDepth)
                .description("Number of PENDING jobs that are due to run")
                .register(meters);
    }
}

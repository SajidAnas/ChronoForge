package dev.chronoforge.worker;

import dev.chronoforge.config.ChronoforgeProperties;
import dev.chronoforge.job.JobStore;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Periodically reclaims jobs stuck in RUNNING past their visibility lock — i.e. jobs whose worker
 * crashed. This is what makes the system crash-safe: no acknowledged job is ever lost.
 */
@Component
public class Reaper {

    private static final Logger log = LoggerFactory.getLogger(Reaper.class);

    private final JobStore store;
    private final ChronoforgeProperties props;
    private final MeterRegistry meters;

    public Reaper(JobStore store, ChronoforgeProperties props, MeterRegistry meters) {
        this.store = store;
        this.props = props;
        this.meters = meters;
    }

    @Scheduled(fixedDelayString = "${chronoforge.reaper.interval-ms}")
    public void reapExpiredLocks() {
        if (!props.workerEnabled()) {
            return;
        }
        int reclaimed = store.reapExpired(props.getReaper().getRequeueBackoffSeconds());
        if (reclaimed > 0) {
            meters.counter("chronoforge.jobs", "outcome", "reaped").increment(reclaimed);
            log.warn("reaper reclaimed {} job(s) from expired locks", reclaimed);
        }
    }
}

package dev.chronoforge.config;

import java.time.Duration;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Typed configuration bound from the {@code chronoforge.*} properties.
 *
 * <p>Validates at startup that the visibility timeout safely exceeds the job timeout, so a
 * still-running job can never have its lease expire (and be reclaimed/double-run) before its own
 * deadline.
 */
@ConfigurationProperties(prefix = "chronoforge")
public class ChronoforgeProperties implements InitializingBean {

    public enum Role {
        API, WORKER, BOTH
    }

    private Role role = Role.BOTH;
    private final Worker worker = new Worker();
    private final Retry retry = new Retry();
    private final Reaper reaper = new Reaper();

    public Role getRole() {
        return role;
    }

    public void setRole(Role role) {
        this.role = role;
    }

    public Worker getWorker() {
        return worker;
    }

    public Retry getRetry() {
        return retry;
    }

    public Reaper getReaper() {
        return reaper;
    }

    public boolean apiEnabled() {
        return role == Role.API || role == Role.BOTH;
    }

    public boolean workerEnabled() {
        return role == Role.WORKER || role == Role.BOTH;
    }

    @Override
    public void afterPropertiesSet() {
        int visibility = worker.getVisibilityTimeoutSeconds();
        int jobTimeout = worker.getJobTimeoutSeconds();
        // Margin must cover the reaper interval so a job at its deadline is never reaped first.
        int margin = (int) Math.ceil(reaper.getIntervalMs() / 1000.0) + 1;
        if (visibility <= jobTimeout + margin) {
            throw new IllegalStateException(
                    "chronoforge.worker.visibility-timeout-seconds (" + visibility + ") must exceed "
                    + "job-timeout-seconds (" + jobTimeout + ") by at least " + margin + "s "
                    + "(reaper interval + slack) so a running job is never reclaimed mid-execution");
        }
    }

    public static class Worker {
        /** Number of concurrent worker poll-loops (each runs on a virtual thread). */
        private int concurrency = 8;
        /** How long a worker waits before polling again when no job was claimed. */
        private long pollIntervalMs = 500;
        /** Visibility timeout: how long a claimed job stays locked before the reaper may reclaim it.
         *  Must be safely larger than jobTimeout (validated at startup). */
        private int visibilityTimeoutSeconds = 90;
        /** Hard timeout for executing a single job handler. */
        private int jobTimeoutSeconds = 30;

        public int getConcurrency() {
            return concurrency;
        }

        public void setConcurrency(int concurrency) {
            this.concurrency = concurrency;
        }

        public long getPollIntervalMs() {
            return pollIntervalMs;
        }

        public void setPollIntervalMs(long pollIntervalMs) {
            this.pollIntervalMs = pollIntervalMs;
        }

        public int getVisibilityTimeoutSeconds() {
            return visibilityTimeoutSeconds;
        }

        public void setVisibilityTimeoutSeconds(int visibilityTimeoutSeconds) {
            this.visibilityTimeoutSeconds = visibilityTimeoutSeconds;
        }

        public int getJobTimeoutSeconds() {
            return jobTimeoutSeconds;
        }

        public void setJobTimeoutSeconds(int jobTimeoutSeconds) {
            this.jobTimeoutSeconds = jobTimeoutSeconds;
        }
    }

    public static class Retry {
        private int maxAttempts = 3;
        private Duration baseDelay = Duration.ofSeconds(2);
        private Duration maxDelay = Duration.ofSeconds(60);
        private double jitterFactor = 0.2;

        public int getMaxAttempts() {
            return maxAttempts;
        }

        public void setMaxAttempts(int maxAttempts) {
            this.maxAttempts = maxAttempts;
        }

        public Duration getBaseDelay() {
            return baseDelay;
        }

        public void setBaseDelay(Duration baseDelay) {
            this.baseDelay = baseDelay;
        }

        public Duration getMaxDelay() {
            return maxDelay;
        }

        public void setMaxDelay(Duration maxDelay) {
            this.maxDelay = maxDelay;
        }

        public double getJitterFactor() {
            return jitterFactor;
        }

        public void setJitterFactor(double jitterFactor) {
            this.jitterFactor = jitterFactor;
        }
    }

    public static class Reaper {
        /** How often the reaper scans for expired locks. */
        private long intervalMs = 5000;
        /** Backoff applied to a reclaimed job's run_after, so a crashing job is not instantly re-claimed. */
        private int requeueBackoffSeconds = 10;

        public long getIntervalMs() {
            return intervalMs;
        }

        public void setIntervalMs(long intervalMs) {
            this.intervalMs = intervalMs;
        }

        public int getRequeueBackoffSeconds() {
            return requeueBackoffSeconds;
        }

        public void setRequeueBackoffSeconds(int requeueBackoffSeconds) {
            this.requeueBackoffSeconds = requeueBackoffSeconds;
        }
    }
}

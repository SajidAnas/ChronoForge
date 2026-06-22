package dev.chronoforge.processor;

import dev.chronoforge.job.Job;
import java.time.Duration;

/**
 * Shared simulation logic for the demo handlers. Payload markers drive behaviour so the system is
 * easy to demo and test:
 * <ul>
 *   <li>{@code "fail"}  -> permanent failure (no retry, goes to FAILED)</li>
 *   <li>{@code "flaky"} -> retryable failure (retried with backoff, then DEAD_LETTERED)</li>
 *   <li>{@code "slow"}  -> sleeps 2s (used to exercise the job timeout)</li>
 *   <li>otherwise       -> success</li>
 * </ul>
 */
public abstract class SimulatedHandler implements JobHandler {

    @Override
    public String handle(Job job) throws Exception {
        String payload = job.getPayload() == null ? "" : job.getPayload();
        if (payload.contains("fail")) {
            throw new PermanentException("permanent failure (simulated) for " + type());
        }
        if (payload.contains("flaky")) {
            throw new RetryableException("transient failure (simulated) for " + type());
        }
        if (payload.contains("slow")) {
            Thread.sleep(Duration.ofSeconds(2));
        }
        return "{\"status\":\"ok\",\"handler\":\"" + type() + "\"}";
    }
}

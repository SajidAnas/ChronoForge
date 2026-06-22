package dev.chronoforge.processor;

import dev.chronoforge.job.Job;

/** A handler for one job type. Returns the result as a JSON string, or throws to signal failure. */
public interface JobHandler {

    String type();

    /**
     * Execute the job. Throw {@link PermanentException} for non-retryable failures, or any other
     * exception (incl. {@link RetryableException}) for retryable ones.
     */
    String handle(Job job) throws Exception;
}

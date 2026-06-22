package dev.chronoforge.job;

/**
 * Job lifecycle:
 * PENDING -> RUNNING -> SUCCESS | FAILED | DEAD_LETTERED
 * A retryable failure with attempts remaining goes RUNNING -> PENDING (with a future run_after).
 */
public enum JobStatus {
    PENDING,
    RUNNING,
    SUCCESS,
    FAILED,
    DEAD_LETTERED
}

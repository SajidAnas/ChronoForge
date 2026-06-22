package dev.chronoforge.processor;

/** A transient failure: the job should be retried (with backoff) until attempts are exhausted. */
public class RetryableException extends RuntimeException {

    public RetryableException(String message) {
        super(message);
    }
}

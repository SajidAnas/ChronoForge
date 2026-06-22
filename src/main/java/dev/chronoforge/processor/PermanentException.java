package dev.chronoforge.processor;

/** A permanent failure: the job should NOT be retried; it goes straight to FAILED. */
public class PermanentException extends RuntimeException {

    public PermanentException(String message) {
        super(message);
    }
}

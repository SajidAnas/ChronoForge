package dev.chronoforge.retry;

import java.time.Duration;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.DoubleSupplier;

/**
 * Exponential backoff with jitter for failed-job retries.
 *
 * <p>delay(attempt) = min(baseDelay * 2^attempt, maxDelay), then scaled down by up to
 * {@code jitterFactor} to spread out retries (avoid thundering herds). {@code attempt} is
 * 0-indexed: attempt 0 is the first retry.
 */
public class RetryPolicy {

    private final int maxAttempts;
    private final long baseDelayMs;
    private final long maxDelayMs;
    private final double jitterFactor;
    private final DoubleSupplier rng;

    public RetryPolicy(int maxAttempts, Duration baseDelay, Duration maxDelay, double jitterFactor) {
        this(maxAttempts, baseDelay, maxDelay, jitterFactor,
                () -> ThreadLocalRandom.current().nextDouble());
    }

    // Package-private: lets tests inject a deterministic RNG.
    RetryPolicy(int maxAttempts, Duration baseDelay, Duration maxDelay, double jitterFactor, DoubleSupplier rng) {
        if (jitterFactor < 0.0 || jitterFactor > 1.0) {
            throw new IllegalArgumentException("jitterFactor must be in [0, 1]");
        }
        this.maxAttempts = maxAttempts;
        this.baseDelayMs = Math.max(0L, baseDelay.toMillis());
        this.maxDelayMs = Math.max(0L, maxDelay.toMillis());
        this.jitterFactor = jitterFactor;
        this.rng = rng;
    }

    public int maxAttempts() {
        return maxAttempts;
    }

    /** True if a job already attempted {@code attemptsSoFar} times may be retried again. */
    public boolean shouldRetry(int attemptsSoFar) {
        return attemptsSoFar < maxAttempts;
    }

    /** Delay before the given 0-indexed retry attempt, with jitter applied. */
    public Duration nextDelay(int attempt) {
        return Duration.ofMillis(computeDelayMillis(attempt, rng.getAsDouble()));
    }

    // Pure function (RNG passed in) so it is fully unit-testable.
    long computeDelayMillis(int attempt, double rand01) {
        if (attempt < 0) {
            attempt = 0;
        }
        double exp = (double) baseDelayMs * Math.pow(2.0, attempt);
        double cap = Math.min(exp, (double) maxDelayMs);
        double factor = 1.0 - jitterFactor * rand01;
        long delay = (long) (cap * factor);
        return Math.max(0L, delay);
    }
}

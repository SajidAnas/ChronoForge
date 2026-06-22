package dev.chronoforge.retry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class RetryPolicyTest {

    private RetryPolicy policy() {
        return new RetryPolicy(3, Duration.ofSeconds(2), Duration.ofSeconds(60), 0.2,
                () -> 1.0); // deterministic RNG for nextDelay()
    }

    @Test
    void firstRetryUsesBaseDelayAtRandZero() {
        // rand=0 -> jitter factor 1.0 -> full cap
        assertThat(policy().computeDelayMillis(0, 0.0)).isEqualTo(2000L);
    }

    @Test
    void delayDoublesEachAttempt() {
        RetryPolicy p = policy();
        assertThat(p.computeDelayMillis(0, 0.0)).isEqualTo(2000L);
        assertThat(p.computeDelayMillis(1, 0.0)).isEqualTo(4000L);
        assertThat(p.computeDelayMillis(2, 0.0)).isEqualTo(8000L);
        assertThat(p.computeDelayMillis(3, 0.0)).isEqualTo(16000L);
    }

    @Test
    void delayIsCappedAtMaxDelay() {
        // 2s * 2^10 = 2048s, capped to 60s
        assertThat(policy().computeDelayMillis(10, 0.0)).isEqualTo(60000L);
    }

    @Test
    void largeAttemptDoesNotOverflow() {
        assertThat(policy().computeDelayMillis(100, 0.0)).isEqualTo(60000L);
    }

    @Test
    void negativeAttemptTreatedAsZero() {
        assertThat(policy().computeDelayMillis(-5, 0.0)).isEqualTo(2000L);
    }

    @Test
    void jitterReducesDelayWithinBounds() {
        RetryPolicy p = policy();
        // rand=1.0 -> factor 1 - 0.2*1 = 0.8 -> 2000*0.8 = 1600
        assertThat(p.computeDelayMillis(0, 1.0)).isEqualTo(1600L);
        // rand=0.5 -> factor 0.9 -> 1800
        assertThat(p.computeDelayMillis(0, 0.5)).isEqualTo(1800L);
    }

    @Test
    void jitteredDelayAlwaysWithinExpectedRange() {
        RetryPolicy p = policy();
        // attempt 2 -> cap 8000; with jitterFactor 0.2 delay is in [6400, 8000]
        for (int i = 0; i <= 100; i++) {
            double r = i / 100.0;
            assertThat(p.computeDelayMillis(2, r)).isBetween(6400L, 8000L);
        }
    }

    @Test
    void shouldRetryRespectsMaxAttempts() {
        RetryPolicy p = policy();
        assertThat(p.shouldRetry(0)).isTrue();
        assertThat(p.shouldRetry(2)).isTrue();
        assertThat(p.shouldRetry(3)).isFalse();
        assertThat(p.shouldRetry(4)).isFalse();
    }

    @Test
    void nextDelayUsesInjectedRng() {
        // rng fixed at 1.0 -> attempt 0 delay = 1600ms
        assertThat(policy().nextDelay(0)).isEqualTo(Duration.ofMillis(1600));
    }

    @Test
    void rejectsInvalidJitterFactor() {
        assertThatThrownBy(() -> new RetryPolicy(3, Duration.ofSeconds(1), Duration.ofSeconds(10), 1.5))
                .isInstanceOf(IllegalArgumentException.class);
    }
}

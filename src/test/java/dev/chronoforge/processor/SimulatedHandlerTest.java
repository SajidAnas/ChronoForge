package dev.chronoforge.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.chronoforge.job.Job;
import org.junit.jupiter.api.Test;

class SimulatedHandlerTest {

    private final EmailHandler handler = new EmailHandler();

    private Job withPayload(String payload) {
        Job j = new Job();
        j.setType("email");
        j.setPayload(payload);
        return j;
    }

    @Test
    void successReturnsOkResult() throws Exception {
        assertThat(handler.handle(withPayload("{\"to\":\"a@b.com\"}")))
                .contains("ok")
                .contains("email");
    }

    @Test
    void failPayloadThrowsPermanent() {
        assertThatThrownBy(() -> handler.handle(withPayload("{\"mode\":\"fail\"}")))
                .isInstanceOf(PermanentException.class);
    }

    @Test
    void flakyPayloadThrowsRetryable() {
        assertThatThrownBy(() -> handler.handle(withPayload("{\"mode\":\"flaky\"}")))
                .isInstanceOf(RetryableException.class);
    }
}

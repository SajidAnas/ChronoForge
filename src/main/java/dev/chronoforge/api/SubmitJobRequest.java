package dev.chronoforge.api;

import tools.jackson.databind.JsonNode;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * @param type         job type (must have a registered handler)
 * @param payload      arbitrary JSON payload
 * @param maxAttempts  optional override of the retry cap (1..10)
 * @param delaySeconds optional delay before the job becomes runnable (scheduled execution)
 */
public record SubmitJobRequest(
        @NotBlank String type,
        @NotNull JsonNode payload,
        @Min(1) @Max(10) Integer maxAttempts,
        @Min(0) @Max(31_536_000) Long delaySeconds) {
}

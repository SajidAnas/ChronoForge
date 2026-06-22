package dev.chronoforge.api;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import dev.chronoforge.job.Job;
import dev.chronoforge.job.JobStatus;
import java.time.Instant;
import java.util.UUID;

/** Full view of a job. payload/result are re-parsed to JSON so responses nest cleanly. */
public record JobView(
        UUID id,
        String type,
        JobStatus status,
        JsonNode payload,
        JsonNode result,
        String error,
        int attempts,
        int maxAttempts,
        Instant runAfter,
        Instant createdAt,
        Instant updatedAt,
        Instant startedAt,
        Instant completedAt) {

    public static JobView from(Job j, ObjectMapper mapper) {
        return new JobView(
                j.getId(), j.getType(), j.getStatus(),
                readTree(mapper, j.getPayload()), readTree(mapper, j.getResult()),
                j.getError(), j.getAttempts(), j.getMaxAttempts(), j.getRunAfter(),
                j.getCreatedAt(), j.getUpdatedAt(), j.getStartedAt(), j.getCompletedAt());
    }

    private static JsonNode readTree(ObjectMapper mapper, String json) {
        if (json == null) {
            return null;
        }
        try {
            return mapper.readTree(json);
        } catch (Exception e) {
            return null;
        }
    }
}

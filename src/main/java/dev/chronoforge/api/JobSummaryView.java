package dev.chronoforge.api;

import dev.chronoforge.job.Job;
import dev.chronoforge.job.JobStatus;
import java.time.Instant;
import java.util.UUID;

/** Lightweight view for list endpoints (omits payload/result blobs). */
public record JobSummaryView(
        UUID id,
        String type,
        JobStatus status,
        String error,
        int attempts,
        int maxAttempts,
        Instant createdAt,
        Instant updatedAt,
        Instant startedAt,
        Instant completedAt) {

    public static JobSummaryView from(Job j) {
        return new JobSummaryView(
                j.getId(), j.getType(), j.getStatus(), j.getError(),
                j.getAttempts(), j.getMaxAttempts(), j.getCreatedAt(), j.getUpdatedAt(),
                j.getStartedAt(), j.getCompletedAt());
    }
}

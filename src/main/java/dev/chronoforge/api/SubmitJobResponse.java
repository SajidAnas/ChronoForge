package dev.chronoforge.api;

import dev.chronoforge.job.JobStatus;
import java.time.Instant;
import java.util.UUID;

public record SubmitJobResponse(UUID jobId, JobStatus status, Instant createdAt, boolean deduplicated) {
}

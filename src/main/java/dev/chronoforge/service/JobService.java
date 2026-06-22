package dev.chronoforge.service;

import tools.jackson.databind.JsonNode;
import dev.chronoforge.config.ChronoforgeProperties;
import dev.chronoforge.error.BadRequestException;
import dev.chronoforge.error.ConflictException;
import dev.chronoforge.error.NotFoundException;
import dev.chronoforge.job.Job;
import dev.chronoforge.job.JobRepository;
import dev.chronoforge.job.JobStatus;
import dev.chronoforge.job.JobStore;
import dev.chronoforge.processor.HandlerRegistry;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;

@Service
public class JobService {

    private final JobStore store;
    private final JobRepository repo;
    private final HandlerRegistry registry;
    private final ChronoforgeProperties props;

    public JobService(JobStore store, JobRepository repo, HandlerRegistry registry, ChronoforgeProperties props) {
        this.store = store;
        this.repo = repo;
        this.registry = registry;
        this.props = props;
    }

    public SubmitResult submit(String type, JsonNode payload, Integer maxAttempts,
                               Long delaySeconds, String idempotencyKey) {
        if (registry.get(type).isEmpty()) {
            throw new BadRequestException(
                    "unknown job type '" + type + "'; known types: " + registry.knownTypes());
        }
        int max = maxAttempts != null ? maxAttempts : props.getRetry().getMaxAttempts();
        Instant runAfter = (delaySeconds != null && delaySeconds > 0)
                ? Instant.now().plusSeconds(delaySeconds)
                : Instant.now();

        Job job = new Job();
        job.setId(UUID.randomUUID());
        job.setType(type);
        job.setStatus(JobStatus.PENDING);
        job.setPayload(payload.toString());
        job.setMaxAttempts(max);
        job.setRunAfter(runAfter);
        job.setIdempotencyKey(idempotencyKey);

        boolean inserted = store.insertIfAbsent(job);
        if (!inserted) {
            // Idempotency key already existed -> return the original job (effectively-once submit).
            Job existing = repo.findByIdempotencyKey(idempotencyKey).orElseThrow(
                    () -> new IllegalStateException("insert conflict but no row for key " + idempotencyKey));
            return new SubmitResult(existing, false);
        }
        Job saved = store.findById(job.getId()).orElseThrow();
        return new SubmitResult(saved, true);
    }

    public Job get(UUID id) {
        return repo.findById(id).orElseThrow(() -> new NotFoundException("job not found: " + id));
    }

    public List<Job> list(JobStatus status, int limit) {
        int capped = Math.min(Math.max(limit, 1), 200);
        Pageable page = PageRequest.of(0, capped);
        return status == null
                ? repo.findAllByOrderByCreatedAtDesc(page)
                : repo.findByStatusOrderByCreatedAtDesc(status, page);
    }

    public Job requeue(UUID id) {
        boolean ok = store.requeue(id);
        if (!ok) {
            if (repo.findById(id).isEmpty()) {
                throw new NotFoundException("job not found: " + id);
            }
            throw new ConflictException("job is not requeueable (must be FAILED or DEAD_LETTERED): " + id);
        }
        return store.findById(id).orElseThrow();
    }
}

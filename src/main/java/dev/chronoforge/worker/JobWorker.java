package dev.chronoforge.worker;

import dev.chronoforge.config.ChronoforgeProperties;
import dev.chronoforge.job.Job;
import dev.chronoforge.job.JobStatus;
import dev.chronoforge.job.JobStore;
import dev.chronoforge.processor.HandlerRegistry;
import dev.chronoforge.processor.JobHandler;
import dev.chronoforge.processor.PermanentException;
import dev.chronoforge.retry.RetryPolicy;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * The worker engine. Each poll-loop runs on a virtual thread and repeatedly:
 * claim a job (SKIP LOCKED) -> run its handler (bounded by a timeout) -> mark success, schedule a
 * retry, or dead-letter. Completion writes are fenced on the held lease, so a worker that lost its
 * lease (e.g. its job was reaped) cannot clobber the new owner. Poll loops only start when the role
 * includes "worker"; {@link #processOne} is always callable (used directly by tests).
 */
@Component
public class JobWorker implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(JobWorker.class);

    private final JobStore store;
    private final HandlerRegistry registry;
    private final RetryPolicy retryPolicy;
    private final ChronoforgeProperties props;
    private final MeterRegistry meters;

    private final String instanceId = "cf-" + UUID.randomUUID().toString().substring(0, 8);

    private volatile boolean running = false;
    private ExecutorService pollExecutor;
    private ExecutorService handlerExecutor;

    public JobWorker(JobStore store, HandlerRegistry registry, RetryPolicy retryPolicy,
                     ChronoforgeProperties props, MeterRegistry meters) {
        this.store = store;
        this.registry = registry;
        this.retryPolicy = retryPolicy;
        this.props = props;
        this.meters = meters;
    }

    @PostConstruct
    void init() {
        // Exists regardless of role so processOne() works even on an api-only node / in tests.
        this.handlerExecutor = Executors.newVirtualThreadPerTaskExecutor();
    }

    /** Claim and process a single job as {@code workerId}. Returns true iff a job was claimed. */
    public boolean processOne(String workerId) {
        Optional<Job> claimed = store.claimNext(workerId, props.getWorker().getVisibilityTimeoutSeconds());
        if (claimed.isEmpty()) {
            return false;
        }
        Job job = claimed.get();
        Optional<JobHandler> handler = registry.get(job.getType());
        if (handler.isEmpty()) {
            recordTerminal(job, workerId, JobStatus.FAILED, "no handler for type: " + job.getType());
            return true;
        }

        Timer.Sample sample = Timer.start(meters);
        Future<String> future = null;
        try {
            future = handlerExecutor.submit(() -> handler.get().handle(job));
            String result = future.get(props.getWorker().getJobTimeoutSeconds(), TimeUnit.SECONDS);
            boolean applied = store.markSuccess(job.getId(), workerId, result);
            meters.counter("chronoforge.jobs", "outcome", applied ? "success" : "lease_lost").increment();
            if (!applied) {
                log.warn("lost lease before marking job {} success (reaped mid-run?)", job.getId());
            }
        } catch (TimeoutException e) {
            future.cancel(true); // interrupt the orphaned handler so it can't keep side-effecting
            handleFailure(job, workerId, "job timed out", true);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            boolean retryable = !(cause instanceof PermanentException);
            handleFailure(job, workerId, cause.getMessage(), retryable);
        } catch (InterruptedException e) {
            if (future != null) {
                future.cancel(true);
            }
            Thread.currentThread().interrupt();
            handleFailure(job, workerId, "worker interrupted", true);
        } finally {
            sample.stop(meters.timer("chronoforge.job.duration"));
        }
        return true;
    }

    private void handleFailure(Job job, String workerId, String error, boolean retryable) {
        if (retryable && job.getAttempts() < job.getMaxAttempts()) {
            long delayMs = retryPolicy.nextDelay(job.getAttempts() - 1).toMillis();
            boolean applied = store.markForRetry(job.getId(), workerId, delayMs, error);
            if (applied) {
                meters.counter("chronoforge.jobs", "outcome", "retried").increment();
                log.info("job {} failed, retry in {}ms (attempt {}/{})",
                        job.getId(), delayMs, job.getAttempts(), job.getMaxAttempts());
            } else {
                meters.counter("chronoforge.jobs", "outcome", "lease_lost").increment();
                log.warn("lost lease before scheduling retry for job {}", job.getId());
            }
        } else {
            recordTerminal(job, workerId, retryable ? JobStatus.DEAD_LETTERED : JobStatus.FAILED, error);
        }
    }

    private void recordTerminal(Job job, String workerId, JobStatus terminal, String error) {
        boolean applied = store.markTerminalFailure(job.getId(), workerId, terminal, error);
        if (applied) {
            String outcome = terminal == JobStatus.DEAD_LETTERED ? "dead_lettered" : "failed";
            meters.counter("chronoforge.jobs", "outcome", outcome).increment();
            log.warn("job {} -> {} ({})", job.getId(), terminal, error);
        } else {
            meters.counter("chronoforge.jobs", "outcome", "lease_lost").increment();
            log.warn("lost lease before marking job {} terminal", job.getId());
        }
    }

    // ---- SmartLifecycle: poll loops only run when the role includes "worker" ----

    @Override
    public void start() {
        if (!props.workerEnabled()) {
            log.info("worker role disabled; not starting poll loops");
            return;
        }
        int concurrency = props.getWorker().getConcurrency();
        running = true;
        pollExecutor = Executors.newVirtualThreadPerTaskExecutor();
        for (int i = 0; i < concurrency; i++) {
            String wid = instanceId + "-" + i;
            pollExecutor.submit(() -> pollLoop(wid));
        }
        log.info("started {} worker poll-loops (instance {})", concurrency, instanceId);
    }

    private void pollLoop(String workerId) {
        long idleSleep = props.getWorker().getPollIntervalMs();
        while (running) {
            try {
                if (!processOne(workerId)) {
                    Thread.sleep(idleSleep);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception e) {
                log.error("poll loop error", e);
                sleepQuietly(idleSleep);
            }
        }
    }

    private void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void stop() {
        drain();
    }

    @Override
    public void stop(Runnable callback) {
        drain();
        callback.run();
    }

    /**
     * Stop claiming new jobs, then give in-flight jobs a bounded window to finish and persist their
     * terminal state. Anything still running past the budget is interrupted and re-queued (the
     * reaper recovers it), so no job is lost. Budget stays within Spring's shutdown phase timeout.
     */
    private void drain() {
        running = false;
        if (pollExecutor != null) {
            long budget = Math.min(props.getWorker().getJobTimeoutSeconds(), 15);
            pollExecutor.shutdown();
            if (!awaitQuietly(pollExecutor, budget)) {
                pollExecutor.shutdownNow();
            }
        }
    }

    private boolean awaitQuietly(ExecutorService ex, long seconds) {
        try {
            return ex.awaitTermination(seconds, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @PreDestroy
    void shutdown() {
        running = false;
        if (pollExecutor != null) {
            pollExecutor.shutdownNow();
        }
        if (handlerExecutor != null) {
            handlerExecutor.shutdownNow();
        }
    }
}

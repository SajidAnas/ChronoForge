package dev.chronoforge.api;

import tools.jackson.databind.ObjectMapper;
import dev.chronoforge.job.Job;
import dev.chronoforge.job.JobStatus;
import dev.chronoforge.service.JobService;
import dev.chronoforge.service.SubmitResult;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/jobs")
public class JobController {

    private final JobService service;
    private final ObjectMapper mapper;

    public JobController(JobService service, ObjectMapper mapper) {
        this.service = service;
        this.mapper = mapper;
    }

    @PostMapping
    public ResponseEntity<SubmitJobResponse> submit(
            @Valid @RequestBody SubmitJobRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        SubmitResult r = service.submit(
                req.type(), req.payload(), req.maxAttempts(), req.delaySeconds(), idempotencyKey);
        Job job = r.job();
        SubmitJobResponse body = new SubmitJobResponse(
                job.getId(), job.getStatus(), job.getCreatedAt(), !r.created());
        return ResponseEntity.status(r.created() ? HttpStatus.CREATED : HttpStatus.OK).body(body);
    }

    @GetMapping("/{id}")
    public JobView get(@PathVariable UUID id) {
        return JobView.from(service.get(id), mapper);
    }

    @GetMapping
    public List<JobSummaryView> list(
            @RequestParam(required = false) JobStatus status,
            @RequestParam(defaultValue = "50") int limit) {
        return service.list(status, limit).stream().map(JobSummaryView::from).toList();
    }

    @GetMapping("/dead")
    public List<JobSummaryView> dead(@RequestParam(defaultValue = "50") int limit) {
        return service.list(JobStatus.DEAD_LETTERED, limit).stream().map(JobSummaryView::from).toList();
    }

    @PostMapping("/{id}/requeue")
    public JobView requeue(@PathVariable UUID id) {
        return JobView.from(service.requeue(id), mapper);
    }
}

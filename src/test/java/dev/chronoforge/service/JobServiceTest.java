package dev.chronoforge.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;

import dev.chronoforge.config.ChronoforgeProperties;
import dev.chronoforge.error.BadRequestException;
import dev.chronoforge.error.ConflictException;
import dev.chronoforge.error.NotFoundException;
import dev.chronoforge.job.Job;
import dev.chronoforge.job.JobRepository;
import dev.chronoforge.job.JobStatus;
import dev.chronoforge.job.JobStore;
import dev.chronoforge.processor.EmailHandler;
import dev.chronoforge.processor.HandlerRegistry;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@ExtendWith(MockitoExtension.class)
class JobServiceTest {

    @Mock
    JobStore store;
    @Mock
    JobRepository repo;
    @Mock
    HandlerRegistry registry;

    private final ChronoforgeProperties props = new ChronoforgeProperties();
    private final JsonMapper mapper = JsonMapper.builder().build();
    private JobService service;

    @BeforeEach
    void setUp() {
        service = new JobService(store, repo, registry, props);
    }

    private JsonNode payload() {
        return mapper.readTree("{\"k\":1}");
    }

    @Test
    void rejectsUnknownType() {
        given(registry.get("nope")).willReturn(Optional.empty());
        assertThatThrownBy(() -> service.submit("nope", payload(), null, null, null))
                .isInstanceOf(BadRequestException.class);
    }

    @Test
    void submitsValidJob() {
        given(registry.get("email")).willReturn(Optional.of(new EmailHandler()));
        given(store.insertIfAbsent(any())).willReturn(true);
        given(store.findById(any())).willAnswer(inv -> {
            Job j = new Job();
            j.setId(inv.getArgument(0));
            j.setStatus(JobStatus.PENDING);
            return Optional.of(j);
        });

        SubmitResult r = service.submit("email", payload(), null, null, null);

        assertThat(r.created()).isTrue();
        verify(store).insertIfAbsent(any());
    }

    @Test
    void deduplicatesOnIdempotencyKey() {
        given(registry.get("email")).willReturn(Optional.of(new EmailHandler()));
        given(store.insertIfAbsent(any())).willReturn(false);
        Job existing = new Job();
        existing.setId(UUID.randomUUID());
        existing.setStatus(JobStatus.SUCCESS);
        given(repo.findByIdempotencyKey("key")).willReturn(Optional.of(existing));

        SubmitResult r = service.submit("email", payload(), null, null, "key");

        assertThat(r.created()).isFalse();
        assertThat(r.job()).isSameAs(existing);
    }

    @Test
    void requeueMissingJobThrowsNotFound() {
        UUID id = UUID.randomUUID();
        given(store.requeue(id)).willReturn(false);
        given(repo.findById(id)).willReturn(Optional.empty());

        assertThatThrownBy(() -> service.requeue(id)).isInstanceOf(NotFoundException.class);
    }

    @Test
    void requeueNonRequeueableThrowsConflict() {
        UUID id = UUID.randomUUID();
        given(store.requeue(id)).willReturn(false);
        given(repo.findById(id)).willReturn(Optional.of(new Job()));

        assertThatThrownBy(() -> service.requeue(id)).isInstanceOf(ConflictException.class);
    }
}

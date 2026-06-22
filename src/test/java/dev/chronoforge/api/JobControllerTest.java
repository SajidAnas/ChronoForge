package dev.chronoforge.api;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.chronoforge.error.NotFoundException;
import dev.chronoforge.job.Job;
import dev.chronoforge.job.JobStatus;
import dev.chronoforge.service.JobService;
import dev.chronoforge.service.SubmitResult;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(JobController.class)
class JobControllerTest {

    @Autowired
    MockMvc mvc;

    @MockitoBean
    JobService service;

    @Test
    void submitReturns201() throws Exception {
        Job job = new Job();
        job.setId(UUID.randomUUID());
        job.setStatus(JobStatus.PENDING);
        job.setCreatedAt(Instant.now());
        given(service.submit(any(), any(), any(), any(), any())).willReturn(new SubmitResult(job, true));

        mvc.perform(post("/jobs").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\":\"email\",\"payload\":{\"to\":\"a@b.com\"}}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.deduplicated").value(false));
    }

    @Test
    void missingTypeReturns400() throws Exception {
        mvc.perform(post("/jobs").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"payload\":{\"x\":1}}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void getMissingJobReturns404() throws Exception {
        given(service.get(any())).willThrow(new NotFoundException("nope"));

        mvc.perform(get("/jobs/" + UUID.randomUUID()))
                .andExpect(status().isNotFound());
    }
}

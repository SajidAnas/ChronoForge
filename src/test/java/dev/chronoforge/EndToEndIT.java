package dev.chronoforge;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.json.JsonMapper;

/**
 * Boots the whole application (role=both, so worker poll-loops run) on a random port and exercises
 * the full path over HTTP: submit -> service -> insert -> worker claim/execute -> read back SUCCESS.
 * Uses the JDK HttpClient + the {@code local.server.port} property (no version-specific test helpers).
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class EndToEndIT {

    @Value("${local.server.port}")
    int port;

    private final HttpClient http = HttpClient.newHttpClient();
    private final JsonMapper mapper = JsonMapper.builder().build();

    @Test
    void submitOverHttpIsProcessedToSuccess() throws Exception {
        String base = "http://localhost:" + port;

        HttpResponse<String> submit = http.send(
                HttpRequest.newBuilder(URI.create(base + "/jobs"))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(
                                "{\"type\":\"email\",\"payload\":{\"to\":\"alice@example.com\"}}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString());

        assertThat(submit.statusCode()).isEqualTo(201);
        String jobId = mapper.readTree(submit.body()).get("jobId").asText();
        assertThat(jobId).isNotBlank();

        String status = null;
        for (int i = 0; i < 50 && !"SUCCESS".equals(status); i++) {
            HttpResponse<String> get = http.send(
                    HttpRequest.newBuilder(URI.create(base + "/jobs/" + jobId)).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            status = mapper.readTree(get.body()).get("status").asText();
            if (!"SUCCESS".equals(status)) {
                Thread.sleep(200);
            }
        }

        assertThat(status).isEqualTo("SUCCESS");
    }
}

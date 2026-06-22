package dev.chronoforge;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

/**
 * Integration test (Failsafe, *IT) — needs Docker for the Postgres Testcontainer.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class ChronoforgeApplicationIT {

    @Test
    void contextLoads() {
    }
}

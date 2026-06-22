package dev.chronoforge.config;

import dev.chronoforge.retry.RetryPolicy;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class ChronoforgeConfig {

    @Bean
    RetryPolicy retryPolicy(ChronoforgeProperties props) {
        ChronoforgeProperties.Retry r = props.getRetry();
        return new RetryPolicy(r.getMaxAttempts(), r.getBaseDelay(), r.getMaxDelay(), r.getJitterFactor());
    }
}

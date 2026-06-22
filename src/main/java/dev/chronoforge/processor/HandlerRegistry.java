package dev.chronoforge.processor;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/** Maps a job type to its handler. Built from all {@link JobHandler} beans on the classpath. */
@Component
public class HandlerRegistry {

    private final Map<String, JobHandler> byType;

    public HandlerRegistry(List<JobHandler> handlers) {
        this.byType = handlers.stream()
                .collect(Collectors.toUnmodifiableMap(JobHandler::type, Function.identity()));
    }

    public Optional<JobHandler> get(String type) {
        return Optional.ofNullable(byType.get(type));
    }

    public Set<String> knownTypes() {
        return byType.keySet();
    }
}

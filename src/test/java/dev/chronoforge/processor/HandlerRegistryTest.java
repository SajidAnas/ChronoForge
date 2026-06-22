package dev.chronoforge.processor;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class HandlerRegistryTest {

    private final HandlerRegistry registry = new HandlerRegistry(
            List.of(new EmailHandler(), new ImageResizeHandler(), new DataTransformHandler()));

    @Test
    void mapsHandlersByType() {
        assertThat(registry.get("email")).containsInstanceOf(EmailHandler.class);
        assertThat(registry.get("image_resize")).containsInstanceOf(ImageResizeHandler.class);
        assertThat(registry.get("data_transform")).containsInstanceOf(DataTransformHandler.class);
    }

    @Test
    void unknownTypeIsEmpty() {
        assertThat(registry.get("nope")).isEmpty();
    }

    @Test
    void knownTypesListsAll() {
        assertThat(registry.knownTypes())
                .containsExactlyInAnyOrder("email", "image_resize", "data_transform");
    }
}

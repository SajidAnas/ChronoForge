package dev.chronoforge.processor;

import org.springframework.stereotype.Component;

@Component
public class ImageResizeHandler extends SimulatedHandler {

    @Override
    public String type() {
        return "image_resize";
    }
}

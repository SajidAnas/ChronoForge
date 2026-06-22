package dev.chronoforge.processor;

import org.springframework.stereotype.Component;

@Component
public class DataTransformHandler extends SimulatedHandler {

    @Override
    public String type() {
        return "data_transform";
    }
}

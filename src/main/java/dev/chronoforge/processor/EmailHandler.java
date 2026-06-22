package dev.chronoforge.processor;

import org.springframework.stereotype.Component;

@Component
public class EmailHandler extends SimulatedHandler {

    @Override
    public String type() {
        return "email";
    }
}

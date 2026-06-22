package dev.chronoforge;

import org.springframework.boot.SpringApplication;

public class TestChronoforgeApplication {

	public static void main(String[] args) {
		SpringApplication.from(ChronoforgeApplication::main).with(TestcontainersConfiguration.class).run(args);
	}

}

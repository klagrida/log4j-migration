package com.example.logdemo;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class Application {

    public static void main(String[] args) {
        // Logging is configured by Spring Boot's Log4J2LoggingSystem from log4j2-spring.xml
        SpringApplication.run(Application.class, args);
    }
}

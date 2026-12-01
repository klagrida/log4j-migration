package com.example.logdemo;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.logging.LoggingSystem;

@SpringBootApplication
public class Application {

    public static void main(String[] args) {
        // Spring Boot has no Log4j 1 support. Without this, Boot would pick JavaLoggingSystem
        // and fight with Log4j 1, which configures itself from log4j.properties on the classpath.
        if (System.getProperty(LoggingSystem.SYSTEM_PROPERTY) == null) {
            System.setProperty(LoggingSystem.SYSTEM_PROPERTY, LoggingSystem.NONE);
        }
        SpringApplication.run(Application.class, args);
    }
}

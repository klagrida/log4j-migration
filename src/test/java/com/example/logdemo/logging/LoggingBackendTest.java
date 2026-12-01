package com.example.logdemo.logging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.ConsoleAppender;
import org.apache.logging.log4j.core.appender.RollingFileAppender;
import org.apache.logging.log4j.core.config.Configuration;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.boot.logging.log4j2.Log4J2LoggingSystem;

import com.example.logdemo.support.PostgresIntegrationTest;

/**
 * Guards which logging backend is actually wired up. A Spring test because log4j2-spring.xml is loaded by
 * Spring Boot, not by Log4j on its own.
 */
class LoggingBackendTest extends PostgresIntegrationTest {

    @Autowired
    private LoggingSystem loggingSystem;

    @Test
    void slf4jIsBoundToLog4j2() {
        assertThat(LoggerFactory.getILoggerFactory().getClass().getName())
                .isEqualTo("org.apache.logging.slf4j.Log4jLoggerFactory");
    }

    @Test
    void springBootManagesLog4j2() {
        assertThat(loggingSystem).isInstanceOf(Log4J2LoggingSystem.class);
    }

    @Test
    void log4j2SpringXmlIsLoadedWithAllAppenders() {
        Configuration config = ((LoggerContext) LogManager.getContext(false)).getConfiguration();

        assertThat(config.getConfigurationSource().getLocation()).endsWith("log4j2-spring.xml");
        assertThat(config.getAppenders().get("CONSOLE")).isInstanceOf(ConsoleAppender.class);
        assertThat(config.getAppenders().get("FILE")).isInstanceOf(RollingFileAppender.class);
        assertThat(config.getAppenders().get("DB")).isInstanceOf(DatabaseLogAppender.class);
        assertThat(((DatabaseLogAppender) config.getAppenders().get("DB")).getIdKey()).isEqualTo("traceId");
        assertThat(config.getLoggerConfig("com.example.logdemo").getLevel()).isEqualTo(Level.DEBUG);
    }

    @Test
    void log4j1IsNotOnTheClasspath() {
        assertThatThrownBy(() -> Class.forName("org.apache.log4j.AppenderSkeleton"))
                .isInstanceOf(ClassNotFoundException.class);
    }

    @Test
    void logbackIsNotOnTheClasspath() {
        assertThatThrownBy(() -> Class.forName("ch.qos.logback.classic.LoggerContext"))
                .isInstanceOf(ClassNotFoundException.class);
    }
}

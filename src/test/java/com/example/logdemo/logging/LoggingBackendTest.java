package com.example.logdemo.logging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.apache.log4j.LogManager;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

/**
 * Guards which logging backend is actually wired up. On the log4j2 migration branch these
 * assertions are expected to change - that is the point of having them.
 */
class LoggingBackendTest {

    @Test
    void slf4jIsBoundToLog4j1() {
        assertThat(LoggerFactory.getILoggerFactory().getClass().getName())
                .isEqualTo("org.slf4j.impl.Log4jLoggerFactory");
    }

    @Test
    void log4jPropertiesIsLoadedWithAllAppenders() {
        org.apache.log4j.Logger root = LogManager.getRootLogger();

        assertThat(root.getAppender("CONSOLE")).isInstanceOf(org.apache.log4j.ConsoleAppender.class);
        assertThat(root.getAppender("FILE")).isInstanceOf(org.apache.log4j.RollingFileAppender.class);
        assertThat(root.getAppender("DB")).isInstanceOf(DatabaseLogAppender.class);
        assertThat(((DatabaseLogAppender) root.getAppender("DB")).getIdKey()).isEqualTo("traceId");
        assertThat(LogManager.getLogger("com.example.logdemo").getLevel())
                .isEqualTo(org.apache.log4j.Level.DEBUG);
    }

    @Test
    void logbackIsNotOnTheClasspath() {
        assertThatThrownBy(() -> Class.forName("ch.qos.logback.classic.LoggerContext"))
                .isInstanceOf(ClassNotFoundException.class);
    }
}

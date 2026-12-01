package com.example.logdemo.logging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.apache.log4j.Level;
import org.apache.log4j.Logger;
import org.apache.log4j.spi.LoggingEvent;
import org.junit.jupiter.api.Test;

/** Appender behaviour that needs no database. */
class DatabaseLogAppenderTest {

    private static LoggingEvent event(Level level, String message) {
        Logger logger = Logger.getLogger("unit.test");
        return new LoggingEvent(Logger.class.getName(), logger, level, message, null);
    }

    @Test
    void dropsEventsUntilDataSourceIsBound() {
        DatabaseLogAppender appender = new DatabaseLogAppender();

        appender.doAppend(event(Level.ERROR, "too early"));
        appender.doAppend(event(Level.ERROR, "still too early"));

        assertThat(appender.getDroppedEvents()).isEqualTo(2);
    }

    @Test
    void respectsThreshold() {
        DatabaseLogAppender appender = new DatabaseLogAppender();
        appender.setThreshold(Level.WARN);

        appender.doAppend(event(Level.INFO, "below threshold, never reaches append()"));

        assertThat(appender.getDroppedEvents()).isZero();
    }

    @Test
    void rejectsTableNamesThatAreNotPlainIdentifiers() {
        DatabaseLogAppender appender = new DatabaseLogAppender();

        assertThatThrownBy(() -> appender.setTableName("app_log; drop table customer"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(appender.getTableName()).isEqualTo("app_log");
    }
}

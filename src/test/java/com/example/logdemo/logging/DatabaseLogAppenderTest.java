package com.example.logdemo.logging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.Filter;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.filter.ThresholdFilter;
import org.apache.logging.log4j.core.impl.Log4jLogEvent;
import org.apache.logging.log4j.message.SimpleMessage;
import org.junit.jupiter.api.Test;

/** Appender behaviour that needs no database. */
class DatabaseLogAppenderTest {

    private static LogEvent event(Level level, String message) {
        return Log4jLogEvent.newBuilder()
                .setLoggerName("unit.test")
                .setLevel(level)
                .setMessage(new SimpleMessage(message))
                .build();
    }

    private static DatabaseLogAppender appender(Filter filter) {
        DatabaseLogAppender appender = DatabaseLogAppender.createAppender("DB", "app_log", true, filter, null);
        appender.start();
        return appender;
    }

    @Test
    void dropsEventsUntilDataSourceIsBound() {
        DatabaseLogAppender appender = appender(null);

        appender.append(event(Level.ERROR, "too early"));
        appender.append(event(Level.ERROR, "still too early"));

        assertThat(appender.getDroppedEvents()).isEqualTo(2);
    }

    @Test
    void respectsThreshold() {
        // Log4j 2 replaced AppenderSkeleton's threshold with a Filter; Log4j calls isFiltered() before append()
        DatabaseLogAppender appender = appender(
                ThresholdFilter.createFilter(Level.WARN, Filter.Result.ACCEPT, Filter.Result.DENY));

        assertThat(appender.isFiltered(event(Level.INFO, "below threshold"))).isTrue();
        assertThat(appender.isFiltered(event(Level.WARN, "at threshold"))).isFalse();
    }

    @Test
    void rejectsTableNamesThatAreNotPlainIdentifiers() {
        assertThatThrownBy(() -> DatabaseLogAppender.createAppender(
                "DB", "app_log; drop table customer", true, null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void defaultsToAppLogTable() {
        assertThat(DatabaseLogAppender.createAppender("DB", "app_log", true, null, null).getTableName())
                .isEqualTo("app_log");
    }
}

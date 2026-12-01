package com.example.logdemo.logging;

import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;

import javax.sql.DataSource;

import org.apache.log4j.Appender;
import org.apache.log4j.LogManager;
import org.apache.log4j.Logger;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Hands Spring's {@link DataSource} to every {@link DatabaseLogAppender} configured in
 * log4j.properties once the context is up (Flyway has created the table by then), and takes it
 * away again on shutdown so the appender never writes to a closed pool.
 */
@Component
public class DatabaseLogAppenderBinder {

    private final DataSource dataSource;

    public DatabaseLogAppenderBinder(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @EventListener(ContextRefreshedEvent.class)
    public void bind() {
        findAppenders().forEach(appender -> appender.setDataSource(dataSource));
    }

    @EventListener(ContextClosedEvent.class)
    public void unbind() {
        findAppenders().forEach(appender -> appender.setDataSource(null));
    }

    /** Looks through the root logger and every configured logger (Log4j 1 API). */
    static List<DatabaseLogAppender> findAppenders() {
        List<DatabaseLogAppender> result = new ArrayList<>();
        collect(LogManager.getRootLogger(), result);
        Enumeration<?> loggers = LogManager.getCurrentLoggers();
        while (loggers.hasMoreElements()) {
            collect((Logger) loggers.nextElement(), result);
        }
        return result;
    }

    private static void collect(Logger logger, List<DatabaseLogAppender> result) {
        Enumeration<?> appenders = logger.getAllAppenders();
        while (appenders.hasMoreElements()) {
            Appender appender = (Appender) appenders.nextElement();
            if (appender instanceof DatabaseLogAppender && !result.contains(appender)) {
                result.add((DatabaseLogAppender) appender);
            }
        }
    }
}

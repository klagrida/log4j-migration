package com.example.logdemo.logging;

import java.beans.PropertyChangeEvent;
import java.beans.PropertyChangeListener;
import java.util.List;
import java.util.stream.Collectors;

import javax.sql.DataSource;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.config.Configuration;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Hands Spring's {@link DataSource} to every {@link DatabaseLogAppender} in the Log4j 2 configuration once the
 * context is up (Flyway has created the table by then), and takes it away again on shutdown so the appender never
 * writes to a closed pool.
 *
 * <p>Log4j 2 builds <em>new</em> appender instances whenever it reconfigures (file reload with
 * {@code monitorInterval}, JMX, {@code LoggerContext.reconfigure()}, ...). The binder therefore listens for
 * configuration changes and binds the new instances too.
 */
@Component
public class DatabaseLogAppenderBinder {

    private final DataSource dataSource;
    private final PropertyChangeListener reconfigurationListener = this::onConfigurationChange;

    public DatabaseLogAppenderBinder(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @EventListener(ContextRefreshedEvent.class)
    public void bind() {
        LoggerContext context = loggerContext();
        context.removePropertyChangeListener(reconfigurationListener); // refresh can fire more than once
        context.addPropertyChangeListener(reconfigurationListener);
        findAppenders(context.getConfiguration()).forEach(appender -> appender.setDataSource(dataSource));
    }

    @EventListener(ContextClosedEvent.class)
    public void unbind() {
        LoggerContext context = loggerContext();
        context.removePropertyChangeListener(reconfigurationListener);
        findAppenders(context.getConfiguration()).forEach(appender -> appender.setDataSource(null));
    }

    private void onConfigurationChange(PropertyChangeEvent event) {
        if (LoggerContext.PROPERTY_CONFIG.equals(event.getPropertyName())
                && event.getNewValue() instanceof Configuration) {
            findAppenders((Configuration) event.getNewValue()).forEach(appender -> appender.setDataSource(dataSource));
        }
    }

    /** All {@link DatabaseLogAppender}s declared in the current Log4j 2 configuration. */
    static List<DatabaseLogAppender> findAppenders() {
        return findAppenders(loggerContext().getConfiguration());
    }

    private static List<DatabaseLogAppender> findAppenders(Configuration configuration) {
        return configuration.getAppenders().values().stream()
                .filter(DatabaseLogAppender.class::isInstance)
                .map(DatabaseLogAppender.class::cast)
                .collect(Collectors.toList());
    }

    private static LoggerContext loggerContext() {
        return (LoggerContext) LogManager.getContext(false);
    }
}

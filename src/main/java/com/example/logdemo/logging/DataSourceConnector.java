package com.example.logdemo.logging;

import javax.sql.DataSource;

import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/** Gives the database appender Spring's DataSource once the app is started (Flyway has created app_log by then). */
@Component
public class DataSourceConnector {

    private final DataSource dataSource;

    public DataSourceConnector(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @EventListener(ContextRefreshedEvent.class)
    public void connect() {
        DatabaseLogAppender.setDataSource(dataSource);
    }

    @EventListener(ContextClosedEvent.class)
    public void disconnect() {
        DatabaseLogAppender.setDataSource(null);
    }
}

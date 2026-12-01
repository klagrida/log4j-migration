package com.example.logdemo.logging;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

import javax.sql.DataSource;

import org.apache.log4j.AppenderSkeleton;
import org.apache.log4j.spi.ErrorCode;
import org.apache.log4j.spi.LoggingEvent;

/**
 * Log4j 1.x appender that writes log events into a PostgreSQL table.
 *
 * <p>Configured from log4j.properties like any Log4j 1 appender (bean-style setters, e.g.
 * {@code log4j.appender.DB.TableName=app_log}). Log4j initialises long before Spring, so the
 * {@link DataSource} is injected later by {@link DatabaseLogAppenderBinder}; events logged before
 * that are dropped and counted.
 */
public class DatabaseLogAppender extends AppenderSkeleton {

    private static final Pattern SQL_IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,62}");

    /** Prevents endless recursion if the JDBC/pool code logs while we are writing an event. */
    private static final ThreadLocal<Boolean> APPENDING = new ThreadLocal<>();

    private volatile DataSource dataSource;
    private String tableName = "app_log";
    private String insertSql = buildInsertSql(tableName);
    private final AtomicLong droppedEvents = new AtomicLong();

    // ---- configuration (called by log4j's PropertyConfigurator) ----

    public String getTableName() {
        return tableName;
    }

    public void setTableName(String tableName) {
        if (tableName == null || !SQL_IDENTIFIER.matcher(tableName).matches()) {
            throw new IllegalArgumentException("Invalid table name: " + tableName);
        }
        this.tableName = tableName;
        this.insertSql = buildInsertSql(tableName);
    }

    // ---- wiring (called from Spring) ----

    public void setDataSource(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    public long getDroppedEvents() {
        return droppedEvents.get();
    }

    // ---- AppenderSkeleton ----

    @Override
    protected void append(LoggingEvent event) {
        DataSource ds = this.dataSource;
        if (ds == null || APPENDING.get() != null) {
            droppedEvents.incrementAndGet();
            return;
        }
        APPENDING.set(Boolean.TRUE);
        try (Connection connection = ds.getConnection();
             PreparedStatement ps = connection.prepareStatement(insertSql)) {
            ps.setTimestamp(1, new Timestamp(event.getTimeStamp()));
            ps.setString(2, event.getLevel().toString());
            ps.setString(3, event.getLoggerName());
            ps.setString(4, event.getThreadName());
            ps.setString(5, layout != null ? layout.format(event) : event.getRenderedMessage());
            Object traceId = event.getMDC("traceId");
            ps.setString(6, traceId != null ? traceId.toString() : null);
            ps.setString(7, stackTraceOf(event));
            ps.executeUpdate();
        } catch (SQLException e) {
            droppedEvents.incrementAndGet();
            errorHandler.error("Could not write log event to table " + tableName, e, ErrorCode.WRITE_FAILURE, event);
        } finally {
            APPENDING.remove();
        }
    }

    @Override
    public boolean requiresLayout() {
        return false;
    }

    @Override
    public void close() {
        closed = true;
        dataSource = null;
    }

    private static String stackTraceOf(LoggingEvent event) {
        String[] lines = event.getThrowableStrRep();
        return lines == null ? null : String.join(System.lineSeparator(), lines);
    }

    private static String buildInsertSql(String table) {
        return "insert into " + table
                + " (logged_at, level, logger, thread, message, trace_id, stack_trace)"
                + " values (?, ?, ?, ?, ?, ?, ?)";
    }
}

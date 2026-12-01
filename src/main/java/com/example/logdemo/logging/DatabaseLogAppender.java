package com.example.logdemo.logging;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;

import javax.sql.DataSource;

import org.apache.log4j.AppenderSkeleton;
import org.apache.log4j.spi.ErrorCode;
import org.apache.log4j.spi.LoggingEvent;

/**
 * Log4j 1.x appender that inserts log events <b>that carry an id</b> into the {@code app_log} table.
 * Events without the id are ignored here; the FILE appender still logs them.
 *
 * <p>The id is read from the MDC key configured in log4j.properties ({@code log4j.appender.DB.IdKey}).
 */
public class DatabaseLogAppender extends AppenderSkeleton {

    private static final String INSERT_SQL = "insert into app_log"
            + " (logged_at, level, logger, thread, message, trace_id, stack_trace)"
            + " values (?, ?, ?, ?, ?, ?, ?)";

    /** Log4j creates this appender before Spring starts, so Spring sets the DataSource later (see DataSourceConnector). */
    private static volatile DataSource dataSource;

    private String idKey = "traceId";

    public static void setDataSource(DataSource ds) {
        dataSource = ds;
    }

    // called by log4j for log4j.appender.DB.IdKey
    public void setIdKey(String idKey) {
        this.idKey = idKey;
    }

    public String getIdKey() {
        return idKey;
    }

    @Override
    protected void append(LoggingEvent event) {
        Object id = event.getMDC(idKey);
        DataSource ds = dataSource;
        if (id == null || ds == null) {
            return; // no id (or Spring not started yet): not stored in the database
        }
        try (Connection connection = ds.getConnection();
             PreparedStatement ps = connection.prepareStatement(INSERT_SQL)) {
            ps.setTimestamp(1, new Timestamp(event.getTimeStamp()));
            ps.setString(2, event.getLevel().toString());
            ps.setString(3, event.getLoggerName());
            ps.setString(4, event.getThreadName());
            ps.setString(5, event.getRenderedMessage());
            ps.setString(6, id.toString());
            String[] stackTrace = event.getThrowableStrRep();
            ps.setString(7, stackTrace == null ? null : String.join(System.lineSeparator(), stackTrace));
            ps.executeUpdate();
        } catch (SQLException e) {
            errorHandler.error("Could not insert log event", e, ErrorCode.WRITE_FAILURE, event);
        }
    }

    @Override
    public boolean requiresLayout() {
        return false;
    }

    @Override
    public void close() {
        closed = true;
    }
}

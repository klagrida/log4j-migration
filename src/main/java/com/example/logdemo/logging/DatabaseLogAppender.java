package com.example.logdemo.logging;

import java.io.PrintWriter;
import java.io.Serializable;
import java.io.StringWriter;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

import javax.sql.DataSource;

import org.apache.logging.log4j.core.Appender;
import org.apache.logging.log4j.core.appender.AppenderLoggingException;
import org.apache.logging.log4j.core.Core;
import org.apache.logging.log4j.core.Filter;
import org.apache.logging.log4j.core.Layout;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.apache.logging.log4j.core.config.plugins.Plugin;
import org.apache.logging.log4j.core.config.plugins.PluginAttribute;
import org.apache.logging.log4j.core.config.plugins.PluginElement;
import org.apache.logging.log4j.core.config.plugins.PluginFactory;
import org.apache.logging.log4j.core.config.plugins.validation.constraints.Required;

/**
 * Log4j 2 appender that writes log events into a PostgreSQL table.
 *
 * <p>Declared in log4j2-spring.xml as {@code <DatabaseLog name="DB" tableName="app_log">}. Log4j finds it through
 * the plugin index generated at compile time by log4j-core's annotation processor. Log4j initialises before
 * Spring, so the {@link DataSource} is injected later by {@link DatabaseLogAppenderBinder}; events logged before
 * that are dropped and counted.
 *
 * <p>Migrated from a Log4j 1 {@code AppenderSkeleton}: see docs/migration-guide.md.
 */
@Plugin(name = DatabaseLogAppender.PLUGIN_NAME, category = Core.CATEGORY_NAME,
        elementType = Appender.ELEMENT_TYPE, printObject = true)
public final class DatabaseLogAppender extends AbstractAppender {

    public static final String PLUGIN_NAME = "DatabaseLog";

    private static final Pattern SQL_IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,62}");

    /** Prevents endless recursion if the JDBC/pool code logs while we are writing an event. */
    private static final ThreadLocal<Boolean> APPENDING = new ThreadLocal<>();

    private final String tableName;
    private final String insertSql;
    private final AtomicLong droppedEvents = new AtomicLong();
    private volatile DataSource dataSource;

    private DatabaseLogAppender(String name, Filter filter, Layout<? extends Serializable> layout,
                                boolean ignoreExceptions, String tableName) {
        super(name, filter, layout, ignoreExceptions, Property.EMPTY_ARRAY);
        this.tableName = tableName;
        this.insertSql = "insert into " + tableName
                + " (logged_at, level, logger, thread, message, trace_id, stack_trace)"
                + " values (?, ?, ?, ?, ?, ?, ?)";
    }

    /** Called by Log4j for each {@code <DatabaseLog>} element in the configuration. */
    @PluginFactory
    public static DatabaseLogAppender createAppender(
            @PluginAttribute("name") @Required(message = "DatabaseLog appender needs a name") String name,
            @PluginAttribute(value = "tableName", defaultString = "app_log") String tableName,
            @PluginAttribute(value = "ignoreExceptions", defaultBoolean = true) boolean ignoreExceptions,
            @PluginElement("Filter") Filter filter,
            @PluginElement("Layout") Layout<? extends Serializable> layout) {
        if (tableName == null || !SQL_IDENTIFIER.matcher(tableName).matches()) {
            throw new IllegalArgumentException("Invalid table name: " + tableName);
        }
        return new DatabaseLogAppender(name, filter, layout, ignoreExceptions, tableName);
    }

    // ---- wiring (called from Spring) ----

    public void setDataSource(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    public String getTableName() {
        return tableName;
    }

    public long getDroppedEvents() {
        return droppedEvents.get();
    }

    // ---- AbstractAppender ----

    @Override
    public void append(LogEvent event) {
        DataSource ds = this.dataSource;
        if (ds == null || APPENDING.get() != null) {
            droppedEvents.incrementAndGet();
            return;
        }
        APPENDING.set(Boolean.TRUE);
        try (Connection connection = ds.getConnection();
             PreparedStatement ps = connection.prepareStatement(insertSql)) {
            ps.setTimestamp(1, new Timestamp(event.getTimeMillis()));
            ps.setString(2, event.getLevel().name());
            ps.setString(3, event.getLoggerName());
            ps.setString(4, event.getThreadName());
            ps.setString(5, messageOf(event));
            ps.setString(6, event.getContextData().getValue("traceId"));
            ps.setString(7, stackTraceOf(event.getThrown()));
            ps.executeUpdate();
        } catch (SQLException e) {
            droppedEvents.incrementAndGet();
            error("Could not write log event to table " + tableName, event, e);
            if (!ignoreExceptions()) {
                throw new AppenderLoggingException(e);
            }
        } finally {
            APPENDING.remove();
        }
    }

    @Override
    public boolean stop(long timeout, TimeUnit timeUnit) {
        setStopping();
        boolean stopped = super.stop(timeout, timeUnit, false);
        dataSource = null;
        setStopped();
        return stopped;
    }

    private String messageOf(LogEvent event) {
        Layout<? extends Serializable> layout = getLayout();
        return layout != null
                ? String.valueOf(layout.toSerializable(event))
                : event.getMessage().getFormattedMessage();
    }

    private static String stackTraceOf(Throwable thrown) {
        if (thrown == null) {
            return null;
        }
        StringWriter out = new StringWriter();
        thrown.printStackTrace(new PrintWriter(out));
        return out.toString().trim();
    }
}

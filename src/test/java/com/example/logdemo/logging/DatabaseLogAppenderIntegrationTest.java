package com.example.logdemo.logging;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.util.Map;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.config.Configuration;
import org.apache.logging.log4j.core.config.Reconfigurable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import com.example.logdemo.support.PostgresIntegrationTest;

/** Logs through the SLF4J API, exactly like application code, and checks what lands in PostgreSQL. */
class DatabaseLogAppenderIntegrationTest extends PostgresIntegrationTest {

    private static final Logger log = LoggerFactory.getLogger("com.example.logdemo.it.AppenderProbe");

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void cleanTable() {
        jdbc.execute("truncate table app_log restart identity");
    }

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void appenderFromLoggingConfigIsBoundToSpringDataSource() {
        assertThat(DatabaseLogAppenderBinder.findAppenders())
                .singleElement()
                .satisfies(appender -> {
                    assertThat(appender.getName()).isEqualTo("DB");
                    assertThat(appender.getTableName()).isEqualTo("app_log");
                });
    }

    @Test
    void storesWarnAndErrorButNotBelowThreshold() {
        log.debug("debug is not stored");
        log.info("info is not stored");
        log.warn("warn is stored");
        log.error("error is stored");

        assertThat(jdbc.queryForList("select level from app_log order by id", String.class))
                .containsExactly("WARN", "ERROR");
    }

    @Test
    void storesAllEventFields() {
        long before = System.currentTimeMillis();
        MDC.put("traceId", "trace-123");

        log.error("Payment {} failed", 42, new IllegalStateException("card declined"));

        Map<String, Object> row = jdbc.queryForMap("select * from app_log");
        assertThat(row.get("level")).isEqualTo("ERROR");
        assertThat(row.get("logger")).isEqualTo("com.example.logdemo.it.AppenderProbe");
        assertThat(row.get("thread")).isEqualTo(Thread.currentThread().getName());
        assertThat(row.get("message")).isEqualTo("Payment 42 failed");
        assertThat(row.get("trace_id")).isEqualTo("trace-123");
        assertThat((String) row.get("stack_trace"))
                .startsWith("java.lang.IllegalStateException: card declined")
                .contains("at " + getClass().getName());
        assertThat(((Timestamp) row.get("logged_at")).getTime()).isGreaterThanOrEqualTo(before - 1000);
    }

    /**
     * Log4j 2 replaces all appenders when it reconfigures (this is what monitorInterval does on a file change).
     * The new DB appender instance must get the DataSource too, otherwise database logging silently stops.
     */
    @Test
    void keepsWritingAfterLog4jReconfiguration() {
        LoggerContext context = (LoggerContext) LogManager.getContext(false);
        DatabaseLogAppender before = DatabaseLogAppenderBinder.findAppenders().get(0);

        Configuration reloaded = ((Reconfigurable) context.getConfiguration()).reconfigure();
        context.setConfiguration(reloaded);

        DatabaseLogAppender after = DatabaseLogAppenderBinder.findAppenders().get(0);
        assertThat(after).isNotSameAs(before);
        log.warn("written by the new appender instance");
        assertThat(jdbc.queryForList("select message from app_log", String.class))
                .containsExactly("written by the new appender instance");
    }

    @Test
    void traceIdIsNullWithoutMdc() {
        log.warn("no trace id");

        assertThat(jdbc.queryForObject("select trace_id from app_log", String.class)).isNull();
    }
}

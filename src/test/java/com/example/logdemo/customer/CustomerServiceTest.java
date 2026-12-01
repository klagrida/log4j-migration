package com.example.logdemo.customer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import com.example.logdemo.support.PostgresIntegrationTest;

class CustomerServiceTest extends PostgresIntegrationTest {

    @Autowired
    private CustomerService customerService;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void cleanTables() {
        jdbc.execute("truncate table customer, app_log restart identity");
    }

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void registersCustomerInPostgres() {
        Customer saved = customerService.register("Jane Doe", "jane@example.com");

        assertThat(saved.getId()).isNotNull();
        assertThat(customerService.findByEmail("jane@example.com"))
                .get()
                .extracting(Customer::getName)
                .isEqualTo("Jane Doe");
        assertThat(jdbc.queryForObject("select count(*) from customer", Integer.class)).isEqualTo(1);
    }

    @Test
    void rejectsDuplicateEmailAndWritesWarningToAppLogTable() {
        MDC.put("traceId", "trace-dup-1");
        customerService.register("Jane Doe", "jane@example.com");

        assertThatThrownBy(() -> customerService.register("Jane Again", "jane@example.com"))
                .isInstanceOf(DuplicateCustomerException.class);

        // INFO "Registered customer" is below the DB appender's WARN threshold, so only the warning is stored
        List<Map<String, Object>> rows = jdbc.queryForList(
                "select level, logger, message, trace_id, stack_trace from app_log");
        assertThat(rows).hasSize(1);
        Map<String, Object> row = rows.get(0);
        assertThat(row.get("level")).isEqualTo("WARN");
        assertThat(row.get("logger")).isEqualTo(CustomerService.class.getName());
        assertThat(row.get("message")).isEqualTo("Rejected duplicate registration for jane@example.com");
        assertThat(row.get("trace_id")).isEqualTo("trace-dup-1");
        assertThat((String) row.get("stack_trace"))
                .contains(DuplicateCustomerException.class.getName())
                .contains("already exists");
    }
}

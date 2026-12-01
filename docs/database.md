# Database

PostgreSQL. The schema is created by **Flyway**; Hibernate runs with `ddl-auto=validate` and only checks that the
JPA mappings match it.

## Connection

`application.properties`:

| Property | Value | Override with env var |
|---|---|---|
| `spring.datasource.url` | `jdbc:postgresql://localhost:5432/logdemo` | `DB_URL` |
| `spring.datasource.username` | `logdemo` | `DB_USER` |
| `spring.datasource.password` | `logdemo` | `DB_PASSWORD` |

The pool is HikariCP (Boot default, 10 connections). The custom log appender borrows connections from the same
pool.

In tests the URL points at the embedded PostgreSQL started by `PostgresIntegrationTest` (user `postgres`,
database `postgres`, random port).

## Schema (`db/migration/V1__init.sql`)

```mermaid
erDiagram
    customer {
        bigserial id PK
        varchar_200 name "not null"
        varchar_320 email "not null, unique"
        timestamp created_at "not null"
    }
    app_log {
        bigserial id PK
        timestamp logged_at "not null, indexed"
        varchar_10 level "not null"
        varchar_255 logger "not null"
        varchar_255 thread
        text message
        varchar_64 trace_id
        text stack_trace
    }
```

The two tables are independent. `customer` belongs to the business domain (JPA entity `Customer`); `app_log`
belongs to logging: `DatabaseLogAppender` inserts a row (plain JDBC) for every log event that has an MDC `traceId`.
It is not a JPA entity.

### `app_log` columns

| Column | Filled from | Example |
|---|---|---|
| `logged_at` | event timestamp (not insert time) | `2026-12-01 22:59:53.714` |
| `level` | event level | `WARN` |
| `logger` | full logger name | `com.example.logdemo.customer.CustomerService` |
| `thread` | thread name | `main` |
| `message` | formatted SLF4J message | `Rejected duplicate registration for jane@example.com` |
| `trace_id` | MDC `traceId` (always set: events without it are not inserted) | `f329e8de-67fb-4325-b778-24651896164c` |
| `stack_trace` | throwable, one line per frame, `NULL` if none | `com.example...DuplicateCustomerException: ...` |

Useful queries:

```sql
-- latest problems
select logged_at, level, logger, message from app_log order by logged_at desc limit 20;

-- everything that happened in one run / request
select logged_at, level, message from app_log where trace_id = '<uuid>' order by id;

-- noisiest loggers
select logger, level, count(*) from app_log group by logger, level order by count(*) desc;
```

## Flyway

- Location: `src/main/resources/db/migration` (Boot default).
- Version: 8.5.x, managed by Boot 2.7. It officially supports PostgreSQL up to 15, which is why CI uses
  `postgres:15`.
- Runs during context startup, **before** `DataSourceConnector` gives the appender its `DataSource`, so `app_log` always
  exists when the first row is inserted.

To change the schema, add `V2__description.sql`. Never edit `V1` after it has run anywhere.

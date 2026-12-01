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
- Version: 12.x, managed by Boot 4.2. CI smoke-tests against `postgres:17`; the embedded test server is 14.
- Dependencies: **`spring-boot-starter-flyway`** (Boot 4 moved Flyway auto-configuration into its own module;
  with `flyway-core` alone the migrations silently never run) and **`flyway-database-postgresql`** (Flyway 10+
  ships database support as separate modules).
- Runs during context startup, **before** `DataSourceConnector` gives the appender its `DataSource`, so `app_log` always
  exists when the first row is inserted.

To change the schema, add `V2__description.sql`. Never edit `V1` after it has run anywhere.

## `Instant` columns and the Hibernate 7 change

`Customer.createdAt` is a `java.time.Instant` mapped to a `timestamp` (without time zone) column.

- **Hibernate 5 (Boot 2.7)** wrote it in the **JVM's local time zone**: `22:53:25Z` was stored as `23:53:25` on a
  Europe/Paris machine.
- **Hibernate 6+ (Boot 3/4)** writes it in **UTC** by default: the same instant would be stored as `22:53:25`.

Existing rows would be read back shifted by the zone offset after the upgrade, and would no longer match
`app_log.logged_at` (written by the appender through plain JDBC, in local time). This branch keeps the old
behaviour:

```properties
spring.jpa.properties.hibernate.type.preferred_instant_jdbc_type=TIMESTAMP
```

`CustomerServiceTest.storesCreatedAtInJvmLocalTimeLikeBeforeTheBoot4Upgrade` guards it, and Surefire runs tests in
`Europe/Paris` so the guard works on UTC CI runners too.

The cleaner long-term model is `timestamptz`:

```sql
-- V2__created_at_timestamptz.sql  (zone = the zone the old application servers ran in)
alter table customer alter column created_at type timestamptz using created_at at time zone 'Europe/Paris';
```

After that migration, remove the property. It is not done on this branch because it is a data migration that
depends on where the old servers ran. Details in the [Boot 4 upgrade guide](boot4-upgrade.md#4-hibernate-7-stores-instant-in-utc-hibernate-5-stored-local-time).

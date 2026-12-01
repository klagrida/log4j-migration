# Class reference

All classes live under `com.example.logdemo`.

```mermaid
classDiagram
    direction LR
    class Application {
        +main(String[] args)$
    }
    class DemoRunner {
        +run(String... args)
    }
    class CustomerService {
        +register(name, email) Customer
        +findByEmail(email) Optional~Customer~
    }
    class CustomerRepository {
        <<interface>>
    }
    class Customer
    class AppenderSkeleton {
        <<Log4j 1>>
    }
    class DatabaseLogAppender {
        -DataSource dataSource$
        -String idKey
        +setDataSource(DataSource)$
        +setIdKey(String)
        #append(LoggingEvent)
    }
    class DataSourceConnector {
        +connect()
        +disconnect()
    }

    DemoRunner --> CustomerService
    CustomerService --> CustomerRepository
    CustomerRepository ..> Customer
    DatabaseLogAppender --|> AppenderSkeleton
    DataSourceConnector ..> DatabaseLogAppender : setDataSource()
```

## Main code

### `Application`

Spring Boot entry point. Before `SpringApplication.run` it sets
`org.springframework.boot.logging.LoggingSystem=none`: Boot has no Log4j 1 support and would otherwise pick
`JavaLoggingSystem`. With `none`, Log4j 1 configures itself from `log4j.properties`, and `logging.level.*` in
`application.properties` has no effect.

### `DemoRunner`

`CommandLineRunner` that produces sample logs on startup:

1. puts a random UUID into the MDC as `traceId`,
2. registers a customer, then the same email again (WARN with stack trace, exception caught),
3. removes `traceId` in `finally`.

Because `traceId` is set, all its log lines (and those of `CustomerService` during the run) go to `app_log`.
Disabled in tests with `logdemo.runner.enabled=false`.

### `customer.Customer`, `CustomerRepository`, `DuplicateCustomerException`

- `Customer`: JPA entity on table `customer` (`id`, `name`, `email` unique, `createdAt`), `javax.persistence`.
- `CustomerRepository`: Spring Data `JpaRepository<Customer, Long>` with `findByEmail`, `existsByEmail`.
- `DuplicateCustomerException`: unchecked, thrown on a duplicate email.

### `customer.CustomerService`

Business logic; uses only the SLF4J API, so it does not change in the migration.

`register(name, email)` logs DEBUG "Registering customer {}", then either INFO "Registered customer id={} ..." or,
for a duplicate, WARN "Rejected duplicate registration for {}" **with the exception** and throws.

### `logging.DatabaseLogAppender`

The custom **Log4j 1** appender (`extends AppenderSkeleton`), the class the migration rewrites.

**Rule:** insert the event into `app_log` **only if it has an id** (MDC key `idKey`, default `traceId`).
Events without an id are ignored; the `FILE` appender still logs them.

```java
protected void append(LoggingEvent event) {
    Object id = event.getMDC(idKey);
    if (id == null || dataSource == null) {
        return;                       // no id: not stored in the database
    }
    // insert logged_at, level, logger, thread, message, trace_id, stack_trace
}
```

| Member | Purpose |
|---|---|
| `setIdKey(String)` | called by Log4j for `log4j.appender.DB.IdKey=traceId` |
| `static setDataSource(DataSource)` | called by `DataSourceConnector`; static because Log4j creates the appender before Spring exists |
| `append(LoggingEvent)` | the rule above + one `PreparedStatement` insert |
| `requiresLayout()` | `false` |
| `close()` | `closed = true` |

| Column | Log4j 1 API |
|---|---|
| `logged_at` | `event.getTimeStamp()` |
| `level` | `event.getLevel().toString()` |
| `logger` | `event.getLoggerName()` |
| `thread` | `event.getThreadName()` |
| `message` | `event.getRenderedMessage()` |
| `trace_id` | `event.getMDC(idKey)` |
| `stack_trace` | `event.getThrowableStrRep()` joined with line separators |

SQL errors go to Log4j's `errorHandler`; nothing is thrown to the code that logged.

### `logging.DataSourceConnector`

Small Spring `@Component`:

- on `ContextRefreshedEvent` → `DatabaseLogAppender.setDataSource(dataSource)` (Flyway has created `app_log` by then),
- on `ContextClosedEvent` → `setDataSource(null)` (so nothing is written to a closed pool).

It does not depend on Log4j at all, so it stays the same through the migration.

## Test code

### `support.PostgresIntegrationTest`

Base class: starts one embedded PostgreSQL per JVM (zonky, no Docker), points `spring.datasource.*` at it,
disables `DemoRunner`. All subclasses share one Spring context.

### `customer.CustomerServiceTest`

| Test | Checks |
|---|---|
| `registersCustomerInPostgres` | customer saved and found; **no MDC id → nothing in `app_log`** |
| `storesTheServiceLogLinesInAppLogWhenATraceIdIsSet` | with `traceId` set, the DEBUG/INFO/DEBUG/WARN lines are stored; the WARN row has logger, message, trace id, stack trace |

### `logging.DatabaseLogAppenderIntegrationTest`

| Test | Checks |
|---|---|
| `storesEventsThatHaveATraceId` | DEBUG, INFO, WARN with `traceId` → 3 rows |
| `ignoresEventsWithoutTraceIdButTheFileStillHasThem` | no `traceId` → 0 rows, but the line is in `logs/app.log` |
| `storesAllEventFields` | every column, including thread and stack trace |

### `logging.LoggingBackendTest`

Guards the wiring (rewritten on the migration branch): SLF4J is bound to Log4j 1; `log4j.properties` created
`CONSOLE`, `FILE` and `DB` (with `IdKey=traceId`); Logback is not on the classpath.

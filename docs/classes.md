# Class reference

All classes live under `com.example.logdemo`.

```mermaid
classDiagram
    direction LR
    class Application {
        +main(String[] args)$
    }
    class DemoRunner {
        -CustomerService customerService
        +run(String... args)
    }
    class CustomerService {
        -CustomerRepository repository
        +register(name, email) Customer
        +findByEmail(email) Optional~Customer~
    }
    class CustomerRepository {
        <<interface>>
        +findByEmail(email) Optional~Customer~
        +existsByEmail(email) boolean
    }
    class Customer {
        -Long id
        -String name
        -String email
        -Instant createdAt
    }
    class DuplicateCustomerException
    class AppenderSkeleton {
        <<Log4j 1>>
    }
    class DatabaseLogAppender {
        -DataSource dataSource
        -String tableName
        -AtomicLong droppedEvents
        +setTableName(String)
        +setDataSource(DataSource)
        +getDroppedEvents() long
        #append(LoggingEvent)
        +requiresLayout() boolean
        +close()
    }
    class DatabaseLogAppenderBinder {
        -DataSource dataSource
        +bind()
        +unbind()
        ~findAppenders()$ List
    }

    DemoRunner --> CustomerService
    CustomerService --> CustomerRepository
    CustomerRepository ..> Customer
    CustomerService ..> DuplicateCustomerException : throws
    DuplicateCustomerException --|> RuntimeException
    DatabaseLogAppender --|> AppenderSkeleton
    DatabaseLogAppenderBinder --> DatabaseLogAppender : injects DataSource
```

---

## Main code

### `Application`

`src/main/java/com/example/logdemo/Application.java`

Spring Boot entry point (`@SpringBootApplication`).

Before calling `SpringApplication.run`, it sets the system property
`org.springframework.boot.logging.LoggingSystem=none` (unless it was already set on the command line).

**Why:** Spring Boot detects a logging system from the classpath. With Logback excluded and no Log4j 2 present it
would fall back to `JavaLoggingSystem`, which reconfigures `java.util.logging` and applies `logging.level.*`
properties to the wrong backend. `none` tells Boot to stay out of the way so Log4j 1 configures itself from
`log4j.properties`.

> Consequence: `logging.level.*` and `logging.file.*` in `application.properties` have **no effect** on this
> branch. Levels are set in `log4j.properties` only.

---

### `DemoRunner`

`src/main/java/com/example/logdemo/DemoRunner.java`

A `CommandLineRunner` that runs once after startup and produces sample log traffic:

1. Puts a random UUID into the MDC under `traceId`.
2. Registers a customer with a unique email (INFO + DEBUG lines).
3. Registers the same email again → `CustomerService` logs a WARN with stack trace and throws
   `DuplicateCustomerException`, which the runner catches.
4. Removes `traceId` from the MDC in a `finally` block.

| Property | Default | Effect |
|---|---|---|
| `logdemo.runner.enabled` | `true` | `@ConditionalOnProperty`; tests set it to `false` so they control all log output themselves. |

The CI smoke test relies on this runner: after `java -jar` exits, it checks the console, `logs/app.log` and the
`app_log` table for the lines this runner causes.

---

### `customer.Customer`

`src/main/java/com/example/logdemo/customer/Customer.java`

JPA entity mapped to the `customer` table.

| Field | Column | Notes |
|---|---|---|
| `id` | `id bigserial` | `GenerationType.IDENTITY` |
| `name` | `name varchar(200) not null` | |
| `email` | `email varchar(320) not null unique` | uniqueness also checked in the service |
| `createdAt` | `created_at timestamp not null` | set to `Instant.now()` in the constructor |

Uses `javax.persistence` (Boot 2.7). On the `boot4-upgrade` branch this becomes `jakarta.persistence`.

---

### `customer.CustomerRepository`

`src/main/java/com/example/logdemo/customer/CustomerRepository.java`

Spring Data JPA interface extending `JpaRepository<Customer, Long>`, with two derived queries:

- `Optional<Customer> findByEmail(String email)`
- `boolean existsByEmail(String email)`

---

### `customer.CustomerService`

`src/main/java/com/example/logdemo/customer/CustomerService.java`

Business logic, and the main producer of log events. It uses only the SLF4J API
(`org.slf4j.Logger` / `LoggerFactory`), so **this class does not change** during the Log4j 2 migration.

| Method | Transaction | Logs |
|---|---|---|
| `register(name, email)` | `@Transactional` | DEBUG "Registering customer {}"; on duplicate: WARN "Rejected duplicate registration for {}" **with the exception**, then throws; on success: INFO "Registered customer id={} email={}" |
| `findByEmail(email)` | `@Transactional(readOnly = true)` | nothing |

Note that the WARN passes the exception as the last argument: SLF4J treats a trailing `Throwable` as the event's
throwable, not as a `{}` parameter. That is what puts the stack trace into the `stack_trace` column.

---

### `customer.DuplicateCustomerException`

`src/main/java/com/example/logdemo/customer/DuplicateCustomerException.java`

Unchecked exception thrown by `register` when the email already exists. Message:
`A customer with email <email> already exists`.

---

### `logging.DatabaseLogAppender`

`src/main/java/com/example/logdemo/logging/DatabaseLogAppender.java`

The custom **Log4j 1** appender, the class that needs the most work in the migration.
It extends `org.apache.log4j.AppenderSkeleton`, which already provides name, threshold, filter chain,
`ErrorHandler`, layout and the `closed` flag. `AppenderSkeleton.doAppend()` checks `closed`, the threshold and the
filters, then calls our `append()`.

**Configuration (bean-style setters, called by Log4j's `PropertyConfigurator`):**

| `log4j.properties` key | Setter | Default | Notes |
|---|---|---|---|
| `log4j.appender.DB.TableName` | `setTableName(String)` | `app_log` | must match `[A-Za-z_][A-Za-z0-9_]{0,62}`, else `IllegalArgumentException` |
| `log4j.appender.DB.Threshold` | inherited `setThreshold(Priority)` | none | set to `WARN` |
| `log4j.appender.DB.layout` | inherited `setLayout(Layout)` | none | optional; if set, its output is stored as `message` |

**Runtime wiring:** `setDataSource(DataSource)` - called by `DatabaseLogAppenderBinder`, not by config.

**`append(LoggingEvent event)`** - one `INSERT` per event:

| Column | Source (Log4j 1 API) |
|---|---|
| `logged_at` | `event.getTimeStamp()` |
| `level` | `event.getLevel().toString()` |
| `logger` | `event.getLoggerName()` |
| `thread` | `event.getThreadName()` |
| `message` | `layout.format(event)` if a layout is set, else `event.getRenderedMessage()` |
| `trace_id` | `event.getMDC("traceId")` |
| `stack_trace` | `event.getThrowableStrRep()` joined with line separators |

Behaviour worth knowing:

- **No `DataSource` yet → event dropped** and `droppedEvents` incremented (no exception, no queue).
- **Re-entrancy guard:** a `ThreadLocal` flag is set during the insert; a nested log event on the same thread
  (e.g. Hikari logging a WARN while handing out the connection) is dropped instead of recursing.
- **SQL errors** are reported through Log4j's `errorHandler.error(..., ErrorCode.WRITE_FAILURE, event)`, never
  thrown to the caller. Logging must not break business code. The default `OnlyOnceErrorHandler` prints the first
  error to `System.err` and swallows the rest.
- `requiresLayout()` returns `false`, so Log4j doesn't warn when no layout is configured.
- `close()` marks the appender closed and drops the `DataSource` reference.

---

### `logging.DatabaseLogAppenderBinder`

`src/main/java/com/example/logdemo/logging/DatabaseLogAppenderBinder.java`

Spring `@Component` that connects the Log4j world (created first, outside Spring) with the Spring world.

| Method | Trigger | Does |
|---|---|---|
| `bind()` | `ContextRefreshedEvent` | gives Spring's `DataSource` to every `DatabaseLogAppender` |
| `unbind()` | `ContextClosedEvent` | sets their `DataSource` to `null` |
| `findAppenders()` (static, package-private) | - | walks `LogManager.getRootLogger()` and `LogManager.getCurrentLoggers()`, collects distinct `DatabaseLogAppender` instances from `getAllAppenders()` |

`findAppenders()` uses Log4j 1 internals (`LogManager`, `Logger.getAllAppenders()`), so this class must be
rewritten for Log4j 2 (`LoggerContext` / `Configuration.getAppenders()`).

---

## Test code

See [Testing & CI](testing.md) for the strategy; summary here.

### `support.PostgresIntegrationTest`

Abstract base for Spring Boot tests. Starts **one embedded PostgreSQL 14 process per JVM** (zonky
`EmbeddedPostgres`, real binaries, no Docker), registers `spring.datasource.*` through `@DynamicPropertySource`,
disables `DemoRunner` and adds a shutdown hook that stops the server.
Because every subclass has identical configuration, Spring's test context cache reuses one application context.

### `customer.CustomerServiceTest`

| Test | Checks |
|---|---|
| `registersCustomerInPostgres` | entity saved, found by email, one row in `customer` |
| `rejectsDuplicateEmailAndWritesWarningToAppLogTable` | exception thrown; exactly one `app_log` row (INFO is below threshold) with level, logger, formatted message, MDC `traceId`, stack trace |

### `logging.DatabaseLogAppenderIntegrationTest`

Logs through the SLF4J API like application code, then reads `app_log` with `JdbcTemplate`.

| Test | Checks |
|---|---|
| `appenderFromLog4jPropertiesIsBoundToSpringDataSource` | exactly one appender named `DB` with table `app_log` |
| `storesWarnAndErrorButNotBelowThreshold` | DEBUG/INFO absent, WARN/ERROR present, in order |
| `storesAllEventFields` | every column, including thread, timestamp and stack trace content |
| `traceIdIsNullWithoutMdc` | missing MDC key → `NULL`, not the string `"null"` |

### `logging.DatabaseLogAppenderTest`

Plain unit tests, no Spring, no database.

| Test | Checks |
|---|---|
| `dropsEventsUntilDataSourceIsBound` | events before binding are counted, nothing thrown |
| `respectsThreshold` | below-threshold events never reach `append()` |
| `rejectsTableNamesThatAreNotPlainIdentifiers` | injection attempt rejected, old value kept |

### `logging.LoggingBackendTest`

Guards **which backend is actually wired**. These tests are expected to fail first on the migration branch and
then be rewritten for Log4j 2.

| Test | Checks |
|---|---|
| `slf4jIsBoundToLog4j1` | `LoggerFactory.getILoggerFactory()` is `org.slf4j.impl.Log4jLoggerFactory` |
| `log4jPropertiesIsLoadedWithAllAppenders` | root logger has `CONSOLE`, `FILE`, `DB` of the right types; `com.example.logdemo` is DEBUG |
| `logbackIsNotOnTheClasspath` | Logback really is excluded |

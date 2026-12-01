# Class reference

All classes live under `com.example.logdemo`. This page describes the `boot4-upgrade` branch. **(changed)** marks
classes that differ from `main` (Log4j 1). The Boot 4 upgrade itself only touched `Customer` and `CustomerServiceTest`.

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
    class AbstractAppender {
        <<Log4j 2>>
    }
    class DatabaseLogAppender {
        <<@Plugin DatabaseLog>>
        -String tableName
        -DataSource dataSource
        -AtomicLong droppedEvents
        +createAppender(name, tableName, ignoreExceptions, filter, layout)$
        +setDataSource(DataSource)
        +getDroppedEvents() long
        +append(LogEvent)
        +stop(timeout, unit) boolean
    }
    class DatabaseLogAppenderBinder {
        -DataSource dataSource
        -PropertyChangeListener reconfigurationListener
        +bind()
        +unbind()
        ~findAppenders()$ List
    }

    DemoRunner --> CustomerService
    CustomerService --> CustomerRepository
    CustomerRepository ..> Customer
    CustomerService ..> DuplicateCustomerException : throws
    DuplicateCustomerException --|> RuntimeException
    DatabaseLogAppender --|> AbstractAppender
    DatabaseLogAppenderBinder --> DatabaseLogAppender : injects DataSource
```

---

## Main code

### `Application` (changed)

`src/main/java/com/example/logdemo/Application.java`

Spring Boot entry point (`@SpringBootApplication`). It just calls `SpringApplication.run`.

On `main` it also set `org.springframework.boot.logging.LoggingSystem=none` so Boot would leave Log4j 1 alone.
That is gone: Boot now manages logging through `Log4J2LoggingSystem` and loads `log4j2-spring.xml`, and
`logging.level.*` in `application.properties` works again.

---

### `DemoRunner`

`src/main/java/com/example/logdemo/DemoRunner.java` (unchanged)

A `CommandLineRunner` that runs once after startup and produces sample log traffic:

1. Puts a random UUID into the MDC under `traceId`.
2. Registers a customer with a unique email (INFO + DEBUG lines).
3. Registers the same email again → `CustomerService` logs a WARN with stack trace and throws
   `DuplicateCustomerException`, which the runner catches.
4. Removes `traceId` from the MDC in a `finally` block.

| Property | Default | Effect |
|---|---|---|
| `logdemo.runner.enabled` | `true` | `@ConditionalOnProperty`; tests set it to `false` so they control all log output themselves. |

The CI smoke test relies on this runner.

---

### `customer.Customer`, `customer.CustomerRepository`, `customer.DuplicateCustomerException`

Unchanged; see the [database page](database.md) for the mapping.

- `Customer` **(changed)**: JPA entity on table `customer` (`id`, `name`, `email` unique, `createdAt`). Imports moved from `javax.persistence` to `jakarta.persistence` (Boot 4 / Jakarta EE). `createdAt` is an `Instant`, stored in JVM local time like on Boot 2.7, see [database](database.md#instant-columns-and-the-hibernate-7-change).
- `CustomerRepository`: `JpaRepository<Customer, Long>` with `findByEmail` and `existsByEmail`.
- `DuplicateCustomerException`: unchecked, `A customer with email <email> already exists`.

---

### `customer.CustomerService`

`src/main/java/com/example/logdemo/customer/CustomerService.java` (unchanged)

Business logic and the main producer of log events. It only uses the SLF4J API, which is why the migration did
not touch it.

| Method | Transaction | Logs |
|---|---|---|
| `register(name, email)` | `@Transactional` | DEBUG "Registering customer {}"; on duplicate: WARN "Rejected duplicate registration for {}" **with the exception**, then throws; on success: INFO "Registered customer id={} email={}" |
| `findByEmail(email)` | `@Transactional(readOnly = true)` | nothing |

---

### `logging.DatabaseLogAppender` (changed)

`src/main/java/com/example/logdemo/logging/DatabaseLogAppender.java`

The custom appender, rewritten from a Log4j 1 `AppenderSkeleton` into a **Log4j 2 plugin**.

```java
@Plugin(name = "DatabaseLog", category = Core.CATEGORY_NAME, elementType = Appender.ELEMENT_TYPE, printObject = true)
public final class DatabaseLogAppender extends AbstractAppender
```

`AbstractAppender` provides the name, the `Filter`, the optional `Layout`, the lifecycle (`start`/`stop`,
`isStarted`) and the error handler. Log4j calls `isFiltered(event)` first; if the filter accepts, it calls our
`append(event)`.

**Construction (from `log4j2-spring.xml`):** Log4j calls the `@PluginFactory` method for each `<DatabaseLog>`
element:

| XML | Factory parameter | Default | Notes |
|---|---|---|---|
| `name="DB"` | `@PluginAttribute("name") @Required String name` | none | config error if missing |
| `tableName="app_log"` | `@PluginAttribute(value = "tableName", defaultString = "app_log")` | `app_log` | must match `[A-Za-z_][A-Za-z0-9_]{0,62}`, else `IllegalArgumentException` |
| `ignoreExceptions="false"` | `@PluginAttribute(value = "ignoreExceptions", defaultBoolean = true)` | `true` | |
| nested `<ThresholdFilter .../>` | `@PluginElement("Filter") Filter` | none | replaces Log4j 1's `Threshold` |
| nested `<PatternLayout .../>` | `@PluginElement("Layout") Layout` | none | optional; if set, its output is stored as `message` |

The constructor is private, so the factory is the only way in. The table name is final: changing it means a new
configuration, which means a new appender instance.

**Runtime wiring:** `setDataSource(DataSource)` - called by `DatabaseLogAppenderBinder`.

**`append(LogEvent event)`** - one `INSERT` per event:

| Column | Source (Log4j 2 API) | Log4j 1 equivalent on `main` |
|---|---|---|
| `logged_at` | `event.getTimeMillis()` | `getTimeStamp()` |
| `level` | `event.getLevel().name()` | `getLevel().toString()` |
| `logger` | `event.getLoggerName()` | same |
| `thread` | `event.getThreadName()` | same |
| `message` | `getLayout().toSerializable(event)` if a layout is set, else `event.getMessage().getFormattedMessage()` | `layout.format()` / `getRenderedMessage()` |
| `trace_id` | `event.getContextData().getValue("traceId")` | `getMDC("traceId")` |
| `stack_trace` | `event.getThrown()` printed with `printStackTrace`, trimmed | `getThrowableStrRep()` joined |

Behaviour (same as on `main`):

- **No `DataSource` yet → event dropped** and `droppedEvents` incremented.
- **Re-entrancy guard:** a `ThreadLocal` flag drops nested events on the same thread. Log4j 2 also detects
  recursive appender calls, but it only prints a status warning.
- **SQL errors** go to `error("Could not write log event ...", event, e)`, Log4j 2's error handler.
  With the default `ignoreExceptions=true` nothing is thrown to the caller. With `false`, an
  `AppenderLoggingException` is thrown, which makes the logging call fail.
- **`stop(timeout, unit)`** follows the Log4j 2 lifecycle (`setStopping()` → `super.stop(...)` → `setStopped()`) and
  drops the `DataSource` reference. Log4j calls it when the configuration is replaced or the context shuts down.

**Discovery:** the `@Plugin` annotation is processed at compile time by `log4j-core`'s `PluginProcessor`, which
writes `META-INF/org/apache/logging/log4j/core/config/plugins/Log4j2Plugins.dat` into the JAR. Log4j reads that
index at startup; no `packages=` attribute is needed.

---

### `logging.DatabaseLogAppenderBinder` (changed)

`src/main/java/com/example/logdemo/logging/DatabaseLogAppenderBinder.java`

Spring `@Component` connecting Log4j (configured before the context exists) with Spring's `DataSource`.

| Method | Trigger | Does |
|---|---|---|
| `bind()` | `ContextRefreshedEvent` | registers the reconfiguration listener on the `LoggerContext`, gives the `DataSource` to every `DatabaseLogAppender` |
| `unbind()` | `ContextClosedEvent` | removes the listener, sets the appenders' `DataSource` to `null` |
| `onConfigurationChange(evt)` | `LoggerContext.PROPERTY_CONFIG` change | binds the appenders of the **new** `Configuration` |
| `findAppenders()` (static, package-private) | - | `LoggerContext.getConfiguration().getAppenders()` filtered to `DatabaseLogAppender` |

Differences from `main`:

- Lookup uses `LoggerContext` / `Configuration` (`org.apache.logging.log4j.core`) instead of walking
  `org.apache.log4j.LogManager` loggers. A Log4j 2 configuration has a single map of all appenders.
- **New: reconfiguration listener.** Log4j 2 builds new appender instances whenever it reconfigures. Without the
  listener, the new `DB` appender would have no `DataSource` and every event would be dropped silently.
- `bind()` removes the listener before adding it, so a second refresh event doesn't register it twice.

---

## Test code

See [Testing & CI](testing.md) for the strategy.

### `support.PostgresIntegrationTest` (unchanged)

Abstract base for Spring Boot tests: one embedded PostgreSQL 14 per JVM, `spring.datasource.*` via
`@DynamicPropertySource`, `DemoRunner` disabled. All subclasses share one cached Spring context.

### `customer.CustomerServiceTest` (one test added)

| Test | Checks |
|---|---|
| **`storesCreatedAtInJvmLocalTimeLikeBeforeTheBoot4Upgrade`** (new on `boot4-upgrade`) | raw `created_at` equals the `Instant` in JVM local time, as Hibernate 5 wrote it; tests run in `Europe/Paris` so this also fails on UTC CI if the mapping changes |
| `rejectsDuplicateEmailAndWritesWarningToAppLogTable` | exactly one `app_log` row with level, logger, message, MDC `traceId`, stack trace |

Passing unchanged is the proof that business code behaves the same after the migration.

### `logging.DatabaseLogAppenderIntegrationTest` (one test added)

| Test | Checks |
|---|---|
| `appenderFromLoggingConfigIsBoundToSpringDataSource` | exactly one appender named `DB` with table `app_log` (renamed from `appenderFromLog4jProperties...`) |
| `storesWarnAndErrorButNotBelowThreshold` | DEBUG/INFO absent, WARN/ERROR present, in order |
| `storesAllEventFields` | every column, including thread, timestamp and stack trace content |
| `traceIdIsNullWithoutMdc` | missing MDC key → `NULL` |
| **`keepsWritingAfterLog4jReconfiguration`** (new) | reloads the configuration (`Reconfigurable.reconfigure()` + `LoggerContext.setConfiguration`, which is what `monitorInterval` does), checks the `DB` appender is a **new** instance and that a WARN still reaches `app_log` |

The new test was checked the other way too: with the binder's listener disabled it fails (0 rows).

### `logging.DatabaseLogAppenderTest` (rewritten)

Plain unit tests, no Spring, no database. Appenders are built through `createAppender(...)` and `start()`ed;
events through `Log4jLogEvent.newBuilder()`.

| Test | Checks |
|---|---|
| `dropsEventsUntilDataSourceIsBound` | events before binding are counted, nothing thrown |
| `respectsThreshold` | a `ThresholdFilter(WARN)` makes `isFiltered()` true for INFO, false for WARN |
| `rejectsTableNamesThatAreNotPlainIdentifiers` | the factory throws on an injection attempt |
| `defaultsToAppLogTable` | table name is kept |

### `logging.LoggingBackendTest` (rewritten, now a Spring test)

It needs Spring now because `log4j2-spring.xml` is loaded by Spring Boot, not by Log4j on its own.

| Test | Checks |
|---|---|
| `slf4jIsBoundToLog4j2` | `LoggerFactory.getILoggerFactory()` is `org.apache.logging.slf4j.Log4jLoggerFactory` |
| `springBootManagesLog4j2` | the `LoggingSystem` bean is `Log4J2LoggingSystem` |
| `log4j2SpringXmlIsLoadedWithAllAppenders` | config source is `log4j2-spring.xml`; `CONSOLE`, `FILE`, `DB` have the right Log4j 2 types; `com.example.logdemo` is DEBUG |
| `log4j1IsNotOnTheClasspath` | `org.apache.log4j.AppenderSkeleton` cannot be loaded |
| `logbackIsNotOnTheClasspath` | Logback really is excluded |

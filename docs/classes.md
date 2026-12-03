# Class reference

All classes live under `com.example.logdemo`. This page describes the `boot4-upgrade` branch; **(changed)** marks
what differs from `main` (Log4j 1). The Boot 4 upgrade itself only touched `Customer` and `CustomerServiceTest`.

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
    class AbstractAppender {
        <<Log4j 2>>
    }
    class DatabaseLogAppender {
        <<@Plugin DatabaseLog>>
        -DataSource dataSource$
        -String idKey
        +createAppender(name, idKey)$
        +setDataSource(DataSource)$
        +append(LogEvent)
    }
    class DataSourceConnector {
        +connect()
        +disconnect()
    }

    DemoRunner --> CustomerService
    CustomerService --> CustomerRepository
    CustomerRepository ..> Customer
    DatabaseLogAppender --|> AbstractAppender
    DataSourceConnector ..> DatabaseLogAppender : setDataSource()
```

## Main code

### `Application` (changed)

Spring Boot entry point; just `SpringApplication.run`. The `LoggingSystem=none` workaround from `main` is gone:
Boot manages logging with `Log4J2LoggingSystem` and loads `log4j2-spring.xml`.

### `DemoRunner`

`CommandLineRunner` that produces sample logs on startup. Uses Lombok (`@Slf4j`, `@RequiredArgsConstructor`) like
many real projects, to show that the Lombok and Log4j annotation processors must both be declared (see
[trap 3](boot4-upgrade.md#the-lombok-variant-of-this-trap-any-jdk)).

1. puts a random UUID into the MDC as `traceId`,
2. registers a customer, then the same email again (WARN with stack trace, exception caught),
3. removes `traceId` in `finally`.

Because `traceId` is set, all its log lines (and those of `CustomerService` during the run) go to `app_log`.
Disabled in tests with `logdemo.runner.enabled=false`.

### `customer.Customer`, `CustomerRepository`, `DuplicateCustomerException`

- `Customer` **(changed)**: JPA entity on table `customer` (`id`, `name`, `email` unique, `createdAt`). Imports moved from `javax.persistence` to `jakarta.persistence`. `createdAt` is an `Instant`, stored in JVM local time like on Boot 2.7, see [database](database.md#instant-columns-and-the-hibernate-7-change).
- `CustomerRepository`: Spring Data `JpaRepository<Customer, Long>` with `findByEmail`, `existsByEmail`.
- `DuplicateCustomerException`: unchecked, thrown on a duplicate email.

### `customer.CustomerService`

Business logic; uses only the SLF4J API, so the migration did not touch it.

`register(name, email)` logs DEBUG "Registering customer {}", then either INFO "Registered customer id={} ..." or,
for a duplicate, WARN "Rejected duplicate registration for {}" **with the exception** and throws.

### `logging.DatabaseLogAppender` (changed)

The custom appender, rewritten from a Log4j 1 `AppenderSkeleton` into a **Log4j 2 plugin**. Same rule as before:
insert the event into `app_log` **only if it has an id** (MDC key `idKey`, default `traceId`).

```java
@Plugin(name = "DatabaseLog", category = Core.CATEGORY_NAME, elementType = Appender.ELEMENT_TYPE)
public final class DatabaseLogAppender extends AbstractAppender {

    @PluginFactory                                   // <DatabaseLog name="DB" idKey="traceId"/>
    public static DatabaseLogAppender createAppender(
            @PluginAttribute("name") String name,
            @PluginAttribute(value = "idKey", defaultString = "traceId") String idKey) { ... }

    @Override
    public void append(LogEvent event) {
        String id = event.getContextData().getValue(idKey);
        if (id == null || dataSource == null) {
            return;                                  // no id: not stored in the database
        }
        // insert logged_at, level, logger, thread, message, trace_id, stack_trace
    }
}
```

| Member | Purpose | Log4j 1 equivalent on `main` |
|---|---|---|
| `@Plugin(name = "DatabaseLog")` | lets `log4j2-spring.xml` use `<DatabaseLog>` | class name in `log4j.appender.DB=` |
| `createAppender(name, idKey)` | `@PluginFactory`, called by Log4j with the XML attributes | no-arg constructor + `setIdKey()` |
| `static setDataSource(DataSource)` | called by `DataSourceConnector` | same |
| `append(LogEvent)` | the rule above + one `PreparedStatement` insert | `append(LoggingEvent)` |

| Column | Log4j 2 API | Log4j 1 API on `main` |
|---|---|---|
| `logged_at` | `event.getTimeMillis()` | `getTimeStamp()` |
| `level` | `event.getLevel().name()` | `getLevel().toString()` |
| `logger` | `event.getLoggerName()` | same |
| `thread` | `event.getThreadName()` | same |
| `message` | `event.getMessage().getFormattedMessage()` | `getRenderedMessage()` |
| `trace_id` | `event.getContextData().getValue(idKey)` | `getMDC(idKey)` |
| `stack_trace` | `event.getThrown()` printed with `printStackTrace` | `getThrowableStrRep()` joined |

SQL errors go to `error(msg, event, e)` (Log4j 2's error handler); nothing is thrown to the code that logged.

Log4j finds the plugin through `Log4j2Plugins.dat`, generated at compile time by `log4j-core`'s annotation
processor (see [logging setup](logging.md#the-custom-appender-in-short)).

### `logging.DataSourceConnector`

**Unchanged from `main`.** Small Spring `@Component`: `ContextRefreshedEvent` → `DatabaseLogAppender.setDataSource(dataSource)`,
`ContextClosedEvent` → `setDataSource(null)`. Because the `DataSource` is static, the new appender instances Log4j 2
creates on a reconfiguration get it too.

## Test code

### `support.PostgresIntegrationTest`

Base class: one embedded PostgreSQL per JVM (zonky, no Docker), `spring.datasource.*` pointed at it, `DemoRunner`
disabled. All subclasses share one Spring context.

### `customer.CustomerServiceTest` (one test added on `boot4-upgrade`)

| Test | Checks |
|---|---|
| `registersCustomerInPostgres` | customer saved and found; no MDC id → nothing in `app_log` |
| **`storesCreatedAtInJvmLocalTimeLikeBeforeTheBoot4Upgrade`** (new) | raw `created_at` equals the `Instant` in JVM local time, as Hibernate 5 wrote it; tests run in `Europe/Paris` so this also fails on UTC CI if the mapping changes |
| `storesTheServiceLogLinesInAppLogWhenATraceIdIsSet` | with `traceId`, the DEBUG/INFO/DEBUG/WARN lines are stored; WARN row has logger, message, trace id, stack trace |

### `logging.DatabaseLogAppenderIntegrationTest` (one test added)

| Test | Checks |
|---|---|
| `storesEventsThatHaveATraceId` | DEBUG, INFO, WARN with `traceId` → 3 rows |
| `ignoresEventsWithoutTraceIdButTheFileStillHasThem` | no `traceId` → 0 rows, but the line is in `logs/app.log` |
| `storesAllEventFields` | every column, including thread and stack trace |
| **`keepsWritingAfterLog4jReconfiguration`** (new) | reloads the configuration like `monitorInterval` does: the `DB` appender is a new instance and still inserts |

### `logging.LoggingBackendTest` (rewritten, now a Spring test)

SLF4J is bound to `org.apache.logging.slf4j.Log4jLoggerFactory`; the `LoggingSystem` is `Log4J2LoggingSystem`;
`log4j2-spring.xml` is loaded with `CONSOLE`, `FILE`, `DB` (`idKey=traceId`); Log4j 1 and Logback are not on the
classpath. It needs Spring because `log4j2-spring.xml` is loaded by Spring Boot, not by Log4j on its own.

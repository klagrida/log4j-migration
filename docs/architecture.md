# Architecture

## Components

```mermaid
flowchart LR
    subgraph App["Spring Boot application"]
        Runner[DemoRunner] --> Service[CustomerService]
        Service --> Repo[CustomerRepository]
        Binder[DatabaseLogAppenderBinder]
    end

    subgraph Logging["Logging stack"]
        SLF4J[SLF4J API] --> Binding[slf4j-log4j12]
        Binding --> Log4j[Log4j 1.2.17]
        Log4j --> Console[CONSOLE<br/>ConsoleAppender]
        Log4j --> File[FILE<br/>RollingFileAppender]
        Log4j --> DB[DB<br/>DatabaseLogAppender]
    end

    Runner -. logs .-> SLF4J
    Service -. logs .-> SLF4J
    Repo --> PG[(PostgreSQL)]
    DB -->|"WARN+ rows"| PG
    Binder -->|"setDataSource()"| DB
    File --> LogFile[[logs/app.log]]
```

The application is deliberately small: one entity, one repository, one service. Its job is to produce realistic
log traffic (DEBUG, INFO, WARN with a stack trace, MDC values) through a realistic logging stack.

## Who logs through what

| Source | API used | How it reaches Log4j 1 |
|---|---|---|
| Our code (`CustomerService`, `DemoRunner`) | SLF4J | `slf4j-log4j12` binding |
| Spring Framework / Spring Boot | Commons Logging (`spring-jcl`) | `spring-jcl` detects SLF4J on the classpath and delegates to it |
| HikariCP, Flyway | SLF4J | `slf4j-log4j12` binding |
| Hibernate | JBoss Logging | JBoss Logging detects Log4j 1 directly (`org.apache.log4j.LogManager`) |
| PostgreSQL JDBC driver | `java.util.logging` | not routed (JUL stays separate, which is fine) |

This matters for the migration: after switching to Log4j 2, every row of this table must still end up in the
new backend (see [migration guide](migration-guide.md#check-every-logging-api-still-arrives)).

## Startup sequence

```mermaid
sequenceDiagram
    participant Main as Application.main
    participant L4J as Log4j 1 (LogManager)
    participant Boot as SpringApplication
    participant Fly as Flyway
    participant Binder as DatabaseLogAppenderBinder
    participant App as DatabaseLogAppender

    Main->>Main: set LoggingSystem=none
    Main->>Boot: run()
    Note over L4J: First Logger lookup triggers Log4j's static init:<br/>reads log4j.properties, creates CONSOLE, FILE, DB<br/>(DB has no DataSource yet)
    Boot->>Boot: create DataSource (Hikari)
    Boot->>Fly: migrate (creates customer, app_log)
    Boot->>Boot: JPA EntityManagerFactory, repositories
    Boot-->>Binder: ContextRefreshedEvent
    Binder->>App: setDataSource(dataSource)
    Boot->>Boot: run CommandLineRunners (DemoRunner)
    Note over App: WARN+ events are now written to app_log
    Boot-->>Binder: ContextClosedEvent (shutdown)
    Binder->>App: setDataSource(null)
```

Key points:

1. **Log4j starts before Spring.** It initialises itself the first time any logger is requested, long before the
   application context exists. That is why the custom appender cannot get its `DataSource` from configuration and
   needs the [binder](classes.md#databaselogappenderbinder).
2. **Events before the bind are dropped**, not queued. They are counted in `DatabaseLogAppender#getDroppedEvents()`.
   Startup warnings (e.g. Flyway notices) therefore only go to console and file.
3. **The bind happens on `ContextRefreshedEvent`**, after Flyway has created `app_log`, so the first insert never
   hits a missing table.
4. **The unbind happens on `ContextClosedEvent`**, before Hikari closes the pool, so late log events during
   shutdown are dropped instead of failing on a closed pool.

## Path of one log call

`log.warn("Rejected duplicate registration for {}", email, ex)` in `CustomerService`:

1. SLF4J formats the message (`{}` → email) and hands the event to `org.slf4j.impl.Log4jLoggerAdapter`.
2. The adapter calls Log4j 1's `Logger.log(...)` for `com.example.logdemo.customer.CustomerService`.
3. Log4j checks the effective level (`com.example.logdemo=DEBUG`): WARN passes.
4. The event goes to every appender attached up the hierarchy - here the three appenders on the root logger.
5. `CONSOLE` and `FILE` format it with their `PatternLayout` (including `%X{traceId}` from the MDC).
6. `DB` checks its `Threshold=WARN` (passes), then `DatabaseLogAppender.append()` inserts one row into
   `app_log`, including the full stack trace and the MDC `traceId`.

An INFO call follows the same path but stops at step 6: `AppenderSkeleton.doAppend()` rejects it because it is
below the `DB` appender's threshold, so `append()` is never called.

## Design decisions

| Decision | Why |
|---|---|
| Custom appender writes synchronously | Simple and deterministic for tests. A real project might wrap it in `AsyncAppender`. |
| Appender uses its own pooled connection, autocommit | A log row survives even if the business transaction that logged it rolls back. |
| Re-entrancy guard (`ThreadLocal`) in the appender | If Hikari or the JDBC driver logs a WARN while we are inserting, we would recurse forever. |
| Table name validated as an SQL identifier | It is concatenated into the `INSERT`; validation rules out SQL injection through config. |
| DB appender declared in `log4j.properties`, not attached from code | Keeps all logging setup visible and configurable in one file, survives reconfiguration, and translates 1:1 to Log4j 2. See [config file or code?](logging.md#declaring-the-db-appender-config-file-or-code) |
| Flyway owns the schema, Hibernate only validates | `app_log` is not a JPA entity, and the schema should be explicit. |
| Non-web app (`CommandLineRunner`) | Keeps the logging output focused; nothing in the migration depends on a web layer. |

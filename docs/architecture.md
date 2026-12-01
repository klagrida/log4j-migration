# Architecture

> Describes the `boot4-upgrade` branch (Spring Boot 4.2, Log4j 2.26). For the Log4j 1 version see
> [`main`](https://github.com/klagrida/log4j-migration/blob/main/docs/architecture.md).

## Components

```mermaid
flowchart LR
    subgraph App["Spring Boot application"]
        Runner[DemoRunner] --> Service[CustomerService]
        Service --> Repo[CustomerRepository]
        Binder[DatabaseLogAppenderBinder]
    end

    subgraph Logging["Logging stack"]
        SLF4J[SLF4J 2 API] --> Binding[log4j-slf4j2-impl]
        Binding --> Log4j[Log4j 2.26.1<br/>log4j2-spring.xml]
        Log4j --> Console[CONSOLE<br/>ConsoleAppender]
        Log4j --> File[FILE<br/>RollingFileAppender]
        Log4j --> DB["DB<br/>DatabaseLogAppender<br/>(@Plugin DatabaseLog)"]
    end

    Runner -. logs .-> SLF4J
    Service -. logs .-> SLF4J
    Repo --> PG[(PostgreSQL)]
    DB -->|"WARN+ rows"| PG
    Binder -->|"setDataSource()<br/>+ on every reconfiguration"| DB
    File --> LogFile[[logs/app.log]]
```

The application is deliberately small: one entity, one repository, one service. Its job is to produce realistic
log traffic (DEBUG, INFO, WARN with a stack trace, MDC values) through a realistic logging stack.

## Who logs through what

| Source | API used | How it reaches Log4j 2 |
|---|---|---|
| Our code (`CustomerService`, `DemoRunner`) | SLF4J 2 | `log4j-slf4j2-impl` provider |
| Spring Framework / Spring Boot | Commons Logging (`commons-logging` 1.4; Spring 7 dropped `spring-jcl`) | detects `log4j-api` and uses it directly |
| HikariCP, Flyway | SLF4J 2 | `log4j-slf4j2-impl` provider |
| Hibernate | JBoss Logging | JBoss Logging detects `log4j-api` directly |
| PostgreSQL JDBC driver | `java.util.logging` | `log4j-jul` (Boot installs `Log4jBridgeHandler`) |

On `main`, JUL was not routed at all. It now ends up in the same appenders as everything else.

## Startup sequence

```mermaid
sequenceDiagram
    participant Boot as SpringApplication
    participant L4J as Log4j 2 (LoggerContext)
    participant LS as Log4J2LoggingSystem
    participant Fly as Flyway
    participant Binder as DatabaseLogAppenderBinder
    participant App as DatabaseLogAppender

    Boot->>L4J: first Logger lookup
    Note over L4J: starts with Boot's quiet placeholder config<br/>(SpringBootConfigurationFactory)
    Boot->>LS: ApplicationEnvironmentPreparedEvent
    LS->>L4J: load log4j2-spring.xml
    Note over L4J: plugin index → @PluginFactory createAppender()<br/>creates CONSOLE, FILE, DB (no DataSource yet)
    Boot->>Boot: create DataSource (Hikari)
    Boot->>Fly: migrate (creates customer, app_log)
    Boot->>Boot: JPA EntityManagerFactory, repositories
    Boot-->>Binder: ContextRefreshedEvent
    Binder->>L4J: addPropertyChangeListener
    Binder->>App: setDataSource(dataSource)
    Boot->>Boot: run CommandLineRunners (DemoRunner)
    Note over App: WARN+ events are now written to app_log
    opt Log4j reconfigures (monitorInterval, JMX, ...)
        L4J->>App: stop() old instance
        L4J-->>Binder: PROPERTY_CONFIG changed
        Binder->>App: setDataSource() on the new instance
    end
    Boot-->>Binder: ContextClosedEvent (shutdown)
    Binder->>App: setDataSource(null)
```

Key points:

1. **Log4j starts before Spring**, as on `main`. On this branch it starts with a placeholder and Boot loads the
   real `log4j2-spring.xml` once the `Environment` is ready, but that is still before any bean exists. So the
   appender still needs the [binder](classes.md#loggingdatabaselogappenderbinder-changed) to get its `DataSource`.
2. **Events before the bind are dropped**, not queued, and counted in `getDroppedEvents()`.
3. **The bind happens on `ContextRefreshedEvent`**, after Flyway has created `app_log`.
4. **The unbind happens on `ContextClosedEvent`**, before Hikari closes the pool.
5. **New on this branch: reconfiguration.** Log4j 2 replaces appender instances when it reconfigures; the binder
   rebinds the new ones through a `PropertyChangeListener`.

## Path of one log call

`log.warn("Rejected duplicate registration for {}", email, ex)` in `CustomerService`:

1. SLF4J 2 hands the call to `org.apache.logging.slf4j.Log4jLogger` (from `log4j-slf4j2-impl`).
2. Log4j 2 checks the level of the `LoggerConfig` for `com.example.logdemo` (DEBUG): WARN passes.
3. A `LogEvent` is built: formatted message, throwable, a snapshot of the ThreadContext (`traceId`).
4. The root `LoggerConfig` passes the event to its three `AppenderRef`s (additivity).
5. `CONSOLE` and `FILE` format it with `PatternLayout` (including `%X{traceId}` and the stack trace).
6. For `DB`, Log4j calls `isFiltered(event)`. The `ThresholdFilter(WARN)` accepts it, then
   `DatabaseLogAppender.append()` inserts one row into `app_log`.

An INFO call stops at step 6: the `ThresholdFilter` returns `DENY`, so `append()` is never called.

## Design decisions

| Decision | Why |
|---|---|
| Custom appender writes synchronously | Simple and deterministic for tests. Could be wrapped in `<Async>` or used with async loggers (then `LogEvent`s are mutable; call `toImmutable()` before queueing). |
| Appender uses its own pooled connection, autocommit | A log row survives even if the business transaction that logged it rolls back. |
| Re-entrancy guard (`ThreadLocal`) in the appender | If Hikari or the JDBC driver logs a WARN while we are inserting, we would recurse. Log4j 2's own check only prints a status warning. |
| Table name validated as an SQL identifier | It is concatenated into the `INSERT`; validation rules out SQL injection through config. |
| DB appender declared in `log4j2-spring.xml`, not added from code | Keeps all logging setup visible and configurable in one file. Appenders added from code are lost on every reconfiguration. See [config file or code?](logging.md#declaring-the-db-appender-config-file-or-code) |
| `log4j2-spring.xml`, not `log4j2.xml` | Loaded once, by Boot; `logging.level.*` and Spring profiles work. |
| `%d{DEFAULT}` instead of `%d{ISO8601}` | Keeps log lines byte-identical to the Log4j 1 format. |
| Flyway owns the schema, Hibernate only validates | `app_log` is not a JPA entity, and the schema should be explicit. |
| Non-web app (`CommandLineRunner`) | Keeps the logging output focused. |

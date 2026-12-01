# Architecture

## Components

```mermaid
flowchart LR
    subgraph App["Spring Boot application"]
        Runner[DemoRunner] --> Service[CustomerService]
        Service --> Repo[CustomerRepository]
        Connector[DataSourceConnector]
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
    DB -->|"rows for events with a traceId"| PG
    Connector -->|"setDataSource()"| DB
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
    participant Conn as DataSourceConnector
    participant App as DatabaseLogAppender

    Main->>Main: set LoggingSystem=none
    Main->>Boot: run()
    Note over L4J: First Logger lookup triggers Log4j's static init:<br/>reads log4j.properties, creates CONSOLE, FILE, DB<br/>(DB has no DataSource yet)
    Boot->>Boot: create DataSource (Hikari)
    Boot->>Fly: migrate (creates customer, app_log)
    Boot-->>Conn: ContextRefreshedEvent
    Conn->>App: setDataSource(dataSource)
    Boot->>Boot: run CommandLineRunners (DemoRunner sets traceId)
    Note over App: events with a traceId are now inserted into app_log
    Boot-->>Conn: ContextClosedEvent (shutdown)
    Conn->>App: setDataSource(null)
```

1. **Log4j starts before Spring**, so the appender cannot get the `DataSource` from `log4j.properties`.
   `DataSourceConnector` sets it (a static field) once the context is up, after Flyway has created `app_log`.
2. Until then the appender has no `DataSource` and simply skips the insert.
3. On shutdown the `DataSource` is removed before Hikari closes the pool.

## Path of one log call

`log.warn("Rejected duplicate registration for {}", email, ex)` in `CustomerService`, with `traceId` in the MDC:

1. SLF4J formats the message (`{}` → email) and hands it to `org.slf4j.impl.Log4jLoggerAdapter`.
2. The adapter calls Log4j 1's `Logger.log(...)`; the level check passes (`com.example.logdemo=DEBUG`).
3. The event goes to the three appenders on the root logger.
4. `CONSOLE` and `FILE` write it with their `PatternLayout` (including `%X{traceId}`).
5. `DatabaseLogAppender.append()` finds `traceId` in the MDC and inserts one row, stack trace included.

The same call **without** `traceId`: steps 1-4 are identical, and in step 5 the appender returns without inserting.

## Design decisions

| Decision | Why |
|---|---|
| Insert only events with an id | Matches the real project: the file has everything, the database only events with an id. |
| `DataSource` in a static field, set by a small Spring bean | Simplest way to connect an appender created by Log4j (before Spring) to Spring's pool. |
| Appender uses its own pooled connection, autocommit | A log row survives even if the business transaction that logged it rolls back. |
| DB appender declared in `log4j.properties`, not attached from code | All logging setup in one file, survives reconfiguration, translates 1:1 to Log4j 2. See [config file or code?](logging.md#declaring-the-db-appender-config-file-or-code) |
| Flyway owns the schema, Hibernate only validates | `app_log` is not a JPA entity, and the schema should be explicit. |
| Non-web app (`CommandLineRunner`) | Keeps the logging output focused. |

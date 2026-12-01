# Architecture

> Describes the `boot4-upgrade` branch (Spring Boot 4.2, Log4j 2.26). For the Log4j 1 version see
> [`main`](https://github.com/klagrida/log4j-migration/blob/main/docs/architecture.md).

## Components

```mermaid
flowchart LR
    subgraph App["Spring Boot application"]
        Runner[DemoRunner] --> Service[CustomerService]
        Service --> Repo[CustomerRepository]
        Connector[DataSourceConnector]
    end

    subgraph Logging["Logging stack"]
        SLF4J[SLF4J 2 API] --> Binding[log4j-slf4j2-impl]
        Binding --> Log4j[Log4j 2.26.1<br/>log4j2-spring.xml]
        Log4j --> Console[CONSOLE<br/>Console]
        Log4j --> File[FILE<br/>RollingFile]
        Log4j --> DB["DB<br/>DatabaseLogAppender<br/>(@Plugin DatabaseLog)"]
    end

    Runner -. logs .-> SLF4J
    Service -. logs .-> SLF4J
    Repo --> PG[(PostgreSQL)]
    DB -->|"rows for events with a traceId"| PG
    Connector -->|"setDataSource()"| DB
    File --> LogFile[[logs/app.log]]
```

The application is deliberately small: one entity, one repository, one service. Its job is to produce realistic
log traffic through a realistic logging stack.

## Who logs through what

| Source | API used | How it reaches Log4j 2 |
|---|---|---|
| Our code (`CustomerService`, `DemoRunner`) | SLF4J 2 | `log4j-slf4j2-impl` provider |
| Spring Framework / Spring Boot | Commons Logging (`commons-logging` 1.4; Spring 7 dropped `spring-jcl`) | detects `log4j-api` and uses it directly |
| HikariCP, Flyway | SLF4J 2 | `log4j-slf4j2-impl` provider |
| Hibernate | JBoss Logging | JBoss Logging detects `log4j-api` directly |
| PostgreSQL JDBC driver | `java.util.logging` | `log4j-jul` (Boot installs `Log4jBridgeHandler`) |

## Startup sequence

```mermaid
sequenceDiagram
    participant Boot as SpringApplication
    participant L4J as Log4j 2 (LoggerContext)
    participant LS as Log4J2LoggingSystem
    participant Fly as Flyway
    participant Conn as DataSourceConnector
    participant App as DatabaseLogAppender

    Boot->>L4J: first Logger lookup (quiet placeholder config)
    Boot->>LS: ApplicationEnvironmentPreparedEvent
    LS->>L4J: load log4j2-spring.xml
    Note over L4J: @PluginFactory createAppender() creates DB<br/>(no DataSource yet)
    Boot->>Boot: create DataSource (Hikari)
    Boot->>Fly: migrate (creates customer, app_log)
    Boot-->>Conn: ContextRefreshedEvent
    Conn->>App: setDataSource(dataSource)
    Boot->>Boot: run CommandLineRunners (DemoRunner sets traceId)
    Note over App: events with a traceId are now inserted into app_log
    Boot-->>Conn: ContextClosedEvent (shutdown)
    Conn->>App: setDataSource(null)
```

1. **Log4j starts before Spring**, as on `main`: Boot loads `log4j2-spring.xml` once the `Environment` is ready, but
   still before any bean exists. `DataSourceConnector` sets the `DataSource` (a static field) once the context is up.
2. Until then the appender has no `DataSource` and skips the insert.
3. If Log4j 2 reloads its configuration later, it creates a **new** `DB` appender instance; the static `DataSource`
   means it keeps inserting.

## Path of one log call

`log.warn("Rejected duplicate registration for {}", email, ex)` in `CustomerService`, with `traceId` in the MDC:

1. SLF4J 2 hands the call to `org.apache.logging.slf4j.Log4jLogger` (from `log4j-slf4j2-impl`).
2. Log4j 2 checks the level of the `LoggerConfig` for `com.example.logdemo` (DEBUG): WARN passes.
3. A `LogEvent` is built: formatted message, throwable, a snapshot of the ThreadContext (`traceId`).
4. The root `LoggerConfig` passes it to `CONSOLE`, `FILE` and `DB`.
5. `CONSOLE` and `FILE` write it with `PatternLayout`.
6. `DatabaseLogAppender.append()` finds `traceId` in the context data and inserts one row.

The same call **without** `traceId`: identical until step 6, where the appender returns without inserting.

## Design decisions

| Decision | Why |
|---|---|
| Insert only events with an id | Matches the real project: the file has everything, the database only events with an id. |
| `DataSource` in a static field, set by a small Spring bean | Simplest way to connect an appender created by Log4j (before Spring) to Spring's pool; also survives Log4j 2 reconfigurations. |
| Appender uses its own pooled connection, autocommit | A log row survives even if the business transaction that logged it rolls back. |
| `log4j2-spring.xml`, not `log4j2.xml` | Loaded once, by Boot; `logging.level.*` and Spring profiles work. |
| `%d{DEFAULT}` instead of `%d{ISO8601}` | Keeps log lines identical to the Log4j 1 format. |
| DB appender declared in `log4j2-spring.xml`, not added from code | All logging setup in one file. Appenders added from code are lost on every reconfiguration. See [config file or code?](logging.md#declaring-the-db-appender-config-file-or-code) |
| Flyway owns the schema, Hibernate only validates | `app_log` is not a JPA entity, and the schema should be explicit. |

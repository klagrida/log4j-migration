# Logging setup (Log4j 1.x)

## Dependencies

Spring Boot ships Logback by default through `spring-boot-starter-logging`. This project removes it and puts
Log4j 1 in its place.

```
compile classpath (logging-related only)
├── org.slf4j:slf4j-api:1.7.36            (managed by Boot)
├── org.slf4j:slf4j-log4j12:1.7.32        SLF4J → Log4j 1 binding
├── log4j:log4j:1.2.17                    Log4j 1 itself
├── org.springframework:spring-jcl        Spring's Commons Logging bridge → detects SLF4J
└── org.jboss.logging:jboss-logging       Hibernate's facade → detects Log4j 1
```

Excluded on purpose (on every starter: `spring-boot-starter`, `-data-jpa`, `-test`):

```
org.springframework.boot:spring-boot-starter-logging
├── ch.qos.logback:logback-classic
├── org.apache.logging.log4j:log4j-to-slf4j
└── org.slf4j:jul-to-slf4j
```

### Why `slf4j-log4j12` is pinned to 1.7.32

From SLF4J 1.7.33 on, `slf4j-log4j12` is only a relocation POM pointing to `slf4j-reload4j`, which depends on
`ch.qos.reload4j:reload4j` (a maintained fork of Log4j 1) instead of `log4j:log4j`. 1.7.32 is the last version
that really binds to `log4j:log4j:1.2.17`, which is what most legacy projects have.

### Enforcer rule

`maven-enforcer-plugin` (`bannedDependencies`) fails `mvn verify` if any of these come back transitively:
`ch.qos.logback:*`, `log4j-core`, `log4j-to-slf4j`, `log4j-slf4j-impl`. Two SLF4J bindings on the classpath only
produce a warning at runtime and a random winner, so it is better to fail the build.

## Spring Boot workaround

Spring Boot dropped Log4j 1 support in 1.4 (`Log4JLoggingSystem` was removed). Without help, Boot 2.7 would pick
`JavaLoggingSystem`. The project sets:

```
org.springframework.boot.logging.LoggingSystem=none
```

- in `Application.main()` (for `java -jar`, unless set on the command line),
- in Surefire's `systemPropertyVariables` (for `mvn test`).

> If you run a test from the IDE without Maven, this property is not set. Tests still pass, because
> `JavaLoggingSystem` only touches `java.util.logging`, but Boot prints its own startup lines differently.

Effect: Boot's `logging.*` properties are ignored. All logging configuration lives in `log4j.properties`.

## `log4j.properties` explained

Log4j 1 finds `log4j.properties` on the classpath by itself during its static initialisation (the first
`Logger` lookup). Nobody calls `PropertyConfigurator.configure()` explicitly.

```properties
log4j.rootLogger=INFO, CONSOLE, FILE, DB
```

Root level INFO, and three appenders attached to the root. Every logger inherits them (additivity is on by default).

```properties
log4j.appender.CONSOLE=org.apache.log4j.ConsoleAppender
log4j.appender.CONSOLE.Target=System.out
log4j.appender.CONSOLE.layout=org.apache.log4j.PatternLayout
log4j.appender.CONSOLE.layout.ConversionPattern=%d{ISO8601} %-5p [%t] %c{1} [%X{traceId}] - %m%n
```

| Token | Meaning |
|---|---|
| `%d{ISO8601}` | `2026-12-01 22:59:53,681` |
| `%-5p` | level, left-aligned to 5 chars |
| `[%t]` | thread name |
| `%c{1}` | last segment of the logger name (`CustomerService`) |
| `[%X{traceId}]` | MDC value `traceId`, empty if missing |
| `%m%n` | message + newline (stack trace is appended automatically by `ConsoleAppender`) |

```properties
log4j.appender.FILE=org.apache.log4j.RollingFileAppender
log4j.appender.FILE.File=logs/app.log
log4j.appender.FILE.MaxFileSize=10MB
log4j.appender.FILE.MaxBackupIndex=5
```

Size-based rolling: `app.log` → `app.log.1` … `app.log.5`. The path is relative to the working directory.
Same pattern as the console, but with the full logger name (`%c`).

```properties
log4j.appender.DB=com.example.logdemo.logging.DatabaseLogAppender
log4j.appender.DB.IdKey=traceId
```

The custom appender. Log4j instantiates the class with its no-arg constructor and calls `setIdKey("traceId")` by
reflection (JavaBeans naming: `IdKey` → `setIdKey`). It has **no threshold**: it stores every event that carries
the MDC key `traceId`, whatever its level, and ignores the rest.

```properties
log4j.logger.com.example.logdemo=DEBUG
log4j.logger.org.springframework=INFO
log4j.logger.org.hibernate=WARN
log4j.logger.com.zaxxer.hikari=INFO
log4j.logger.org.flywaydb=INFO
```

Per-package levels. Our code logs at DEBUG and above; Hibernate is quieted to WARN.

### Which events end up where

| Event | CONSOLE | FILE | DB |
|---|:-:|:-:|:-:|
| any event (at an enabled level) **with** MDC `traceId` | ✓ | ✓ | ✓ |
| any event **without** MDC `traceId` (e.g. Spring startup) | ✓ | ✓ | - |
| an event with `traceId` before Spring has started | ✓ | ✓ | - (no `DataSource` yet) |
| `org.hibernate` INFO | - | - | - (level disabled) |

## MDC

Code uses `org.slf4j.MDC`. With `slf4j-log4j12`, SLF4J's MDC delegates to `org.apache.log4j.MDC`, so:

- PatternLayout reads it with `%X{traceId}`.
- The custom appender reads it with `event.getMDC("traceId")` and uses it to decide whether to insert.

`DemoRunner` sets `traceId` at the start of its run and removes it in `finally`. Always remove MDC keys you set;
threads are reused in pools and stale values leak into unrelated log lines (and here, into the database).

## The custom appender in short

See the [class reference](classes.md#loggingdatabaselogappender) for details. The Log4j 1 contract it implements:

| Log4j 1 API | Our implementation |
|---|---|
| `extends AppenderSkeleton` | inherits name, filters, error handler, `closed` flag |
| `protected void append(LoggingEvent)` | no id → return; otherwise one JDBC insert |
| JavaBeans setter `setIdKey` | `log4j.appender.DB.IdKey` |
| `public boolean requiresLayout()` | `false` |
| `public void close()` | `closed = true` |
| `errorHandler.error(...)` | reports SQL failures without throwing |

The `DataSource` is a **static** field set by `DataSourceConnector` (a small Spring bean) once the app has started.
Log4j creates the appender before Spring exists, so it cannot be passed in from the config file.

## Declaring the DB appender: config file or code?

Declaring `DB` in `log4j.properties` is **not required**: Log4j 1 also accepts appenders attached from Java code.
This project keeps it in the config file:

| | In `log4j.properties` (this project) | Attached from code |
|---|---|---|
| Visibility | all appenders in one file; ops can turn it off without a code change | logging setup split between file and Java |
| Reconfiguration | survives (it is in the file) | removed: `PropertyConfigurator` calls `removeAllAppenders()` on loggers it configures again |
| Migration | translates 1:1 to `<DatabaseLog>` in `log4j2-spring.xml` | registration code must be rewritten for Log4j 2 too |

Log4j 1's built-in `org.apache.log4j.jdbc.JDBCAppender` is not an option: it builds SQL from the log message
(**CVE-2022-23305**, SQL injection) and cannot use a `DataSource`.

## Known limitations (intentional, they are migration material)

- Log4j 1.2.17 is end-of-life (2015) and has known CVEs (e.g. CVE-2019-17571 in `SocketServer`,
  CVE-2021-4104 in `JMSAppender`, CVE-2022-23305 in `JDBCAppender`). This project does not use the affected
  classes, but they are on the classpath.
- No async logging: the DB appender inserts on the caller's thread.

# log4j-migration-demo

A small Spring Boot app used as a sandbox for migrating **Log4j 1.x → Log4j 2**.

| Branch | Spring Boot | Java | Logging |
|---|---|---|---|
| `main` (this) | 2.7.18 | 8 | SLF4J → `slf4j-log4j12` → **Log4j 1.2.17**, `log4j.properties` |
| `log4j2-migration` (next) | 2.7.18 | 8 | SLF4J → **Log4j 2** (`spring-boot-starter-log4j2`), `log4j2.xml` |
| `boot4-upgrade` (later) | 4.x | 17+ | Log4j 2 |

📖 **Full documentation in [`docs/`](docs/README.md)**: [architecture](docs/architecture.md) ·
[class reference](docs/classes.md) · [logging setup](docs/logging.md) · [database](docs/database.md) ·
[testing & CI](docs/testing.md) · [migration guide](docs/migration-guide.md)

## What's in it

- Spring Data JPA + Hibernate on PostgreSQL, schema managed by Flyway (`src/main/resources/db/migration`).
- `CustomerService` logs through the SLF4J API (DEBUG/INFO/WARN with exception, MDC `traceId`).
- `log4j.properties` with three appenders:
  - `CONSOLE` – `ConsoleAppender`
  - `FILE` – `RollingFileAppender` → `logs/app.log`
  - `DB` – **custom `DatabaseLogAppender extends AppenderSkeleton`**: inserts events **that have an MDC `traceId`** into
    the `app_log` table and ignores the others (they are still in the file)
- `DataSourceConnector` (a few lines) gives the appender Spring's `DataSource` once the app has started (Log4j starts
  before Spring).

### Log4j 1 on Spring Boot

Boot dropped Log4j 1 support in 1.4, so this project:

1. excludes `spring-boot-starter-logging` (Logback) from every starter,
2. adds `log4j:log4j:1.2.17` + `org.slf4j:slf4j-log4j12:1.7.32`,
3. disables Boot's logging system (`-Dorg.springframework.boot.logging.LoggingSystem=none`, set in `Application.main` and in Surefire) so Log4j 1 configures itself from `log4j.properties`,
4. uses `maven-enforcer-plugin` to fail the build if Logback or Log4j 2 come back.

> Log4j 1.x is end-of-life and has known CVEs. That is exactly why this project exists – don't ship it.

## Build & test

```bash
mvn verify
```

Tests run against a **real PostgreSQL** (zonky embedded-postgres binaries, no Docker needed), including the custom
appender inserting only events with an id. JDK 8+ works; on JDK 9+ the code is compiled with `--release 8`.

## Run

Needs a PostgreSQL database (defaults: `localhost:5432/logdemo`, user/password `logdemo`):

```bash
mvn -DskipTests package
DB_URL=jdbc:postgresql://localhost:5432/logdemo DB_USER=logdemo DB_PASSWORD=logdemo \
  java -jar target/log4j-migration-demo-1.0.0-SNAPSHOT.jar
```

The demo runner registers a customer, then the same one again: you get INFO lines on the console and in
`logs/app.log`; because the runner sets a `traceId`, its lines (including the duplicate WARN with stack trace) are
also in `app_log`. Spring's startup lines have no `traceId`: they are only in the console and the file.

## CI

`.github/workflows/ci.yml`:

- **test** – `mvn verify` on Java 8 and 17 (embedded PostgreSQL).
- **smoke** – packages the JAR, runs it against a `postgres:15` service container and checks the console output,
  `logs/app.log` and the rows written to `app_log` by the custom appender.

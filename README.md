# log4j-migration-demo

A small Spring Boot app used as a sandbox for migrating **Log4j 1.x → Log4j 2**.

| Branch | Spring Boot | Java | Logging |
|---|---|---|---|
| `main` | 2.7.18 | 8 | SLF4J → `slf4j-log4j12` → **Log4j 1.2.17**, `log4j.properties` |
| `log4j2-migration` (this) | 2.7.18 | 8 | SLF4J → `log4j-slf4j-impl` → **Log4j 2.17.2**, `log4j2-spring.xml` |
| `boot4-upgrade` (later) | 4.x | 17+ | Log4j 2 |

What changed between the two: [main...log4j2-migration](https://github.com/klagrida/log4j-migration/compare/main...log4j2-migration),
explained step by step in the [migration guide](docs/migration-guide.md).

📖 **Full documentation in [`docs/`](docs/README.md)**: [architecture](docs/architecture.md) ·
[class reference](docs/classes.md) · [logging setup](docs/logging.md) · [database](docs/database.md) ·
[testing & CI](docs/testing.md) · [migration guide](docs/migration-guide.md)

## What's in it

- Spring Data JPA + Hibernate on PostgreSQL, schema managed by Flyway (`src/main/resources/db/migration`).
- `CustomerService` logs through the SLF4J API (DEBUG/INFO/WARN with exception, MDC `traceId`).
- `log4j2-spring.xml` with three appenders:
  - `CONSOLE` – `Console`
  - `FILE` – `RollingFile` → `logs/app.log`
  - `DB` – **custom `DatabaseLogAppender`, a Log4j 2 `@Plugin` extending `AbstractAppender`**, WARN and above →
    `app_log` table
- `DatabaseLogAppenderBinder` gives the appender Spring's `DataSource` after startup, and again after every Log4j
  reconfiguration (Log4j 2 creates new appender instances then).

### Log4j 2 on Spring Boot

- `spring-boot-starter-log4j2` replaces Logback (still excluded from every starter).
- Spring Boot's `Log4J2LoggingSystem` loads `log4j2-spring.xml`; `logging.level.*` in `application.properties` works.
- `maven-enforcer-plugin` fails the build if Log4j 1, reload4j, `slf4j-log4j12` or Logback come back.

## Build & test

```bash
mvn verify
```

16 tests run against a **real PostgreSQL** (zonky embedded-postgres binaries, no Docker needed), including the
custom appender writing to the `app_log` table and surviving a Log4j reconfiguration. JDK 8+ works; on JDK 9+ the
code is compiled with `--release 8`.

## Run

Needs a PostgreSQL database (defaults: `localhost:5432/logdemo`, user/password `logdemo`):

```bash
mvn -DskipTests package
DB_URL=jdbc:postgresql://localhost:5432/logdemo DB_USER=logdemo DB_PASSWORD=logdemo \
  java -jar target/log4j-migration-demo-1.0.0-SNAPSHOT.jar
```

The demo runner registers a customer, then the same one again: you get INFO lines on the console and in
`logs/app.log`, and the duplicate WARN (with stack trace and trace id) in `app_log`. The output is identical to
`main`.

## CI

`.github/workflows/ci.yml`:

- **test** – `mvn verify` on Java 8 and 17 (embedded PostgreSQL).
- **smoke** – packages the JAR, runs it against a `postgres:15` service container and checks the console output,
  `logs/app.log` and the rows written to `app_log` by the custom appender.

# log4j-migration-demo

A small Spring Boot app used as a sandbox for migrating **Log4j 1.x → Log4j 2**, then upgrading Spring Boot.

| Branch | Spring Boot | Java | Logging |
|---|---|---|---|
| `main` | 2.7.18 | 8 | SLF4J 1 → `slf4j-log4j12` → **Log4j 1.2.17**, `log4j.properties` |
| `log4j2-migration` | 2.7.18 | 8 | SLF4J 1 → `log4j-slf4j-impl` → **Log4j 2.17.2**, `log4j2-spring.xml` |
| `boot4-upgrade` (this) | **4.2.0** | **17+** | SLF4J 2 → `log4j-slf4j2-impl` → **Log4j 2.26.1**, `log4j2-spring.xml` |

Step by step:

1. [main...log4j2-migration](https://github.com/klagrida/log4j-migration/compare/main...log4j2-migration): logging only,
   explained in the [migration guide](docs/migration-guide.md).
2. [log4j2-migration...boot4-upgrade](https://github.com/klagrida/log4j-migration/compare/log4j2-migration...boot4-upgrade):
   platform only, explained in the [Boot 4 upgrade guide](docs/boot4-upgrade.md).

📖 **Full documentation in [`docs/`](docs/README.md)**: [architecture](docs/architecture.md) ·
[class reference](docs/classes.md) · [logging setup](docs/logging.md) · [database](docs/database.md) ·
[testing & CI](docs/testing.md) · [migration guide](docs/migration-guide.md) · [Boot 4 upgrade](docs/boot4-upgrade.md)

## What's in it

- Spring Data JPA + Hibernate 7 on PostgreSQL, schema managed by Flyway (`src/main/resources/db/migration`).
- `CustomerService` logs through the SLF4J API (DEBUG/INFO/WARN with exception, MDC `traceId`).
- `log4j2-spring.xml` with three appenders:
  - `CONSOLE` – `Console`
  - `FILE` – `RollingFile` → `logs/app.log`
  - `DB` – **custom `DatabaseLogAppender`, a Log4j 2 `@Plugin` extending `AbstractAppender`**: inserts events **that
    have an MDC `traceId`** into the `app_log` table and ignores the others (they are still in the file)
- `DataSourceConnector` (a few lines) gives the appender Spring's `DataSource` once the app has started.

### Boot 4 specifics

- `spring-boot-starter-flyway` + `flyway-database-postgresql`: without the starter, Boot 4 doesn't run Flyway.
- `maven-compiler-plugin` declares Log4j's `PluginProcessor`: JDK 23+ doesn't run annotation processors implicitly,
  and without it the `DB` appender is not found.
- `hibernate.type.preferred_instant_jdbc_type=TIMESTAMP`: keeps `Instant` columns in JVM local time as on Boot 2.7.
- `maven-enforcer-plugin` fails the build if Log4j 1, reload4j, Logback or the SLF4J 1 binding come back.

## Build & test

```bash
mvn verify
```

12 tests run against a **real PostgreSQL** (zonky embedded-postgres binaries, no Docker needed), in the
`Europe/Paris` time zone. They cover the custom appender inserting only events with an id (also after a Log4j
reconfiguration) and `Instant` storage. Requires JDK 17+ (tested on 17, 21, 25).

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

- **test** – `mvn verify` on Java 17, 21 and 25 (embedded PostgreSQL).
- **smoke** – packages the JAR, runs it on Java 17 against a `postgres:17` service container and checks the console
  output, `logs/app.log` and the rows written to `app_log` by the custom appender.

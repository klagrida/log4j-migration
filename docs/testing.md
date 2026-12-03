# Testing & CI

## Strategy

The point of this project is to see what breaks during a logging migration, so tests check **real behaviour**:
real PostgreSQL, the real `log4j2-spring.xml`, logging through the SLF4J API exactly like application code.
No mocks of the logging framework or the database.

| Level | Classes | Spring context | Database |
|---|---|:-:|:-:|
| Integration | `CustomerServiceTest`, `DatabaseLogAppenderIntegrationTest`, `LoggingBackendTest` | ✓ | embedded PostgreSQL |
| Smoke (CI only) | the packaged JAR | full app | `postgres:17` container |

Per-test descriptions are in the [class reference](classes.md#test-code).

## Embedded PostgreSQL

`PostgresIntegrationTest` uses [zonky embedded-postgres](https://github.com/zonkyio/embedded-postgres):

- downloads nothing at test time - the PostgreSQL 14 binaries for Windows, Linux and macOS (x86-64; Apple Silicon runs them via Rosetta) come as Maven
  dependencies and are extracted to the temp folder on first use;
- needs **no Docker**, so the same tests run on a developer laptop and in GitHub Actions;
- one server per JVM (static field), stopped by a shutdown hook;
- each test truncates the tables it uses in `@BeforeEach` (`truncate ... restart identity`).

All integration tests extend the same base class with the same properties, so Spring caches and reuses **one**
application context across them. The custom appender is bound once.

## Running

```bash
mvn verify                                      # everything
mvn test -Dtest=DatabaseLogAppenderIntegrationTest
mvn test -Dtest='CustomerServiceTest#rejects*'
```

Requirements: JDK 17 or newer (tested on 17, 21, 25), Maven 3.6+. No database to install.

Surefire runs the tests with `-Duser.timezone=Europe/Paris`. A non-UTC zone makes time zone bugs (like the
[Hibernate 7 `Instant` change](boot4-upgrade.md#4-hibernate-7-stores-instant-in-utc-hibernate-5-stored-local-time)) fail
the build, even on UTC CI runners.

Expected result: 12 tests, 0 failures on this branch (11 on `log4j2-migration`, 8 on `main`).

## What the tests protect

| If this breaks... | ...this test fails |
|---|---|
| SLF4J no longer bound to Log4j 2 | `LoggingBackendTest.slf4jIsBoundToLog4j2` |
| Boot not managing logging (e.g. `LoggingSystem=none` back) | `LoggingBackendTest.springBootManagesLog4j2` |
| config file not loaded, plugin not found, appender missing | `LoggingBackendTest.log4j2SpringXmlIsLoadedWithAllAppenders`, `storesEventsThatHaveATraceId` |
| "only events with an id" rule broken | `ignoresEventsWithoutTraceIdButTheFileStillHasThem`, `registersCustomerInPostgres` (0 rows without id) |
| MDC not carried to the appender | `storesEventsThatHaveATraceId`, `storesAllEventFields` (`trace_id`) |
| exception not passed to the appender | `storesAllEventFields` (`stack_trace`) |
| message formatting changed | `storesAllEventFields` (`Payment 42 failed`) |
| Logback or Log4j 1 reappears | `logbackIsNotOnTheClasspath`, `log4j1IsNotOnTheClasspath` + enforcer rule |
| DB logging stops after a Log4j reconfiguration | `keepsWritingAfterLog4jReconfiguration` |
| `Instant` columns change meaning (Hibernate 7) | `storesCreatedAtInJvmLocalTimeLikeBeforeTheBoot4Upgrade` |

## GitHub Actions (`.github/workflows/ci.yml`)

Triggers: push to any branch, pull requests, manual (`workflow_dispatch`).

```mermaid
flowchart LR
    push([push / PR]) --> t17["test<br/>Java 17"]
    push --> t21["test<br/>Java 21"]
    push --> t25["test<br/>Java 25"]
    t17 --> smoke["smoke<br/>JAR + postgres:17"]
    t21 --> smoke
    t25 --> smoke
```

### Job `test` (matrix Java 17, 21 and 25)

1. Checkout, set up Temurin JDK with Maven cache.
2. `mvn -B -ntp verify`: compile, enforcer rule, all tests on embedded PostgreSQL.
3. Upload `target/surefire-reports/` as an artifact (always, also on failure).

Java 25 is there because JDK 23+ no longer runs annotation processors implicitly: it is the job that would catch a
missing Log4j plugin index ([trap 3](boot4-upgrade.md#3-jdk-23-skips-the-log4j-plugin-processor)).

### Job `smoke`

Runs only when all test jobs pass. It runs the JAR on Java 17 and treats the app as a black box:

1. Starts a `postgres:17` service container (`logdemo`/`logdemo`, health-checked with `pg_isready`).
2. `mvn -DskipTests package`, then `java -jar` with `DB_URL`/`DB_USER`/`DB_PASSWORD` (120 s timeout).
   `DemoRunner` registers a customer and a duplicate, then the app exits.
3. Checks:
   - console output contains the INFO `Registered customer` line → `CONSOLE` appender works;
   - `logs/app.log` contains the WARN → `FILE` appender works;
   - `app_log` has a WARN row from `CustomerService` with a `trace_id` and a stack trace containing
     `DuplicateCustomerException` → custom appender + MDC + throwable work;
   - `app_log` has the INFO `Demo run started` row (any level is stored when there is an id);
   - `app_log` has no row without `trace_id` and none from Spring's startup (no id) → the "only with id" rule works.
4. Uploads the console output and `logs/` as the `smoke-logs` artifact.

This job catches problems unit tests cannot: packaging (the Boot fat JAR, including the `Log4j2Plugins.dat` plugin index), Boot's logging initialisation,
a config file missing from the JAR, and a different PostgreSQL major version.

### Reading a failed run

```bash
gh run list -R klagrida/log4j-migration
gh run view <run-id> --log-failed
gh run download <run-id> -n smoke-logs          # console + logs/app.log
gh run download <run-id> -n surefire-reports-java-8
```

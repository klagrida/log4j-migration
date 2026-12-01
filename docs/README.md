# Documentation

Developer documentation for **log4j-migration-demo**, a small Spring Boot app built to practise migrating from
Log4j 1.x to Log4j 2 in a setup close to a real project (SLF4J, `log4j.properties`, a custom `AppenderSkeleton`
appender, JPA on PostgreSQL).

| Document | What it covers |
|---|---|
| [Architecture](architecture.md) | Components, startup sequence, how a log call travels to console / file / database |
| [Class reference](classes.md) | Every main and test class: responsibility, collaborators, key methods |
| [Logging setup](logging.md) | Dependencies, `log4j.properties` line by line, the custom appender, MDC, Boot workarounds |
| [Database](database.md) | Schema, Flyway migration, JPA mapping, the `app_log` table |
| [Testing & CI](testing.md) | Test strategy, embedded PostgreSQL, each test class, the GitHub Actions workflow |
| [Migration guide](migration-guide.md) | What has to change for Log4j 2, file by file, and the traps to watch for |

## Branch plan

| Branch | Spring Boot | Java | Logging backend | Config file |
|---|---|---|---|---|
| `main` | 2.7.18 | 8 | Log4j 1.2.17 via `slf4j-log4j12` | `log4j.properties` |
| `log4j2-migration` | 2.7.18 | 8 | Log4j 2 via `spring-boot-starter-log4j2` | `log4j2.xml` |
| `boot4-upgrade` | 4.x | 17+ | Log4j 2 | `log4j2.xml` |

Only the logging changes between `main` and `log4j2-migration`, so any failure on that branch is a logging
problem, not a Spring problem.

## Project layout

```
.
├── .github/workflows/ci.yml                 # tests on Java 8/17 + smoke test of the JAR
├── pom.xml                                  # Boot 2.7 parent, Logback excluded, Log4j 1 added
├── src/main/java/com/example/logdemo/
│   ├── Application.java                     # entry point, disables Boot's logging system
│   ├── DemoRunner.java                      # CommandLineRunner that produces sample logs
│   ├── customer/
│   │   ├── Customer.java                    # JPA entity
│   │   ├── CustomerRepository.java          # Spring Data JPA repository
│   │   ├── CustomerService.java             # business logic, logs via SLF4J
│   │   └── DuplicateCustomerException.java
│   └── logging/
│       ├── DatabaseLogAppender.java         # custom Log4j 1 appender (AppenderSkeleton)
│       └── DatabaseLogAppenderBinder.java   # gives the appender Spring's DataSource
├── src/main/resources/
│   ├── application.properties
│   ├── log4j.properties
│   └── db/migration/V1__init.sql
└── src/test/java/com/example/logdemo/
    ├── customer/CustomerServiceTest.java
    ├── logging/DatabaseLogAppenderIntegrationTest.java
    ├── logging/DatabaseLogAppenderTest.java
    ├── logging/LoggingBackendTest.java
    └── support/PostgresIntegrationTest.java
```

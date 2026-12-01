# Documentation

> This is the documentation of the **`boot4-upgrade`** branch (Spring Boot 4.2, Java 17+, Log4j 2.26). The Log4j 1 version lives on
> [`main`](https://github.com/klagrida/log4j-migration/tree/main/docs).

Developer documentation for **log4j-migration-demo**, a small Spring Boot app built to practise migrating from
Log4j 1.x to Log4j 2 in a setup close to a real project (SLF4J, `log4j.properties` → `log4j2-spring.xml`, a custom `AppenderSkeleton`
appender, JPA on PostgreSQL).

| Document | What it covers |
|---|---|
| [Architecture](architecture.md) | Components, startup sequence, how a log call travels to console / file / database |
| [Class reference](classes.md) | Every main and test class: responsibility, collaborators, key methods |
| [Logging setup](logging.md) | Dependencies, `log4j2-spring.xml` line by line, the custom plugin appender, MDC, reconfiguration |
| [Database](database.md) | Schema, Flyway migration, JPA mapping, the `app_log` table |
| [Testing & CI](testing.md) | Test strategy, embedded PostgreSQL, each test class, the GitHub Actions workflow |
| [Migration guide](migration-guide.md) | What changed for Log4j 2, file by file, the traps, and what actually happened |
| [Boot 4 upgrade](boot4-upgrade.md) | Boot 2.7 → 4.2: versions, file-by-file changes, the five traps found (Flyway starter, JDK 23 annotation processing, Hibernate 7 `Instant`, ...) |

## Branch plan

| Branch | Spring Boot | Java | Logging backend | Config file |
|---|---|---|---|---|
| `main` | 2.7.18 | 8 | Log4j 1.2.17 via `slf4j-log4j12` | `log4j.properties` |
| `log4j2-migration` | 2.7.18 | 8 | Log4j 2.17.2 via `spring-boot-starter-log4j2` | `log4j2-spring.xml` |
| `boot4-upgrade` | 4.2.0 | 17+ | Log4j 2.26.1 via `spring-boot-starter-log4j2` (SLF4J 2) | `log4j2-spring.xml` |

Only the logging changes between `main` and `log4j2-migration`, so any failure on that branch is a logging
problem, not a Spring problem.

## Project layout

```
.
├── .github/workflows/ci.yml                 # tests on Java 17/21/25 + smoke test of the JAR
├── pom.xml                                  # Boot 4.2 parent, Logback excluded, spring-boot-starter-log4j2
├── src/main/java/com/example/logdemo/
│   ├── Application.java                     # entry point
│   ├── DemoRunner.java                      # CommandLineRunner that produces sample logs
│   ├── customer/
│   │   ├── Customer.java                    # JPA entity
│   │   ├── CustomerRepository.java          # Spring Data JPA repository
│   │   ├── CustomerService.java             # business logic, logs via SLF4J
│   │   └── DuplicateCustomerException.java
│   └── logging/
│       ├── DatabaseLogAppender.java         # custom Log4j 2 appender (@Plugin, AbstractAppender)
│       └── DatabaseLogAppenderBinder.java   # gives the appender Spring's DataSource
├── src/main/resources/
│   ├── application.properties
│   ├── log4j2-spring.xml
│   └── db/migration/V1__init.sql
└── src/test/java/com/example/logdemo/
    ├── customer/CustomerServiceTest.java
    ├── logging/DatabaseLogAppenderIntegrationTest.java
    ├── logging/DatabaseLogAppenderTest.java
    ├── logging/LoggingBackendTest.java
    └── support/PostgresIntegrationTest.java
```

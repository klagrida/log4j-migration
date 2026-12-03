# Upgrade guide: Spring Boot 2.7 → 4.2

The `boot4-upgrade` branch starts from `log4j2-migration` (Log4j 2 already done) and upgrades the platform.
Doing the Log4j migration first, on the old Boot version, meant this step changes **no logging code**. The only
logging change is in the build, see [trap 3](#3-jdk-23-skips-the-log4j-plugin-processor).

Diff: [log4j2-migration...boot4-upgrade](https://github.com/klagrida/log4j-migration/compare/log4j2-migration...boot4-upgrade)

## Versions

| | `log4j2-migration` | `boot4-upgrade` |
|---|---|---|
| Spring Boot | 2.7.18 | **4.2.0** |
| Spring Framework | 5.3.31 | 7.1.0 |
| Java (minimum / CI) | 8 / 8, 17 | **17** / 17, 21, 25 |
| Persistence API | `javax.persistence` | **`jakarta.persistence`** |
| Hibernate | 5.6 | 7.4 |
| Flyway | 8.5 | 12.11 (+ `flyway-database-postgresql`) |
| Log4j 2 | 2.17.2 | 2.26.1 |
| SLF4J | 1.7.36 (`log4j-slf4j-impl`) | 2.0.20 (**`log4j-slf4j2-impl`**) |
| Commons Logging bridge | `spring-jcl` | `commons-logging` 1.4 |
| JUnit | 5.8 | 6.1 |
| zonky embedded-postgres | 2.0.7 | 2.2.3 |
| CI smoke database | `postgres:15` | `postgres:17` |

## What changed, file by file

| File | Change |
|---|---|
| `pom.xml` | parent 4.2.0; `java.version` 17; Java 8 profile removed; `flyway-core` → `spring-boot-starter-flyway` + `flyway-database-postgresql`; Lombok added; compiler plugin declares the Lombok and Log4j plugin processors; Surefire runs tests in `Europe/Paris`; enforcer also bans `log4j-slf4j-impl`; zonky 2.2.3 |
| `Customer.java` | `javax.persistence.*` → `jakarta.persistence.*` |
| `application.properties` | `hibernate.type.preferred_instant_jdbc_type=TIMESTAMP` |
| `DemoRunner.java` | Lombok `@Slf4j` + `@RequiredArgsConstructor` (shows the Lombok processor trap) |
| `CustomerServiceTest.java` | new test `storesCreatedAtInJvmLocalTimeLikeBeforeTheBoot4Upgrade` |
| `.github/workflows/ci.yml` | matrix Java 17/21/25, smoke on Java 17 and `postgres:17` |
| **Logging code** (`DatabaseLogAppender`, `DataSourceConnector`, `log4j2-spring.xml`) | **unchanged** |

## The traps, in the order they showed up

### 1. `javax.persistence` does not exist

Compile error, the easy one. Jakarta EE renamed the packages: replace `javax.persistence.` with
`jakarta.persistence.` (here only in `Customer`). `javax.sql.DataSource` is part of the JDK and stays.
Real projects also have `javax.validation`, `javax.servlet`, `javax.annotation`, `javax.transaction`.
OpenRewrite's `org.openrewrite.java.migrate.jakarta.JavaxMigrationToJakarta` recipe automates the renaming.

### 2. Flyway silently stopped running

All Spring tests failed with `Schema validation: missing table [customer]`. There was no Flyway error, because
Flyway never started.

Boot 4 split its auto-configuration into modules. Flyway's moved to `spring-boot-flyway`, which only
`spring-boot-starter-flyway` brings in. With `flyway-core` alone, nothing runs the migrations. Separately,
since Flyway 10 each database needs its own module (`flyway-database-postgresql`).

```xml
<dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-flyway</artifactId>
    <exclusions><!-- keep Logback out --></exclusions>
</dependency>
<dependency>
    <groupId>org.flywaydb</groupId>
    <artifactId>flyway-database-postgresql</artifactId>
</dependency>
```

The same applies to other technologies that used to be auto-configured just by having the library on the
classpath (Liquibase, Kafka, etc.): in Boot 4 you need their starter or `spring-boot-<tech>` module.

### 3. JDK 23+ skips the Log4j plugin processor

On JDK 17 everything passed. On JDK 25 (the default JDK on the dev machine), the appender tests failed and Log4j
printed:

```
ERROR Error processing element DatabaseLog ([Appenders: null]): CLASS_NOT_FOUND
```

Since JDK 23, `javac` no longer runs annotation processors it merely finds on the classpath. `log4j-core`'s
`PluginProcessor` never ran, so `Log4j2Plugins.dat` was not generated, so Log4j did not know `<DatabaseLog>`.
The DB appender silently didn't exist: no `app_log` rows, the app still started.

Fix: declare the processor explicitly:

```xml
<plugin>
    <groupId>org.apache.maven.plugins</groupId>
    <artifactId>maven-compiler-plugin</artifactId>
    <configuration>
        <annotationProcessorPaths>
            <path>
                <groupId>org.projectlombok</groupId>
                <artifactId>lombok</artifactId>
                <version>${lombok.version}</version>
            </path>
            <path>
                <groupId>org.apache.logging.log4j</groupId>
                <artifactId>log4j-core</artifactId>
                <version>${log4j2.version}</version>
            </path>
        </annotationProcessorPaths>
        <annotationProcessors>
            <processor>lombok.launch.AnnotationProcessorHider$AnnotationProcessor</processor>
            <processor>org.apache.logging.log4j.core.config.plugins.processor.PluginProcessor</processor>
        </annotationProcessors>
    </configuration>
</plugin>
```

`${lombok.version}` and `${log4j2.version}` are inherited from the Boot parent; don't redefine them. Listing the
processors also silences the build warning from Log4j's `GraalVmProcessor`.

#### The Lombok variant of this trap (any JDK)

Most projects already declare Lombok in `annotationProcessorPaths`. That alone turns off classpath discovery, on
**every** JDK (17 included): Lombok runs, `PluginProcessor` doesn't. The code compiles, `@Slf4j` works, but
`Log4j2Plugins.dat` is missing and `<DatabaseLog>` is `CLASS_NOT_FOUND`. IntelliJ copies the same processor path
from the POM (*Settings → Compiler → Annotation Processors*), so the IDE fails the same way; after changing the
POM, **Reload All Maven Projects** and **Rebuild Project**.

This project uses Lombok in `DemoRunner` to show it. Removing `log4j-core` from the processor path reproduces it:
`DemoRunner` still compiles, 5 tests fail.

The `packages="..."` attribute of `<Configuration>` is not a fix: it is deprecated (2.19+), and its runtime package
scan cannot read Spring Boot's nested JARs, so it fails with `java -jar` even when it works in the IDE. Rely on
`Log4j2Plugins.dat` only. Every other processor (MapStruct, `spring-boot-configuration-processor`) goes in the
same two lists.

> This is not specific to Boot 4. The `log4j2-migration` branch has the same problem when compiled with
> JDK 23+; it is only hidden there because its CI uses Java 8 and 17.

### 4. Hibernate 7 stores `Instant` in UTC, Hibernate 5 stored local time

No test failed, and nothing would have failed in CI either, because GitHub runners use UTC. A probe on the dev
machine (Europe/Paris) showed it:

| | `Instant` in Java | value written to `created_at timestamp` |
|---|---|---|
| Hibernate 5 (Boot 2.7) | `22:53:25Z` | `23:53:25` (JVM local time) |
| Hibernate 7 (Boot 4) | `22:53:06Z` | `22:53:06` (UTC) |

After the upgrade, every existing row would be read back shifted by the zone offset (1 h in winter, 2 h in summer
for Paris). `app_log.logged_at` is written by the appender through plain JDBC and stays in local time, so the two
tables would also disagree with each other.

Fix used here: keep the Hibernate 5 behaviour:

```properties
spring.jpa.properties.hibernate.type.preferred_instant_jdbc_type=TIMESTAMP
```

Protection: Surefire now runs tests with `-Duser.timezone=Europe/Paris`, and
`storesCreatedAtInJvmLocalTimeLikeBeforeTheBoot4Upgrade` checks the raw column value. Without the property
it fails, also on a UTC CI runner.

The long-term fix is a `timestamptz` column (`V2__created_at_timestamptz.sql` with
`alter column created_at type timestamptz using created_at at time zone '<zone the old app ran in>'`) and then
removing the property. That is a data migration and needs the zone of every server that ever wrote rows, so it
is left out of this branch.

### 5. SLF4J 2 needs a different Log4j binding

Boot 4's `spring-boot-starter-log4j2` already brings `log4j-slf4j2-impl`, so nothing broke here. But SLF4J 2
**ignores** the old `log4j-slf4j-impl` binding (it uses `ServiceLoader` providers now) and falls back to a no-op
logger, printing only a short warning to stderr. A library that still pulls `log4j-slf4j-impl` would silently turn
off logging. The enforcer rule now bans it.

## What did not need changing

- `DatabaseLogAppender`, `DataSourceConnector`, `log4j2-spring.xml`: the Log4j 2.17 → 2.26 jump is compatible.
- `CustomerService`, `DemoRunner`, `CustomerRepository`: SLF4J API and Spring Data JPA usage unchanged.
- All existing tests: same assertions; JUnit 6 runs JUnit 5-style tests as they are.
- `Application`, `@SpringBootTest`, `@DynamicPropertySource`.
- Log output: same line format; the JAR writes the same WARN row to `app_log`.

## Checklist

- [x] `javax.*` (except `javax.sql`) gone from `src/`
- [x] every auto-configured technology has its Boot 4 starter (Flyway here)
- [x] `Log4j2Plugins.dat` generated on the newest JDK you build with
- [x] `Instant` / `java.time` columns compared before/after on a **non-UTC** machine
- [x] no SLF4J 1.x API or binding on the classpath (`mvn dependency:tree -Dincludes=org.slf4j,org.apache.logging.log4j`); enforcer bans `slf4j-api:[,2.0.0)`
- [x] 12 tests green on Java 17, 21, 25; CI smoke job green on `postgres:17`

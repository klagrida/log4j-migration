# Migration guide: Log4j 1.x → Log4j 2

How the `log4j2-migration` branch was made from `main`. **Only logging changes**: Spring Boot stays 2.7.18,
Java stays 8. Diff: [main...log4j2-migration](https://github.com/klagrida/log4j-migration/compare/main...log4j2-migration).

## Overview

```mermaid
flowchart TB
    subgraph Before["main (Log4j 1)"]
        A1[SLF4J API] --> B1[slf4j-log4j12] --> C1[log4j 1.2.17]
        C1 --> D1["log4j.properties"]
        C1 --> E1["DatabaseLogAppender<br/>extends AppenderSkeleton"]
    end
    subgraph After["log4j2-migration (Log4j 2)"]
        A2[SLF4J API] --> B2[log4j-slf4j-impl] --> C2[log4j-core 2.x]
        C2 --> D2["log4j2-spring.xml"]
        C2 --> E2["DatabaseLogAppender<br/>@Plugin extends AbstractAppender"]
    end
    Before ==> After
```

| File | Change |
|---|---|
| `pom.xml` | swap the logging dependencies, flip the enforcer rule, drop the Surefire property |
| `Application.java` | remove `LoggingSystem=none` |
| `log4j.properties` | deleted, replaced by `log4j2-spring.xml` |
| `DatabaseLogAppender.java` | **rewritten** as a Log4j 2 plugin (same rule: insert only events with an id) |
| `LoggingBackendTest.java` | rewritten for Log4j 2 |
| `DataSourceConnector`, `CustomerService`, `DemoRunner`, entities, other tests | **no change** |

## Step 1 - Dependencies (`pom.xml`)

Remove `org.slf4j:slf4j-log4j12` and `log4j:log4j`. Keep the `spring-boot-starter-logging` exclusions (Logback
must stay out) and add:

```xml
<dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-log4j2</artifactId>
</dependency>
```

The starter brings `log4j-core`, `log4j-api`, `log4j-slf4j-impl` (SLF4J → Log4j 2) and `log4j-jul`. Boot 2.7.18
manages Log4j **2.17.2** (`log4j2.version` property).

Flip the enforcer rule so the old stack cannot come back through a transitive dependency: ban `ch.qos.logback:*`,
`log4j:log4j`, `org.slf4j:slf4j-log4j12`, `org.slf4j:slf4j-reload4j`, `ch.qos.reload4j:reload4j`,
`org.apache.logging.log4j:log4j-to-slf4j`.

> **Real project tip:** run `mvn dependency:tree -Dincludes=log4j:log4j` before and after. Old libraries often pull
> `log4j:log4j` transitively: exclude it there, and add `log4j-1.2-api` if a library calls `org.apache.log4j.*`
> directly.

## Step 2 - Let Spring Boot manage logging again

Delete the `LoggingSystem=none` block in `Application.main()` and the `systemPropertyVariables` entry in Surefire.
Boot now detects `log4j-core`, uses `Log4J2LoggingSystem`, and `logging.level.*` works again.

## Step 3 - `log4j.properties` → `log4j2-spring.xml`

```xml
<Configuration status="WARN">
    <Properties>
        <Property name="consolePattern">%d{DEFAULT} %-5p [%t] %c{1} [%X{traceId}] - %m%n</Property>
        <Property name="filePattern">%d{DEFAULT} %-5p [%t] %c [%X{traceId}] - %m%n</Property>
    </Properties>
    <Appenders>
        <Console name="CONSOLE" target="SYSTEM_OUT">
            <PatternLayout pattern="${consolePattern}"/>
        </Console>
        <RollingFile name="FILE" fileName="logs/app.log" filePattern="logs/app.log.%i">
            <PatternLayout pattern="${filePattern}"/>
            <Policies>
                <SizeBasedTriggeringPolicy size="10 MB"/>
            </Policies>
            <DefaultRolloverStrategy max="5"/>
        </RollingFile>
        <DatabaseLog name="DB" idKey="traceId"/>
    </Appenders>
    <Loggers>
        <Logger name="com.example.logdemo" level="DEBUG"/>
        ...
        <Root level="INFO">
            <AppenderRef ref="CONSOLE"/>
            <AppenderRef ref="FILE"/>
            <AppenderRef ref="DB"/>
        </Root>
    </Loggers>
</Configuration>
```

Name it `log4j2-spring.xml`, not `log4j2.xml`: Boot then loads it once, after the Spring environment is ready,
and Spring extensions (`<SpringProfile>`, `${spring:...}`) work.

| Log4j 1 (`log4j.properties`) | Log4j 2 (`log4j2-spring.xml`) |
|---|---|
| `log4j.rootLogger=INFO, CONSOLE, FILE, DB` | `<Root level="INFO">` + three `<AppenderRef>` |
| `log4j.logger.X=DEBUG` | `<Logger name="X" level="DEBUG"/>` |
| `ConsoleAppender`, `Target=System.out` | `<Console target="SYSTEM_OUT">` |
| `RollingFileAppender`, `File=` | `<RollingFile fileName=...>` + **required** `filePattern` |
| `MaxFileSize=10MB` / `MaxBackupIndex=5` | `<SizeBasedTriggeringPolicy size="10 MB"/>` / `<DefaultRolloverStrategy max="5"/>` |
| `layout.ConversionPattern=` | `<PatternLayout pattern=...>` |
| `DB=com.example...DatabaseLogAppender` | `<DatabaseLog>`: the **plugin name**, not the class name |
| `DB.IdKey=traceId` | `idKey="traceId"` attribute → `@PluginAttribute("idKey")` |

**Date format trap:** Log4j 1 `%d{ISO8601}` prints `2026-12-01 22:59:53,681`; Log4j 2 `%d{ISO8601}` prints
`2026-12-01T22:59:53,681`. Use `%d{DEFAULT}` to keep the old format if anything parses the logs.

## Step 4 - Rewrite the custom appender

Log4j 2 has no `AppenderSkeleton`, no JavaBeans setters and no `LoggingEvent`. The logic stays the same.

**Before (Log4j 1):**

```java
public class DatabaseLogAppender extends AppenderSkeleton {

    private static volatile DataSource dataSource;
    private String idKey = "traceId";

    public void setIdKey(String idKey) {          // log4j.appender.DB.IdKey
        this.idKey = idKey;
    }

    @Override
    protected void append(LoggingEvent event) {
        Object id = event.getMDC(idKey);
        if (id == null || dataSource == null) {
            return;
        }
        // insert: event.getTimeStamp(), event.getLevel().toString(), event.getRenderedMessage(),
        //         event.getThrowableStrRep() ...
    }

    @Override public boolean requiresLayout() { return false; }
    @Override public void close() { closed = true; }
}
```

**After (Log4j 2):**

```java
@Plugin(name = "DatabaseLog", category = Core.CATEGORY_NAME, elementType = Appender.ELEMENT_TYPE)
public final class DatabaseLogAppender extends AbstractAppender {

    private static volatile DataSource dataSource;
    private final String idKey;

    private DatabaseLogAppender(String name, String idKey) {
        super(name, null, null, true, Property.EMPTY_ARRAY);
        this.idKey = idKey;
    }

    @PluginFactory                                // <DatabaseLog name="DB" idKey="traceId"/>
    public static DatabaseLogAppender createAppender(
            @PluginAttribute("name") String name,
            @PluginAttribute(value = "idKey", defaultString = "traceId") String idKey) {
        return new DatabaseLogAppender(name, idKey);
    }

    @Override
    public void append(LogEvent event) {
        String id = event.getContextData().getValue(idKey);
        if (id == null || dataSource == null) {
            return;
        }
        // insert: event.getTimeMillis(), event.getLevel().name(),
        //         event.getMessage().getFormattedMessage(), event.getThrown() ...
    }
}
```

| Log4j 1 | Log4j 2 |
|---|---|
| `extends AppenderSkeleton` | `extends AbstractAppender` + `@Plugin(name = "DatabaseLog", ...)` |
| no-arg constructor + `setIdKey()` called by reflection | `@PluginFactory` static method with `@PluginAttribute("idKey")` |
| `protected void append(LoggingEvent)` | `public void append(LogEvent)` |
| `requiresLayout()`, `close()` | gone (layout is a constructor argument, lifecycle is `start()`/`stop()`) |
| `errorHandler.error(msg, e, ErrorCode.WRITE_FAILURE, event)` | `error(msg, event, e)` |
| `event.getTimeStamp()` | `event.getTimeMillis()` |
| `event.getLevel().toString()` | `event.getLevel().name()` |
| `event.getRenderedMessage()` | `event.getMessage().getFormattedMessage()` |
| `event.getMDC("traceId")` (`Object`) | `event.getContextData().getValue("traceId")` |
| `event.getThrowableStrRep()` (`String[]`) | `event.getThrown()` (`Throwable`), printed with `printStackTrace` |
| `event.getLoggerName()`, `event.getThreadName()` | same |

`DataSourceConnector` does not change: it only calls the static `DatabaseLogAppender.setDataSource(...)`.

### Appender traps

1. **Plugin discovery.** Log4j 2 finds `<DatabaseLog>` through `META-INF/.../Log4j2Plugins.dat`, generated at compile
   time by an annotation processor inside `log4j-core`. If annotation processing is off (`-proc:none`, or **JDK 23+**,
   which no longer runs processors found on the classpath), the file is missing and Log4j prints
   `Error processing element DatabaseLog: CLASS_NOT_FOUND`. Declare the processor in `maven-compiler-plugin` when
   building on JDK 23+ (see the [Boot 4 upgrade guide](https://github.com/klagrida/log4j-migration/blob/boot4-upgrade/docs/boot4-upgrade.md#3-jdk-23-skips-the-log4j-plugin-processor)).
2. **Reconfiguration creates new appender instances.** Log4j 2 builds new appenders whenever it reloads its
   configuration (`monitorInterval`, JMX). Anything set on the old instance is lost. Here the `DataSource` is a
   **static** field, so new instances see it automatically.
   `DatabaseLogAppenderIntegrationTest.keepsWritingAfterLog4jReconfiguration` checks it.
3. **Mutable events.** With async loggers, `LogEvent` objects are reused; call `event.toImmutable()` before keeping
   one. Not an issue for a synchronous insert.

## Step 5 - Tests

- `LoggingBackendTest` fails first (that is its job), then is rewritten: SLF4J bound to
  `org.apache.logging.slf4j.Log4jLoggerFactory`, Boot uses `Log4J2LoggingSystem`, `log4j2-spring.xml` loaded with
  `CONSOLE`, `FILE`, `DB`. It becomes a Spring test, because `log4j2-spring.xml` is only loaded by Spring Boot.
- **Every other test passes unchanged.** `CustomerServiceTest` and `DatabaseLogAppenderIntegrationTest` only use
  SLF4J and SQL: if they fail, the migration changed behaviour (id rule, MDC, message format, stack trace).
- New: `keepsWritingAfterLog4jReconfiguration` (trap 2).

## Check every logging API still arrives

| Source | API | After migration |
|---|---|---|
| our code, Hikari, Flyway | SLF4J | `log4j-slf4j-impl` ✓ |
| Spring | `spring-jcl` | detects Log4j 2 API directly ✓ |
| Hibernate | JBoss Logging | detects Log4j 2 API directly ✓ |
| PostgreSQL driver | JUL | Boot 2.7 installs `SLF4JBridgeHandler` (`jul-to-slf4j`) ✓ |
| libraries calling `org.apache.log4j.*` | Log4j 1 API | need `log4j-1.2-api` (none in this project) |

## Not recommended: the bridge-only route

`log4j-1.2-api` plus `-Dlog4j1.compatibility=true` lets Log4j 2 read `log4j.properties` and wrap some Log4j 1
appenders. It is a stopgap for libraries you cannot change. A custom `AppenderSkeleton` is only partly supported
that way. Rewriting it, as above, is the real fix.

## Done checklist

- [ ] `mvn dependency:tree` shows no `log4j:log4j`, `slf4j-log4j12`, `reload4j` or Logback
- [ ] no `org.apache.log4j` import left in `src/` (`grep -r "org.apache.log4j" src`)
- [ ] `log4j.properties` deleted, `log4j2-spring.xml` added
- [ ] `LoggingSystem=none` removed from `Application` and Surefire
- [ ] `Log4j2Plugins.dat` present in `target/classes/META-INF/...`
- [ ] all tests green; only `LoggingBackendTest` rewritten
- [ ] CI smoke job green: same console lines, same `logs/app.log`, same `app_log` rows as `main`
- [ ] log line format compared with `main` (date format!) if anything parses the logs

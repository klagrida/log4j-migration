# Migration guide: Log4j 1.x → Log4j 2

This is the plan for the `log4j2-migration` branch, written against this codebase. The same steps apply to the
real project. **Only logging changes**: Spring Boot stays 2.7.18, Java stays 8.

> **Status: done** on `log4j2-migration`. The diff is at
> [main...log4j2-migration](https://github.com/klagrida/log4j-migration/compare/main...log4j2-migration).
> What turned out differently from the plan is listed in [What actually happened](#what-actually-happened).

## Overview

```mermaid
flowchart TB
    subgraph Before["main (Log4j 1)"]
        A1[SLF4J API] --> B1[slf4j-log4j12] --> C1[log4j 1.2.17]
        C1 --> D1["log4j.properties"]
        C1 --> E1["DatabaseLogAppender<br/>extends AppenderSkeleton"]
        F1["LoggingSystem=none"]
    end
    subgraph After["log4j2-migration (Log4j 2)"]
        A2[SLF4J API] --> B2[log4j-slf4j-impl] --> C2[log4j-core 2.x]
        C2 --> D2["log4j2-spring.xml"]
        C2 --> E2["DatabaseLogAppender<br/>@Plugin extends AbstractAppender"]
        F2["Boot's Log4J2LoggingSystem"]
    end
    Before ==> After
```

| File | Change |
|---|---|
| `pom.xml` | swap dependencies, flip the enforcer rule, drop the Surefire property |
| `Application.java` | remove `LoggingSystem=none` |
| `log4j.properties` | delete; replaced by `log4j2-spring.xml` |
| `DatabaseLogAppender.java` | rewrite as a Log4j 2 plugin |
| `DatabaseLogAppenderBinder.java` | rewrite the appender lookup with the Log4j 2 API |
| `LoggingBackendTest.java` | rewrite assertions for Log4j 2 |
| `CustomerService`, `DemoRunner`, entities, other tests | **no change** (they only use SLF4J) |

## Step 1 - Dependencies (`pom.xml`)

Remove:

```xml
<dependency><groupId>org.slf4j</groupId><artifactId>slf4j-log4j12</artifactId></dependency>
<dependency><groupId>log4j</groupId><artifactId>log4j</artifactId></dependency>
```

Keep the `spring-boot-starter-logging` exclusions (Logback must stay out) and add:

```xml
<dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-log4j2</artifactId>
</dependency>
```

The starter brings `log4j-core`, `log4j-api`, `log4j-slf4j-impl` (SLF4J → Log4j 2) and `log4j-jul`
(java.util.logging → Log4j 2). Boot 2.7.18 manages Log4j **2.17.2** (`log4j2.version` property, can be raised).

Flip the enforcer rule so the old stack cannot sneak back through a transitive dependency:

```xml
<excludes>
    <exclude>ch.qos.logback:*</exclude>
    <exclude>log4j:log4j</exclude>
    <exclude>org.slf4j:slf4j-log4j12</exclude>
    <exclude>org.slf4j:slf4j-reload4j</exclude>
    <exclude>ch.qos.reload4j:reload4j</exclude>
    <exclude>org.apache.logging.log4j:log4j-to-slf4j</exclude>
</excludes>
```

> **Real project tip:** run `mvn dependency:tree -Dincludes=log4j:log4j,org.slf4j` before and after. Old libraries
> often pull `log4j:log4j` transitively. Exclude it there and add `log4j-1.2-api` if a library calls
> `org.apache.log4j.Logger` directly.

## Step 2 - Let Spring Boot manage logging again

- Delete the `LoggingSystem=none` block in `Application.main()`.
- Delete the `systemPropertyVariables` entry in the Surefire configuration.

Boot now detects `log4j-core` and uses `Log4J2LoggingSystem`. Side effect: `logging.level.*` in
`application.properties` works again.

## Step 3 - Configuration: `log4j.properties` → `log4j2-spring.xml`

Name it `log4j2-spring.xml`, not `log4j2.xml`: Boot then loads it itself (after the environment is ready) and
supports Spring extensions such as `<SpringProfile>` and `${spring:...}` lookups. With `log4j2.xml`, Log4j
configures itself first and Boot configures it again.

```xml
<?xml version="1.0" encoding="UTF-8"?>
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

        <DatabaseLog name="DB" tableName="app_log">
            <ThresholdFilter level="WARN" onMatch="ACCEPT" onMismatch="DENY"/>
        </DatabaseLog>
    </Appenders>

    <Loggers>
        <Logger name="com.example.logdemo" level="DEBUG"/>
        <Logger name="org.springframework" level="INFO"/>
        <Logger name="org.hibernate" level="WARN"/>
        <Logger name="com.zaxxer.hikari" level="INFO"/>
        <Logger name="org.flywaydb" level="INFO"/>
        <Root level="INFO">
            <AppenderRef ref="CONSOLE"/>
            <AppenderRef ref="FILE"/>
            <AppenderRef ref="DB"/>
        </Root>
    </Loggers>
</Configuration>
```

### Property-by-property mapping

| Log4j 1 (`log4j.properties`) | Log4j 2 (`log4j2-spring.xml`) |
|---|---|
| `log4j.rootLogger=INFO, CONSOLE, FILE, DB` | `<Root level="INFO">` + three `<AppenderRef>` |
| `log4j.logger.X=DEBUG` | `<Logger name="X" level="DEBUG"/>` |
| `org.apache.log4j.ConsoleAppender`, `Target=System.out` | `<Console target="SYSTEM_OUT">` |
| `RollingFileAppender`, `File=` | `<RollingFile fileName=...>` + **required** `filePattern` |
| `MaxFileSize=10MB` | `<SizeBasedTriggeringPolicy size="10 MB"/>` |
| `MaxBackupIndex=5` | `<DefaultRolloverStrategy max="5"/>` |
| `layout=PatternLayout`, `ConversionPattern=` | `<PatternLayout pattern=...>` |
| `DB=com.example...DatabaseLogAppender` | `<DatabaseLog>`: the plugin **name**, not the class name |
| `DB.Threshold=WARN` | `<ThresholdFilter level="WARN" .../>` (or `level` on the `AppenderRef`) |
| `DB.TableName=app_log` | `tableName="app_log"` attribute → `@PluginAttribute` |

### Pattern traps

| Token | Log4j 1 | Log4j 2 | Action |
|---|---|---|---|
| `%d{ISO8601}` | `2026-12-01 22:59:53,681` | `2026-12-01T22:59:53,681` (with `T`) | use `%d{DEFAULT}` to keep the old format if anything parses the logs |
| `%X{traceId}` | MDC | ThreadContext map | same syntax, works |
| `%c{1}`, `%t`, `%-5p`, `%m%n` | | | identical |
| exceptions | appended by the appender | appended by `PatternLayout` (`alwaysWriteExceptions=true`) | nothing to do |

## Step 4 - Rewrite the custom appender

The most important change. Log4j 2 has no `AppenderSkeleton`, no JavaBeans setters and no `LoggingEvent`.

| Log4j 1 | Log4j 2 |
|---|---|
| `extends AppenderSkeleton` | `extends AbstractAppender` + `@Plugin(name = "DatabaseLog", category = Core.CATEGORY_NAME, elementType = Appender.ELEMENT_TYPE)` |
| no-arg constructor + `setTableName()` by reflection | `@PluginFactory` static method (or `@PluginBuilderFactory` builder) with `@PluginAttribute("tableName")`, `@PluginElement("Filter")`, `@PluginElement("Layout")` |
| `protected void append(LoggingEvent)` | `public void append(LogEvent)` |
| `requiresLayout()` | gone; layout is optional, passed to the constructor |
| `close()` | `stop(long timeout, TimeUnit unit)`; call `setStopping()` / `setStopped()` |
| `setThreshold()` | `Filter` (from config) |
| `errorHandler.error(msg, e, ErrorCode.WRITE_FAILURE, event)` | `error(msg, event, e)`; if `!ignoreExceptions()` throw `org.apache.logging.log4j.core.appender.AppenderLoggingException` |
| `event.getTimeStamp()` | `event.getTimeMillis()` (or `getInstant()`) |
| `event.getLevel().toString()` | `event.getLevel().name()` |
| `event.getLoggerName()` | `event.getLoggerName()` |
| `event.getThreadName()` | `event.getThreadName()` |
| `event.getRenderedMessage()` | `event.getMessage().getFormattedMessage()` |
| `event.getMDC("traceId")` | `event.getContextData().getValue("traceId")` |
| `event.getThrowableStrRep()` (`String[]`) | `event.getThrown()` (`Throwable`), format it yourself (`StringWriter` + `printStackTrace`) |
| `layout.format(event)` (`String`) | `getLayout().toSerializable(event)` (`Serializable`, a `String` for `PatternLayout`) |

Skeleton:

```java
@Plugin(name = "DatabaseLog", category = Core.CATEGORY_NAME, elementType = Appender.ELEMENT_TYPE, printObject = true)
public final class DatabaseLogAppender extends AbstractAppender {

    private volatile DataSource dataSource;
    private final String insertSql;

    private DatabaseLogAppender(String name, Filter filter, Layout<? extends Serializable> layout,
                                boolean ignoreExceptions, String tableName) {
        super(name, filter, layout, ignoreExceptions, Property.EMPTY_ARRAY);
        this.insertSql = buildInsertSql(validate(tableName));
    }

    @PluginFactory
    public static DatabaseLogAppender createAppender(
            @PluginAttribute("name") @Required String name,
            @PluginAttribute(value = "tableName", defaultString = "app_log") String tableName,
            @PluginAttribute(value = "ignoreExceptions", defaultBoolean = true) boolean ignoreExceptions,
            @PluginElement("Filter") Filter filter,
            @PluginElement("Layout") Layout<? extends Serializable> layout) {
        return new DatabaseLogAppender(name, filter, layout, ignoreExceptions, tableName);
    }

    @Override
    public void append(LogEvent event) {
        // same JDBC insert as before, using the Log4j 2 getters from the table above
    }
}
```

### Appender traps

1. **Plugin discovery.** Log4j 2 finds plugins through `META-INF/org/apache/logging/log4j/core/config/plugins/Log4j2Plugins.dat`,
   generated at compile time by the annotation processor inside `log4j-core`. It runs automatically when
   `log4j-core` is on the compile classpath. If the build sets `-proc:none`, or the processor list is restricted
   (e.g. for Lombok/MapStruct), the file is missing and Log4j prints `Error processing element DatabaseLog: CLASS_NOT_FOUND`.
   Don't fall back to `<Configuration packages="...">`: it is deprecated and slow.
2. **Reconfiguration creates new appender instances.** On every (re)configuration Log4j 2 builds new appenders and
   stops the old ones. With Spring Boot this happens at least once during startup, plus every time
   `monitorInterval` reloads the file. A `DataSource` set on the old instance is lost. Either bind after Boot's logging
   init (`ContextRefreshedEvent` is late enough) **and** rebind on reconfiguration, or keep the `DataSource` in a
   static holder the appender reads.
3. **Events can be mutable.** With async loggers or garbage-free mode, `LogEvent` objects are reused. Fine for a
   synchronous insert; if you ever queue events, call `event.toImmutable()` first.
4. **Exceptions.** With `ignoreExceptions=false` your appender must throw, so the logging call fails. Keep the
   default `true` (same behaviour as the Log4j 1 version: report and continue).
5. **Re-entrancy.** Keep the `ThreadLocal` guard. Log4j 2 has its own recursion detection, but it only warns.

## Step 5 - Rewrite the binder

Log4j 1 API:

```java
LogManager.getRootLogger().getAllAppenders();
LogManager.getCurrentLoggers();
```

Log4j 2 API:

```java
LoggerContext ctx = (LoggerContext) org.apache.logging.log4j.LogManager.getContext(false);
ctx.getConfiguration().getAppenders().values().stream()
        .filter(DatabaseLogAppender.class::isInstance)
        .map(DatabaseLogAppender.class::cast)
        .forEach(a -> a.setDataSource(dataSource));
```

`getConfiguration().getAppenders()` already contains every appender in the file, so walking loggers is no longer
needed. To handle trap 2, also register `ctx.addPropertyChangeListener(...)` for
`LoggerContext.PROPERTY_CONFIG` and rebind when the configuration changes.

## Step 6 - Tests

`LoggingBackendTest` is expected to fail first. Rewrite it:

| Old assertion | New assertion |
|---|---|
| ILoggerFactory is `org.slf4j.impl.Log4jLoggerFactory` | is `org.apache.logging.slf4j.Log4jLoggerFactory` |
| root logger has `CONSOLE`/`FILE`/`DB` (Log4j 1 types) | `ctx.getConfiguration().getAppenders()` has `CONSOLE` (`ConsoleAppender`), `FILE` (`RollingFileAppender`), `DB` (`DatabaseLogAppender`) |
| `com.example.logdemo` level DEBUG | `ctx.getConfiguration().getLoggerConfig("com.example.logdemo").getLevel()` is `DEBUG` |
| Logback absent | add: `org.apache.log4j.Logger` absent (no Log4j 1 left) |

`DatabaseLogAppenderTest` (unit) must build the appender through `createAppender(...)` and `start()` it, and build
events with `Log4jLogEvent.newBuilder()`.

**Every other test must pass unchanged.** `CustomerServiceTest` and `DatabaseLogAppenderIntegrationTest` only
use SLF4J and SQL. If they fail, the migration changed behaviour (threshold, MDC, message format or stack trace),
and that is a bug.

## Check every logging API still arrives

| Source | API | After migration |
|---|---|---|
| our code, Hikari, Flyway | SLF4J | `log4j-slf4j-impl` ✓ |
| Spring | `spring-jcl` | detects Log4j 2 API directly ✓ |
| Hibernate | JBoss Logging | detects Log4j 2 API directly ✓ |
| PostgreSQL driver | JUL | `jul-to-slf4j`: Boot installs `SLF4JBridgeHandler`, then SLF4J → Log4j 2 ✓ |
| libraries calling `org.apache.log4j.*` | Log4j 1 API | need `log4j-1.2-api` (none in this project) |

## Alternative: the bridge-only route (not recommended here)

`log4j-1.2-api` plus `-Dlog4j1.compatibility=true` lets Log4j 2 read `log4j.properties` and even wrap some Log4j 1
appenders. It is a stopgap for libraries you cannot change. Custom `AppenderSkeleton` subclasses rely on
Log4j 1 internals, are only partly supported, and you would still ship Log4j 1-style code. Rewriting the appender
is the real fix, and it is what this branch does.

## Done checklist

- [ ] `mvn dependency:tree` shows no `log4j:log4j`, `slf4j-log4j12`, `reload4j` or Logback
- [ ] no `org.apache.log4j` import left in `src/` (`grep -r "org.apache.log4j" src`)
- [ ] `log4j.properties` deleted, `log4j2-spring.xml` added
- [ ] `LoggingSystem=none` removed from `Application` and Surefire
- [ ] `Log4j2Plugins.dat` present in `target/classes/META-INF/...`
- [ ] all original tests green (only `LoggingBackendTest` and `DatabaseLogAppenderTest` rewritten)
- [ ] CI smoke job green: console, `logs/app.log` and `app_log` rows as before
- [ ] log line format compared with `main` (date format!) if anything parses the logs

## What actually happened

Notes from doing the migration on this codebase, in order:

1. **The dependency swap was clean.** After step 1, `mvn dependency:tree` showed only `log4j-api`, `log4j-core`,
   `log4j-slf4j-impl`, `log4j-jul` (2.17.2) and `jul-to-slf4j`. No library in this project pulled `log4j:log4j`
   transitively, so no `log4j-1.2-api` was needed. Expect this to be different in the real project.
2. **Compile error: wrong package for `AppenderLoggingException`.** It lives in
   `org.apache.logging.log4j.core.appender`, not `org.apache.logging.log4j.core`. That was the only compile error.
3. **The plugin index was generated without any extra configuration.** `Log4j2Plugins.dat` appeared in
   `target/classes/META-INF/...` as soon as `log4j-core` was on the compile classpath.
4. **`LoggingBackendTest` had to become a Spring test.** With `log4j2-spring.xml`, Log4j outside a Spring
   context only has Boot's placeholder configuration, so "is the config loaded with all appenders?" can only be
   checked with Boot running. It also gained `springBootManagesLog4j2` and `log4j1IsNotOnTheClasspath`.
5. **`CustomerServiceTest` and the four existing `DatabaseLogAppenderIntegrationTest` tests passed unchanged**
   (one test method was renamed because its name mentioned `log4j.properties`). Threshold, MDC, message
   formatting and stack traces behave as before.
6. **The reconfiguration trap is real.** A new test reloads the configuration the way `monitorInterval` does.
   It gets a new `DB` appender instance. With the binder's listener removed, the test fails with 0 rows in
   `app_log`; with the listener, it passes.
7. **Output is identical to `main`.** Running the JAR against PostgreSQL gave the same console lines (`%d{DEFAULT}`
   keeps the Log4j 1 date format), the same 66 lines in `logs/app.log` and the same single WARN row in `app_log`.
   There was no StatusLogger noise at startup.

Result: 16 tests (12 original + 4 new), all green on Java 8 and 17, CI smoke job green.

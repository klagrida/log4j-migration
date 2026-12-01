# Logging setup (Log4j 2)

> This branch (`log4j2-migration`) runs on **Log4j 2.17.2**. The Log4j 1 setup it replaced is documented in
> [`docs/logging.md` on `main`](https://github.com/klagrida/log4j-migration/blob/main/docs/logging.md), and the
> step-by-step change in the [migration guide](migration-guide.md).

## Dependencies

```
compile classpath (logging-related only)
├── org.slf4j:slf4j-api:1.7.36                     (managed by Boot)
└── org.springframework.boot:spring-boot-starter-log4j2:2.7.18
    ├── org.apache.logging.log4j:log4j-slf4j-impl:2.17.2   SLF4J → Log4j 2 binding
    │   └── org.apache.logging.log4j:log4j-api:2.17.2
    ├── org.apache.logging.log4j:log4j-core:2.17.2          the implementation (+ plugin annotation processor)
    ├── org.apache.logging.log4j:log4j-jul:2.17.2           java.util.logging → Log4j 2
    └── org.slf4j:jul-to-slf4j:1.7.36
```

Still excluded from every starter: `spring-boot-starter-logging` (Logback).

The Log4j 2 version is managed by Boot's `log4j2.version` property. To pick up a newer 2.x patch without
upgrading Boot:

```xml
<properties>
    <log4j2.version>2.24.3</log4j2.version>
</properties>
```

### Enforcer rule

`maven-enforcer-plugin` fails `mvn verify` if the old stack comes back through a transitive dependency:
`ch.qos.logback:*`, `log4j:log4j`, `org.slf4j:slf4j-log4j12`, `org.slf4j:slf4j-reload4j`,
`ch.qos.reload4j:reload4j`, `org.apache.logging.log4j:log4j-to-slf4j` (that one would route Log4j 2 → SLF4J →
Log4j 2 in a loop).

## Spring Boot integration

No workaround any more. Boot sees `log4j-core` on the classpath and uses `Log4J2LoggingSystem`:

1. On the first logger lookup, Log4j 2 starts with Boot's own `SpringBootConfigurationFactory`, a quiet
   placeholder configuration. You don't get the usual "No Log4j 2 configuration file found" warning.
2. When the Spring `Environment` is ready (`ApplicationEnvironmentPreparedEvent`), Boot finds
   `log4j2-spring.xml` on the classpath and loads it.
3. `logging.level.*` from `application.properties` is applied on top. It works again on this branch.

`log4j2-spring.xml` rather than `log4j2.xml`: with the plain name, Log4j would configure itself from the file at
class-load time and Boot would then configure it a second time. The `-spring` suffix means it is loaded once, by
Boot, and Spring extensions (`<SpringProfile>`, `${spring:...}` lookups) are available.

> Consequence: code that runs **without** a Spring context (plain unit tests, a `main` without Boot) gets Boot's
> placeholder configuration, not `log4j2-spring.xml`. That is why `LoggingBackendTest` is a Spring test on this
> branch.

## `log4j2-spring.xml` explained

```xml
<Configuration status="WARN">
```

`status` is the level of Log4j's **own** internal logger (the StatusLogger). Raise it to `DEBUG` when a plugin is not
found or an attribute is ignored. It prints exactly what Log4j does while reading the file.

```xml
<Properties>
    <Property name="consolePattern">%d{DEFAULT} %-5p [%t] %c{1} [%X{traceId}] - %m%n</Property>
    <Property name="filePattern">%d{DEFAULT} %-5p [%t] %c [%X{traceId}] - %m%n</Property>
</Properties>
```

| Token | Meaning |
|---|---|
| `%d{DEFAULT}` | `2026-12-01 22:59:53,681`, **same output as Log4j 1's `%d{ISO8601}`**. Log4j 2's `%d{ISO8601}` prints `2026-12-01T22:59:53,681`. |
| `%-5p` | level, left-aligned to 5 chars |
| `[%t]` | thread name |
| `%c{1}` / `%c` | last segment / full logger name |
| `[%X{traceId}]` | ThreadContext (MDC) value `traceId`, empty if missing |
| `%m%n` | message + newline; the stack trace is appended by `PatternLayout` (`alwaysWriteExceptions=true`) |

```xml
<Console name="CONSOLE" target="SYSTEM_OUT">
    <PatternLayout pattern="${consolePattern}"/>
</Console>
```

```xml
<RollingFile name="FILE" fileName="logs/app.log" filePattern="logs/app.log.%i">
    <PatternLayout pattern="${filePattern}"/>
    <Policies>
        <SizeBasedTriggeringPolicy size="10 MB"/>
    </Policies>
    <DefaultRolloverStrategy max="5"/>
</RollingFile>
```

Size-based rolling, as before: `app.log` → `app.log.1` … `app.log.5`. Unlike Log4j 1, `filePattern` is mandatory;
`%i` is the backup index.

```xml
<DatabaseLog name="DB" tableName="app_log">
    <ThresholdFilter level="WARN" onMatch="ACCEPT" onMismatch="DENY"/>
</DatabaseLog>
```

The custom appender. `DatabaseLog` is the **plugin name** from `@Plugin(name = "DatabaseLog")`, not a class name.
`name` and `tableName` are passed to the `@PluginFactory` method; the nested `ThresholdFilter` arrives through
`@PluginElement("Filter")`. This replaces Log4j 1's `Threshold=WARN`.

```xml
<Loggers>
    <Logger name="com.example.logdemo" level="DEBUG"/>
    ...
    <Root level="INFO">
        <AppenderRef ref="CONSOLE"/>
        <AppenderRef ref="FILE"/>
        <AppenderRef ref="DB"/>
    </Root>
</Loggers>
```

Same levels as before. Appenders hang off the root; additivity is on by default, as in Log4j 1.

### Which events end up where

Unchanged from `main`:

| Event | CONSOLE | FILE | DB |
|---|:-:|:-:|:-:|
| `com.example.logdemo` DEBUG | ✓ | ✓ | - |
| `com.example.logdemo` INFO | ✓ | ✓ | - |
| any WARN/ERROR after context refresh | ✓ | ✓ | ✓ |
| any WARN/ERROR during startup (before bind) | ✓ | ✓ | dropped |
| `org.hibernate` INFO | - | - | - |

## MDC / ThreadContext

Code still uses `org.slf4j.MDC`. With `log4j-slf4j-impl`, SLF4J's MDC delegates to Log4j 2's `ThreadContext`:

- `PatternLayout` reads it with `%X{traceId}` (same syntax as before).
- The custom appender reads it with `event.getContextData().getValue("traceId")` (was `event.getMDC("traceId")`).

## Who logs through what

| Source | API | Reaches Log4j 2 through |
|---|---|---|
| our code, HikariCP, Flyway | SLF4J | `log4j-slf4j-impl` |
| Spring Framework / Boot | `spring-jcl` | detects `log4j-api` and uses it directly |
| Hibernate | JBoss Logging | detects `log4j-api` and uses it directly |
| PostgreSQL JDBC driver | `java.util.logging` | `jul-to-slf4j`: Boot installs `SLF4JBridgeHandler`, then SLF4J → Log4j 2 |

## The custom appender in short

See the [class reference](classes.md#loggingdatabaselogappender) for details.

| Log4j 2 API | Our implementation |
|---|---|
| `@Plugin(name = "DatabaseLog", category = "Core", elementType = "appender")` | registers `<DatabaseLog>` |
| `@PluginFactory createAppender(name, tableName, ignoreExceptions, filter, layout)` | validates the table name, builds the appender |
| `extends AbstractAppender` | inherits filter, layout, lifecycle (`start`/`stop`), error handler |
| `public void append(LogEvent)` | one JDBC insert |
| `stop(timeout, unit)` | forgets the `DataSource` |
| `error(msg, event, e)` + `ignoreExceptions()` | reports SQL failures; throws `AppenderLoggingException` only if `ignoreExceptions=false` |

Log4j discovers the plugin through
`target/classes/META-INF/org/apache/logging/log4j/core/config/plugins/Log4j2Plugins.dat`, generated at compile
time by the `PluginProcessor` annotation processor in `log4j-core`. If that file is missing (annotation processing
disabled), Log4j reports `Error processing element DatabaseLog` and the DB appender silently does not exist.

## Reconfiguration

Log4j 2 builds **new appender instances** each time it reconfigures (a file change with `monitorInterval`, JMX,
`LoggerContext.setConfiguration(...)`). `DatabaseLogAppenderBinder` registers a `PropertyChangeListener` on the
`LoggerContext` and hands the `DataSource` to the new `DatabaseLogAppender` as well. Without it, database logging
would stop silently after the first reload. `DatabaseLogAppenderIntegrationTest.keepsWritingAfterLog4jReconfiguration`
covers this.

To reload the config file automatically, add `monitorInterval="30"` (seconds) to `<Configuration>`. The binder
already handles it.

## Declaring the DB appender: config file or code?

Declaring `DatabaseLog` in `log4j2-spring.xml` is **not required**: Log4j 2 also accepts appenders added from
Java code. This project keeps it in the config file on purpose. The three options:

### 1. In the config file (what this project does)

```xml
<DatabaseLog name="DB" tableName="app_log">
    <ThresholdFilter level="WARN" onMatch="ACCEPT" onMismatch="DENY"/>
</DatabaseLog>
...
<Root level="INFO">
    <AppenderRef ref="DB"/>
</Root>
```

| Pros | Cons |
|---|---|
| All logging setup is in one file: ops can see the DB appender, change its threshold, or turn it off without a code change | Log4j creates the appender **before** Spring exists, so it needs `DatabaseLogAppenderBinder` to receive the `DataSource` later |
| Same levels, filters and reload behaviour as `CONSOLE` and `FILE` | Events logged before the bind are dropped |
| Covered by `log4j2SpringXmlIsLoadedWithAllAppenders` | |

### 2. Added from code (a Spring bean)

```java
@Bean
ApplicationRunner registerDbAppender(DataSource dataSource) {
    return args -> {
        LoggerContext ctx = (LoggerContext) LogManager.getContext(false);
        DatabaseLogAppender appender = DatabaseLogAppender.createAppender("DB", "app_log", true,
                ThresholdFilter.createFilter(Level.WARN, Filter.Result.ACCEPT, Filter.Result.DENY), null);
        appender.setDataSource(dataSource);
        appender.start();
        ctx.getConfiguration().addAppender(appender);
        ctx.getConfiguration().getRootLogger().addAppender(appender, null, null);
        ctx.updateLoggers();
    };
}
```

| Pros | Cons |
|---|---|
| The appender gets its `DataSource` immediately: no binder class | **Every later reconfiguration throws it away.** `monitorInterval` reloads, JMX and `LoggerContext.reconfigure()` build a new `Configuration` from the file, and appenders added in code are not in it (the same happens if you register it before Boot has loaded `log4j2-spring.xml`). You would have to rebuild and re-add the whole appender, which is the same trap the binder handles, only worse |
| | Logging setup is split between XML and Java; the file no longer tells the full story |
| | Nothing in the config shows that database logging exists |

### 3. Log4j 2's built-in `<JDBC>` appender

Log4j 2 ships a `JdbcAppender` (`<JDBC>`) that maps event fields to columns in XML (`<Column name="level"
pattern="%level"/>`, `<Column name="trace_id" pattern="%X{traceId}"/>` ...). It could replace the custom class,
but it gets connections from `<DataSource jndiName=...>` or a static `<ConnectionFactory class=... method=...>`,
so reaching Spring's pool still needs a static holder. This project keeps a custom appender because the real
project has one, and rewriting an `AppenderSkeleton` is the part of the migration worth practising.

### Recommendation

Keep it in the config file. The only extra work is the binder, and its tricky part (rebinding after a
reconfiguration) is already handled and tested by `keepsWritingAfterLog4jReconfiguration`.

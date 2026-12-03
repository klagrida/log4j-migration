# Logging setup (Log4j 2)

> This branch (`boot4-upgrade`) runs on **Log4j 2.26.1** with Spring Boot 4.2 and SLF4J 2. Earlier states:
> Boot 2.7 + Log4j 2.17 on [`log4j2-migration`](https://github.com/klagrida/log4j-migration/blob/log4j2-migration/docs/logging.md),
> Log4j 1 on [`main`](https://github.com/klagrida/log4j-migration/blob/main/docs/logging.md). See the
> [migration guide](migration-guide.md) and the [Boot 4 upgrade guide](boot4-upgrade.md).

## Dependencies

```
compile classpath (logging-related only)
├── org.slf4j:slf4j-api:2.0.20                     (managed by Boot)
└── org.springframework.boot:spring-boot-starter-log4j2:4.2.0
    ├── org.apache.logging.log4j:log4j-slf4j2-impl:2.26.1  SLF4J 2 → Log4j 2 provider
    │   └── org.apache.logging.log4j:log4j-api:2.26.1
    ├── org.apache.logging.log4j:log4j-core:2.26.1          the implementation (+ plugin annotation processor)
    └── org.apache.logging.log4j:log4j-jul:2.26.1           java.util.logging → Log4j 2
```

Still excluded from every starter: `spring-boot-starter-logging` (Logback).

The Log4j 2 version is managed by Boot's `log4j2.version` property (2.26.1 with Boot 4.2.0). Override it there to
pick up a newer 2.x patch without upgrading Boot.

### Enforcer rules

`maven-enforcer-plugin` runs three rules at `validate`:

| Rule | Looks at | Fails when |
|---|---|---|
| `banDuplicatePomDependencyVersions` | this `pom.xml` only | the same dependency is declared twice (Maven alone only warns and keeps one) |
| `bannedDependencies` | whole tree | a banned jar or version is on the classpath (list below) |
| `dependencyConvergence` (limited to `org.slf4j`, `org.apache.logging.log4j`) | whole tree | two paths resolve the same logging artifact to different versions |

`org.slf4j:slf4j-api:[,2.0.0)` is banned: an SLF4J **1.x** API does not see `log4j-slf4j2-impl`, prints
`Failed to load class "org.slf4j.impl.StaticLoggerBinder"` and logs nothing. That happens when a version is
pinned (`<slf4j.version>1.7.x`, an explicit `<version>`, another BOM); transitive 1.7 versions are already
overridden by Boot's dependency management.

`bannedDependencies` also fails if the old stack comes back through a transitive dependency:
`ch.qos.logback:*`, `log4j:log4j`, `org.slf4j:slf4j-log4j12`, `org.slf4j:slf4j-reload4j`,
`ch.qos.reload4j:reload4j`, `org.apache.logging.log4j:log4j-to-slf4j` (that one would route Log4j 2 → SLF4J →
Log4j 2 in a loop), and `org.apache.logging.log4j:log4j-slf4j-impl` (the SLF4J **1** binding: SLF4J 2 ignores it and
falls back to a no-op logger).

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
<DatabaseLog name="DB" idKey="traceId"/>
```

The custom appender. `DatabaseLog` is the **plugin name** from `@Plugin(name = "DatabaseLog")`, not a class name.
`name` and `idKey` are passed to the `@PluginFactory` method (`@PluginAttribute("idKey")`); this replaces Log4j 1's
`log4j.appender.DB.IdKey=traceId` → `setIdKey(...)`. No filter: the appender itself ignores events without an id.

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
| any event (at an enabled level) **with** MDC `traceId` | ✓ | ✓ | ✓ |
| any event **without** MDC `traceId` (e.g. Spring startup) | ✓ | ✓ | - |
| an event with `traceId` before Spring has started | ✓ | ✓ | - (no `DataSource` yet) |
| `org.hibernate` INFO | - | - | - (level disabled) |

## MDC / ThreadContext

Code still uses `org.slf4j.MDC`. With `log4j-slf4j2-impl`, SLF4J's MDC delegates to Log4j 2's `ThreadContext`:

- `PatternLayout` reads it with `%X{traceId}` (same syntax as before).
- The custom appender reads it with `event.getContextData().getValue("traceId")` (was `event.getMDC("traceId")`).

## Who logs through what

| Source | API | Reaches Log4j 2 through |
|---|---|---|
| our code, HikariCP, Flyway | SLF4J 2 | `log4j-slf4j2-impl` |
| Spring Framework / Boot | `commons-logging` 1.4 (Spring 7 dropped `spring-jcl`) | detects `log4j-api` and uses it directly |
| Hibernate | JBoss Logging | detects `log4j-api` and uses it directly |
| PostgreSQL JDBC driver | `java.util.logging` | `log4j-jul`: Boot installs `Log4jBridgeHandler` |

## The custom appender in short

See the [class reference](classes.md#loggingdatabaselogappender-changed) for details.

| Log4j 2 API | Our implementation |
|---|---|
| `@Plugin(name = "DatabaseLog", category = "Core", elementType = "appender")` | registers `<DatabaseLog>` |
| `@PluginFactory createAppender(name, idKey)` | builds the appender from the XML attributes |
| `extends AbstractAppender` | inherits name, lifecycle (`start`/`stop`), error handler |
| `public void append(LogEvent)` | no id → return; otherwise one JDBC insert |
| `error(msg, event, e)` | reports SQL failures without throwing |

Log4j discovers the plugin through
`target/classes/META-INF/org/apache/logging/log4j/core/config/plugins/Log4j2Plugins.dat`, generated at compile
time by the `PluginProcessor` annotation processor in `log4j-core`. If that file is missing (annotation processing
disabled, or **JDK 23+**, which no longer runs processors found on the classpath), Log4j reports
`Error processing element DatabaseLog: CLASS_NOT_FOUND` and the DB appender silently does not exist. On this branch the
processor is therefore declared explicitly in `maven-compiler-plugin` (`annotationProcessorPaths` +
`annotationProcessors`), see [trap 3 of the Boot 4 upgrade](boot4-upgrade.md#3-jdk-23-skips-the-log4j-plugin-processor).

## Reconfiguration

Log4j 2 builds **new appender instances** each time it reconfigures (a file change with `monitorInterval`, JMX,
`LoggerContext.setConfiguration(...)`). The `DataSource` is a **static** field of `DatabaseLogAppender`, so the new
instance can insert right away; nothing else is needed. `DatabaseLogAppenderIntegrationTest.keepsWritingAfterLog4jReconfiguration`
covers this.

## Declaring the DB appender: config file or code?

Declaring `DatabaseLog` in `log4j2-spring.xml` is **not required**: Log4j 2 also accepts appenders added from Java
code (`ctx.getConfiguration().addAppender(...)`). This project keeps it in the config file:

| | In `log4j2-spring.xml` (this project) | Added from code |
|---|---|---|
| Visibility | all appenders in one file; ops can turn it off without a code change | logging setup split between XML and Java |
| Reconfiguration | recreated from the file on every reload | **lost** on every reload (`monitorInterval`, JMX): the new configuration is built from the file only |
| Migration | 1:1 translation of `log4j.appender.DB=...` | registration code to write and maintain |

Log4j 2 also ships a `<JDBC>` appender, but it has no "insert only if the MDC id is set" rule and needs a static
connection factory or JNDI to reach Spring's pool, so the custom appender stays.

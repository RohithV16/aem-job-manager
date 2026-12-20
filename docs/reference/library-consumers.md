---
title: "Library consumers"
description: "How another bundle depends on aem-job-manager.core from Maven Central and uses the exported PhaseLog API."
category: "Reference"
order: 2
---
# Library consumers

How another bundle depends on `io.github.rohithv16:aem-job-manager.core` and uses its exported `api`
package, instead of copying a DTO, a resource type or the phase-log format.

The artifact is an OSGi bundle (`Bundle-SymbolicName: io.github.rohithv16.aem-job-manager.core`) that
AEM supplies at runtime once the add-on is installed. You compile against it; you do not bundle it.

## Exported packages

`core/pom.xml` declares exactly six packages in bnd's `Export-Package`:

```
Export-Package: io.github.rohithv16.aem.jobmanager.api,
                io.github.rohithv16.aem.jobmanager.audit,
                io.github.rohithv16.aem.jobmanager.config,
                io.github.rohithv16.aem.jobmanager.model,
                io.github.rohithv16.aem.jobmanager.security,
                io.github.rohithv16.aem.jobmanager.service
```

All six carry a package version derived from the bundle version and bnd-generated `uses:`
constraints (on `model` and `org.osgi.framework` where applicable).

| Package | Classes | What it holds |
| --- | --- | --- |
| `…jobmanager.api` | 2 | `PhaseLog` (the progress-log contract) and `ApiResources` (the resource-type constants) |
| `…jobmanager.model` | 1 | `JobDtos` — every nested record the API serializes |
| `…jobmanager.audit` | 11 | `AuditService`, its append-only JCR store, retention, sinks and supporting records |
| `…jobmanager.config` | 4 | `InstanceId`, `JobManagerConfig` (the OSGi configuration interface), `JobManagerSettings`, `AemRepositoryPaths` |
| `…jobmanager.security` | 5 | `Identity`, `Role`, `RoleResolver`, `ElevationService`, `TopicPolicy` |
| `…jobmanager.service` | 55 | Service interfaces and implementations (job query, control, queue health, metrics, readiness, quarantine, ...) |

## Supported API, and exported-but-not-supported

Being on `Export-Package` makes a package visible to the resolver; it does not make every class a
supported dependency.

**Supported — documented, and changes here are contract changes:**

* `io.github.rohithv16.aem.jobmanager.api.PhaseLog` — `line(int, String)`, `parse(String)`,
  `isPhaseLine(String)` and the `PhaseLog.Parsed` record. The format, accepted separators,
  card-status derivation and consumer caveats are in
  [phase-log-format.md](../architecture/phase-log-format.md).
* `io.github.rohithv16.aem.jobmanager.api.ApiResources` — `META`, `STATS`, `AUDIT`, `HEALTH`,
  `ACTION`, `ELEVATION`, `QUARANTINE`, `METRICS`, `QUEUE`, `DIAGNOSTICS`, `EXPLAIN`,
  `ATTESTATION`, `VIEWS`, `TRIGGER`. Use these constants to address an endpoint by resource type.

**Exported, but internal — no compatibility promise:**

`audit`, `config`, `security`, `service` and `model` are exported because the bundle's own model
classes and OSGi service registrations refer to them, and a sibling bundle may want to inject a
service interface. Treat a method on `JobQueryService` or a field on `JobDtos.Topic` as an
implementation detail: it may change in a patch release. If you need one as a public contract, record
it here and in `CHANGELOG.md` first.

**Not exported — invisible at compile time:** `…jobmanager.util`,
`…jobmanager.relay`, `…jobmanager.api.model`, `…jobmanager.api.servlet`,
`…jobmanager.api.support`, `…jobmanager.api.service`. Reach behavior through the HTTP API
([api.md](./api.md)) or the exported service interfaces registered in OSGi.

## Depending on it

Maven Central carries the artifact. Add the core module to your `pom.xml` with `provided` scope:

```xml
<dependency>
  <groupId>io.github.rohithv16</groupId>
  <artifactId>aem-job-manager.core</artifactId>
  <version>1.1.0</version>
  <scope>provided</scope>
</dependency>
```

The parent POM (`io.github.rohithv16:aem-job-manager`) resolves transitively, and no extra
`<repositories>` entry is required because Maven Central is the default. The installable `all`
package is the deployment dependency (see the root README).

`provided` is not a style choice. The bundle is installed into AEM by the add-on package; if you
`compile`-scope it, your bundle embeds or re-exports a second copy of the same packages and the
resolver wires your class against your copy while AEM wires its servlets against its own — two
`PhaseLog` classes, one of which never sees the other's changes. `provided` also keeps the jar out of
your content package.

bnd generates the import from the package version (no `Import-Package` is written by hand in your
bundle): a 1.0.x package yields `io.github.rohithv16.aem.jobmanager.api;version="[1.0,2)"`, and a
1.1.x package yields `[1.1,2)`. Either range accepts later 1.x releases but not 2.0. If you override
the default consumer policy for your own bundle, keep an explicit compatible range instead of an
unbounded import.

## Worked example: a JobExecutor with phase lines

New job code should implement Sling's `JobExecutor`: its `process(Job, JobExecutionContext)` receives
the execution context that owns progress and log calls. `PhaseLog.line` produces the string
`JobExecutionContext.log` must receive. A producer does not need to parse its own line — write it and
let the console parse it:

```java
import io.github.rohithv16.aem.jobmanager.api.PhaseLog;
import org.apache.sling.event.jobs.Job;
import org.apache.sling.event.jobs.consumer.JobExecutionResult;
import org.apache.sling.event.jobs.consumer.JobExecutionContext;
import org.apache.sling.event.jobs.consumer.JobExecutor;
import org.osgi.service.component.annotations.Component;

@Component(
    service = JobExecutor.class,
    property = JobExecutor.PROPERTY_TOPICS + "=com/acme/import")
public final class ImportExecutor implements JobExecutor {

    @Override
    public JobExecutionResult process(Job job, JobExecutionContext context) {
        context.initProgress(2, 0);
        context.log(PhaseLog.line(1, "PROCESSING — loading 42 records\r\ninto the delta"));
        context.incrementProgressCount(1);
        context.log(PhaseLog.line(2, "FINALIZING — refreshing indexes"));
        context.incrementProgressCount(1);
        return context.result().message("Imported 42 records").succeeded();
    }
}
```

A consumer that already has a raw progress log line (for example, when rendering a log export) can
parse it with the same implementation the console uses:

```java
String rawLine = "Phase 2 - loading the delta";
PhaseLog.parse(rawLine).ifPresent(parsed ->
        System.out.println(parsed.number() + ": " + parsed.text()));
```

Facts that code depends on, verified in `PhaseLogTest`:

* `line(number, text)` throws `IllegalArgumentException` for `number < 1`, folds `\r\n`, `\r` and
  `\n` into single spaces, and returns `Phase <n>` with no separator when the text is empty.
* `parse` returns `Optional.empty()` for a non-matching line, a `Phase 0` line and a ten-digit number
  — not an exception.
* `Parsed.line()` is the trimmed input; `Parsed.text()` is the detail after the separator. Unlike
  `line(number, text)`, `parse` does not fold internal newlines.

## AEM 6.5 uber-jar compatibility

`JobExecutionContext.log(String, Object...)` is present in **Sling Event 4.x** but absent from the
**AEM 6.5 uber-jar** (`com.adobe.aem:uber-jar:6.5.x`), which only exposes `initProgress`,
`incrementProgressCount`, `isStopped` and `result`. A bundle that compiles against the uber-jar can
either compile against the Sling Event API (`org.apache.sling:org.apache.sling.event`, `provided`)
or reach the method reflectively:

```java
private static final Method LOG = findLog();   // JobExecutionContext.class.getMethod("log", String.class, Object[].class)

static void write(JobExecutionContext context, String line) {
    if (LOG == null) {
        return;                       // an older job API: the job still runs, without a job log
    }
    try {
        LOG.invoke(context, line, new Object[0]);
    } catch (ReflectiveOperationException | RuntimeException ignored) {
        // a job log is diagnostic; never fail the job it describes
    }
}
```

Whichever route you take, keep the fallback: on an instance without the method the job must still run.

## OSGi facts

What `core/pom.xml` configures:

| Setting | Value | Effect |
| --- | --- | --- |
| `Bundle-SymbolicName` | `io.github.rohithv16.aem-job-manager.core` | BSN differs from the Maven artifactId (`aem-job-manager.core`) — match on the BSN in the Felix console |
| `Export-Package` | the six packages above | No wildcard: a new package is unexported until listed |
| `Import-Package` | computed by bnd from package versions | Do not hand-edit `core/pom.xml` to add it; your own bundle's policy is separate |
| `aem-sdk-api` | `2026.3.25194.20260330T181734Z-260300`, `provided` | Your bundle needs the same SDK on its classpath |

The manifest also declares OSGi service capabilities (`Provide-Capability`, `Require-Capability`) for
the SCR-registered services and their collaborators. Build-time details (`-noextraheaders`,
`-snapshot`, the model scanner plugin and source/javadoc plugins) live in `core/pom.xml` and the
[extending reference](../contributing/extending/reference.md).

## Compatibility matrix

| Dimension | Supported | Notes |
| --- | --- | --- |
| Library version | `1.x` | Import ranges follow the package version (`1.0.x` → `[1.0,2)`, `1.1.x` → `[1.1,2)`); 2.0 is a breaking change |
| Runtime | AEM as a Cloud Service, SDK `2026.3.25194.20260330T181734Z-260300` | Author tier; the console is an author-side tool |
| Java | Build toolchain 21+ (25 accepted), bytecode 21 | `maven.compiler.release` is 21 |
| OSGi | R7 bundle (`Bundle-ManifestVersion: 2`) | Installed by the `all` package, not by Maven |
| Maven Central | `1.x` published | `core`, `all` and the parent POM; `1.0.2` is the latest verified Central release and `1.1.0` is tagged — see [release.md](../contributing/release.md) |
| AEM 6.5 / AMS | not a target | Only the phase-log class has an explicit 6.5 story |

## Rules for a consumer

* **Depend with `provided`, never `compile`.** Two copies of `PhaseLog` in one resolver produce "the
  console only shows the first stage".
* **Use `PhaseLog`, do not re-implement the grammar.** The parser is bounded so a long log line cannot
  backtrack inside a request.
* **Address endpoints by `ApiResources` constants, not string literals.**
* **Reach services through OSGi, not through implementation classes.**
* **Do not read the audit or job DTOs as a stability contract.** Parse defensively if you must.
* **Keep your own bundle's `Import-Package` policy explicit.** Let bnd derive the range from the
  package version, or pin a compatible range such as `[1.1,2)` so a 2.0 fails at resolve time
  instead of being silently accepted.

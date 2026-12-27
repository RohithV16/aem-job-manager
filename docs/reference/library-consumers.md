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

All six carry a package version derived from the bundle version; most also have bnd-generated
`uses:` constraints on referenced packages (`model`, Sling Event/API packages, etc.). `api` and
`model` have no `uses:` clause.

| Package | Classes | What it holds |
| --- | --- | --- |
| `…jobmanager.api` | 2 | `PhaseLog` (the progress-log contract) and `ApiResources` (the resource-type constants) |
| `…jobmanager.model` | 1 | `JobDtos` — every nested record the API serializes |
| `…jobmanager.audit` | 13 | Audit service contracts, retention scheduler/executor and schedule/status records, sink service and supporting records |
| `…jobmanager.config` | 4 | `InstanceId`, `JobManagerConfig` (the OSGi configuration interface), `JobManagerSettings`, `AemRepositoryPaths` |
| `…jobmanager.security` | 5 | `Identity`, `Role`, `RoleResolver`, `ElevationService`, `TopicPolicy` |
| `…jobmanager.service` | 20 | Service interfaces and shared value types (job query, control, queue health, readiness, quarantine, ...) |

## Supported API, and exported-but-not-supported

Being on `Export-Package` makes a package visible to the resolver; it does not make every class a
supported dependency.

**Supported — documented, and changes here are contract changes:**

* `io.github.rohithv16.aem.jobmanager.api.PhaseLog` — `line(int, String)`, `parse(String)`,
  `isPhaseLine(String)` (shorthand for `parse(line).isPresent()`) and the `PhaseLog.Parsed` record.
  The format, accepted separators, card-status derivation and consumer caveats are in
  [phase-log-format.md](../architecture/phase-log-format.md).
* `io.github.rohithv16.aem.jobmanager.api.ApiResources` — `META`, `STATS`, `AUDIT`, `HEALTH`,
  `ACTION`, `ELEVATION`, `QUARANTINE`, `QUEUE`, `DIAGNOSTICS`, `EXPLAIN`, `ATTESTATION`, `VIEWS`,
  `TRIGGER`, `LIST`, `DETAIL`. These are Sling resource types (not URL paths) with prefix
  `aem-job-manager/components/api/<name>` under `/apps/aem-job-manager/content/dashboard/jcr:content/api`.

**Exported, but internal — no compatibility promise:**

`audit`, `config`, `security`, `service` and `model` are exported because the bundle's own model
classes and OSGi service registrations refer to them, and a sibling bundle may want to inject a
service interface. Treat a method on `JobQueryService` or a field on `JobDtos.Topic` as an
implementation detail: it may change in a patch release. If you need one as a public contract, record
it here and in `CHANGELOG.md` first.

**Not exported — hidden from the OSGi resolver (do not compile against them even though javac can
see the jar's classes):** `…jobmanager.util`,
`…jobmanager.relay`, `…jobmanager.api.model`, `…jobmanager.api.servlet`,
`…jobmanager.api.support`, `…jobmanager.api.service`, `…jobmanager.api.service.impl`,
`…jobmanager.audit.impl` and `…jobmanager.service.impl`. Reach behavior through the HTTP API
([api.md](./api.md)) or the exported service interfaces registered in OSGi.

## Depending on it

Maven Central carries the artifact. You can browse it on
[Maven Central](https://central.sonatype.com/artifact/io.github.rohithv16/aem-job-manager.core),
the direct [repo1.maven.org directory](https://repo1.maven.org/maven2/io/github/rohithv16/aem-job-manager.core/),
or the [Maven Repository](https://mvnrepository.com/artifact/io.github.rohithv16/aem-job-manager.core)
mirror (which can lag Maven Central by up to 24 hours).
Add the core module to your `pom.xml` with `provided` scope:

```xml
<dependency>
  <groupId>io.github.rohithv16</groupId>
  <artifactId>aem-job-manager.core</artifactId>
  <version>1.1.7</version>
  <scope>provided</scope>
</dependency>
```

Maven Central and GitHub Releases are published independently and can be at different versions:
GitHub Releases can be ahead while Maven Central waits for a release run with `maven_central`
selected (which auto-publishes and waits until the upload is live). The snippet above is pinned to
the latest Maven Central release at the time of writing, while the compatibility matrix below
records the current tagged GitHub release. Check Maven Central metadata before pinning a newer tag.

Maven resolves the parent POM (`io.github.rohithv16:aem-job-manager`) from Central automatically when
reading the core POM, and no extra `<repositories>` entry is required because Maven Central is the
default. The installable `all` package is the deployment artifact: if you consume it rather than the
GitHub release zip, declare `io.github.rohithv16:aem-job-manager.all` with `<type>zip</type>` in
your project's `all/pom.xml` (or inherit it from your parent POM), add a FileVault `<embedded>`
entry targeting an `install` folder, and add the matching `<filter root>` in `filter.xml` as
described in [install.md — Embed in your AEM project](../getting-started/install.md#embed-in-your-aem-project).

`provided` is not a style choice. The bundle is installed into AEM by the add-on package; `provided`
prevents transitive propagation and accidental packaging into your own bundle/package while the
installed add-on supplies the runtime classes. If you `compile`-scope it and your bundle embeds or
re-exports a second copy of the same packages, the resolver can wire your class against your copy
while AEM wires its servlets against its own — two `PhaseLog` classes, one of which never sees the
other's changes.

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

Facts that code depends on (from `PhaseLog` and `PhaseLogTest`):

* `line(number, text)` throws `IllegalArgumentException` for `number < 1`, folds `\r\n`, `\r` and
  `\n` into single spaces, and returns `Phase <n>` with no separator when the text is `null`, empty,
  or blank. For example, `PhaseLog.line(1, "PROCESSING — loading 42 records\r\ninto the delta")`
  returns `"Phase 1: PROCESSING — loading 42 records into the delta"`.
* `parse` returns `Optional.empty()` for a non-matching line, a `Phase 0` line and a ten-digit number
  — not an exception.
* `Parsed.line()` is the trimmed input; `Parsed.text()` is the detail after the separator. `parse`
  does not accept or fold internal newlines: a phase line containing an embedded newline is treated
  as non-matching (`Optional.empty()`).

## OSGi facts

What the bundle manifest and build configure:

| Setting | Value | Effect |
| --- | --- | --- |
| `Bundle-SymbolicName` | `io.github.rohithv16.aem-job-manager.core` | BSN differs from the Maven artifactId (`aem-job-manager.core`) — match on the BSN in the Felix console |
| `Export-Package` | the six packages above | No wildcard: a new package is unexported until listed |
| `Import-Package` | computed by bnd from bytecode references and compile-dependency exports (e.g., `aem-sdk-api`) | Do not hand-edit `core/pom.xml` to add it; your own bundle's policy is separate |
| `aem-sdk-api` | `2026.3.25194.20260330T181734Z-260300`, `provided` | Version and scope are set in the root `pom.xml`; `core/pom.xml` declares the dependency. Your bundle needs a compatible AEM SDK (or Sling Event API) on its classpath to compile against `JobExecutor` / `JobExecutionContext` |

The manifest also declares OSGi service capabilities (`Provide-Capability`, `Require-Capability`) for
the SCR-registered services and their collaborators. Build-time details (`-noextraheaders`,
`-snapshot`, the model scanner plugin and source/javadoc plugins) live in `core/pom.xml` and the
[extending reference](../contributing/extending/reference.md).

## Compatibility matrix

| Dimension | Supported | Notes |
| --- | --- | --- |
| Library version | `1.x` | Import ranges follow the package version (`1.0.x` → `[1.0,2)`, `1.1.x` → `[1.1,2)`); 2.0 is a breaking change |
| Runtime | AEM as a Cloud Service, or AEM SDK `2026.10+` (local/verification target) | Author tier; the console is an author-side tool. The `aem-sdk-api` 2026.3 artifact is the compile dependency, kept older so bnd package ranges resolve on newer runtimes |
| Java | Build toolchain 21+ (25 accepted), bytecode 21 by default | `maven.compiler.release` is 21; `-Pjava25` emits Java 25 bytecode |
| OSGi | `Bundle-ManifestVersion: 2`; imports `org.osgi.framework` `[1.10,2)` and requires DS 1.5 (OSGi R8-era) | Installed by the `all` package, not by Maven |
| Maven Central | `1.x` published | `core`, `all` and the parent POM; `1.1.7` is the latest Maven Central release and `1.1.7` is the current tagged release — Maven Central can lag GitHub Releases; see [release.md](../contributing/release.md) |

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

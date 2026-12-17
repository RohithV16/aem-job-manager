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

Verified against the built manifest (`core/target/classes/META-INF/MANIFEST.MF`), all six at
`version="1.0.0"` in the current `1.0.3-SNAPSHOT` build, with `uses:` constraints on `model` and
`org.osgi.framework` where applicable.

| Package | Classes | What it holds |
| --- | --- | --- |
| `…jobmanager.api` | 2 | `PhaseLog` (the progress-log contract) and `ApiResources` (the resource-type constants) |
| `…jobmanager.model` | 1 | `JobDtos` — every nested record the API serialises |
| `…jobmanager.audit` | 10 | `AuditService`, its append-only JCR store, retention and the `LoggerAuditSink` |
| `…jobmanager.config` | 3 | `InstanceId`, `JobManagerConfig` (the OSGi configuration interface), `JobManagerSettings` |
| `…jobmanager.security` | 4 | `Identity`, `Role`, `RoleResolver`, `ElevationService` |
| `…jobmanager.service` | 53 | The service interfaces and their implementations (job query, control, queue health, metrics, readiness, quarantine, scheduled jobs, vendor registry, deployment profile, ...) |

## Supported API, and exported-but-not-supported

Being on the `Export-Package` list makes a package *visible to the resolver*. It does not make every
class in it a supported dependency of yours. Be honest with yourself about the difference:

**Supported — documented, and changes here are contract changes:**

* `io.github.rohithv16.aem.jobmanager.api.PhaseLog` — `line(int, String)`, `parse(String)`,
  `isPhaseLine(String)`, and the `PhaseLog.Parsed` record. The format, the accepted separators, the
  card-status derivation and the consumer caveats (the `JobExecutionContext.log` API generation
  difference) are documented in [phase-log-format.md](../architecture/phase-log-format.md) — read that, not this
  table.
* `io.github.rohithv16.aem.jobmanager.api.ApiResources` — `META`, `STATS`, `AUDIT`, `HEALTH`,
  `ACTION`, `ELEVATION`, `QUARANTINE`, `SCHEDULED`, `METRICS`, `QUEUE`, `DIAGNOSTICS`,
  `EXPLAIN`, `ATTESTATION`. Use these constants if you need to address an
  endpoint by resource type; they are the same strings the servlets and models are bound to.

**Exported, but internal — no compatibility promise:**

`audit`, `config`, `security`, `service` and `model` are exported because the bundle's own model
classes and OSGi service registrations refer to them, and because a sibling bundle may legitimately
want to inject one of the service interfaces. Nothing in the repository states a support guarantee for
them, and the bnd baseline plugin is configured with `<failOnMissing>false</failOnMissing>`, so with no
released predecessor resolvable it enforces nothing. Treat a method on `JobQueryService` or a field on
`JobDtos.Topic` as an implementation detail: it may change in a patch release. If you need one of them
as a public contract, that is a decision to record here and in `CHANGELOG.md` first.

**Not exported — invisible to you at compile time:**

```
…jobmanager.util            io.github.rohithv16.aem.jobmanager.util
…jobmanager.relay
…jobmanager.api.model       (Private-Package in the manifest)
…jobmanager.api.servlet
…jobmanager.api.support
…jobmanager.api.service
```

`JobMapper`, `CursorCodec`, `FailureFingerprint`, every exporter and every servlet live there. You
cannot compile against them, and you should not need to: reach behaviour through the HTTP API
([api.md](./api.md)) or through the exported service interfaces registered in OSGi.

## Depending on it

The supported release is consumed from Maven Central. To compile another OSGi bundle against the
exported API, add the core module to your `pom.xml` with `provided` scope:

```xml
<dependency>
  <groupId>io.github.rohithv16</groupId>
  <artifactId>aem-job-manager.core</artifactId>
  <version>1.0.2</version>
  <scope>provided</scope>
</dependency>
```

The parent POM (`io.github.rohithv16:aem-job-manager`) resolves transitively, and no extra
`<repositories>` entry is required because Maven Central is the default. The installable `all`
package is the package dependency (see the root README).

### JitPack option from a GitHub Release tag

Release tags that include `jitpack.yml` can also be resolved through
[JitPack](https://jitpack.io/#RohithV16/aem-job-manager). Add the repository and use a tag that
contains the file:

```xml
<repositories>
  <repository>
    <id>jitpack.io</id>
    <url>https://jitpack.io</url>
  </repository>
</repositories>

<dependency>
  <groupId>com.github.RohithV16.aem-job-manager</groupId>
  <artifactId>aem-job-manager.core</artifactId>
  <version>vX.Y.Z</version>
  <scope>provided</scope>
</dependency>
```

`jitpack.yml` pins OpenJDK 21 and Maven 3.9.7 and runs
`./mvnw -pl all -am install -DskipTests`, publishing the `all` package and its core module. The
existing `v1.0.1` and `v1.0.2` tags predate it, so JitPack builds fail for those tags — the first
JitPack release will be the next tag cut after the file landed. `release.yml` rewrites the snippet
to the tag that just shipped.

`provided` is not a style choice. The bundle is installed into AEM by the add-on package; if you
`compile`-scope it, your bundle embeds or re-exports a second copy of the same packages and the
resolver wires your class against your copy while AEM wires its servlets against its own — two
`PhaseLog` classes, one of which never sees the other's changes. `provided` also keeps the jar out of
your content package.

bnd then generates the import for you: no `Import-Package` is written by hand anywhere in this POM, so
the entry is computed from your bytecode and your consumer policy. The producer exports its packages at
`version="1.0.0"`, and the imports it does declare are ordinary platform ranges — verified in the built
manifest:

```
Import-Package: com.day.cq.mailer;version="[6.0,7)",
                com.fasterxml.jackson.annotation;version="[2.19,3)",
                com.fasterxml.jackson.databind;version="[2.19,3)",
                javax.servlet;version="[4.0,5)", javax.servlet.http;version="[3.1,4)",
                org.apache.sling.api;version="[2.3,3)",
                org.apache.sling.api.resource;version="[2.13,3)",
                org.apache.sling.models.annotations;version="[1.5,2)", ...
```

(A bundle never imports its own exports, so `io.github.rohithv16.aem.jobmanager.*` does not appear in
that list — it appears in `Export-Package` only.) With bnd's default consumer policy your bundle
imports `io.github.rohithv16.aem.jobmanager.api;version="[1.0,2)"`, which is why a 1.x release is
import-compatible and a 2.0 is not. If you override the policy, keep that range explicit.

## Is it on Maven Central?

Yes — `1.0.2` is published (verified 2026-12-17). Releases publish three coordinates to Maven
Central: the core bundle (`io.github.rohithv16:aem-job-manager.core`), the `all` package
(`io.github.rohithv16:aem-job-manager.all`) and the parent POM
(`io.github.rohithv16:aem-job-manager`) both inherit from — see
[release.md](../contributing/release.md). `ui.apps`, `ui.config` and `ui.frontend` are not separate
Central coordinates: the first two are embedded in the `all` package and the last is build-time
only.

```
$ curl -sI -o /dev/null -w '%{http_code}\n' \
    https://repo1.maven.org/maven2/io/github/rohithv16/aem-job-manager.core/maven-metadata.xml
200
$ curl -sI -o /dev/null -w '%{http_code}\n' \
    https://repo1.maven.org/maven2/io/github/rohithv16/aem-job-manager.all/maven-metadata.xml
200
$ curl -sI -o /dev/null -w '%{http_code}\n' \
    https://repo1.maven.org/maven2/io/github/rohithv16/aem-job-manager/maven-metadata.xml
200
```

The parent POM resolves with either dependency; no repository entry is needed beyond Central itself.
For a local checkout or a release not yet published, install into your local repository:

### Local install from a checkout

From a checkout of this repository:

```bash
# the parent POM first: it is a separate artifact and the core POM references it
mvn -o -B -ntp -N install
mvn -o -B -ntp -pl core install -DskipTests
```

Verified: the second command prints

```
Installing .../aem-job-manager.core-1.0.3-SNAPSHOT.pom
Installing .../aem-job-manager.core-1.0.3-SNAPSHOT.jar
Installing .../aem-job-manager.core-1.0.3-SNAPSHOT-sources.jar
Installing .../aem-job-manager.core-1.0.3-SNAPSHOT-javadoc.jar
BUILD SUCCESS
```

`-DskipTests` is safe here: the jar is byte-identical to what `mvn package` produces, and the tests
gate the change, not the install. Drop it if you want the install to prove the tree.

To install a jar you already have instead of building:

```bash
mvn -o install:install-file \
  -Dfile=aem-job-manager.core-1.0.2.jar \
  -DgroupId=io.github.rohithv16 -DartifactId=aem-job-manager.core \
  -Dversion=1.0.2 -Dpackaging=jar -DgeneratePom=true
```

`-DgeneratePom=true` writes a minimal POM beside the jar; without it the artifact installs but a
`<dependency>` on it has no metadata. Verified: the command installs both files and reports
`BUILD SUCCESS`.

Then depend on `1.0.3-SNAPSHOT` (or the version you installed) with `provided` scope as above. Local
installs are per-machine: a teammate and CI need the same command until the release lands.

## Worked example: write a phase line and parse one back

`PhaseLog.line` produces the string `JobExecutionContext.log` must receive; `PhaseLog.parse` applies
the console's own rules. Both are in the exported `api` package, so neither side of the contract has to
be re-implemented.

```java
import io.github.rohithv16.aem.jobmanager.api.PhaseLog;
import org.apache.sling.event.jobs.consumer.JobExecutionContext;

public final class ImportStages {

    /** Writes stage 2 of 4 and reads it back the way the console will. */
    public static void report(JobExecutionContext context, int records) {
        String line = PhaseLog.line(2, "PROCESSING — loading " + records + " records\r\ninto the delta");

        context.log(line);                       // the only writer; see phase-log-format.md
        context.incrementProgressCount(1);

        PhaseLog.Parsed parsed = PhaseLog.parse(line).orElseThrow();
        int stage = parsed.number();             // 2
        String detail = parsed.text();           // "PROCESSING — loading 42 records into the delta"
        String message = parsed.line();          // the whole line, trimmed: what the card shows
        if (PhaseLog.isPhaseLine("Step " + stage + " of 4")) {
            throw new IllegalStateException("that line must not become a card");
        }
    }
}
```

Facts that code depends on, all from `PhaseLog`'s own javadoc and verified in `PhaseLogTest`:

* `line(number, text)` throws `IllegalArgumentException` for `number < 1`, folds `\r\n`, `\r` and `\n`
  into single spaces, and returns `Phase <n>` with no separator when the text is empty.
* `parse` returns `Optional.empty()` for a non-matching line, a `Phase 0` line and a ten-digit number —
  not an exception. A line that does not match still exists in the job log; it just makes no card.
* `Parsed.line()` is the trimmed input, so the card message is byte-for-byte what the producer wrote
  (modulo the newline folding), which is what makes a log and its cards comparable when debugging.

`JobExecutionContext.log(String, Object...)` is present in Sling Event 4.x and absent from the AEM 6.5
uber-jar. If your bundle must compile against both, reach it reflectively — [phase-log-format.md](../architecture/phase-log-format.md)
has the bridge and the two supported options.

## OSGi facts, straight from the POM

Everything below is what `core/pom.xml` actually configures; nothing is inherited folklore.

| Setting | Value | Effect |
| --- | --- | --- |
| `Bundle-SymbolicName` | `io.github.rohithv16.aem-job-manager.core` | BSN differs from the Maven artifactId (`aem-job-manager.core`) — match on the BSN in Felix/`/system/console/bundles` |
| `Bundle-Category` | `AEM Job Manager` | Cosmetic grouping in the console |
| `Bundle-DocURL` | the GitHub repository URL | Cosmetic |
| `-noextraheaders: true` | — | bnd's informational headers (`Created-By`, `Bnd-LastModified`, `Tool`) are omitted; verified absent from the built manifest, which keeps rebuilds byte-stable |
| `-snapshot: SNAPSHOT` | — | A `-SNAPSHOT` build carries the qualifier in `Bundle-Version` (`1.0.0.SNAPSHOT`) |
| `-plugin org.apache.sling.bnd.models.ModelsScannerPlugin` | `org.apache.sling.bnd.models:1.0.0` | Scans `@Model` annotations and emits `Sling-Model-Classes` (verified present), so the models are registered without `Sling-Model-Packages` being maintained by hand |
| `Export-Package` | the six packages above | No wildcard: a new package is unexported until it is listed |
| `Import-Package` | not configured | bnd computes it from the bytecode; do not add ranges by hand |
| `maven-jar-plugin` `archive/manifestFile` | `${project.build.outputDirectory}/META-INF/MANIFEST.MF` | The installed jar *is* the bundle — the bnd manifest is what ships |
| `maven-source-plugin` / `maven-javadoc-plugin` | attached at `package` under `-Prelease` | Central requires both next to the jar; `doclint` is off because a record component without `@param` would otherwise fail the build |
| `bnd-baseline-maven-plugin` | `<failOnMissing>false</failOnMissing>` | Semantic-versioning check against the previous release; skips when no predecessor resolves (which is the case until the first publish) |
| `jacoco-maven-plugin` | `check` at `package`, `service`+`util`, 0.95 instruction / 0.84 branch | A consumer never sees this; it is why the jar is only produced by a green build |
| `aem-sdk-api` | `${aem.sdk.api}` = `2026.3.25194.20260330T181734Z-260300`, `provided` | Your bundle needs the same SDK on its own classpath; the add-on supplies the runtime |

The manifest also declares OSGi service capabilities: `Provide-Capability` lists every service
interface the SCR registers (`ConsoleContext`, `ChatOpsRelay`, the audit and service interfaces,
`javax.servlet.Servlet`), and `Require-Capability ... effective:=active` names the ones the bundle needs
(`MessageGatewayService` is `resolution:=optional`). That means a missing mandatory collaborator is a
resolve-time error, not a `null` service at runtime.

## Compatibility matrix

| Dimension | Supported | Notes |
| --- | --- | --- |
| Library version | `1.0.x` | `Import-Package` is `[1.0,2)`; a 2.0 is a breaking change by construction |
| Runtime | AEM as a Cloud Service, SDK `2026.3.25194.20260330T181734Z-260300` | Author tier; the console is an author-side tool |
| Java | Build toolchain 25, bytecode 21 | `maven-enforcer-plugin` requires JDK ≥ 25 and Maven ≥ 3.9.0; `maven.compiler.release` is 21, which is what Cloud Manager produces |
| OSGi | R7 bundle (`Bundle-ManifestVersion: 2`) | Installed by the `all` package, not by Maven |
| Maven Central | `1.0.x` published (`1.0.2` current) | `core`, `all` and the parent POM; see [release.md](../contributing/release.md) |
| AEM 6.5 / AMS | not a target | The add-on targets AEMaaCS; only the phase-log class has an explicit 6.5 story (the `JobExecutionContext.log` gap) |

## Rules for a consumer

* **Depend with `provided`, never `compile`.** Two copies of `PhaseLog` in one resolver is the failure
  mode that produces "the console only shows the first stage".
* **Use `PhaseLog`, do not re-implement the grammar.** The parser is bounded on purpose (`\d{1,9}`,
  capped whitespace, a negative lookahead after the number) so a long log line cannot backtrack inside
  a request; a hand-rolled regex will not have that property.
* **Address endpoints by `ApiResources` constants, not string literals.** A resource type is a
  registration key, and a typo fails as a 404 with no hint.
* **Reach the services through OSGi, not through the implementation classes.** The implementations
  carry `…Impl` names in `service`; the interfaces are what the exporters inject.
* **Do not read the audit or job DTOs as a stability contract.** They are exported, `DtoContractTest`
  pins them only against this repository's own TypeScript client, and both can gain fields in a patch
  release. Parse defensively (`JsonNode`, optional fields) if you must.
* **Keep your own bundle's `Import-Package` policy.** If you set `-consumer-policy` or pin ranges by
  hand, pin `io.github.rohithv16.aem.jobmanager.api` to `[1.0,2)` so a 2.0 fails at resolve time
  rather than at the first `NoSuchMethodError`.

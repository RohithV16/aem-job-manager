![AEM Job Manager: see every Sling job, know why it is stuck, and act on it.](docs/website-assets/brand/banner@2x.png)

# ![AEM Job Manager mark](docs/website-assets/brand/icon.svg) AEM Job Manager

[![Quality Gate Status](https://sonarcloud.io/api/project_badges/measure?project=RohithV16_aem-job-manager&metric=alert_status)](https://sonarcloud.io/summary/new_code?id=RohithV16_aem-job-manager)
[![Coverage](https://sonarcloud.io/api/project_badges/measure?project=RohithV16_aem-job-manager&metric=coverage)](https://sonarcloud.io/summary/new_code?id=RohithV16_aem-job-manager)
[![Duplicated Lines](https://sonarcloud.io/api/project_badges/measure?project=RohithV16_aem-job-manager&metric=duplicated_lines_density)](https://sonarcloud.io/summary/new_code?id=RohithV16_aem-job-manager)
[![Bugs](https://sonarcloud.io/api/project_badges/measure?project=RohithV16_aem-job-manager&metric=bugs)](https://sonarcloud.io/summary/new_code?id=RohithV16_aem-job-manager)
[![Vulnerabilities](https://sonarcloud.io/api/project_badges/measure?project=RohithV16_aem-job-manager&metric=vulnerabilities)](https://sonarcloud.io/summary/new_code?id=RohithV16_aem-job-manager)
[![Code Smells](https://sonarcloud.io/api/project_badges/measure?project=RohithV16_aem-job-manager&metric=code_smells)](https://sonarcloud.io/summary/new_code?id=RohithV16_aem-job-manager)
[![Lines of Code](https://sonarcloud.io/api/project_badges/measure?project=RohithV16_aem-job-manager&metric=ncloc)](https://sonarcloud.io/summary/new_code?id=RohithV16_aem-job-manager)

[![Maven Central](https://img.shields.io/maven-central/v/io.github.rohithv16/aem-job-manager.core)](https://central.sonatype.com/artifact/io.github.rohithv16/aem-job-manager.core)
[![License](https://img.shields.io/badge/license-Apache--2.0-blue)](LICENSE)
[![AEM as a Cloud Service](https://img.shields.io/badge/AEM-as%20a%20Cloud%20Service-red)](https://experienceleague.adobe.com/en/docs/experience-manager-cloud-service)

> The badges read SonarCloud for the `main` branch. A verified local run of the same code measures
> **0 issues and 0.8% duplicated lines** (`scripts/sonar-local.sh`); the gate badge turns green as
> those analyses land on `main`.

An operations console for Apache Sling jobs on AEM as a Cloud Service: inspect jobs, stop or retry
them, remove history, requeue work, attribute work to a vendor and review an audit trail — every
write gated by role checks and CSRF validation.

React 19 + TypeScript bundled into one AEM client library, fronted by an OSGi bundle that talks to
the Sling `JobManager`.

## Why this exists

Production support needs to answer three questions quickly and safely:

1. **What is running, what is stuck, and who owns it?**
2. **Can I stop or retry this without SSH, JMX or the Felix console?**
3. **Who changed what, when, and with what reason?**

## Quick start

```bash
mvn clean install                     # builds the all zip and the clientlib
# upload all/target/aem-job-manager.all-<version>.zip in Package Manager
# open Tools → Jobs (/apps/aem-job-manager/content/dashboard.html)
```

Then point `viewerGroups`/`operatorGroups`/`adminGroups` at your own groups and set
`topicPrefixes` — until a viewer group is configured the console serves data to `admin` only.
Step-by-step instructions, including the dispatcher fragment, are in
[docs/getting-started/install.md](docs/getting-started/install.md).

## Add it as a Maven dependency

Maven Central carries the installable **`all`** package (core bundle, UI apps and author
configuration). Depend on it with `<type>zip</type>`:

```xml
<dependency>
  <groupId>io.github.rohithv16</groupId>
  <artifactId>aem-job-manager.all</artifactId>
  <version>1.0.2</version>
  <type>zip</type>
</dependency>
```

The parent POM resolves transitively, and `ui.apps` and `ui.config` are embedded inside the zip.
If you are compiling another OSGi bundle against the exported API instead, depend on the `core`
module as described in [library consumers](docs/reference/library-consumers.md).

### JitPack from a GitHub Release tag

Release tags that include `jitpack.yml` can also be resolved through
[JitPack](https://jitpack.io/#RohithV16/aem-job-manager). Add its repository to your `pom.xml`:

```xml
<repositories>
  <repository>
    <id>jitpack.io</id>
    <url>https://jitpack.io</url>
  </repository>
</repositories>
```

Then depend on the `all` package with a tag that contains `jitpack.yml` (JitPack builds it on first
request):

```xml
<dependency>
  <groupId>com.github.RohithV16.aem-job-manager</groupId>
  <artifactId>aem-job-manager.all</artifactId>
  <version>vX.Y.Z</version>
  <type>zip</type>
</dependency>
```

`jitpack.yml` pins OpenJDK 21 and Maven 3.9.7. The existing `v1.0.1` and `v1.0.2` tags predate it, so
JitPack builds fail for those tags — use the Maven Central artifacts above for `1.0.2`; the next
release tag includes the file. `release.yml` updates the version snippet on every new release.

## Documentation

The full index lives in [docs/README.md](docs/README.md).

| Folder | What it covers |
| --- | --- |
| [getting-started](docs/getting-started/) | [Install and first-run setup](docs/getting-started/install.md), [development setup, gates and submit checklist](docs/getting-started/development.md) |
| [architecture](docs/architecture/) | [System design](docs/architecture/architecture.md), [modules](docs/architecture/modules.md), [frontend and console state](docs/architecture/frontend.md), [phase log format](docs/architecture/phase-log-format.md) |
| [security](docs/security/) | [Access control: roles, groups, elevation, topic scope](docs/security/access-control.md), [audit trail and property redaction](docs/security/audit-trail.md) |
| [operations](docs/operations/) | [Build, deploy, configure and observe](docs/operations/operations.md), [notifications](docs/operations/notifications.md), [dispatcher fragment](docs/dispatcher/README.md) |
| [reference](docs/reference/) | [HTTP API](docs/reference/api.md), [library consumers](docs/reference/library-consumers.md) |
| [contributing](docs/contributing/) | [Extending the console](docs/contributing/extending.md), [testing](docs/contributing/testing.md), [release](docs/contributing/release.md), [roadmap ideas](docs/contributing/roadmap.md) |

Diagrams: Mermaid figures live inline in the guides; the editable drawio sources are under
[docs/diagrams/](docs/diagrams/). Brand assets and screenshots are under
[docs/website-assets/](docs/website-assets/).

## Build and test

`mvn clean install` runs the Java suites, the JaCoCo floors, the architecture rules, the DTO
contract, the frontend typecheck, `test:coverage` and the build, then produces
`all/target/aem-job-manager.all-<version>.zip`. The Playwright suites (`npm run e2e:mock` hermetic,
`npm run e2e:*` live) run outside the reactor. See
[development](docs/getting-started/development.md) and [testing](docs/contributing/testing.md).

## Release and distribution

GitHub Releases carry the `all` zip, the core jar and a `SHA256SUMS` covering both. Maven Central
carries the parent POM, the core bundle and the `all` package (`1.0.2` is published); `ui.apps` and
`ui.config` ride inside the `all` zip and `ui.frontend` is build-time only, so they are not separate
Central coordinates. Release tags are also buildable through JitPack from the first tag that
includes `jitpack.yml` — the next release onward; `v1.0.1` and `v1.0.2` predate it. Publishing
requires the `release` profile, a GPG key and the `central` server in `~/.m2/settings.xml`. See
[release](docs/contributing/release.md).

## License

Apache License 2.0. See [LICENSE](LICENSE).

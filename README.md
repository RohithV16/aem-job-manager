![AEM Job Manager: see every Sling job, know why it is stuck, and act on it.](docs/website-assets/brand/JOB-Manager-DashBoard.png)

# ![AEM Job Manager mark](docs/website-assets/brand/icon.svg) AEM Job Manager

[![Quality Gate Status](https://sonarcloud.io/api/project_badges/measure?project=RohithV16_aem-job-manager&metric=alert_status)](https://sonarcloud.io/summary/new_code?id=RohithV16_aem-job-manager)
[![Coverage](https://sonarcloud.io/api/project_badges/measure?project=RohithV16_aem-job-manager&metric=coverage)](https://sonarcloud.io/summary/new_code?id=RohithV16_aem-job-manager)
[![Duplicated Lines](https://sonarcloud.io/api/project_badges/measure?project=RohithV16_aem-job-manager&metric=duplicated_lines_density)](https://sonarcloud.io/summary/new_code?id=RohithV16_aem-job-manager)
[![Bugs](https://sonarcloud.io/api/project_badges/measure?project=RohithV16_aem-job-manager&metric=bugs)](https://sonarcloud.io/summary/new_code?id=RohithV16_aem-job-manager)
[![Vulnerabilities](https://sonarcloud.io/api/project_badges/measure?project=RohithV16_aem-job-manager&metric=vulnerabilities)](https://sonarcloud.io/summary/new_code?id=RohithV16_aem-job-manager)
[![Code Smells](https://sonarcloud.io/api/project_badges/measure?project=RohithV16_aem-job-manager&metric=code_smells)](https://sonarcloud.io/summary/new_code?id=RohithV16_aem-job-manager)
[![Lines of Code](https://sonarcloud.io/api/project_badges/measure?project=RohithV16_aem-job-manager&metric=ncloc)](https://sonarcloud.io/summary/new_code?id=RohithV16_aem-job-manager)

[![Maven Central](https://img.shields.io/maven-central/v/io.github.rohithv16/aem-job-manager.core)](https://central.sonatype.com/artifact/io.github.rohithv16/aem-job-manager.all)
[![License](https://img.shields.io/badge/license-Apache--2.0-blue)](LICENSE)
[![AEM as a Cloud Service](https://img.shields.io/badge/AEM-as%20a%20Cloud%20Service-red)](https://experienceleague.adobe.com/en/docs/experience-manager-cloud-service)

An operations console for Apache Sling jobs on AEM as a Cloud Service: inspect jobs, stop or retry
them, remove history, requeue work and review an audit trail — every write gated by role checks and
CSRF validation.

React 19 + TypeScript bundled into one AEM client library, fronted by an OSGi bundle that talks to
the Sling `JobManager`.

## Install and configure

1. Upload `aem-job-manager.all-<version>.zip` from
   [GitHub Releases](https://github.com/RohithV16/aem-job-manager/releases) in **Package Manager**
   (or add the Maven dependency below to your Cloud Manager pipeline).
2. Set `viewerGroups` (plus `operatorGroups` / `adminGroups`) to your AEM groups — the package
   creates none, and until `viewerGroups` is set only `admin` can read data.
3. Set `topicPrefixes` to your application namespace. The shipped `config.author` uses
   `["com/rohithaem/"]`; replace it.
4. Add the dispatcher deny fragment (`docs/dispatcher/ajm_filters.any`) **before**
   `default_filters.any` in your dispatcher config.
5. Open **Tools → Jobs** and check the readiness doctor on **About**.

Full checklist: [install.md](docs/getting-started/install.md). Every OSGi key, default and when to
change it: [configuration.md](docs/getting-started/configuration.md).

## What it does

Production support needs to answer three questions quickly and safely:

1. **What is running, what is stuck, and who owns it?**
2. **Can I stop or retry this without SSH, JMX or the Felix console?**
3. **Who changed what, when, and with what reason?**

`readOnlyMode` is on by default; writes are enabled deliberately or through per-user, time-boxed
break-glass elevation. Audit is write-ahead and append-only, with optional NDJSON forwarding to your
SIEM.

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

## Documentation

The full index lives in [docs/README.md](docs/README.md).

| Folder | What it covers |
| --- | --- |
| [getting-started](docs/getting-started/) | [Install and first-run setup](docs/getting-started/install.md), [configuration reference](docs/getting-started/configuration.md), [development](docs/getting-started/development.md) |
| [architecture](docs/architecture/) | [System design](docs/architecture/architecture.md), [modules](docs/architecture/modules.md), [frontend and console state](docs/architecture/frontend.md), [phase log format](docs/architecture/phase-log-format.md) |
| [security](docs/security/) | [Access control: roles, groups, elevation, topic scope](docs/security/access-control.md), [audit trail and property redaction](docs/security/audit-trail.md) |
| [operations](docs/operations/) | [Observability, retention, logs and freeze](docs/operations/operations.md), [notifications](docs/operations/notifications.md), [dispatcher fragment](docs/dispatcher/README.md) |
| [reference](docs/reference/) | [HTTP API](docs/reference/api.md), [library consumers](docs/reference/library-consumers.md) |
| [contributing](docs/contributing/) | [Extending the console](docs/contributing/extending.md), [testing](docs/contributing/testing.md), [release](docs/contributing/release.md), [roadmap ideas](docs/contributing/roadmap.md) |

Diagrams: Mermaid figures live inline in the guides; the editable drawio sources are under
[docs/diagrams/](docs/diagrams/). Brand assets and screenshots are under
[docs/website-assets/](docs/website-assets/).

## Release and distribution

GitHub Releases carry the `all` zip, the core jar and a `SHA256SUMS` covering both. Maven Central
carries the parent POM, the core bundle and the `all` package (`1.0.2` is published); `ui.apps` and
`ui.config` ride inside the `all` zip and `ui.frontend` is build-time only. Releases are cut manually
through the release workflow; see [release](docs/contributing/release.md).

## License

Apache License 2.0. See [LICENSE](LICENSE).

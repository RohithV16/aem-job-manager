![AEM Job Manager: see every Sling job, know why it is stuck, and act on it.](docs/website-assets/brand/JOB-Manager-DashBoard.png)

# ![AEM Job Manager mark](docs/website-assets/brand/icon.svg) AEM Job Manager

[![Quality Gate Status](https://sonarcloud.io/api/project_badges/measure?project=RohithV16_aem-job-manager&metric=alert_status)](https://sonarcloud.io/summary/new_code?id=RohithV16_aem-job-manager)
[![Coverage](https://sonarcloud.io/api/project_badges/measure?project=RohithV16_aem-job-manager&metric=coverage)](https://sonarcloud.io/summary/new_code?id=RohithV16_aem-job-manager)
[![Duplicated Lines](https://sonarcloud.io/api/project_badges/measure?project=RohithV16_aem-job-manager&metric=duplicated_lines_density)](https://sonarcloud.io/summary/new_code?id=RohithV16_aem-job-manager)
[![Bugs](https://sonarcloud.io/api/project_badges/measure?project=RohithV16_aem-job-manager&metric=bugs)](https://sonarcloud.io/summary/new_code?id=RohithV16_aem-job-manager)
[![Vulnerabilities](https://sonarcloud.io/api/project_badges/measure?project=RohithV16_aem-job-manager&metric=vulnerabilities)](https://sonarcloud.io/summary/new_code?id=RohithV16_aem-job-manager)
[![Code Smells](https://sonarcloud.io/api/project_badges/measure?project=RohithV16_aem-job-manager&metric=code_smells)](https://sonarcloud.io/summary/new_code?id=RohithV16_aem-job-manager)
[![Lines of Code](https://sonarcloud.io/api/project_badges/measure?project=RohithV16_aem-job-manager&metric=ncloc)](https://sonarcloud.io/summary/new_code?id=RohithV16_aem-job-manager)
[![E2E (mock)](https://img.shields.io/github/actions/workflow/status/RohithV16/aem-job-manager/e2e-mock.yml?branch=main&label=E2E%20(mock))](https://github.com/RohithV16/aem-job-manager/actions/workflows/e2e-mock.yml)
[![Docs site](https://img.shields.io/github/actions/workflow/status/RohithV16/aem-job-manager/site.yml?branch=main&label=docs%20site)](https://github.com/RohithV16/aem-job-manager/actions/workflows/site.yml)

[![Maven Central](https://img.shields.io/maven-central/v/io.github.rohithv16/aem-job-manager.core)](https://central.sonatype.com/artifact/io.github.rohithv16/aem-job-manager.all)
[![Release](https://img.shields.io/github/v/release/RohithV16/aem-job-manager)](https://github.com/RohithV16/aem-job-manager/releases)
[![Java](https://img.shields.io/badge/Java-21-ED8B00)](pom.xml)
[![License](https://img.shields.io/badge/license-Apache--2.0-blue)](LICENSE)
[![AEM as a Cloud Service](https://img.shields.io/badge/AEM-as%20a%20Cloud%20Service-red)](https://experienceleague.adobe.com/en/docs/experience-manager-cloud-service)

An operations console for Apache Sling jobs on AEM as a Cloud Service: inspect jobs, stop or retry
them, remove history, requeue work and review an audit trail — every write gated by role checks and
CSRF validation.

React 19 + TypeScript bundled into one AEM client library, fronted by an OSGi bundle that talks to
the Sling `JobManager`.

## Quick Install Script

For developers who want to quickly install the latest AEM Job Manager package from GitHub without
using Maven, a bash script is provided.

### Single-command install

```bash
curl -sSL https://raw.githubusercontent.com/rohithv16/aem-job-manager/main/scripts/install-job-manager-package.sh | bash
```

Or run it from a clone:

```bash
./scripts/install-job-manager-package.sh
```

The script resolves the latest GitHub release tag (or accepts `-v 1.1.3` / `-v v1.1.3` for a
specific release), downloads `aem-job-manager.all-<version>.zip` into an OS temp directory
(`TMPDIR` on macOS/Linux, or `TEMP`/`TMP` through `cygpath` on Windows Git Bash), installs it into
the local AEM instance, and deletes the downloaded package when the script exits, whether
installation succeeds or fails. It installs and verifies the new release first, then removes
superseded package records and their installed core bundle jars and embedded UI packages —
including older `SNAPSHOT` builds — so only the target release remains installed and a failed
install leaves the old version in place. Running it again for an already-installed release only
cleans up older versions; pass `-f` / `--force` to reinstall it. Defaults to
`http://localhost:4502` with `admin:admin`.

Options: `-p` / `--port PORT`, `--host HOST`, `-v` / `--version VERSION`, `-f` / `--force`, `-h` / `--help`.
Environment overrides: `AEM_HOST`, `AEM_PORT`, `AEM_USER` and `AEM_PASSWORD` (the password is never
printed).
Requires `bash`, `curl`, and `python3`.

## Install and configure

1. Upload `aem-job-manager.all-<version>.zip` from
   [GitHub Releases](https://github.com/RohithV16/aem-job-manager/releases) in **Package Manager**
   (or add the Maven dependency below to your Cloud Manager pipeline).
2. Set `viewerGroups` (plus `operatorGroups` / `adminGroups`) to your AEM groups — the package
   creates none, and until `viewerGroups` is set only `admin` and members of configured
   `adminGroups` can read console data.
3. Set `topicPrefixes` to your application namespace. No `JobManagerConfig` file ships, so keys
   default to their annotation values (`topicPrefixes` defaults to `[]`); add a config under
   `config.author` or set keys through the Cloud Manager config pipeline / Web Console.
4. Add the dispatcher deny fragment (`docs/dispatcher/ajm_filters.any`) **after**
   `default_filters.any` in your dispatcher config (Dispatcher uses last-match-wins).
5. Open **Tools → General → Job Manager** and check the readiness doctor on **About**.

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
configuration). Browse the artifact on [Maven Repository](https://mvnrepository.com/artifact/io.github.rohithv16/aem-job-manager)
or [Maven Central](https://central.sonatype.com/artifact/io.github.rohithv16/aem-job-manager.all).
Depend on it with `<type>zip</type>`:

```xml
<dependency>
  <groupId>io.github.rohithv16</groupId>
  <artifactId>aem-job-manager.all</artifactId>
  <version>1.1.3</version>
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
| [getting-started](docs/getting-started/) | [Install and first-run setup](docs/getting-started/install.md), [configuration reference](docs/getting-started/configuration.md), [using the console](docs/getting-started/console.md), [development](docs/getting-started/development.md) |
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

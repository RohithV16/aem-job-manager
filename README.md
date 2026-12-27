![AEM Job Manager: see every Sling job, know why it is stuck, and act on it.](docs/website-assets/brand/JOB-Manager-DashBoard.png)

# ![AEM Job Manager mark](docs/website-assets/brand/icon.svg) AEM Job Manager

[![Release](https://img.shields.io/github/v/release/RohithV16/aem-job-manager)](https://github.com/RohithV16/aem-job-manager/releases)
[![Maven Central](https://img.shields.io/maven-central/v/io.github.rohithv16/aem-job-manager.all?label=maven%20central%20(all))](https://central.sonatype.com/artifact/io.github.rohithv16/aem-job-manager.all)
[![Core API](https://img.shields.io/maven-central/v/io.github.rohithv16/aem-job-manager.core?label=maven%20central%20(core))](https://central.sonatype.com/artifact/io.github.rohithv16/aem-job-manager.core)
[![Docs](https://img.shields.io/badge/docs-GitHub%20Pages-blue)](https://rohithv16.github.io/aem-job-manager/)
[![Changelog](https://img.shields.io/badge/changelog-latest-lightgrey)](https://rohithv16.github.io/aem-job-manager/docs/changelog/)
[![License](https://img.shields.io/badge/license-Apache--2.0-blue)](LICENSE)

[![Quality Gate Status](https://sonarcloud.io/api/project_badges/measure?project=RohithV16_aem-job-manager&metric=alert_status)](https://sonarcloud.io/project/overview?id=RohithV16_aem-job-manager)
[![Coverage](https://sonarcloud.io/api/project_badges/measure?project=RohithV16_aem-job-manager&metric=coverage)](https://sonarcloud.io/project/overview?id=RohithV16_aem-job-manager)
[![Security Rating](https://sonarcloud.io/api/project_badges/measure?project=RohithV16_aem-job-manager&metric=security_rating)](https://sonarcloud.io/project/overview?id=RohithV16_aem-job-manager)
[![Bugs](https://sonarcloud.io/api/project_badges/measure?project=RohithV16_aem-job-manager&metric=bugs)](https://sonarcloud.io/project/overview?id=RohithV16_aem-job-manager)
[![Code Smells](https://sonarcloud.io/api/project_badges/measure?project=RohithV16_aem-job-manager&metric=code_smells)](https://sonarcloud.io/project/overview?id=RohithV16_aem-job-manager)
[![OpenSSF Scorecard](https://api.scorecard.dev/projects/github.com/RohithV16/aem-job-manager/badge)](https://scorecard.dev/viewer/?uri=github.com/RohithV16/aem-job-manager)
[![E2E Mock](https://github.com/RohithV16/aem-job-manager/actions/workflows/e2e-mock.yml/badge.svg)](https://github.com/RohithV16/aem-job-manager/actions/workflows/e2e-mock.yml)
[![Site Deploy](https://github.com/RohithV16/aem-job-manager/actions/workflows/site.yml/badge.svg)](https://github.com/RohithV16/aem-job-manager/actions/workflows/site.yml)

[![Java](https://img.shields.io/badge/Java-21-ED8B00)](pom.xml)
[![AEM as a Cloud Service](https://img.shields.io/badge/AEM-as%20a%20Cloud%20Service-red)](https://experienceleague.adobe.com/en/docs/experience-manager-cloud-service)
[![Downloads](https://img.shields.io/github/downloads/RohithV16/aem-job-manager/total)](https://github.com/RohithV16/aem-job-manager/releases)
[![Last Commit](https://img.shields.io/github/last-commit/RohithV16/aem-job-manager)](https://github.com/RohithV16/aem-job-manager/commits/main)
[![Stars](https://img.shields.io/github/stars/RohithV16/aem-job-manager?style=social)](https://github.com/RohithV16/aem-job-manager/stargazers)
[![Security Policy](https://img.shields.io/badge/security-policy-green)](SECURITY.md)
[![Contributing](https://img.shields.io/badge/contributing-welcome-brightgreen)](CONTRIBUTING.md)

AEM Job Manager is an operations console for Apache Sling jobs on AEM as a Cloud Service. It runs
on the author tier and helps support teams see what is running or stuck, act on jobs, and know who
changed what.

## What it does

- **Inspect jobs** — view active, queued, failed and succeeded jobs by topic, including parameters,
  queue wait times and failure details.
- **Act safely** — stop, retry, remove history or requeue jobs, or trigger a new job with the same
  parameters. Every write requires a reason, the right role, CSRF validation, and either
  `readOnlyMode: false` or an active per-user Admin break-glass elevation.
- **Control access** — map your own AEM groups to Viewer, Operator and Admin roles, optionally scope
  non-admin roles by topic prefix, and use time-boxed, per-user Admin break-glass elevation for
  writes while `readOnlyMode` is on.
- **Audit changes** — write-ahead audit trail with CSV export, retention controls and optional
  NDJSON log forwarding for SIEM tools. Sensitive job properties are redacted before they reach the
  console or captured-failure (`quarantine`) store.

Read-only mode is on by default. The package creates no AEM groups; you point it at groups you
already manage.

## Quick start

Requires an AEM as a Cloud Service author instance or a local AEM SDK (2026.10+ runtime; the build
compiles against `aem-sdk-api` 2026.3 so newer SDKs resolve upward).

### Local AEM SDK: one command

With a local AEM SDK author instance running on `http://localhost:4502` (`admin:admin`), run from a
clone (recommended so you can inspect the script before executing it):

```bash
./scripts/install-job-manager-package.sh
```

If you do not have a clone, download the script from a tagged release and inspect it before running
it (avoid piping mutable `main` directly into `bash`):

```bash
curl -sSLO https://raw.githubusercontent.com/RohithV16/aem-job-manager/v1.1.7/scripts/install-job-manager-package.sh
less install-job-manager-package.sh
bash install-job-manager-package.sh
```

The script installs the latest GitHub Release `aem-job-manager.all-<version>.zip` on
`http://localhost:4502` (`admin:admin`), confirms Package Manager reports the version as installed,
and removes older versions. Pass `-v 1.1.7` / `-v v1.1.7` to pick a release, `-p 4502` / `--host`
for another instance, or `-f` to reinstall. Requires `bash`, `curl` and `python3`.

### Manual install (any author instance)

1. Download `aem-job-manager.all-<version>.zip` from
   [GitHub Releases](https://github.com/RohithV16/aem-job-manager/releases).
2. In AEM, open **Tools → Deployment → Packages** and upload and install the zip.
3. Configure your groups and topics (see [Configure OSGi](#configure-osgi) below), then open
   **Tools → General → Job Manager**.

Install on the author tier only. Publish instances refuse writes with `403 TIER_READ_ONLY`. Standard
Cloud Manager installs target Author only; if you mount the console on a Dispatcher-fronted tier,
include the [dispatcher deny fragment](docs/dispatcher/ajm_filters.any) last in `filters.any`.

### Embed in your AEM / Cloud Manager project

Add the package to your project's `all` module. A dependency alone does not embed it — you also
need a FileVault `<embedded>` entry and a matching filter root.

1. Add the dependency in `all/pom.xml` (or in your parent POM):

   ```xml
   <dependency>
     <groupId>io.github.rohithv16</groupId>
     <artifactId>aem-job-manager.all</artifactId>
     <version>1.1.7</version>
     <type>zip</type>
   </dependency>
   ```

2. Add the embedded package to `filevault-package-maven-plugin` in `all/pom.xml`:

   ```xml
   <embeddeds>
     <embedded>
       <groupId>io.github.rohithv16</groupId>
       <artifactId>aem-job-manager.all</artifactId>
       <type>zip</type>
       <target>/apps/acme-packages/application/install</target>
     </embedded>
   </embeddeds>
   ```

3. Add the same path as a filter root in your `all` package's `META-INF/vault/filter.xml`:

   ```xml
   <filter root="/apps/acme-packages/application/install" mode="merge"/>
   ```

Replace `acme` with your project name. The target must be under an `install` folder so AEM
installs the embedded zip. Keep `<embeddeds>` in the `all` module; the dependency may live there or
be inherited from your parent POM. The zip already contains the core bundle, UI and author
configuration — do not add `ui.apps` or `ui.config` separately.

The version above is the Maven Central release at the time of writing (see [Releases](#releases)
for channel details). See
[install.md](docs/getting-started/install.md#embed-in-your-aem-project) for the full setup.

## Configure OSGi

The package ships no `JobManagerConfig` file, so keys start at their defaults. Add a config file in
your project's `ui.config` module and deploy it with your build:

```text
ui.config/src/main/content/jcr_root/apps/<your-project>/osgiconfig/config.author/io.github.rohithv16.aem.jobmanager.config.JobManagerConfig.cfg.json
```

```json
{
  "viewerGroups": ["acme-jobs-viewers"],
  "operatorGroups": ["acme-jobs-operators"],
  "adminGroups": ["acme-jobs-admins"],
  "topicPrefixes": ["com/acme/"],
  "readOnlyMode": true
}
```

- **`viewerGroups`, `operatorGroups`, `adminGroups`** — your existing AEM groups for each role. The
  package creates only its own service users, not your groups. Without `viewerGroups`, only `admin`
  and members of your configured `operatorGroups` or `adminGroups` can read data.
- **`topicPrefixes`** — your application's job topic prefixes, for example `com/acme/`. Without
  this (and no `topicMappings`), the Application jobs scope is empty.
- **`readOnlyMode`** — defaults to `true`. Keep it on and use break-glass elevation, or turn it off
  only during an approved change window.
- **`allowOotbOperations`** — defaults to `false`, so actions stay limited to your custom topics.

You can also edit the PID in **Web Console → OSGi → Configuration** or through the Cloud Manager
config pipeline. Every key and default is documented in
[configuration.md](docs/getting-started/configuration.md).

## First-run checklist

1. Set `viewerGroups` (plus optional `operatorGroups` / `adminGroups`) and `topicPrefixes` as above.
2. If the console is mounted on a Dispatcher-fronted tier, add
   [`docs/dispatcher/ajm_filters.any`](docs/dispatcher/ajm_filters.any) **last** in `filters.any`,
   after `default_filters.any` and any project allow rules (Dispatcher uses last-match-wins).
3. Open **Tools → General → Job Manager** and check the **About** tab for readiness warnings or
   failures.
4. Optional: set `environmentLabel`, enable the `logger` audit sink for SIEM forwarding, or
   configure email/Slack/Teams notifications.

## Documentation

- [Install and first-run setup](docs/getting-started/install.md)
- [Configuration reference](docs/getting-started/configuration.md)
- [Using the console](docs/getting-started/console.md)
- [Developer guide](docs/getting-started/development.md)
- [Library consumers](docs/reference/library-consumers.md) — depend on the `core` API from another
  OSGi bundle
- [Release and distribution](docs/contributing/release.md)
- [Full docs index](docs/README.md)

## Releases

The installable artifact is `aem-job-manager.all` (core bundle, UI and author configuration).
GitHub Releases carry the `all` zip, core jar and `SHA256SUMS`; Maven Central carries the parent
POM, `core` and `all`. The two channels are independent, so Maven Central can lag GitHub Releases;
check the [Releases page](https://github.com/RohithV16/aem-job-manager/releases),
[Maven Central (`all`)](https://central.sonatype.com/artifact/io.github.rohithv16/aem-job-manager.all),
the [Maven Central namespace](https://central.sonatype.com/namespace/io.github.rohithv16) (parent
POM, `core`, and `all`), or the direct
[repo1.maven.org directory](https://repo1.maven.org/maven2/io/github/rohithv16/aem-job-manager.all/)
for the current versions. Code quality is tracked on
[SonarCloud](https://sonarcloud.io/project/overview?id=RohithV16_aem-job-manager), supply-chain
security on [OpenSSF Scorecard](https://scorecard.dev/viewer/?uri=github.com/RohithV16/aem-job-manager),
and rendered documentation is published on
[GitHub Pages](https://rohithv16.github.io/aem-job-manager/).

## License

Apache License 2.0. See [LICENSE](LICENSE).

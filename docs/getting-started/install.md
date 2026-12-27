---
title: "Install and first-run setup"
description: "Install the all package on AEM as a Cloud Service or SDK, configure groups and topics, and run the readiness checklist."
category: "Start here"
order: 1
---
# Install and first-run setup

Short checklist to get the console running on an AEM as a Cloud Service (or SDK) author instance.
Every key mentioned here is documented with its default and rationale in
[configuration.md](./configuration.md).

```mermaid
flowchart LR
    A[Install all zip] --> B[Set groups +<br/>topicPrefixes]
    B --> C[Open Tools → General →<br/>Job Manager]
    C --> D[Check readiness<br/>on About]
    D --> E[Add dispatcher<br/>deny fragment]
```

## Requirements

- AEM as a Cloud Service, or AEM SDK 2026.10+ runtime for local development (the build compiles
  against `aem-sdk-api` `2026.3.25194.20260330T181734Z-260300` so Import-Package floors resolve
  upward on newer instances).
- Dispatcher configuration is pipeline code on AEMaaCS; you add the deny fragment there (below).

> **Author-only console.** AEM Job Manager is not a publish-tier or CDN-facing tool. Install it on
> the author tier only, and add the dispatcher deny fragment so its API is never served through the
> CDN. Publish instances refuse every write with `403 TIER_READ_ONLY`.

## Install

### Quick install on a local AEM SDK

With a local AEM SDK author instance running on `http://localhost:4502` (`admin:admin`), run from a
clone (recommended so you can inspect the script before executing it):

```bash
./scripts/install-job-manager-package.sh
```

Without a clone, download the script from a tagged release and inspect it before running it (avoid
piping mutable `main` directly into `bash`):

```bash
curl -sSLO https://raw.githubusercontent.com/RohithV16/aem-job-manager/v1.1.7/scripts/install-job-manager-package.sh
less install-job-manager-package.sh
bash install-job-manager-package.sh
```

Pass `-v <version>` to pick a release,
`-p <port>` / `--host` for another author instance, or `-f` to reinstall (uses plain HTTP, defaults
to `admin:admin`, requires `bash`, `curl` and `python3`).

To build and deploy your current working tree (`SNAPSHOT` builds) instead of a released zip, run
`./scripts/deploy-local.sh` (accepts `-p` / `--port`, `--skip-build`, `--with-tests`, `--offline`).
It removes prior `/apps/aem-job-manager` and package records first so Sling's installer does not skip
a same-version snapshot.

### Manual install (any author instance)

1. Download `aem-job-manager.all-<version>.zip` from the
   [GitHub Releases](https://github.com/RohithV16/aem-job-manager/releases) page (or resolve it from
   Maven Central as described in [Embed in your AEM project](#embed-in-your-aem-project) below; you
   can also browse the artifact on
   [Maven Repository](https://mvnrepository.com/artifact/io.github.rohithv16/aem-job-manager.all)).
2. Upload and install it in **Tools → Deployment → Packages**, or embed
   `io.github.rohithv16:aem-job-manager.all` (`<type>zip</type>`) in your project's `all` module as
   described below.
3. Open **Tools → General → Job Manager** (`/apps/aem-job-manager/content/dashboard.html`).

GitHub Releases and Maven Central are published independently, so Maven Central can lag GitHub
Releases by one or more releases. Check
[Maven Central](https://central.sonatype.com/artifact/io.github.rohithv16/aem-job-manager.all) or
the direct [repo1.maven.org directory](https://repo1.maven.org/maven2/io/github/rohithv16/aem-job-manager.all/)
for the published version before pinning a newer GitHub Release version in your POM (the third-party
`mvnrepository.com` mirror can lag Maven Central by up to 24 hours).

The package creates four service users and the `/var/aem-job-manager` and `/conf/aem-job-manager`
stores. It creates **no groups**.

<figure class="ajm-shot">
  <img src="../website-assets/console/console-aem-tools.webp" alt="AEM global navigation open on Tools with General selected and the Job Manager tile highlighted, described as Monitor, operate and audit Sling jobs." width="1920" height="1320" loading="lazy" decoding="async" />
  <figcaption><b>Open it from AEM Tools.</b> Choose <b>Tools → General → Job Manager</b>; the highlighted tile opens <code>/apps/aem-job-manager/content/dashboard.html</code> inside AEM's author shell.</figcaption>
</figure>

### Embed in your AEM project

To deploy AEM Job Manager with your own Cloud Manager build, embed the `all` package in your
project's `all` module. Two pieces are required — a Maven dependency alone does not carry the zip
into your package:

1. Add the dependency in your project's `all/pom.xml` (or inherit it from your parent POM):

   ```xml
   <dependency>
     <groupId>io.github.rohithv16</groupId>
     <artifactId>aem-job-manager.all</artifactId>
     <version>1.1.7</version>
     <type>zip</type>
   </dependency>
   ```

   The version above is the latest Maven Central release; Maven Central can lag GitHub Releases.

2. Add a FileVault `<embeddeds>` entry to the `all` module's `filevault-package-maven-plugin`
   configuration, pointing at an `install` folder (replace `acme` with your project name):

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

3. Include that target path as a filter root in the consumer `all` package's
   `META-INF/vault/filter.xml`:

   ```xml
   <filter root="/apps/acme-packages/application/install" mode="merge"/>
   ```

Keep `<embeddeds>` in the `all` module; the dependency itself may live in the `all` module or be
inherited from the parent POM. The target must be under an `install` folder: when the consumer `all`
package installs, AEM installs the embedded `aem-job-manager.all` zip, which in turn installs its
nested `ui.apps` and `ui.config` packages and the core bundle. The package already sets `<cloudManagerTarget>author</cloudManagerTarget>` and
`<packageType>container</packageType>` in its own FileVault properties. Add the target's parent
roots to the FileVault validator `validRoots` if you want to silence ancestor/orphaned-filter
warnings on the container package. See [Cloud Manager](../operations/operations.md#cloud-manager) for
the pipeline notes.

## First-run checklist

1. **Configure your role groups.** The package creates no groups (only its internal service users),
   so until a role group list names a group you manage, only the built-in `admin` user can access
   the console (it always resolves to `ADMIN`; write actions still obey `readOnlyMode`). Members of
   configured `viewerGroups`, `operatorGroups` or `adminGroups` can read data. See
   [Groups](./configuration.md#groups-start-here).
2. **Set `topicPrefixes`** to your application namespace, for example `["com/acme/"]`. The default
   is `[]`, so the *Application jobs* scope is empty (and says why) while `scope=all` still lists
   everything. See [Scope and topics](./configuration.md#scope-and-topics).
3. **Decide write access.** `readOnlyMode` defaults to `true` and `allowOotbOperations` to `false`,
   so writes stay off and, once enabled, are limited to custom topics. Keep the defaults and let
   administrators use [break-glass elevation](../security/break-glass-elevation.md),
   or turn read-only off deliberately for a change window. See
   [Safety and write policy](./configuration.md#safety-and-write-policy).
4. **Check readiness.** The About tab runs the readiness doctor and
   `/apps/aem-job-manager/content/dashboard/jcr:content/api/health.model.json` carries the same
   report and console health rows. A FAIL row names the broken thing and its fix — most commonly all
   three role group lists being empty, or a configured group that does not exist.
5. **Add the dispatcher deny fragment.** The API is ordinary `.model.json` under the page, and
   project/customer filter sets may permit `.model.json` (for example the AEM archetype's editable
   `/0101` sample for `/content/*`, or custom `/apps/*` allows). Copy
   [`docs/dispatcher/ajm_filters.any`](../dispatcher/ajm_filters.any) into your dispatcher
   configuration and `$include` it **after** `default_filters.any` and after any project allow that
   could match `/apps/aem-job-manager` (Dispatcher uses last-match-wins). See
   [dispatcher/README.md](../dispatcher/README.md) for ordering and the external verification check.
6. **Optional:** set `environmentLabel` per environment, add `logger`
   to `auditSinks` for SIEM forwarding, and configure `relayEmailRecipients` (or Slack/Teams
   webhooks) for write notifications. See [configuration.md](./configuration.md).

Next, take the console tour in [Using the console](./console.md) for keyboard shortcuts, the job
popup and full page, safe write confirmations, requeue and **Trigger new job with same params**, and
how to make your own job details richer with `JobExecutor` progress and `PhaseLog` lines.

### Readiness walkthrough

<figure class="ajm-demo">
  <video class="ajm-demo__video" width="1280" height="720" controls muted loop playsinline preload="metadata" poster="../website-assets/console/console-about-diagnostics-poster.webp" aria-label="About readiness and diagnostics demo: open the About page, show readiness, console health and queue wait SLO cards, then run the redacted administrator-only diagnostics report and copy its JSON">
    <source src="../website-assets/console/console-about-diagnostics.mp4" type="video/mp4" />
  </video>
  <figcaption><b>Readiness and diagnostics walkthrough.</b> About shows readiness, console health and queue wait SLO; run the administrator-only redacted diagnostics report and copy its JSON for support.</figcaption>
</figure>

## If the table is empty

If the console loads with zero rows, verify that there are `ACTIVE`/`QUEUED` jobs or retained
history in your selected scope, and that `topicPrefixes` or `topicMappings` matches your bundle
topics. Installing only the `core` bundle leaves no dashboard page or `jcr:content/api` resources
(15 of them); always install `all`.

<details>
<summary>Advanced: inspect the raw API response</summary>

The list endpoint is the page's Sling Models exporter (there is no `/jobs` or `/bin` servlet):

```text
/apps/aem-job-manager/content/dashboard/jcr:content/api/list.model.json?scope=all&limit=10
```

`pagination.available = 0` means there are no `ACTIVE`/`QUEUED` jobs and no retained history in that
scope to open. Fetch a job detail from:

```text
/apps/aem-job-manager/content/dashboard/jcr:content/api/detail.model.json?id=<job-id>
```

The full endpoint list is in [api.md](../reference/api.md).

</details>

## Troubleshooting

The console logs under `io.github.rohithv16.aem.jobmanager` on the AEM error log:

- `...api` — servlet errors and request failures
- `...service.impl.JobControlServiceImpl` — job action failures
- `...audit.impl.AuditServiceImpl` — audit store and service-resolver failures

A `JSC_PARSE_ERROR` for `jobmanager-dashboard/js/app.js` means AEM's GCC minifier cannot parse the
bundle; the client library sets `jsProcessor="[min:none]"` — keep it. Logs, health and known
messages are in [operations.md](../operations/operations.md#logs).

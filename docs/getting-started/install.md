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
    B --> C[Check readiness<br/>on About]
    C --> D[Add dispatcher<br/>deny fragment]
    D --> E[Open Tools → General → Job Manager]
```

## Requirements

- AEM as a Cloud Service, or AEM SDK 2026.10+ for local development.
- Dispatcher configuration is pipeline code on AEMaaCS; you add the deny fragment there (below).

> **Author-only console.** AEM Job Manager is not a publish-tier or CDN-facing tool. Install it on
> the author tier only, and add the dispatcher deny fragment so its API is never served through the
> CDN. Publish instances refuse every write with `403 TIER_READ_ONLY`.

## Install

1. Download `aem-job-manager.all-<version>.zip` from the
   [GitHub Releases](https://github.com/RohithV16/aem-job-manager/releases) page (or resolve it from
   Maven Central as described in the [README](../../README.md#add-it-as-a-maven-dependency); you can
   also browse the artifact on
   [Maven Repository](https://mvnrepository.com/artifact/io.github.rohithv16/aem-job-manager)).
2. Upload and install it in **Tools → Deployment → Packages**, or add
   `io.github.rohithv16:aem-job-manager.all:<version>` (`<type>zip</type>`) to your Cloud Manager
   pipeline.
3. Open **Tools → General → Job Manager** (`/apps/aem-job-manager/content/dashboard.html`).

The package creates four service users and the `/var/aem-job-manager` and `/conf/aem-job-manager`
stores. It creates **no groups**.

## First-run checklist

1. **Configure your role groups.** The package ships no principals, so until `viewerGroups` names a
   group you manage (and optionally `operatorGroups` / `adminGroups`), only `admin` and members of
   any configured `adminGroups` can read data. See
   [Groups](./configuration.md#groups-start-here).
2. **Set `topicPrefixes`** to your application namespace, for example `["com/acme/"]`. The default
   is `[]`, so the *Application jobs* scope is empty (and says why) while `scope=all` still lists
   everything. See [Scope and topics](./configuration.md#scope-and-topics).
3. **Decide write access.** `readOnlyMode` defaults to `true` and `allowOotbOperations` to `false`,
   so writes stay off and, once enabled, are limited to custom topics. Keep the defaults and let
   administrators use [break-glass elevation](../security/break-glass-elevation.md),
   or turn read-only off deliberately for a change window. See
   [Safety and write policy](./configuration.md#safety-and-write-policy).
4. **Check readiness.** The About tab runs the readiness doctor (also exposed as the `AEM Job
   Manager readiness` Sling health check and in `/api/health.model.json`). A FAIL row names the broken
   thing and its fix — most commonly an empty `viewerGroups` or a configured group that does not
   exist.

5. **Add the dispatcher deny fragment.** The API is ordinary `.model.json` under the page and the
   stock AEMaaCS filters allow that shape. Copy
   [`docs/dispatcher/ajm_filters.any`](../dispatcher/ajm_filters.any) into your dispatcher
   configuration and `$include` it **after** `default_filters.any` (Dispatcher uses last-match-wins). See
   [dispatcher/README.md](../dispatcher/README.md) for ordering and the external verification check.
6. **Optional:** set `environmentLabel` per environment, add `logger`
   to `auditSinks` for SIEM forwarding, and configure `relayEmailRecipients` (or Slack/Teams
   webhooks) for write notifications. See [configuration.md](./configuration.md).

Next, take the console tour in [Using the console](./console.md) for keyboard shortcuts, the job
popup and full page, safe write confirmations, requeue and **Trigger new job with same params**, and
how to make your own job details richer with `JobExecutor` progress and `PhaseLog` lines.

### Readiness walkthrough

<video class="ajm-demo__video" width="1280" height="720" controls muted loop playsinline preload="metadata" poster="../website-assets/console/console-audit-about-admin-poster.webp" aria-label="Audit, About and Admin demo: open the Audit trail table, hover Export CSV, Purge retention and a job link, then the About page with healthy PASS readiness and console health cards, then the Admin page with instance, access, notifications and saved views cards">
     <source src="../website-assets/console/console-audit-about-admin.mp4" type="video/mp4" />
   </video>

## If the table is empty

If the console loads with zero rows, verify that there are `ACTIVE`/`QUEUED` jobs or retained
history in your selected scope, and that `topicPrefixes` matches your bundle topics. Installing
only the `core` bundle leaves the UI without its `jcr:content/api` resources (16 of them); always
install `all`.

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
- `...service.JobControlServiceImpl` — job action failures
- `...audit.AuditServiceImpl` — audit store and service-resolver failures

A `JSC_PARSE_ERROR` for `jobmanager-dashboard/js/app.js` means AEM's GCC minifier cannot parse the
bundle; the client library sets `jsProcessor="[min:none]"` — keep it. Logs, metrics, health checks
and known messages are in [operations.md](../operations/operations.md#logs).

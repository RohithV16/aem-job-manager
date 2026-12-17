# Install and first-run setup

Short checklist to get the console running on an AEM as a Cloud Service (or SDK) author instance.
Every key mentioned here is documented with its default and rationale in
[configuration.md](./configuration.md).

```mermaid
flowchart LR
    A[Install all zip] --> B[Set groups +<br/>topicPrefixes]
    B --> C[Check readiness<br/>on About]
    C --> D[Add dispatcher<br/>deny fragment]
    D --> E[Open Tools → Jobs]
```

## Requirements

- AEM as a Cloud Service, or AEM SDK 2026.10+ for local development.
- Dispatcher configuration is pipeline code on AEMaaCS; you add the deny fragment there (below).

## Install

1. Download `aem-job-manager.all-<version>.zip` from the
   [GitHub Releases](https://github.com/RohithV16/aem-job-manager/releases) page (or resolve it from
   Maven Central as described in the [README](../../README.md#add-it-as-a-maven-dependency)).
2. Upload and install it in **Tools → Deployment → Packages**, or add
   `io.github.rohithv16:aem-job-manager.all:<version>` (`<type>zip</type>`) to your Cloud Manager
   pipeline.
3. Open **Tools → Jobs** (`/apps/aem-job-manager/content/dashboard.html`).

The package creates four service users and the `/var/aem-job-manager` stores. It creates **no
groups**.

## First-run checklist

1. **Configure your role groups.** The shipped configuration creates no principals, so until
   `viewerGroups` names a group you manage (and optionally `operatorGroups` / `adminGroups`), only
   `admin` can read data. See [Groups](./configuration.md#groups-start-here).
2. **Set `topicPrefixes`** to your application namespace. The shipped `config.author` sets
   `["com/rohithaem/"]` as an example; replace it. Empty means the *Application jobs* scope is empty
   (and says why) while `scope=all` still lists everything. See
   [Scope and topics](./configuration.md#scope-and-topics).
3. **Decide write access.** `readOnlyMode` defaults to `true` and `allowOotbOperations` defaults to
   `false`, so a fresh install cannot act on jobs. Keep those defaults and let administrators use
   [break-glass elevation](../security/access-control.md#break-glass-elevation), or turn read-only
   off deliberately for a change window. See
   [Safety and write policy](./configuration.md#safety-and-write-policy).
4. **Check readiness.** The About tab runs the readiness doctor (also exposed as the `AEM Job
   Manager readiness` Sling health check and in `/api/health.model.json`). A FAIL row names the broken
   thing and its fix — most commonly an empty `viewerGroups` or a group name that does not exist.
5. **Add the dispatcher deny fragment.** The API is ordinary `.model.json` under the page and the
   stock AEMaaCS filters allow that shape. Copy
   [`docs/dispatcher/ajm_filters.any`](../dispatcher/ajm_filters.any) into your dispatcher
   configuration and `$include` it **before** `default_filters.any`. See
   [dispatcher/README.md](../dispatcher/README.md) for ordering and the external verification check.
6. **Optional:** set `environmentId` / `regionId` / `environmentLabel` per environment, add `logger`
   to `auditSinks` for SIEM forwarding, and configure `relayEmailRecipients` (or Slack/Teams
   webhooks) for write notifications. See [configuration.md](./configuration.md).

## If the table is empty

The list endpoint is the page's Sling Models exporter; there is no `/jobs` or `/bin` servlet:

```text
/apps/aem-job-manager/content/dashboard/jcr:content/api/list.model.json?scope=all&limit=10
```

`pagination.available = 0` means the instance has no `ACTIVE`/`QUEUED` jobs and no retained history
to open. A job detail is fetched from:

```text
/apps/aem-job-manager/content/dashboard/jcr:content/api/detail.model.json?id=<job-id>
```

The full endpoint list is in [api.md](../reference/api.md). Installing only the `core` bundle leaves
the UI without its `jcr:content/api` resources (16 of them); always install `all`.

## Troubleshooting

The console logs under `io.github.rohithv16.aem.jobmanager` on the AEM error log:

- `...api` — servlet errors and request failures
- `...service.JobControlServiceImpl` — job action failures
- `...audit.AuditServiceImpl` — audit write failures

A `JSC_PARSE_ERROR` for `jobmanager-dashboard/js/app.js` means AEM's GCC minifier cannot parse the
bundle; the client library sets `jsProcessor="[min:none]"` — keep it. Logs, metrics, health checks
and known messages are in [operations.md](../operations/operations.md#logs).

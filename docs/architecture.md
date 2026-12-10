# Architecture

## Shape of the system

AEM Job Manager is a normal AEM project with a deliberate split between a static frontend and a
small, auditable backend.

```
Browser
  └── Granite shell page  /apps/aem-job-manager/content/dashboard.html
        └── React client library  aem.jobmanager.dashboard
              └── JSON over  /bin/aem-job-manager/*
                    ├── ApiServlet + RequestGuard
                    ├── RoleResolver (request resolver)
                    ├── JobQueryService  ──► Sling JobManager.findJobs
                    ├── JobControlService ──► JobManager.stop/retry/remove + addJob
                    ├── TopicCatalog      ──► configured + discovered topics
                    ├── VendorRegistry    ──► VendorOagConfig + env-var credentials
                    ├── AuditService      ──► /var/aem-job-manager/audit
                    └── MetricsService    ──► /var/aem-job-manager/metrics
```

The editable diagram is [architecture.drawio](diagrams/architecture.drawio). Open it in
[draw.io](https://app.diagrams.net/) or the VS Code Draw.io Integration extension.

## Modules

| Module | Responsibility |
| --- | --- |
| `core` | OSGi bundle: exporters, servlets, services, security, audit, metrics |
| `ui.frontend` | React 19 + Vite + TypeScript source, Vitest tests, client-library publisher |
| `ui.apps` | Granite page, dashboard component, client library, Tools menu entry |
| `ui.config` | OSGi config, service-user mapping, repoinit, vendor factory examples |
| `ui.apps.structure` | Empty package that defines the repository filter structure |
| `all` | Deployable package that embeds the bundle and the content packages |

## Request lifecycle

1. The browser loads the Granite shell page. The page includes `aem.jobmanager.dashboard`, which is
   the built `js/app.js` and `css/app.css`.
2. React reads the root element (`#aem-job-manager-root`) and calls `GET /bin/aem-job-manager/meta`.
3. `ApiServlet.requireView` asks `RoleResolver` for the role of the **request** user. If the user is
   not in a viewer, operator or administrator group, the request ends with `403`.
4. The client then calls the page's `jcr:content/api/list.model.json` exporter and `/stats`.
   Results include the capability set, so the UI can hide actions the caller cannot execute.
   Hiding is presentation only; the action servlet re-checks every write.
5. A write sends `POST /action` with `Content-Type: application/json`, a `CSRF-Token` header from
   Granite and a body under 16 KB. `RequestGuard` rejects anything else before a job is touched.
6. `JobControlService` re-reads the job, checks state and capability again, performs the Sling
   operation, reads the job back where possible, and writes an audit record.
7. List responses carry a weak ETag derived from the job list, summary and pagination. A matching
   `If-None-Match` returns `304` and costs no JSON serialization.

## Why reads and writes use different resolvers

The bundle's service-user mapping (`aem-job-manager-service`) is used **only** for audit and metric
writes. Reads and actions use the caller's resource resolver. This prevents a viewer from gaining
the service user's privileges through an accidental `getServiceResourceResolver()` call.

The audit store is deliberately outside `/content` and `/apps`: `/var/aem-job-manager` is writable
by the service user and readable by administrators, not by the general authoring population.

## Query model

`JobQueryService` normalizes a `JobQuery`:

- `scope`: `custom`, `ootb`, `all` or `vendor:<id>`
- `topic`: repeatable exact topic
- `state`: repeatable state, normalized from Sling/Adobe spellings
- `vendor`, `queue`: optional exact filters
- `q`: case-insensitive substring over id, topic, queue, result and properties
- `from`, `to`: ISO-8601 instants
- `limit`, `cursor`: bounded pagination; `maxLimit` and `maxQueryLimit` cap the work
- `sort`, `order`: `created`, `started`, `finished`, `duration`, `state`; `asc`/`desc`

Sling's `JobManager.findJobs` is called per topic/state bucket; results are merged, de-duplicated
and filtered. A short cache (`queryCacheSeconds`) absorbs auto-refresh bursts. When the number of
distinct topics is large, the service reports `truncated` rather than scanning without bound.

## Metrics

`MetricsService` writes a small snapshot (overall counters and per-topic counts) to
`/var/aem-job-manager/metrics` at most once per `metricsIntervalSeconds` while the console is in
use. The 24-hour trends in the UI read those snapshots; they are not a second job database.
Retention is controlled by `metricsRetentionHours`.

## Audit

`AuditService` appends JSON records under `/var/aem-job-manager/audit/<yyyy>/<MM>/<dd>/`. Each record
contains the action, actor, role, job id, topic, outcome, message, remote IP, user agent, duration
and a small metadata map (for example `reason`, `previousState`).

Job control is **write-ahead audited**: an `INTENT` record is written before the Sling mutation. If
the audit store cannot be written, the action is refused, so an unaudited mutation cannot occur.
The final outcome is written after the operation.

`AuditRetentionTask` runs daily at 03:30 (`0 30 3 * * ?`) on a single cluster member and removes day
buckets older than `auditRetentionDays`. Administrators can purge earlier from the Audit view.

## Vendors and OAG

`VendorRegistry` reads every `VendorOagConfig` factory configuration. A vendor maps topic patterns
(or prefixes ending in `*`) to an owner, contact, SLA and optional OAG endpoint. The registry
matches a job topic to the most specific pattern; `TopicCatalog` uses the same mapping to label
topics and to build the vendor scope.

OAG health probes are cached (`vendorHealthCacheSeconds`) and bounded (`vendorHealthTimeoutMs`).
Credential *names* are configuration; credential *values* come from environment variables at call
time and are never returned by `/vendors` or written to the audit record.

## Frontend design system

The console is scoped under `.ajm-shell` so it cannot restyle Granite or Coral host pages. The
tokens are deliberately small: one neutral surface scale, one blue accent, semantic success /
warning / danger colours, 8 px radii, 1 px rules, tabular numerals. The table is the primary
surface; KPI values are segments in one bordered band, not six floating cards. There are no
gradients, illustrations or decorative shadows.

The UI mounts on `DOMContentLoaded` because the client library is included in the page `<head>`.
`ui.frontend/src/main.tsx` handles that explicitly; do not remove the guard.

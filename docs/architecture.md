# Architecture

## Shape of the system

AEM Job Manager is a normal AEM project with a deliberate split between a static frontend and a
small, auditable backend.

```
Browser
  └── Granite shell page  /apps/aem-job-manager/content/dashboard.html
        └── React client library  aem.jobmanager.dashboard
              └── JSON over  /apps/aem-job-manager/content/dashboard/jcr:content/api/*
                    ├── Sling Models exporters (reads) + resource-type servlets (writes)
                    ├── ApiSupport (401/403, response envelope, no-store)
                    ├── RoleResolver + ElevationService  ──► effective capabilities.writable
                    ├── JobActionPolicy  ──► one verdict for button, API and executor
                    ├── JobQueryService  ──► Sling JobManager.findJobs
                    ├── JobControlService ──► JobManager.stop/retry/remove + addJob
                    ├── ActionRequestStore ──► /var/aem-job-manager/requests
                    ├── QuarantineService ──► /var/aem-job-manager/quarantine
                    ├── ScheduledJobs     ──► JobManager.getScheduledJobs
                    ├── QueueHealthService ──► sampled queue depth, wait SLO, drain ETA
                    ├── TopicCatalog      ──► configured + discovered topics
                    ├── VendorRegistry    ──► JobManagerConfig vendor mapping
                    ├── ServiceResolvers  ──► read / write / audit / retention principals
                    ├── AuditService      ──► /var/aem-job-manager/audit (hash chain, holds, receipts, sinks)
                    ├── MetricsService    ──► /var/aem-job-manager/metrics
                    └── ChatOpsRelay      ──► Slack, Teams and email after every write
```

The editable diagram is [architecture.drawio](diagrams/architecture.drawio). Open it in
[draw.io](https://app.diagrams.net/) or the VS Code Draw.io Integration extension.

## Modules

| Module | Responsibility |
| --- | --- |
| `core` | OSGi bundle: exporters, servlets, services, security, audit, metrics |
| `ui.frontend` | React 19 + Vite + TypeScript source, Vitest tests, client-library publisher |
| `ui.apps` | Granite page, dashboard component, client library, Tools menu entry |
| `ui.config` | OSGi config (console + vendor), service-user mapping, repoinit |
| `dispatcher` | The `ajm_filters.any` deny fragment for the customer dispatcher; not packaged into `all` |
| `ui.apps.structure` | Empty package that defines the repository filter structure |
| `all` | Deployable package that embeds the bundle and the content packages (not `dispatcher`) |

## Package layout

The bundle groups classes by **what they are**, not by what they do — all servlets together, all
model exporters together, services and their implementations together. `core` is one module, and
the package is the unit of ownership.

| Package | Holds |
| --- | --- |
| `…jobmanager.api` | `ApiResources` — the endpoint catalogue, one constant per resource type — and `PhaseLog`, the **published** phase-line writer/parser other bundles compile against |
| `…api.servlet` | every servlet: the 7 write endpoints plus the CSV, Prometheus and attestation exports — bound with `sling.servlet.resourceTypes` |
| `…api.model` | every Sling Models exporter (`MetaModel`, `JobApiExportModel`, …) — reads |
| `…api.support` | `ApiServlet`, `ApiSupport`, `ApiException`, `ApiParams`, `RequestGuard`, `RequestCorrelation`, `AuditRequest`, `ChatOpsRelay`, `JobActionPolicy` — plumbing and pure statics |
| `…api.service` | `ConsoleContext` and `ConsoleContextImpl` — the servlet layer's dependency holder |
| `…service` | every service interface and its implementation side by side (`JobQueryService` + `JobQueryServiceImpl`, `ScheduledJobs` + `ScheduledJobsImpl`, …), plus value types |
| `…audit` | the audit store, chain/seal, retention, holds, purge receipts and the sinks |
| `…config` | `JobManagerConfig` (the OSGi component) and `JobManagerSettings` (the resolved snapshot) |
| `…model` | `JobDtos` — the JSON DTOs, one nested record per response block |
| `…security` | `RoleResolver`, `Identity`, `Role`, `ElevationService` |
| `…util` | `JobMapper`, `Json`, `CursorCodec`, `FailureFingerprint`, `TopicLabels` — pure helpers |
| `…relay` | `ChatOpsRelay` implementations (Slack, Teams, email) |

The layer graph is enforced, not suggested: `ArchitectureRulesTest` scans the sources and fails the
build on a new edge between packages, and a servlet outside `api` or a `sling.servlet.paths`
registration fails the same test.

### Exported packages

`core/pom.xml` exports `api`, `audit`, `config`, `model`, `security` and `service`. Only `api` is
documented as supported API for other bundles — in practice `PhaseLog`; see
[library-consumers.md](library-consumers.md). The rest are exported because the bundle's own
subservices reference them, not because they are a compatibility promise.

Reads are GET through a model exporter; writes are POST (and, where the thing can be released,
DELETE) through a resource-type servlet. There is no request filter on the API tree: the verb split
is expressed in each endpoint's own registration, and the endpoint's servlet or exporter answers
the request.

One pair is deliberately split: `security.ElevationService` (the interface) stays in `security` and
`service.ElevationServiceImpl` lives with the implementations, because `RoleResolver` — in
`security` — holds an `ElevationService`, so moving the interface into `service` would make
`security` depend on `service` and invert the layer rule the build enforces.

## Endpoints

All endpoints are resources under `…/content/dashboard/jcr:content/api`, bound to resource type
`aem-job-manager/components/api/<name>`; none uses `sling.servlet.paths`.

| Endpoint | Method | Kind |
| --- | --- | --- |
| `meta` | GET | Sling Models exporter |
| `list` | GET | Sling Models exporter (`list.csv` is a servlet) |
| `detail` | GET | Sling Models exporter |
| `stats` | GET | Sling Models exporter |
| `audit` | GET | Sling Models exporter (`audit.csv` is a servlet) |
| `health` | GET | Sling Models exporter |
| `metrics` | GET | Sling Models exporter (`metrics.prom` is a servlet) |
| `queue` | GET | Sling Models exporter (`queue.csv` is a servlet) |
| `diagnostics` | GET | Sling Models exporter (administrator) |
| `auditverify` | GET / POST | resource-type servlet (verify / seal) |
| `hold` | GET / POST / DELETE | resource-type servlet (legal holds) |
| `explain` | GET | Sling Models exporter |
| `attestation` | GET | resource-type servlet (JSON / CSV) |
| `quarantine` | GET / POST | resource-type servlet: Parked list/detail, redrive and redact |
| `scheduled` | GET / POST | exporter + resource-type servlet (list / cancel a schedule) |
| `action` | POST | resource-type servlet |
| `elevation` | POST / DELETE | resource-type servlet |

Every endpoint is implemented. The earlier "Phase 2 in progress" note is obsolete: `quarantine`
(F2.5) and `scheduled` (F2.6) are part of the shipped surface and covered by the servlet harness and
unit tests.

## Request lifecycle

1. The browser loads the Granite shell page. The page includes `aem.jobmanager.dashboard`, which is
   the built `js/app.js` and `css/app.css`.
2. React reads the root element (`#aem-job-manager-root`), derives the api tree from
   `data-page-path` and calls `GET …/jcr:content/api/meta.model.json`. The reply carries the role,
   the capability set (including the effective `writable` flag), the elevation state and the limits.
3. `ApiSupport.requireView` answers `401` for an anonymous caller and `403` when the request user is
   not in a viewer, operator or administrator group. It never elevates to the service user.
4. The client calls the `list.model.json` and `stats.model.json` exporters. Each job in the list
   carries `allowedActions[]` and `blockedReasons{}` computed by `JobActionPolicy`, so the UI cannot
   render a button the action endpoint would refuse. Hiding is presentation only; the write path
   re-evaluates the same policy.
5. A write sends `POST …/api/action` with `Content-Type: application/json`, a Granite `CSRF-Token`
   header and a body under 16 KB. `RequestGuard` also checks same-origin before a job is touched.
6. The controller resolves capabilities and `writable` (read-only off, or a live elevation) and calls
   `JobActionPolicy.decide` per job. With `dryRun` it returns that plan and writes nothing. Otherwise
   it claims `requestId` in `ActionRequestStore`, writes an `INTENT` audit record, performs the Sling
   operation, re-reads the job for stop outcomes, writes the `OK`/`FORBIDDEN` record and completes
   the request store with the serialised response.
7. A mixed batch answers `207`; a batch that was applied but still has a pending stop answers `202`;
   a replayed `requestId` returns the stored response with `replayed: true`.
8. Every response is `Cache-Control: no-store`, so the browser never caches job data. Identical
   list queries are memoised inside the bundle for `queryCacheSeconds`.

## Elevation

`GET …/api/meta` reports the caller's own elevation state; `POST …/api/elevation` (administrator
only, CSRF, reason required) writes `INTENT`/`OK`, then records `{userId, reason, ticket, grantedAt,
expiresAt}` at `/var/aem-job-manager/elevation/<sha256(userId)[0..40]>`. The name is a hash because a
user id may contain `/`, `@` or a space; the `userId` property is compared on every read, so a record
can only answer for its holder — `active(bob)` is null while alice holds a grant. `DELETE` revokes the
caller's window early (`?user=<id>` for an administrator acting on someone else's). `ElevationService`
caches each user's record for two seconds per JVM, and `ElevationExpiryTask` clears every lapsed
record's properties (keeping the nodes — deleting them needs `jcr:removeChildNodes`, which the service
users do not hold) and audits one `EXPIRED` row per holder every five minutes. `allowElevation:false`
makes the endpoint answer `403 ELEVATION_DISABLED` and keeps read-only a hard lock; an optional
`elevationTicketPattern` regex gates the ticket.

## Why reads and writes use different resolvers

Reads and actions run on the caller's resource resolver. The service side is split four ways
(F7.1) so no single principal can do everything:

| Subservice | Used by | Cannot |
| --- | --- | --- |
| `aem-job-manager-read` | ownership, deployment profile, readiness, instances | read the audit, requests, elevation, metrics, receipts or holds trees; write anything |
| `aem-job-manager-write` | quarantine, request store, elevation record, metrics, instance registration | read or write the audit tree, receipts or holds |
| `aem-job-manager-audit` | appending an audit record | delete a node anywhere in the audit tree |
| `aem-job-manager-retention` | nightly retention and seal, legal holds, purge receipts | append a record on the normal path |

There is no broad single-user fallback: four named subservices are the only mappings, and a blank
name fails closed. `diagnostics.model.json` opens each resolver and runs its own
`hasPermission` checks (15 probes), so the split is proven rather than read from configuration; an
unresolved mapping is a FAIL, not a silent fallback to the system user.

The stores are deliberately outside `/content` and `/apps`: `/var/aem-job-manager` is readable by
administrators, not by the general authoring population, and the audit user is append-only.

## Query model

`JobQueryService` normalizes a `JobQuery`:

- `scope`: `custom`, `ootb`, `all` or `vendor:<id>`
- `topic`: repeatable exact topic
- `state`: repeatable state, normalized from Sling/Adobe spellings
- `vendor`, `queue`: optional exact filters
- `q`: case-insensitive substring over id, topic, label, queue and result message
- `from`, `to`: ISO-8601 instants
- `limit`, `nextCursor`: a bounded window and an opaque keyset cursor (base64url of the last row's
  sort key, job id and mint time). The next page seeks past the key; an integer offset is refused.
  `maxLimit` and `maxQueryLimit` cap the work. A cursor minted under different filters or sort order
  reports `cursorExpired` and starts at the top rather than shifting the page.
- `sort`, `order`: `created`, `started`, `finished`, `duration`, `state`, `topic`; `asc`/`desc`

Sling's `JobManager.findJobs` is called per topic/state bucket; results are merged, de-duplicated
and filtered. A short cache (`queryCacheSeconds`) absorbs auto-refresh bursts. When the number of
distinct topics is large, the service reports `truncated` rather than scanning without bound.

## Metrics

`MetricsService.recordIfDue` writes a small snapshot (overall counters and per-topic counts) to
`/var/aem-job-manager/metrics`, at most one per `metricsIntervalSeconds`. It is driven by
`MetricsSamplerTask`, a Sling Scheduler task, not by the request that renders `/stats`: snapshots
keep landing while nobody has the console open. The interval bucket (`now / interval`) is both the
in-JVM compare-and-set key and the repository node name, so one snapshot wins per interval
cluster-wide. Retention is `metricsRetentionHours` and is purged from the same write path. The
`/stats` query path only reads; it cannot create or move a point.

## Audit

`AuditService` appends JSON records under `/var/aem-job-manager/audit/<yyyy>/<MM>/<dd>/`. Each record
contains the action, actor, role, job id, topic, outcome, message, remote IP, user agent, duration,
`requestId`, environment stamp and a small metadata map (for example `reason`, `previousState`).

Job control is **write-ahead audited**: an `INTENT` record is written before the Sling mutation. If
the durable audit store cannot be written, the action is refused, so an unaudited mutation cannot
occur. The final outcome is written after the operation. Sinks (JCR, NDJSON logger, HMAC webhook)
fan out only after that commit; a sink failure is counted and surfaced as health WARN, and cannot
change the action's answer.

Each record also carries `prevHash`/`recordHash` (SHA-256 over a canonical field set plus the
previous hash), chained inside its day bucket (F7.2). `GET …/api/auditverify.model.json` verifies a
range and names the first break; `POST` writes an HMAC-sealed node per bucket under
`$[secret:JM_AUDIT_KEY]`. A row after a seal is `SEALED_PREFIX`, not a break; a seal that cannot be
checked is `UNVERIFIABLE`, never `OK`. Pre-chain rows are counted as `UNCHAINED`. The chain is
tamper-evident, not tamper-proof — see `docs/permissions.md`.

`AuditRetentionTask` runs daily at 03:30 (`0 30 3 * * ?`) on a single cluster member and removes day
buckets older than `auditRetentionDays`. Legal holds (F7.3) block retention, the manual purge and
quarantine eviction; a blocked delete is audited `HOLD_BLOCKED`. Every purge writes an
immutable-by-hash `PURGE_RECEIPT` under `/var/aem-job-manager/receipts`, a tree retention never
scans. Administrators can purge earlier from the Audit view.

## Vendor

`VendorRegistry` reads the single vendor from `JobManagerSettings` (`vendorEnabled`, `vendorId`,
`vendorTopicPatterns`, `vendorOwner`, `vendorContact`, `vendorSlaMinutes`). No factory configuration
is involved: one deployment fronts one vendor and the definition is rebuilt whenever the
configuration revision changes. The mapping turns topic patterns (or prefixes ending in `*`) into a
label, owner and SLA, and `TopicCatalog` builds the vendor scope from it.

## Frontend design system

The console is scoped under `.ajm-shell` so it cannot restyle Granite or Coral host pages. The
tokens are deliberately small: one neutral surface scale, one blue accent, semantic success /
warning / danger colours, 8 px radii, 1 px rules, tabular numerals. The table is the primary
surface; KPI values are segments in one bordered band, not six floating cards. There are no
gradients, illustrations or decorative shadows.

Themes are light and dark. Motion has three settings — full, subtle or off — and the OS
`prefers-reduced-motion` setting wins over the stored choice. Routes are deep-linkable: `?job=<id>`
opens a job, and Back restores the list with its filters and scroll position; an unknown id degrades
to a recoverable panel. Every surface has an empty state.

The UI mounts on `DOMContentLoaded` because the client library is included in the page `<head>`.
`ui.frontend/src/main.tsx` handles that explicitly; do not remove the guard.

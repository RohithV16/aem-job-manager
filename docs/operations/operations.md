---
title: "Operations"
description: "Verify the install, monitor health and metrics, operate safely, deploy or remove, and reference runtime stores."
category: "Configuration and operations"
order: 1
landing:
  - group: inspect
    order: 1
    title: "Queue health and diagnostics"
    blurb: "Wait SLO, drain ETA, metrics snapshots and resolver probes, without opening the Felix console."
---
# Operations

Runtime behavior after install, organized by task. Configuration keys and defaults live in
[configuration.md](../getting-started/configuration.md).

- **Verify** — [Check the install](#check-the-install-in-the-console), [Environment identity](#environment-identity)
- **Monitor** — [Metrics sampling](#metrics-sampling), [Observability](#observability), [Logs](#logs)
- **Operate** — [Performance](#performance), [Freeze procedure](#freeze-procedure)
- **Deploy and remove** — [Cloud Manager](#cloud-manager), [Dispatcher protection](#dispatcher-protection), [Uninstall](#uninstall)
- **Reference** — [Topic scope and redaction](#topic-scope-and-redaction), [Deployment topology and the publish tier](#deployment-topology-and-the-publish-tier), [Ownership profiles](#ownership-profiles), [Scheduled components](#scheduled-components), [Request, elevation and quarantine stores](#request-elevation-and-quarantine-stores), [Outbound notifications](#outbound-notifications), [Orphaned jobs](#orphaned-jobs)

## Check the install in the console

Open **Tools → General → Job Manager** and choose **About**. The readiness doctor is the first
check: a `PASS` row confirms the configured groups, service users and write paths resolve; a `FAIL`
row names the broken thing and its fix. The same rows back the `AEM Job Manager readiness` Sling
health check. The Tools entry is at `/apps/cq/core/content/nav/tools/general/aem-job-manager` and
the console page is at `/apps/aem-job-manager/content/dashboard.html`.

The add-on creates **no groups**. With all three group lists empty, only `admin` can read data;
everyone else gets a `403` naming the three keys, and the readiness doctor FAILs with the same
keys — that is the shipped default, not a defect.

If the console will not load, use the exporter fallback with an authenticated session:

```text
/apps/aem-job-manager/content/dashboard/jcr:content/api/health.model.json
/apps/aem-job-manager/content/dashboard/jcr:content/api/meta.model.json
```

Expected: `health.model.json` returns `status: UP` (or `DEGRADED`) with a real `instanceId` and
`jobManagerAvailable: true`; `meta.model.json` returns your role, topics and capabilities; the page
returns `200` and loads the `aem.jobmanager.dashboard` clientlib.

## Environment identity

`environmentLabel` labels the deployment (for example `{ "environmentLabel": "$[env:AJM_ENVIRONMENT_LABEL]" }`);
AEM substitutes `$[env:...]` at config-install time. A placeholder still literal at runtime is a
configuration error: one WARN at activation, `/meta` and `/health` report
`environment.unresolved=true`, **Admin** shows `environment unresolved` in its Instance card, About
shows a banner, and readiness reports a FAIL. It is reported as an error, never presented as the
environment name; audit rows and export file names use the `unresolved` stamp, and non-placeholder
file names are limited to `[A-Za-z0-9._-]`. The stamp is injected in `AuditServiceImpl.append()`, so
every audit row carries it.

## Metrics sampling

The trend charts read `/var/aem-job-manager/metrics`, written by the metrics sampler rather than by
a `/stats` request. Sampling is periodic and independent of console traffic: a flat section means
the sampler is not running, not that the console was closed.

- Interval is `metricsIntervalSeconds` (OSGi-configurable, default 60 s; changes reschedule the
  sampler); `MetricsSamplerTaskImpl` floors it at 1 s. Metrics are enabled (`metricsEnabled = true`,
  fixed in this build); if disabled, the sampler stops and charts keep existing history.
- Every pod runs the sampler. The in-JVM interval compare-and-set in `MetricsServiceImpl.recordIfDue`
  rejects a second in-process attempt; across pods the snapshot node is named after its interval
  bucket, so one snapshot wins per interval cluster-wide.
- Retention is `metricsRetentionHours` (fixed 168), purged at most once a day from the same write
  path. `/stats` only reads history; a request cannot create or move a point.

Scheduled log line: `Metrics sampler scheduled every N s as io.github.rohithv16.aem.jobmanager.metrics-sampler`.
`rejected by the Sling Scheduler` or `failed to schedule` means nothing samples;
`not scheduled: metrics snapshots are disabled` is expected when metrics are disabled.

## Observability

### One line per API request

`RequestCorrelationFilter` (`api.support`) wraps the console API tree and logs one JSON line per
request on `io.github.rohithv16.aem.jobmanager.access` at **DEBUG** (`msg=api.request`, with
`requestId`, `actor`, `operation`, `outcome`, `status`, `durationMs`, `tier`, `instanceId`, `path`).
Enable DEBUG on that logger in Log Support for an access trail. The response carries
`X-AJM-Request-Id`; the id is in the request MDC and stamped on every audit row as
`metadata.requestId` (including `FORBIDDEN` refusals and the logger sink line).
`metadata.idempotencyKey` is recorded when supplied. Client-supplied ids must match
`^[A-Za-z0-9][A-Za-z0-9._:-]{0,63}$`; an unsafe value is replaced by a UUID. The same filter feeds
`ConsoleMetrics.api(...)`, populating `aem_jobmanager_api_calls_total{operation,outcome,tier}` and
`aem_jobmanager_api_duration_seconds_*`.

### Metric store and the Prometheus endpoint

`ConsoleMetrics` is a fixed-size store: allowlists bound it at 210 API series (14 operations × 5
outcomes × 3 tiers) and 16 sink series (4 sinks × 4 results). An unmapped sink or result folds into
`other`/`unknown`; a burst of distinct operation values still fills one `other` series. Scrape
`GET …/jcr:content/api/metrics.prom`; the JSON form is `metrics.model.json`.

| Metric | Type | Labels |
| --- | --- | --- |
| `aem_jobmanager_api_calls_total` | counter | `operation`, `outcome`, `tier` |
| `aem_jobmanager_api_duration_seconds_{sum,count,max}` | summary | `operation`, `outcome`, `tier` |
| `aem_jobmanager_audit_writes_total` | counter | `result` = `ok` / `failed` |
| `aem_jobmanager_sink_events_total` | counter | `sink` = `jcr`/`logger`/`webhook`/`other`, `result` = `sent` / `failed` / `dropped` / `unknown` |
| `aem_jobmanager_sampler_present` | gauge | — (1 once the sampler has ticked) |
| `aem_jobmanager_sampler_last_success_timestamp_seconds` | gauge | — |
| `aem_jobmanager_snapshot_last_write_timestamp_seconds` | gauge | — |
| `aem_jobmanager_info` | gauge (1) | `version`, `tier`, `instance` |

### Tagged health checks

| Check | Tags | Can go CRITICAL | Rows |
| --- | --- | --- | --- |
| `AEM Job Manager console` | `aem-job-manager-console` | yes | JobManager service, metrics sampler, snapshot persistence, audit writes, audit sinks |
| `AEM Job Manager platform` | `aem-job-manager-platform` | no (WARN max) | readiness findings, queue wait SLO breaches |

Rules the implementation enforces:

- A check that cannot decide returns **UNKNOWN**, which the Sling health checks report as WARN,
  never OK (no audit write attempted yet, sampler disabled by configuration, no waiting job to
  measure).
- "Console broken" (FAIL: no JobManager, last audit write failed) is CRITICAL on the console check;
  "AEM slow" (queue over its wait SLO, readiness finding) is WARN on the platform check.
- `/api/health.model.json` carries a `console` block with the same `status`, counts, `rows` and `tags`;
  About renders those rows verbatim.
- **The endpoint's own status follows the console.** A console `FAIL` is `status: DEGRADED` with HTTP
  **503**; a console `WARN` or `UNKNOWN` is `DEGRADED` with HTTP **200**. Only `PASS` reads `UP`, so an
  all-unknown console is degraded, not green. Monitor on `status` (or the HTTP code), not
  `jobManagerAvailable`. The response carries `monitor.key = "status"` and a `reason`.

### Queue wait SLO

Sampling is owned by the metrics tick: `/api/queue.model.json`, About, the CSV and both health checks
read the last sampler snapshot and never run `findJobs` on the request thread. The snapshot carries
`stale`, `ageMs`, `staleAfterMs` and `sampleDurationMs`; a snapshot older than
`queueBoardStaleAfterSeconds` (fixed 180) is `stale:true` and the health row is UNKNOWN. If you see
stale, the sampler is not running.

`queueWaitSloMs` is fixed at 300000 ms (5 min) in `JobManagerSettings` and floored at 1000 ms. It is
the target for **created → processing start, per queue**, over jobs waiting at sample time: wait so
far for queued jobs and served wait for active jobs. The board reports `PASS`, `BREACH`, `NO_DATA`
or `UNKNOWN` per queue; `NO_DATA` means nothing was waiting and renders neutral.

Per queue the board also reports depth, active count, derived arrival/completion rate, wait
p50/p95/oldest (p95 needs at least 20 samples), average service time, drain ETA (absent when nothing
is waiting or the completion rate is unknown/zero), and a `stalled` badge when work is waiting and
nothing completed since the previous sample. Burn-rate windows (5 m and 60 m) are fixed 60-slot
rings per queue; state is capped at 64 queues and the sample at 50 jobs per topic / 16 topics per
queue. Stall detection needs two samples, so a stopped consumer becomes visible after roughly **two
intervals** (~120 s at the default tick). Drain ETA is clamped at 30 days (`drainEtaCapped=true`, UI
renders `> 30 d`). `/api/queue.csv` exports the same rows and flag.

### Audit sinks and retention

`auditSinks` selects sinks; `jcr` is the durable default and the only one that gates a write.

| Sink | Behavior |
| --- | --- |
| `jcr` | `/var/aem-job-manager/audit`, one commit per record |
| `logger` | one NDJSON line per record on `io.github.rohithv16.aem.jobmanager.audit.sink` |

Write-ahead semantics: **the durable JCR commit is the record of truth.** When `jcr` is enabled, an
action is refused if the `INTENT` row cannot be committed, regardless of what the side sinks
reported. Sinks fan out strictly after a successful commit; their failures are counted per sink
and surface as health WARN but cannot change an action's outcome. Removing `jcr` is an explicit sink-only deployment; the
surviving sinks become the only acknowledgement and console health reports the durable store as FAIL.

SIEM forwarding is the `logger` sink plus the platform log forwarder; keep `jcr` on for the durable
store. There is no HTTP audit transport — the only outbound HTTP is the notification relay.
`auditSinkTimeoutMs` (fixed 2000) is enforced by the dispatcher on a bounded pool. Sink health and
last error appear in `/api/diagnostics.model.json` (`sinks[]`) and console health rows.

`AuditRetentionTask` removes day buckets older than `auditRetentionDays` and logs
`Audit retention complete: N day bucket(s), M record(s) removed; K bucket(s) failed`. A bucket Oak
refuses to delete is counted in `K`; the rest still runs. Administrators can purge earlier from the
Audit view. Tamper evidence is the external NDJSON copy, not the JCR store.

`POST …/api/quarantine {"action":"redact","id":"…","reason":"…"}` clears `resultMessage`, `stack`,
`logTail` and the properties map in place (audited `REDACT`/`REDACTED`) and states whether the node
is versionable and that earlier backups still hold the value.

### Diagnostics

`/api/diagnostics.model.json` is administrator-only and read-only. It reports role derivation,
service-user resolution, CSRF enforcement (SKIP: enforced by the platform), JobManager bounds, catalog
size, snapshot freshness, an audit write probe, query-cost hints and the allowlisted effective
settings (`settingsKeys`); credential-bearing settings are excluded by construction and the
user/group/service-user identifiers plus check detail and fix strings are redacted with the
job-detail redactor. It also carries `serviceUser.split[]` (resolved user per
subservice) and `serviceUser.probes[]` (13 `hasPermission` checks run as the resolved service users).
All 13 should be `ok:true`; a `false` means repoinit did not apply or the mapping is stale, and a
missing subservice is a FAIL, never a silent fallback.

## Logs

The package logs under `io.github.rohithv16.aem.jobmanager`:

| Logger | What it tells you |
| --- | --- |
| `...jobmanager.api` | Servlet errors, request failures |
| `...jobmanager.access` | Per-request JSON access line at DEBUG (see Observability) |
| `...jobmanager.audit.sink` | One NDJSON audit record per line when the `logger` sink is enabled |
| `...service.JobQueryServiceImpl` | JobManager query failures |
| `...service.JobControlServiceImpl` | Stop/retry/remove/requeue failures |
| `...audit.AuditServiceImpl` | Audit store and service-resolver failures |
| `...service.MetricsServiceImpl` | Metric snapshot failures |
| `...service.MetricsSamplerTaskImpl` | Sampling scheduled / rejected / run failures |
| `...service.ElevationExpiryTaskImpl` | Elevation expiry scheduled, and the `EXPIRED` transition |
| `...service.QuarantineJobChangeListener` | Failure capture from job persistence, queue overflow/reconciliation, and worker failures |

### Known log messages

**`Unable to write audit event VIEW` with `No readable ancestor for /var/aem-job-manager/...`** — the
audit service user cannot read the parent path. Re-apply `ui.config` (repoinit ACLs) or check
`/var/aem-job-manager` is readable by `aem-job-manager-audit`.

**`Unable to create node at /var/aem-job-manager/audit/<year>`** — the audit service user lacks
`jcr:nodeTypeManagement`; the repoinit grants it.

**`JSC_PARSE_ERROR` / `GCCScriptProcessor ... 1 error(s)`** — AEM's GCC minifier cannot parse the
modern React bundle. The client library sets `jsProcessor="[min:none]"`; keep it.

**`Operations on out-of-the-box jobs are disabled.` / `OOTB_PROTECTED` (outcome `FORBIDDEN`)** —
expected when `allowOotbOperations=false`. Configure your application topic prefixes, or explicitly
enable OOTB operations.

**Bundle stays in `Installed` state after a package install** — the Sling installer can skip an
unchanged bundle version; restart the bundle from the Felix console.

**The job list is empty and no detail opens** — the list endpoint only returns `ACTIVE` and `QUEUED`
jobs plus retained Sling history. If `pagination.available` is `0`, no jobs match on that instance.
A `400 Invalid recursion selector value 'model'` means the Sling Models exporter is not registered
(check the bundle's `Sling-Model-Classes` header and the installed `components/api/list` and
`components/api/detail` resources). A `404 NOT_FOUND` means the job is no longer in the JobManager,
or is hidden or outside the caller's topic scope.

**`Job Manager` does not appear under Tools** — the nav entry uses an `update_properties` filter on
`/apps/cq/core/content/nav/tools/general` plus a child filter for
`/apps/cq/core/content/nav/tools/general/aem-job-manager`; `update_properties` keeps the existing
General entries intact. Do not replace it with a plain filter root.

**`The audit trail requires the administrator role`** — expected for viewers and operators. Add the
user to a configured `adminGroups` group, or use `admin`. The add-on creates no
`aem-job-manager-admins` group.

## Performance

`maxQueryLimit` (OSGi-configurable, default 1000) bounds jobs per topic query;
`maxExportRows` (default 5000) caps `list.csv` and `audit.csv`. `audit.csv` reports partial results
in `X-Audit-Truncated` plus total/returned headers, and `list.csv` in `X-Jobs-Returned`/
`X-Jobs-Available`. `queryCacheSeconds=3` memoizes identical list queries in-bundle, and responses
are never browser-cached (`Cache-Control: no-store, private`); the UI virtualizes the table.
Auto-refresh (off / 5 / 10 / 30 / 60 s, default 30 s) applies to the job list, open job detail and
pinned jobs; list polling shortens to at most 5 s while active or queued jobs exist, an open
non-terminal detail polls at 5–10 s scaled by the preference, and pinned jobs poll at
max(10 s, the preference). Those queries pause while the tab is hidden and stop when auto-refresh
is off. The queue board is read once per static About visit without a background interval. Audit
reads are capped at 90 days per query. See
[configuration.md](../getting-started/configuration.md#tuning-and-storage-limits).

## Freeze procedure

1. Set `readOnlyMode` to `true` in the OSGi config. For a hard freeze, also set `allowElevation` to
   `false`; otherwise an administrator can still open a break-glass window (or continue an active
   one). With `allowElevation` false, existing grants are ignored immediately.
2. Confirm `/meta` returns `"readOnlyMode": true` and all write capabilities are `false`.
3. Viewers and operators can still inspect jobs; administrators can still read the audit trail.
4. Revert after the freeze; no restart is required.

## Cloud Manager

- Add `io.github.rohithv16:aem-job-manager.all` (`<type>zip</type>`) to your project's `all` module
  (or upload the release zip in the pipeline's package step).
- Keep `.cloudmanager/java-version` at `21` unless deliberately moving the environment to Java 25.
- `ui.config` ships author configuration only; there is no `config.publish`, and a publish instance is
  detected at runtime and refuses every write.
- repoinit creates the service users on install but **no groups**: put your own group names into
  `viewerGroups`/`operatorGroups`/`adminGroups` and manage membership in your own config/repoinit.

## Dispatcher protection

The API is ordinary `.model.json` under the console page, and the stock AEMaaCS filter set allows that
shape:

```
/0101 { /type "allow" /extension "json" /selectors "model" /path "/content/*" }
```

A dispatcher not told otherwise will serve job data through the CDN. Copy
[`docs/dispatcher/ajm_filters.any`](../dispatcher/ajm_filters.any) into your dispatcher configuration
and include it **after** `default_filters.any` (Dispatcher uses last-match-wins); see [docs/dispatcher/README.md](../dispatcher/README.md)
for the exact order and verification. Every API response also sets `Cache-Control: no-store, private`
and `X-Content-Type-Options: nosniff`; headers are not a substitute for the deny rules.

Verify anonymity from outside AEM (CI or a synthetic check against the Dispatcher URL without a
session): a login redirect or `401`/`403` is protected; a `2xx` means the API is exposed. The console
does not probe its own public URL because an Author JVM behind IMS/VPN cannot reach it.

## Uninstall

Removing the package removes the bundle, the dashboard page and the OSGi configs. It does **not**
remove repository state under `/var/aem-job-manager` (see the stores above), the created service users
under `/home/users/system/aem-job-manager`, or groups you created and configured. Remove those
manually if required. Audit records are evidence; archive them before deleting the store.

## Topic scope and redaction

`topicPrefixes`, `topicMappings`, `hiddenTopics`, `topicOperatorGroups` and the `TOPIC_NOT_PERMITTED`
refusal are documented in
[topic-scoped-permissions.md — Topic-scoped permissions](../security/topic-scoped-permissions.md).
`redactPropertyPatterns` and the built-in credential floor are documented in
[property-redaction.md — Property redaction](../security/property-redaction.md).

## Deployment topology and the publish tier

`/meta` returns a `topology` descriptor: `profile` (`aemaacs`, `sdk`, `ams`, `unknown`), `tier`
(`author`/`publish`/`unknown`), `mutableApps`, `selfServiceConfig` and a `links` map. The probe upgrades the
profile only on positive evidence; an exception degrades to `unknown`. Instance facts use the
**service** resolver and are cached; permission-derived `links[*].enabled` flags are rebuilt from the
caller's resolver per request, with a `reason` when disabled. The SPA renders OSGi console, config
manager, CRX/DE and package manager links from those flags.

**What ships is author-only.** `ui.config` carries `config.author` and the shared `config` tree
(repoinit, service-user mapping); there is no `config.publish`, and the container is built with
`cloudManagerTarget=author`. The tier is a runtime fact: `DeploymentProfileService` classifies a
publish instance from the JVM run modes, and every write endpoint refuses with `403 TIER_READ_ONLY`
before resolving a job — including elevation revoke. On publish, readiness skips empty group lists
rather than warning; a manual publish install still needs its own `viewerGroups` to read anything.

`topologyOverride` is diagnostics only (`aemaacs`, `sdk`, `ams`, `unknown`, or `publish`); it is not
an OSGi key.

## Ownership profiles

Create an ownership rule:

```text
/conf/aem-job-manager/ownership/<site>
  topicPatterns   = ["com/acme/payroll/*"]
  owner           = "Payroll platform"
  supportContact  = "payroll@example.com"
  businessUnit    = "Finance"
  costCenter      = "CC-1042"
  slaMinutes      = 30
```

Jobs are annotated with `site`, `owner` and `slaBreached`; `list.csv` includes them, `scope=site:<id>`
filters by site, and an unowned out-of-the-box topic is owned by `Platform` (an unowned application
topic has no owner). The registry is annotation only and never gates an action. Nested prefixes
coexist (`com/acme/*` vs `com/acme/payroll/*`) and the longest prefix wins; two rules claiming a
topic at the same specificity are reported as a conflict by readiness. A pattern whose `*` is not
last (`com/acme/*/job`) is reported as unsupported; use a trailing `*` or an exact topic.

## Scheduled components

Six scheduled tasks. Three are registered programmatically with
`ScheduleOptions.canRunConcurrently(false)`; the two retention sweeps use the Sling Scheduler
whiteboard with `runOn=SINGLE`; the success digest is a Sling JobManager scheduled job.

| Task | Registration | Period | What it does |
| --- | --- | --- | --- |
| `audit.AuditRetentionTask` | Sling Scheduler whiteboard | `0 30 3 * * ?`, `runOn=SINGLE` | Purges audit day buckets older than `auditRetentionDays` |
| `service.RequestRetentionTask` | Sling Scheduler whiteboard | `0 15 * * * ?`, `runOn=SINGLE` | Deletes action idempotency records older than `requestRetentionHours` (fixed default 24) |
| `service.MetricsSamplerTaskImpl` | Programmatic | 60 s | Calls `MetricsService.recordIfDue` so snapshots land without console traffic |
| `service.ElevationExpiryTaskImpl` | Programmatic (`NOW(-1, 300)`, single instance) | 300 s | Clears lapsed per-user elevations and audits one `EXPIRED` row per holder |
| `service.InstanceRegistrationImpl` | Programmatic (`NOW(-1, 900)`) | 900 s | Writes bundle version and tier to `/var/aem-job-manager/instances/<slingId>` for version-skew and orphan detection |
| `service.SuccessDigestScheduler` + `service.SuccessDigestJobConsumer` | Sling JobManager scheduled job (`createJob(topic).schedule().cron(relaySuccessCron)`) + `JobConsumer` | cron, only when configured | Sends the batched digest of newly succeeded jobs when `relayEnabled` and `relayNotifySuccesses` are on and `relaySuccessCron` is non-blank and valid |

Quarantine capture is deliberately **not** on this list. `service.QuarantineJobChangeListener`
observes `/var/eventing/jobs/cancelled` in Sling's JCR job persistence and captures the failed job
on a single daemon worker within seconds, so no Sling Scheduler entry (and no
`/var/eventing/scheduled-jobs` node) is created. Activation runs one bounded `sweep()` to reconcile
failures committed while the bundle was stopped: at most 1000 jobs per failure state
(`ERROR`/`GIVEN_UP`/`DROPPED`, because `JobManager.findJobs` has no offset query) and a warning when
that cap is reached; there is no periodic sweep. An overflow, unparseable leaf, unresolved job or
unexpected worker exception asks for one more bounded sweep; a sweep never asks for another. A
manually stopped job is written to the same subtree as `STOPPED`, but stopping is an operator
action, not a failure, so it is never parked or notified. TTL and size-ceiling eviction runs after
sweeps and throttled capture batches, not on a timer, so on a quiet instance expired records stay
until the next capture or restart. This requires JCR job persistence (the AEM default): with
in-memory persistence there are no change events and only the activation sweep captures anything.

The whiteboard path requires a typed property: `"scheduler.concurrent:Boolean=false"`. Without
`:Boolean` DS publishes a `String`, the whiteboard logs `Property scheduler.concurrent is not of type
Boolean`, and the task is silently never scheduled; new tasks should schedule themselves
programmatically. `ElevationExpiryTaskImpl` runs on a single instance
(`onSingleInstanceOnly(true)`) so a lapse is audited once. The metrics sampler and instance
registration run on every pod; their single-writer guarantees live in the services (the interval
bucket for metrics; one node per `slingId` for instance registration).

## Request, elevation and quarantine stores

Stores under `/var/aem-job-manager`, written only by service users:

| Path | Purpose |
| --- | --- |
| `/var/aem-job-manager/requests/<requestId>` | Idempotency records for `POST …/api/action` and `POST …/api/trigger` (redrive `requestId` records share this tree). Claimed `IN_PROGRESS` before the call, completed with the serialized response; a replay returns the stored result, and a claim older than 120 s is abandoned. `RequestRetentionTask` deletes records older than `requestRetentionHours` (fixed 24). |
| `/var/aem-job-manager/elevation/<first 40 hex chars of sha256(userId)>` | One break-glass record per user (`userId`, `reason`, `ticket`, `grantedAt`, `expiresAt`, `revokedAt`). The child name is a hash because a user id may contain `/`, `@` or a space; the real id is a property compared on every read. `ElevationExpiryTask` clears lapsed properties and audits one `EXPIRED` row per holder; nodes are kept because deleting them needs `jcr:removeChildNodes`, which the service users do not hold. |
| `/var/aem-job-manager/quarantine/<fingerprint>/<jobId>` | Parked failure evidence. `QuarantineJobChangeListener` captures a failure from Sling's `/var/eventing/jobs/cancelled` persistence within seconds, with one reconciliation `sweep()` at activation (and one-shot resyncs after overflow/unresolved events). `quarantineRetentionDays` (14) and `quarantineMaxMegabytes` (64) evict old or oversized records after sweeps and throttled capture batches, not on a timer (best effort on a quiet instance). Granted to the write service user by repoinit. |

A reused request id for a different action or job is refused with `409 REQUEST_ID_REUSED`; a live
concurrent claim is `409 REQUEST_IN_PROGRESS`; an unwritable store is `503 REQUEST_STORE_UNAVAILABLE`
and nothing runs.

## Outbound notifications

See [notifications.md](./notifications.md).

## Orphaned jobs

Author pods recycle and scale in and out, so a job executing on a gone pod stays `ACTIVE` until the
platform notices or retries. `InstanceRegistrationImpl` upserts
`/var/aem-job-manager/instances/<slingId>` with `version`, `tier` and `lastSeen` every 15 minutes;
`ReadinessService.activeInstances(withinMillis)` returns ids seen in the last 30 minutes. Each job
row carries `createdInstance`, `targetInstance` and `orphaned`: `true` only when the job is
**non-terminal** and its executing instance is not active. The executing instance is
`targetInstance` when pinned; an unpinned job is never flagged (`createdInstance` is only the
enqueuing pod). If the registry cannot be read, `orphaned` is `false`.

Limits: the registry only knows instances running this bundle, and a 15-minute heartbeat means the
flag appears after roughly two missed beats. Acting on an orphaned job is an ordinary operator
decision with the ordinary policy gates. The table renders an `ORPHAN` pill; detail shows both ids.

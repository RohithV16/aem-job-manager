---
title: "Operations"
description: "Verify the install, monitor health, operate safely, deploy or remove, and reference runtime stores."
category: "Configuration and operations"
order: 1
landing:
  - group: inspect
    order: 1
    title: "Queue health and diagnostics"
    blurb: "Wait SLO, drain ETA, health report and resolver probes, without opening the Felix console."
---
# Operations

Runtime behavior after install, organized by task. Configuration keys and defaults live in
[configuration.md](../getting-started/configuration.md).

- **Verify** — [Check the install](#check-the-install-in-the-console), [Environment identity](#environment-identity)
- **Monitor** — [Observability](#observability), [Logs](#logs)
- **Operate** — [Performance](#performance), [Freeze procedure](#freeze-procedure)
- **Deploy and remove** — [Cloud Manager](#cloud-manager), [Dispatcher protection](#dispatcher-protection), [Upgrading and manual cleanup](#upgrading-and-manual-cleanup), [Uninstall](#uninstall)
- **Reference** — [Topic scope and redaction](#topic-scope-and-redaction), [Deployment topology and the publish tier](#deployment-topology-and-the-publish-tier), [Ownership profiles](#ownership-profiles), [Scheduled components](#scheduled-components), [Request, elevation and quarantine stores](#request-elevation-and-quarantine-stores), [Outbound notifications](#outbound-notifications)

## Check the install in the console

Open **Tools → General → Job Manager** and choose **About**. The readiness doctor is the first
check: a `PASS` row confirms the configured groups, service users and write paths resolve; a `FAIL`
row names the broken thing and its fix. The same rows back `/api/health.model.json`. The Tools entry
is at `/apps/cq/core/content/nav/tools/general/aem-job-manager` and the console page is at
`/apps/aem-job-manager/content/dashboard.html`.

The add-on creates **no groups**. With all three group lists empty, only `admin` can read data;
everyone else gets a `403` naming the three keys, and the readiness doctor FAILs with the same
keys — that is the shipped default, not a defect.

<figure class="ajm-shot">
  <img src="../website-assets/console/console-about-diagnostics.webp" alt="About view with the expanded redacted Diagnostics report, Query limits, Edge protection and API surface panels; Copy JSON and Download JSON controls sit above the results." width="1440" height="900" loading="lazy" decoding="async" />
  <figcaption><b>About diagnostics.</b> The expanded redacted report lists role resolution, audit writability, service users, audit probe, topic catalog and emitted config keys, with Copy JSON and Download JSON above it.</figcaption>
</figure>

If the console will not load, use the exporter fallback with an authenticated session:

```text
/apps/aem-job-manager/content/dashboard/jcr:content/api/health.model.json
/apps/aem-job-manager/content/dashboard/jcr:content/api/meta.model.json
```

Expected: `health.model.json` returns `status: UP` (or `DEGRADED` — on a fresh install with default
empty group lists it returns HTTP `200 DEGRADED` because readiness `FAIL` surfaces as platform
`WARN` and `audit-write` is `UNKNOWN` until the first durable write) with a real `instanceId` and
`jobManagerAvailable: true`; `meta.model.json` returns your role, topics and capabilities; the page
returns `200` and loads the `aem.jobmanager.dashboard` clientlib.

## Environment identity

`environmentLabel` labels the deployment (for example `{ "environmentLabel": "$[env:AJM_ENVIRONMENT_LABEL]" }`);
AEM substitutes `$[env:...]` at config-install time. A placeholder still literal at runtime is a
configuration error: one WARN at activation, `/meta` and `/health` report
`environment.unresolved=true`, **Admin** shows `environment unresolved` in its Instance card, About
shows a banner, and readiness reports a FAIL. The console display, audit rows/CSV and the audit CSV
filename use the `unresolved` stamp; `list.csv` (`aem-job-manager-jobs.csv`) and `queue.csv`
(`aem-job-manager-queues.csv`) use fixed filenames. Audit CSV filenames sanitize non-placeholder
stamps by replacing characters outside `[A-Za-z0-9._-]` with `_`, stripping leading `.`, treating
values containing `$[` as `unresolved`, and truncating to 60 characters (defaulting to
`unconfigured` when empty). `/meta` and `/health` still carry
the literal `environment.label` string, which should be treated as misconfiguration.
`AuditServiceImpl.append()` stamps `metadata.environment` when the label is configured or
unresolved; with the default empty label, `unconfigured` adds none.

## Observability

### One line per API request

`RequestCorrelationFilter` (`api.support`) wraps the console API tree and logs one JSON line per
request on `io.github.rohithv16.aem.jobmanager.access` at **DEBUG** (`msg=api.request`, with
`requestId`, `user`, `operation`, `outcome`, `status`, `durationMs`, `tier`, `instanceId`, `path`).
Enable DEBUG on that logger in Log Support for an access trail. The response carries
`X-AJM-Request-Id`; the id is in the request MDC and stamped on every API-request audit row as
`metadata.requestId` (including `FORBIDDEN` refusals and the logger sink line; system rows such as
`PURGE`/`RETENTION` have no request id). A client-supplied `X-AJM-Request-Id` header must match
`^[A-Za-z0-9][A-Za-z0-9._:-]{0,63}$`; an unsafe value is replaced by a UUID. Body idempotency keys
follow their endpoint contracts: `POST /api/action` and `/api/trigger` require a UUID and record it
as `metadata.idempotencyKey`, while quarantine redrive accepts up to 128 characters (an invalid or
reused-for-another-record key is handled as documented under the stores below). The filter also
enforces per-user API rate limiting via `ApiSupport.enforceRateLimit(...)`, short-circuiting with
`429 TOO_MANY_REQUESTS` and a `Retry-After` header (see
[API reference](../reference/api.md) for the per-JVM limits).

### Console health report

There are no Sling `HealthCheck` services and no metrics sampler, snapshot store or Prometheus
endpoint. `/api/health.model.json` carries a `console` block with `status`, `fail`, `warn`, `unknown`,
`generatedAt` and `rows[]`; About renders those rows verbatim. Queue rows and the console status
derived from them are scoped to the caller's topic prefixes, so a scoped viewer never sees hidden
or out-of-scope queue names or wait breaches. Each row carries a `scope`:

| Scope | Describes | Result |
| --- | --- | --- |
| `console` | this bundle and its audit path: JobManager service, durable JCR store, side sinks and runtime durable-write health | `FAIL` means the console is broken |
| `platform` | readiness findings and queue wait SLO rows | readiness FAILs and queue breaches surface as `WARN`, or `UNKNOWN` when no check/sample can decide |

Rules the implementation enforces:

- A row that cannot decide returns **UNKNOWN**, never `PASS` (an all-skipped readiness report, no
  waiting job to measure, no sink evaluated); readiness with only some checks SKIPped still reports
  `PASS` when the rest pass. `status` ranks FAIL over WARN over UNKNOWN over PASS.
- The **durable audit writes** row is `UNKNOWN` until the first durable write since this instance
  started, `PASS` after the last one succeeded and `FAIL` (with a redacted error and consecutive
  failure count) after one failed; the next success recovers it to `PASS`. It is an in-memory
  signal, not a sampler or a metrics endpoint.
- **The endpoint's own status follows the console.** A console `FAIL` is `status: DEGRADED` with HTTP
  **503**; a console `WARN` or `UNKNOWN` is `DEGRADED` with HTTP **200**. Only `PASS` reads `UP`, so an
  all-unknown console is degraded, not green. A missing `JobManager` is always `503 DEGRADED`. Monitor
  on `status` (or the HTTP code), not `jobManagerAvailable`. The response carries
  `monitor.key = "status"` and a `reason`.

### Queue wait SLO

Sampling is on demand: `QueueHealthService.board()` reuses its cached sample while younger than
`queueBoardStaleAfterSeconds` (default 180) and takes one fresh bounded sample synchronously on the
first call or after the cache expires. There is no background sampler; `/api/queue.model.json`, About,
the CSV, console health rows and diagnostics all read the board, so a request at most pays for one
sample per cache window (50 waiting jobs per topic, 16 topics per queue). The board carries `stale`,
`ageMs`, `staleAfterMs` and `sampleDurationMs`; a failed sample records an `UNKNOWN`, `stale:true`
board that is reused until the cache window passes (there is no shorter backoff on failure, so
raising `queueBoardStaleAfterSeconds` extends outage blindness after a transient exception), and
the health row is UNKNOWN.

Queue topics configured with Sling wildcards (`*`, a trailing `*` such as `com/acme/*`, or a trailing
`.` package matcher) are never passed to `JobManager.findJobs` literally: the board samples all topics
with a null topic and keeps only jobs whose queue name matches, just like the default `*` queue.

`queueWaitSloMs` (OSGi, default 300000 ms = 5 min, clamped to 1000 ms–1 day) is the target for
**created → processing start, per queue**, over jobs waiting at sample time: wait so
far for queued jobs and served wait for active jobs. The board reports `PASS`, `BREACH`, `NO_DATA`
or `UNKNOWN` per queue; `NO_DATA` means nothing was waiting and renders neutral.

Per queue the board also reports depth, active count, derived arrival/completion rate, wait
p50/p95/oldest (p95 needs at least 20 samples), average service time, drain ETA (absent when nothing
is waiting or the completion rate is unknown/zero), and a `stalled` badge when work is waiting and
nothing completed since the previous sample. Burn-rate windows (5 m and 60 m) are fixed 60-slot
rings per queue; state is capped at 64 queues (retired/ephemeral queue names are not evicted
until bundle restart) and the sample at 50 jobs per topic / 16 topics per
queue. Stall detection needs two samples; because sampling is on demand, a stopped consumer becomes
visible when the board is read again after the cache window (`queueBoardStaleAfterSeconds`, default
180 s). Drain ETA is clamped at 30 days (`drainEtaCapped=true`, UI renders `> 30 d`).
`/api/queue.csv` exports the same rows and sets `X-Queue-Slo-State`, `X-Queue-Board-Stale`,
`X-Queue-Board-Age-Ms`, `X-Queue-Board-Truncated` and, when the board carries notes,
`X-Queue-Board-Notes` (header-safe sanitized text). A successful export always records an `EXPORT`
audit event (`auditExports` is fixed on in this build).

### Audit sinks and retention

`auditSinks` selects sinks; `jcr` is the durable default and the only one that gates a write.
Readiness reports a FAIL when the configured sinks could accept no record, a WARN for unregistered
ids and for sink-only setups without a durable store.

| Sink | Behavior |
| --- | --- |
| `jcr` | `/var/aem-job-manager/audit`, one commit per record |
| `logger` | one NDJSON line per record on `io.github.rohithv16.aem.jobmanager.audit.sink` |

Write-ahead semantics: **the durable JCR commit gates writes.** When `jcr` is enabled, an action is
refused if the `INTENT` row cannot be committed, regardless of what the side sinks reported. Sinks
fan out strictly after a successful commit; their failures are counted per sink and surface as
health WARN but cannot change an action's outcome. Removing `jcr` is an explicit sink-only
deployment; the surviving sinks become the only acknowledgement and console health reports the
durable store as FAIL.

SIEM forwarding is the `logger` sink plus the platform log forwarder; keep `jcr` on for the durable
store and keep the forwarded NDJSON copy as the auditor's tamper-evident system of record. There is no HTTP audit transport — the only outbound HTTP is the notification relay.
`auditSinkTimeoutMs` (fixed 2000) is enforced by the dispatcher on a bounded pool. Sink health and
last error appear in `/api/diagnostics.model.json` (`sinks[]`) and console health rows.

`AuditRetentionJobExecutor` is the only caller of `AuditService.purge(int)` and runs on `auditRetentionCron` (default 03:30) on a
single cluster member. It writes a fail-closed `PURGE` `INTENT` row, removes day buckets older than
`auditRetentionDays`, and logs `Audit retention complete: N day bucket(s), M record(s) removed;
K bucket(s) failed`. A bucket Oak refuses to delete is counted in `K`; the rest still runs. The same
run independently deletes console idempotency records older than `requestRetentionHours` (fixed 24)
and calls `ElevationService.lapsed()` to read lapsed elevation records, audits one `ELEVATION` /
`EXPIRED` row per lapsed holder, and clears each record with `clearLapsed(state)` only after its
row is stored (revoked records are cleared by `clearRevoked()` without an `EXPIRED` row). Request cleanup records its own `RETENTION` outcome (`OK`) only when records are removed, or `ERROR` when the retention setting cannot be read or the store sweep fails; a zero-removal run writes no `RETENTION` row. The same run also calls `QuarantineService.evict()` in an isolated sweep;
a failure in any sweep never skips the others, though any sweep failure (`failures > 0`) returns
`failed()` so the Sling queue retries all four sweeps (producing duplicate `PURGE` rows until the
failing sweep is resolved). There is no manual purge endpoint, console control or
relay path: the Audit and Admin views only display the configured retention window. Tamper evidence
is the external NDJSON copy, not the JCR store.

`POST …/api/quarantine {"action":"redact","id":"…","reason":"…"}` clears `resultMessage`, `stack`,
`logTail` and the properties map in place (audited `REDACT`/`REDACTED`) and states whether the node
is versionable and that earlier backups still hold the value.

### Diagnostics

`/api/diagnostics.model.json` is administrator-only and read-only. It reports role derivation,
service-user resolution, CSRF enforcement (SKIP: enforced by the platform), JobManager bounds, catalog
size, an audit write probe, query-cost hints and the allowlisted effective settings
(`settingsKeys`); credential-bearing settings are excluded by construction and the
user/group/service-user identifiers plus check detail and fix strings are redacted with the
job-detail redactor. It also carries `serviceUser.split[]` (resolved user per
subservice) and `serviceUser.probes[]` (12 `hasPermission` checks run as the resolved service users).
All 12 should be `ok:true`; a `false` means repoinit did not apply or the mapping is stale, and a
missing subservice is a FAIL, never a silent fallback. `audit.writeHealth` reports the in-memory
durable-write outcome (UNKNOWN/PASS/FAIL with a redacted error), and `quarantine` reports the
effective retention days, the effective clamped ceiling and the current stored payload bytes
(same measure as the ceiling) with percent used; a broken store walk degrades only that block to
`sizeBytes: null` plus an `error`.

## Logs

The package logs under `io.github.rohithv16.aem.jobmanager`:

| Logger | What it tells you |
| --- | --- |
| `...jobmanager.api` | Servlet errors, request failures |
| `...jobmanager.access` | Per-request JSON access line at DEBUG (see Observability) |
| `...jobmanager.audit.sink` | One NDJSON audit record per line when the `logger` sink is enabled |
| `...service.impl.JobQueryServiceImpl` | JobManager query failures |
| `...service.impl.JobControlServiceImpl` | Stop/retry/remove/requeue failures |
| `...audit.impl.AuditServiceImpl` | Audit store and service-resolver failures |
| `...audit.AuditRetentionJobExecutor` | Nightly retention results, skipped INTENT and failures |
| `...service.impl.QueueHealthServiceImpl` | Queue sampling failures |
| `...service.QuarantineJobChangeListener` | Failure capture from job persistence, queue overflow/reconciliation, and worker failures |

### Known log messages

**`Unable to write audit event <action>` with `No readable ancestor for /var/aem-job-manager/...`** —
the audit service user cannot read the audit path. Check that `/var/aem-job-manager/audit` exists
and that `aem-job-manager-audit` can `jcr:read` and `jcr:addChildNodes` on it (the repoinit creates
the `/var/aem-job-manager` ancestors and intentionally denies `jcr:read` on the root), then re-apply
`ui.config` if the ACLs are missing.

**`Unable to write audit event <action>` on a missing day/year node** — the audit service user
lacks `jcr:nodeTypeManagement` or `jcr:addChildNodes` on `/var/aem-job-manager/audit`; the repoinit
grants both.

**`JSC_PARSE_ERROR` / `GCCScriptProcessor ... 1 error(s)`** — AEM's GCC minifier cannot parse the
modern React bundle. The client library sets `jsProcessor="[min:none]"`; keep it.

**`Operations on out-of-the-box jobs are disabled.` / `OOTB_PROTECTED` (outcome `FORBIDDEN`)** —
expected when `allowOotbOperations=false`. Configure your application topic prefixes, or explicitly
enable OOTB operations.

**Bundle stays in `Installed` state after a package install** — the Sling installer can skip an
unchanged bundle version; restart the bundle from the Felix console.

**The job list is empty and no detail opens** — the list endpoint returns `ACTIVE` and `QUEUED`
jobs plus retained Sling history (`SUCCEEDED`, `FAILED`, `STOPPED`). If `pagination.available` is
`0`, no jobs match on that instance.
A `400 Invalid recursion selector value 'model'` means the Sling Models exporter is not registered
(check the bundle's `Sling-Model-Classes` header and the installed `components/api/list` and
`components/api/detail` resources). A `404 NOT_FOUND` means the job is no longer in the JobManager,
or is hidden or outside the caller's topic scope.

**`Job Manager` does not appear under Tools** — the nav entry uses a `mode="merge"` filter on
`/apps/cq/core/content/nav/tools/general` plus a child filter for
`/apps/cq/core/content/nav/tools/general/aem-job-manager`; merge mode keeps the existing General
entries intact. Do not replace it with a plain filter root.

**`The audit trail requires the administrator role`** — expected for viewers and operators. Add the
user to a configured `adminGroups` group, or use `admin`. The add-on creates no
`aem-job-manager-admins` group.

## Performance

`maxQueryLimit` (OSGi-configurable, default 1000) bounds jobs per topic query;
`maxExportRows` (default 5000) caps `list.csv` and `audit.csv`. `audit.csv` reports partial results
in `X-Audit-Truncated` plus total/returned headers, and `list.csv` in `X-Jobs-Returned`/
`X-Jobs-Available` plus `X-Jobs-Truncated` (`true` when the Sling scan window was capped or the export
hit the row cap). `queryCacheSeconds=3` memoizes identical list queries in-bundle, and responses
are never browser-cached (`Cache-Control: no-store, private`); the UI virtualizes the table.
Auto-refresh (off / 5 / 10 / 30 / 60 s, default 30 s) applies to the job list, open job detail and
pinned jobs; list polling shortens to at most 5 s while active or queued jobs exist, an open
non-terminal detail polls at 5–10 s scaled by the preference, and pinned jobs poll at
max(20 s, the preference). Those queries pause while the tab is hidden and stop when auto-refresh
is off. The queue board is read once per static About visit without a background interval. Audit
reads are capped at 90 days per query. See
[configuration.md](../getting-started/configuration.md#tuning-and-storage-limits).

## Freeze procedure

1. Set `readOnlyMode` to `true` in the OSGi config and revoke any live elevation grants. An
   administrator can otherwise still open a break-glass window (or continue an active one).
   There is no separate elevation kill-switch: for a hard freeze, also remove console users from
   configured administrator groups and do not use the built-in `admin` user for console access
   (it is always an administrator and can still open a window while `readOnlyMode` is true, so
   restrict its credentials for the freeze).
2. Confirm `/meta` returns `"readOnlyMode": true` and all write capabilities are `false` (with no
   live grant).
3. Viewers and operators can still inspect jobs; administrators can still read the audit trail.
4. Revert after the freeze; no restart is required.

## Cloud Manager

- Embed `io.github.rohithv16:aem-job-manager.all` (`<type>zip</type>`) in your project's `all`
  module: declare the dependency in `all/pom.xml` (or inherit it from your parent POM) **and** add a
  FileVault `<embedded>` entry to the `all` module's `filevault-package-maven-plugin` configuration
  targeting `/apps/<your-project>-packages/application/install`, with a matching filter root in
  `filter.xml`. A dependency without `<embeddeds>` does not put the package into your `all` zip.
- Keep the target under an `install` folder; installing the consumer `all` package then installs
  the embedded `aem-job-manager.all` zip and its nested `ui.apps`/`ui.config` packages and core
  bundle. Full snippet in
  [install.md — Embed in your AEM project](../getting-started/install.md#embed-in-your-aem-project).
- Maven Central can lag GitHub Releases. Use the latest version actually published on Maven Central
  (the dependency snippets in the README and install guide are pinned there); a new GitHub tag is
  not on Central until a release runs with `maven_central` selected (the release profile
  auto-publishes and waits for publication).
- Keep `.cloudmanager/java-version` at `21` unless deliberately moving the environment to Java 25.
- `ui.config` carries `config.author` plus the shared `config` tree (repoinit, service-user mapping,
  queue config), which runs on author and publish; it ships no `config.publish`. The `all` container
  package is built with `cloudManagerTarget=author`, and a publish instance is detected at runtime
  and refuses every write.
- repoinit creates the service users on install but **no groups**: put your own group names into
  `viewerGroups`/`operatorGroups`/`adminGroups` and manage membership in your own config/repoinit.

## Dispatcher protection

The API is ordinary `.model.json` under the console page. A standard Cloud Manager install is
author-only (`cloudManagerTarget=author`) and Author is not fronted by the publish Dispatcher, but
a non-standard Dispatcher-fronted install or a project `filters.any` with broad `.model.json` or
`/apps/*` allows (for example the archetype's editable `/0101` `/content/*` sample for a console
mounted under `/content/...`) can expose job data through the CDN. For those installs, copy
[`docs/dispatcher/ajm_filters.any`](../dispatcher/ajm_filters.any) into your dispatcher configuration
and include it **last** in `filters.any`, after `default_filters.any` and any project allow rules
(Dispatcher uses last-match-wins); see [docs/dispatcher/README.md](../dispatcher/README.md) for the
exact order and verification. Every API response also sets `Cache-Control: no-store, private` and
`X-Content-Type-Options: nosniff`; headers are not a substitute for the deny rules.

Verify anonymity from outside AEM against the tier where the console is served (CI or a synthetic
check without a session): a login redirect, `401`/`403`/`404` or another non-JSON response is
protected; a `2xx` JSON response means the API is exposed. The console does not probe its own public
URL because an AEM JVM behind IMS/VPN cannot reach it.

## Upgrading and manual cleanup

Earlier releases created and granted two repository stores that this build no longer uses:
`/var/aem-job-manager/metrics` (metrics snapshots) and `/var/aem-job-manager/instances` (instance
heartbeats). Repoinit no longer creates or grants either path, and the metrics sampler, Prometheus
endpoints, instance registry, instance view, orphaned-job flag, manual audit purge endpoint and
scheduled elevation expiry task are removed. Existing repository nodes are **left untouched** by
the upgrade; there is no automatic cleanup. If you do not need the historical nodes, back them up
and delete `/var/aem-job-manager/metrics` and `/var/aem-job-manager/instances` manually (for
example in CRX/DE) after the new bundle is active on every pod. The removed OSGi keys
(`metricsIntervalSeconds` and any fixed metrics settings) no longer exist; remove stale values from
hand-maintained configuration files. The separate scheduled elevation-expiry task is gone too:
elevation expiry now runs inside the nightly `AuditRetentionJobExecutor` beside audit and request retention
and audits one `EXPIRED` row per lapsed holder. Earlier releases also created legacy console groups
(`aem-job-manager-viewers`/`-operators`/`-admins`) and their `/apps/aem-job-manager` ACEs; they are no
longer created or read, and existing ones can be cleaned up as described in
[access-control.md — Upgrading from a release that shipped groups](../security/access-control.md#upgrading-from-a-release-that-shipped-groups).

## Uninstall

Removing the package removes the bundle, the dashboard page and the OSGi configs. It does **not**
remove repository state under `/var/aem-job-manager` (see
[the stores](#request-elevation-and-quarantine-stores)), the created service users under
`/home/users/system/aem-job-manager`, repository state under `/conf/aem-job-manager` (ownership
profiles and shared views), or groups you created and configured. Remove those manually if
required. Audit records are evidence; archive them before deleting the store. If you upgraded an
older instance, also remove the legacy `/metrics` and `/instances` subtrees and legacy groups as
described above.

Two repo-owned Sling scheduled-job entries can remain in the persistent Sling JobManager store under
`/var/eventing/scheduled-jobs` after the package is removed. Their nodes are named by Sling schedule
id, so identify them by the `event.job.topic` property:

- `io/github/rohithv16/aem/jobmanager/audit-retention`
- `io/github/rohithv16/aem/jobmanager/success-digest`

The audit-retention schedule always survives deactivation; the success-digest schedule survives
while the digest remains enabled and valid. Both are cluster-wide and deliberately left in place so
a rolling restart cannot remove them. On uninstall, after the package is removed, clean up those nodes so
no orphan nightly/cron jobs fire against missing consumers. Run the scoped helper in dry-run mode first
(it lists only entries with these two topics and removes nothing without `--delete` plus a
confirmation, or `--delete --yes` for automation):

```bash
./scripts/cleanup-scheduled-jobs.sh
./scripts/cleanup-scheduled-jobs.sh --delete   # asks y/N before removing the listed nodes
```

The helper uses plain HTTP only (default `localhost:4502`, `admin:admin`), requires `python3`, and
accepts `--host`, `-p`/`--port`, and `AEM_HOST`/`AEM_PORT`/`AEM_USER`/`AEM_PASSWORD`. For HTTPS
instances, remove the nodes via CRX/DE or `curl`.

Or remove the matching nodes under `/var/eventing/scheduled-jobs` manually through CRX/DE after
checking that each node's `event.job.topic` is one of the two topics above (or unschedule them through
the Sling JobManager console). Re-run the dry-run list afterwards to confirm both topics are absent.
Never run this cleanup during a rolling restart; only remove the schedules as part of an uninstall.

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
rather than failing (all empty) or warning (some empty); a manual publish install still needs its
own `viewerGroups` to read anything.

`topologyOverride` is a reserved/unwired diagnostic field (`aemaacs`, `sdk`, `ams`, `unknown`, or
`publish`) that is hard-coded empty in production builds and only mocked in tests; it is not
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

Two scheduled components ship. The nightly retention task is the only scheduled job that runs by
default; the success digest is opt-in and creates **zero** schedules in the shipped configuration.

| Task | Registration | Period | What it does |
| --- | --- | --- | --- |
| `audit.AuditRetentionScheduler` + `audit.AuditRetentionJobExecutor` | Sling JobManager scheduled job (`createJob(topic).schedule().cron(auditRetentionCron)`) + `JobExecutor` | `auditRetentionCron` (default `0 30 3 * * ?`; invalid fails closed) | The only caller of `AuditService.purge(int)`: purges audit day buckets older than `auditRetentionDays`, independently deletes action/trigger and redrive idempotency records older than `requestRetentionHours` (fixed default 24) from both request trees, expires lapsed elevation records (`expiresAt <= now`), auditing one `EXPIRED` row per lapsed holder, and calls `QuarantineService.evict()` so `quarantineRetentionDays` / `quarantineMaxMegabytes` are enforced even on quiet instances. Readiness reports the schedule and the last run. |
| `service.SuccessDigestScheduler` + `service.SuccessDigestJobExecutor` | Sling JobManager scheduled job (`createJob(topic).schedule().cron(relaySuccessCron)`) + `JobExecutor` | cron, only when configured | Sends the batched digest of newly succeeded jobs when `relayEnabled` and `relayNotifySuccesses` are on and `relaySuccessCron` is non-blank and valid |

No other tasks exist: there is no metrics sampler, separate elevation expiry task, instance
registration heartbeat or separate request-retention task.

Quarantine capture is deliberately **not** on this list. `service.QuarantineJobChangeListener`
observes `/var/eventing/jobs/cancelled` in Sling's JCR job persistence and captures the failed job
on a single daemon worker within seconds, so no Sling Scheduler entry (and no
`/var/eventing/scheduled-jobs` node) is created. Activation runs one bounded `sweep()` to reconcile
failures committed while the bundle was stopped: at most 1000 jobs per failure state
(`ERROR`/`GIVEN_UP`/`DROPPED`, because `JobManager.findJobs` has no offset query) and a warning when
that cap is reached; there is no periodic sweep. An overflow, unparseable leaf, unresolved job or
unexpected worker exception asks for one more bounded sweep; a sweep never asks for another. A
manually stopped job is written to the same subtree as `STOPPED`, but stopping is an operator
action, not a failure, so it is never parked or notified. TTL and size-ceiling eviction also runs
after sweeps and throttled capture batches for prompt cleanup, and the nightly
`AuditRetentionJobExecutor` calls `QuarantineService.evict()` in an isolated sweep, so expired or
oversized records are reclaimed even on a quiet instance (a quarantine eviction failure logs WARN and
never skips the other retention sweeps). This requires JCR job persistence (the AEM default): with
in-memory persistence there are no change events and only the activation sweep captures anything.

`AuditRetentionScheduler` registers the nightly job on activation via
`jobManager.createJob(topic).schedule().cron(auditRetentionCron).add()` and replaces any existing
schedule for its topic; `AuditRetentionJobExecutor` is the matching `JobExecutor`. The cron is the
`auditRetentionCron` OSGi key (default `0 30 3 * * ?`); an invalid value fails closed, and a
configuration change reschedules the job. Deactivation always leaves the cluster-wide schedule in
place so a rolling restart cannot remove it; activation or modification clears a leftover schedule
when the cron is invalid. The schedule is cluster-wide in Sling's scheduled-job store, so
one job runs per nightly trigger; its `PURGE` rows (and `RETENTION` rows when request records were
removed or cleanup failed) leave the nightly audit trail.
Readiness `retention` and the diagnostics `retention` section report whether the schedule exists and
the last run's outcome/time recorded by this instance.

`ui.config` also ships a dedicated Sling queue configuration,
`ui.config/src/main/content/jcr_root/apps/aem-job-manager/osgiconfig/config/org.apache.sling.event.jobs.QueueConfiguration~aem-job-manager.cfg.json`. It
routes `io/github/rohithv16/aem/jobmanager/*` — the audit-retention and success-digest topics and
future repo-owned jobs — to the `AEM Job Manager` `ORDERED` queue (`queue.maxparallel=1`,
`queue.retries=3`, `queue.retrydelay=60000`, `queue.priority=NORM`, `queue.keepJobs=false`,
`service.ranking=10`) instead of the Sling default queue. The repo's jobs therefore run serially and
appear as their own row on the queue health board.

## Request, elevation and quarantine stores

Stores under `/var/aem-job-manager`, written only by service users:

| Path | Purpose |
| --- | --- |
| `/var/aem-job-manager/requests/<requestId>` | Idempotency records for `POST …/api/action` and `POST …/api/trigger`. Claimed `IN_PROGRESS` before the call, completed with the serialized response; a replay returns the stored result, and a claim older than 120 s is abandoned. The nightly `AuditRetentionJobExecutor` deletes records older than `requestRetentionHours` (fixed 24) from this tree and the redrive tree, independently of the audit purge. |
| `/var/aem-job-manager/redrive-requests/<requestId>` | Quarantine redrive (`POST …/api/quarantine`) idempotency records, claimed and completed the same way; the nightly `AuditRetentionJobExecutor` sweeps this tree with `/var/aem-job-manager/requests`. |
| `/var/aem-job-manager/elevation/<first 40 hex chars of sha256(userId)>` | One break-glass record per user (`userId`, `reason`, `ticket`, `grantedAt`, `expiresAt`, `revokedAt`). The child name is a hash because a user id may contain `/`, `@` or a space; the real id is a property compared on every read. Lapsed and revoked records are refused on read immediately; the nightly `AuditRetentionJobExecutor` lists lapsed records with `ElevationService.lapsed()`, audits one `ELEVATION` / `EXPIRED` row per lapsed holder, then clears audited properties with `clearLapsed(state)` (keeping the node, because deleting them needs `jcr:removeChildNodes`, which the service users do not hold); a failed audit leaves the record for retry, active elevations are untouched and `clearRevoked()` clears revoked records without an `EXPIRED` row. |
| `/var/aem-job-manager/quarantine/<fingerprint>/<sanitized-jobId>` | Parked failure evidence (job-id characters outside `[A-Za-z0-9_.-]` become `_`; use the returned `id`). `QuarantineJobChangeListener` captures a failure from Sling's `/var/eventing/jobs/cancelled` persistence within seconds, with one reconciliation `sweep()` at activation (and one-shot resyncs after overflow/unresolved events). `quarantineRetentionDays` (14) and `quarantineMaxMegabytes` (64) evict old or oversized records after sweeps and throttled capture batches, and the nightly `AuditRetentionJobExecutor` also runs `QuarantineService.evict()` so the bounds hold on quiet instances. Granted to the write service user by repoinit. |

For action and trigger, a reused request id for a different payload is refused with `409
REQUEST_ID_REUSED` and a live concurrent claim is `409 REQUEST_IN_PROGRESS`; a store failure before
execution is `503 REQUEST_STORE_UNAVAILABLE` and nothing runs, while a store failure after the
action or job already ran also answers `503` (a retry may then return `409
REQUEST_APPLIED_UNRECORDED`). Quarantine redrive stores its idempotency record in the
`redrive-requests` tree under an escaped form of `requestId`, and reusing a redrive `requestId` for
another quarantine record answers `200` with `outcome: REFUSED` rather than `409`. The quarantine
child is the sanitized job id, not the literal `<jobId>`.

## Outbound notifications

See [notifications.md](./notifications.md).

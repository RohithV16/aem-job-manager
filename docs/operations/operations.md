# Operations

## Toolchain

| Component | Version |
| --- | --- |
| Java | 21 (`.cloudmanager/java-version` = `21`) |
| Maven | 3.9+ |
| AEM SDK | 2026.10+ (Java 21 runtime by default) |
| Node (frontend only) | 22.14+ |
| React | 19 |
| Vite | 6 |

`maven.compiler.release` is `21`, and the pipeline builds with JDK 21. That is deliberately the
conservative pair: in Cloud Manager, selecting JDK 25 in `.cloudmanager/java-version` also opts the
target environment into the Java 25 **runtime**, whatever bytecode is emitted. An add-on installed
into somebody else's pipeline must not migrate their runtime as a side effect of a build. Use JDK 25
locally, and the `java25` profile when every target environment has opted in:

```bash
mvn clean install -Pjava25
```

The `java21` profile is kept as an explicit alias for the default. The local AEM SDK on this
machine runs Java 21; a Java 25 bundle fails to resolve with `osgi.ee ... version=25`. That is why
the shipped artifact stays on Java 21 bytecode; the enforcer accepts any JDK 21 or newer, so a
JDK 25 build of the default profile still works.

Java 25 is supported by AEM Cloud Service builds and runtime as of the 2026.11 release, and the
AEMaaCS SDK supports it locally since 2026.10. Move `.cloudmanager/java-version` to `25` once you
*intend* to move the environment's runtime: the file controls the runtime opt-in, not just the
build image. The SDK must be release 28386 or later.

## Build

```bash
export JAVA_HOME=/opt/homebrew/opt/openjdk@21
mvn clean install
```

What happens:

1. `ui.frontend` runs `npm ci` and `npm run build`, which runs `tsc --noEmit`, the Vite build and
   `ui.frontend/scripts/publish-clientlib.mjs` (which copies the clientlib).
2. The built `js/app.js` and `css/app.css` are copied to
   `ui.apps/.../clientlibs/jobmanager-dashboard`.
3. `core` compiles the bundle with bnd metadata.
4. `ui.apps` and `ui.config` are packaged.
5. `all` embeds everything into `all/target/aem-job-manager.all-<version>.zip`.

The Maven build uses `frontend-maven-plugin`; it downloads its own Node. `npm ci` runs from the
lockfile, so the frontend is reproducible without a global Node install.

## Local deployment

```bash
# whole package — the profile lives in the `all` module, so run it from the repository root
mvn clean install -PautoInstallSinglePackage

# only the bundle
mvn clean install -pl core -PautoInstallBundle

# only a content package
mvn clean install -pl ui.apps -PautoInstallPackage

# the same package into a local publish instance (port 4503) — the tier is detected there and
# every write is refused; no separate publish configuration ships
mvn clean install -PautoInstallPackagePublish
```

The default target is `http://localhost:4502`, user `admin`. Override with `-Daem.host=...` and
`-Daem.port=...`. Never commit local credentials.

Only the `all` package creates the `jcr:content/api` child nodes. A `-PautoInstallBundle` install
updates the Java code and leaves the page without its endpoints — reinstall `all` when the console
answers 404 for every `.model.json`.

Manual upload:

```bash
curl -u admin:admin \
  -F file=@all/target/aem-job-manager.all-1.0.0-SNAPSHOT.zip \
  -F name=aem-job-manager.all.zip \
  -F force=true -F install=true \
  http://localhost:4502/crx/packmgr/service.jsp
```

## Post-install checks

```bash
# authenticated session required
curl -u admin:admin http://localhost:4502/apps/aem-job-manager/content/dashboard/jcr:content/api/health.model.json
curl -u admin:admin http://localhost:4502/apps/aem-job-manager/content/dashboard/jcr:content/api/meta.model.json

# page and client library
curl -o /dev/null -w '%{http_code}\n' -u admin:admin \
  http://localhost:4502/apps/aem-job-manager/content/dashboard.html
```

Expected:

- `health.model.json` returns `status: UP` (or `DEGRADED` with HTTP 200/503 — see below), a real
  `instanceId`, and `jobManagerAvailable: true`.
- `meta.model.json` returns your role, topics and capabilities.
- The page returns `200` and includes `aem.jobmanager.dashboard` in the head.
- The Tools entry is at `/apps/cq/core/content/nav/tools/general/aem-job-manager`.

The add-on creates **no groups**. Permissions come only from `viewerGroups`, `operatorGroups` and
`adminGroups` in the configuration, and the names are your organization's. With all three empty
(the shipped state) only the AEM `admin` user can read console data, everyone else gets a `403`
naming the three keys, and the readiness doctor FAILs with the same three keys — that is the
product, not a defect. Point `viewerGroups` at a group you already manage to open it up. See
`docs/security/access-control.md` for the model and why the shell is readable by `everyone` while the data is
not. No publish configuration ships: a publish instance is detected at runtime and creates no
groups either.

`health.model.json` also carries the readiness doctor (`readiness.checks[]`). A `FAIL` row names the
broken thing and its fix. The same rows are the `AEM Job Manager readiness` Sling health check, so
the platform health console and a monitoring probe see them too.

## Topic scope

Topic-scoped operator permissions (`topicOperatorGroups`, `topicPrefixes`, the
`TOPIC_NOT_PERMITTED` refusal, and the read-side scoping that comes with it) are documented in
[access-control.md — Topic-scoped permissions](../security/access-control.md#topic-scoped-permissions).

## Property redaction

`redactPropertyPatterns` and the built-in credential floor that masks job property values before
the DTO exists are documented in
[audit-trail.md — Property redaction](../security/audit-trail.md#property-redaction).

## Environment identity (F5.3)

`environmentId`, `regionId` and `environmentLabel` label the deployment:

```json
{ "environmentId": "$[env:AJM_ENVIRONMENT_ID]", "regionId": "$[env:AJM_REGION]", "environmentLabel": "Prod EU" }
```

AEM substitutes `$[env:...]` from the process environment at config-install time. A placeholder
that is still literal at runtime is a configuration error: the bundle logs one WARN at activation,
`/meta` and `/health` report `environment.unresolved=true`, the header shows an "environment
unresolved" chip, About shows a banner, and the readiness doctor reports a FAIL. It is never
printed as if it were an environment name: the audit export's file name maps the placeholder to
`unresolved` and limits the name to `[A-Za-z0-9._-]`, so it can never become a path. The stamp is
injected centrally in `AuditServiceImpl.record()`, so every audit row carries it — including rows
built by the job-control service and the elevation-expiry task — and the audit CSV's `environment`
column falls back to the current stamp for rows written before that existed.

## Deployment topology and the publish tier (F5.2, F5.4)

`/meta` returns a `topology` descriptor: `profile` (`aemaacs`, `sdk`, `ams`, `unknown`), `tier`
(`author`/`publish`), `mutableApps`, `selfServiceConfig` and a `links` map. The probe only upgrades
the profile on positive evidence — a `cloud` run mode, or cloud configuration the instance cannot
install into; the SDK needs the `sdk` run mode; an exception degrades to `unknown`. The probe reads
its instance facts with the **service** resolver and caches only those (run modes, package-manager
registration, whether the service user may install packages); nothing permission-derived is cached.
The `links[*].enabled` flags are rebuilt from the caller's own resolver on every request, so a
viewer never receives an administrator's profile. A disabled link carries a `reason` naming the
blocker — `needs console admin` when the caller lacks the permission, or `not available on AEM as a
Cloud Service` when the platform does. The SPA renders the OSGi console, config manager, CRX/DE and
package manager links from `links[*].enabled` and `links[*].href` alone, so on AEMaaCS the links are
absent instead of 403ing.

**What ships is author-only.** `ui.config` carries `config.author` (trimmed to the values that
differ from the component defaults) and the shared `config` tree with the repoinit and
service-user mapping; there is no `config.publish`, and the container is built with
`cloudManagerTarget=author`. The tier is still a runtime fact: `DeploymentProfileService` classifies
a publish instance from the JVM's run modes, and every write endpoint refuses with
`403 TIER_READ_ONLY` on that tier before it resolves a job — including elevation revoke — so an
instance that ends up on publish by hand is read-only whatever its configuration says. On that tier
the readiness doctor treats an empty `adminGroups`/`operatorGroups` as expected and SKIPs those rows
rather than failing. A manual publish install needs its own `viewerGroups`; nothing in the package
creates groups.

`topologyOverride` is diagnostics only: `aemaacs`, `sdk`, `ams` or `unknown` forces the profile and
`publish` forces the publish tier. It is how the link and write gating is verified without a cloud
or publish instance, and the descriptor's `detail` always says the value was forced.

## Ownership profiles (F5.6)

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
filters by them, and an unowned out-of-the-box topic is owned by `Platform`. The registry is
annotation only and never gates an action. Nested prefixes are a valid hierarchy: `com/acme/*` for
site A and `com/acme/payroll/*` for site B coexist, and the longest prefix wins. Only two rules that
claim a topic at the **same** specificity are reported as a conflict by the readiness doctor. A
pattern whose `*` is not the last character (`com/acme/*/job`) is reported as unsupported rather
than silently matching nothing; use a trailing `*` or an exact topic.

## Scheduled components

There are six scheduled tasks. Four are registered **programmatically** with
`ScheduleOptions.canRunConcurrently(false)`; the two retention sweeps use the whiteboard with
`runOn=SINGLE`, so one pod performs each.

| Task | Registration | Period | What it does |
| --- | --- | --- | --- |
| `audit.AuditRetentionTask` | Sling Scheduler whiteboard | `0 30 3 * * ?`, `runOn=SINGLE` | Purges audit day buckets older than `auditRetentionDays` |
| `service.RequestRetentionTask` | Sling Scheduler whiteboard | `0 15 * * * ?`, `runOn=SINGLE` | Deletes action idempotency records older than `requestRetentionHours` (default 24) |
| `service.MetricsSamplerTask` | Programmatic (`scheduler.NOW(-1, interval)`) | 60 s (fixed default in `JobManagerSettings`; not an OSGi setting) | Calls `MetricsService.recordIfDue` so snapshots land without console traffic |
| `service.ElevationExpiryTask` | Programmatic (`scheduler.NOW(300, 300)`, `onSingleInstanceOnly(true)`) | Every 300 s, one pod | Clears every lapsed per-user elevation record (properties only, the node stays) and audits one `EXPIRED` row per holder |
| `service.QuarantineSamplerTask` | Programmatic (`scheduler.NOW(-1, 60)`) | Every 60 s | Captures terminal failures into quarantine and evicts expired / over-ceiling records (F2.5) |
| `service.InstanceRegistration` | Programmatic (`scheduler.NOW(5, 900)`) | Every 900 s | Writes this instance's bundle version and tier to `/var/aem-job-manager/instances/<slingId>`; the doctor compares them to detect author/publish version skew |

The whiteboard path has a trap. The `scheduler.concurrent` property **must** carry a type hint:

```java
@Component(service = Runnable.class, property = {
        "scheduler.expression=0 30 3 * * ?",
        "scheduler.concurrent:Boolean=false",
        "scheduler.runOn=SINGLE"
})
```

Without `:Boolean` DS publishes the value as a `String`, the whiteboard logs
`Ignoring service [java.lang.Runnable] : Property scheduler.concurrent is not of type Boolean` and the
task is **silently never scheduled** — which is why the nightly audit purge never ran before 1.0.0.
The two newer tasks avoid the trap entirely by scheduling themselves with
`ScheduleOptions.canRunConcurrently(false)`, which takes a boolean rather than a component property.
Use the programmatic form whenever the period is a runtime configuration value.

`ElevationExpiryTask` is single-instance (`onSingleInstanceOnly(true)`), so one pod sweeps lapsed records and audits each lapse once. The other three programmatic tasks (`MetricsSamplerTask`, `QuarantineSamplerTask` and `InstanceRegistration`) run on every pod; the single-writer or dedupe guarantees live in the services (an interval bucket for metrics, one record node per user for elevation, one node per slingId for instance registration), not in the scheduler.

## Metrics sampling

The trend charts read `/var/aem-job-manager/metrics`, which is written by
`service.MetricsSamplerTask` (a Sling Scheduler job) rather than by the request that happens to
render `/stats`. Sampling is periodic and independent of console traffic: snapshots keep landing
while nobody has the page open, so a flat section of the chart means the sampler is not running,
not that the console was closed.

- The interval is fixed at `metricsIntervalSeconds` = 60 in `JobManagerSettings`; it is not exposed
  as an OSGi setting in this build. `MetricsSamplerTaskImpl` floors the scheduled period at 1 s, so
  the default 60 s applies. The interval is the sampling resolution: two points are never closer
  together than one interval, and a point is the state at the sample, not "right now".
- Metrics are enabled by default (`metricsEnabled` is a fixed `true` in this build); when false the
  sampler stops. The charts then show the history that already exists and it stops growing.
- Every node in the cluster runs the sampler. Inside one JVM the interval compare-and-set in
  `MetricsServiceImpl.recordIfDue` rejects the second attempt; across pods the snapshot node is named
  after the interval bucket it belongs to, so the write that finds the bucket already present (or
  loses the commit) writes nothing. One snapshot per interval, cluster-wide.
- Retention is `metricsRetentionHours` (default `168`); the purge runs at most once a day from the
  same write path, so old points are removed even when the console is idle.
- The query path no longer samples. `GET .../stats.model.json` only reads the history; a request
  cannot create a point and cannot shift an existing one.

Verify the sampler is alive:

```bash
grep -i "Metrics sampler" crx-quickstart/logs/error.log | tail -5

curl -s -u admin:admin 'http://localhost:4502/var/aem-job-manager/metrics.json?depth=3' \
  | python3 -c 'import sys,json;d=json.load(sys.stdin);print(len(d), sorted(d)[-3:])'
```

`Metrics sampler scheduled every N s as io.github.rohithv16.aem.jobmanager.metrics-sampler` is the
healthy line. `Metrics sampler was rejected by the Sling Scheduler` or `Metrics sampler failed to
schedule` means the bundle is up but nothing samples — the charts freeze at the last timestamp.
`Metrics sampler not scheduled: metrics snapshots are disabled` is expected when
`metricsEnabled=false`.

## Observability (F6)

### One line per API request

`RequestCorrelationFilter` (`api.support`) is a Sling `REQUEST` filter ranked above the API
endpoints. For requests under the console API tree it calls `RequestCorrelation.begin(request,
response)` before dispatch and `RequestCorrelation.complete(...)` in `finally`, producing one JSON
line per request on the `io.github.rohithv16.aem.jobmanager.access` logger at **DEBUG** level
(`msg=api.request`, with `requestId`, `actor`, `operation`, `outcome`, `status`, `durationMs`,
`tier`, `instanceId`, `path`). At the default INFO level the per-request line stays silent; raise
`io.github.rohithv16.aem.jobmanager.access` to DEBUG in the Sling Log Support console or a
LogManager config when an access trail is needed.
The response carries `X-AJM-Request-Id`, the id is present in the request MDC for the duration of
the dispatch (and cleared in `finally`), and every audit row stamps it as `metadata.requestId` —
action rows (`STOP`, `RETRY`, `REMOVE`, `REQUEUE`, `SCHEDULE`), `FORBIDDEN` refusals and the SIEM
logger line. When the client sends `metadata.idempotencyKey` (action idempotency), it is
recorded alongside under that key.

Client-supplied ids are accepted only as `^[A-Za-z0-9][A-Za-z0-9._:-]{0,63}$`; an unsafe value is
replaced by a UUID (never echoed, never used as a path or node name).

```bash
# One request across the console log, audit row and SIEM line
grep '\"msg\":\"api.request\".*\"requestId\":\"<id>\"' crx-quickstart/logs/error.log
grep '\"requestId\":\"<id>\"' crx-quickstart/logs/error.log
```

The same filter feeds `ConsoleMetrics.api(...)`, so
`aem_jobmanager_api_calls_total{operation,outcome,tier}` and
`aem_jobmanager_api_duration_seconds_*` are populated (see
[api.md](../reference/api.md#get-apimetricsmodeljson-and-apimetricsprom-f61)).

### Metric store and the Prometheus endpoint

`ConsoleMetrics` is a fixed-size store, not a registry: the operation/outcome/tier allowlists bound
it at 225 API series and 16 sink series (4 sinks × 4 results), and every label is resolved through
those arrays. An unmapped sink or result folds into the reserved `other`/`unknown` pair. A burst of
10 000 distinct "operation" values still fills one `other` series (asserted by a unit test). Scrape
`GET …/jcr:content/api/metrics.prom`; the JSON form is `metrics.model.json`. Name summary:

| Metric | Type | Labels |
| --- | --- | --- |
| `aem_jobmanager_api_calls_total` | counter | `operation`, `outcome`, `tier` |
| `aem_jobmanager_api_duration_seconds_{sum,count,max}` | summary | `operation`, `outcome`, `tier` |
| `aem_jobmanager_audit_writes_total` | counter | `result` = `ok` / `failed` |
| `aem_jobmanager_sink_events_total` | counter | `sink` = `jcr`/`logger`/`other` (the retired `webhook` label is kept so existing series keep their cardinality), `result` = `sent` / `failed` / `dropped` / `unknown` |
| `aem_jobmanager_sampler_present` | gauge | — (1 once the sampler has ticked; the timestamp series below is omitted while it has never run) |
| `aem_jobmanager_sampler_last_success_timestamp_seconds` | gauge | — |
| `aem_jobmanager_snapshot_last_write_timestamp_seconds` | gauge | — |
| `aem_jobmanager_info` | gauge (1) | `version`, `tier`, `instance` |

### Tagged health checks

Two Sling health checks, deliberately separate so a monitoring integration can subscribe to one
without the other:

| Check | Tags | Can go CRITICAL | Rows |
| --- | --- | --- | --- |
| `AEM Job Manager console` | `aem-job-manager-console` | yes | JobManager service, metrics sampler, snapshot persistence, audit writes, side sinks |
| `AEM Job Manager platform` | `aem-job-manager-platform` | no (WARN max) | readiness findings, queue wait SLO breaches |

Rules the implementation enforces:

- A check that cannot decide returns **UNKNOWN**, and the platform mapping turns that into WARN.
  It is never OK. Examples: no audit write attempted yet, sampler disabled by configuration, no
  waiting job to measure.
- "Console broken" (FAIL: no JobManager, last audit write failed) is CRITICAL on the console check.
  "AEM slow" (queue over its wait SLO, readiness finding) is WARN on the platform check.
- `/api/health.model.json` returns a `console` block with the same `status`, counts, `rows` and
  `tags`; the About panel renders those rows verbatim, so the console shows what the platform sees.
- **The endpoint's own status follows the console.** A console `FAIL` (broken audit store, no
  JobManager) is `status: DEGRADED` with HTTP **503**; a console `WARN` or `UNKNOWN` is
  `status: DEGRADED` with HTTP **200**. Only `PASS` reads `UP`, so an all-unknown console (sampler
  never ran, no audit attempt, empty queues) is degraded, not green. Monitor on `status` (or the
  HTTP code), not on `jobManagerAvailable`. The response carries `monitor.key = "status"` and a
  `reason` that names `UNKNOWN (the console cannot decide)`.

### Queue wait SLO

Sampling is owned by the metrics tick (P6-03): `/api/queue.model.json`, the About panel, the CSV and
both health checks read the last sampler snapshot and **never** run `findJobs` on the request
thread. The snapshot carries `stale`, `ageMs`, `staleAfterMs` and `sampleDurationMs`; a snapshot
older than `queueBoardStaleAfterSeconds` (default 180) is reported `stale:true` with its age, and
the health row is UNKNOWN. If you see stale, the sampler is not running — check
`metricsEnabled` and the Sling Scheduler.

`queueWaitSloMs` is fixed at 300000 (5 min) in `JobManagerSettings` in this build; it is not an OSGi
setting. `QueueHealthServiceImpl` floors it at 1000 ms. It is the target for **created → processing
start, per queue**, measured over the jobs waiting at sample time: the wait so far for queued jobs
and the served wait for active jobs. The board reports `PASS`, `BREACH`, `NO_DATA` or `UNKNOWN` per
queue. `NO_DATA` means nothing was waiting — an empty board is a fact, not a 100% success, and the
UI renders it neutral.

Per queue the board also reports depth, active count, derived arrival/completion rate (flow balance
between two samples, `null` on the first), wait p50/p95/oldest, the queue's average service time,
a drain ETA (absent when the completion rate is unknown or zero), and a `stalled` badge when work is
waiting and nothing completed since the previous sample. Burn-rate windows (5 m and 60 m share of
sampled waiting jobs over the target) are fixed 60-slot rings per queue; the state map is capped at
64 queues and the sample at 50 jobs per topic / 16 topics per queue. Sampling runs on the metrics
tick (60 s by default). Stall detection needs two samples (a completion rate only exists once a
previous sample is available), so a stopped consumer becomes visible after roughly **two
intervals** — about 120 s with the default tick — not within one. The drain ETA is clamped at 30
days; when it hits that ceiling the board sets `drainEtaCapped=true` and the UI renders `> 30 d`
instead of the clamped value. `/api/queue.csv` exports the same rows and the flag.

### Audit sinks (F6.6)

`auditSinks` selects sinks; `jcr` is the durable default and the only one that has always gated a
write.

| Sink | Behaviour |
| --- | --- |
| `jcr` | the existing `/var/aem-job-manager/audit` store, one commit per record |
| `logger` | one NDJSON line per record on `io.github.rohithv16.aem.jobmanager.audit.sink` |

Write-ahead semantics: **the durable JCR commit is the record of truth.** When `jcr` is enabled (the
shipped default), an action is refused if the `INTENT` row cannot be committed, whatever the side
sinks said; a logger line is not a durable audit row and is never allowed to satisfy the gate. Sinks
fan out strictly **after** a successful commit; their failures are counted per sink and surface as a
health WARN, but they cannot change an action's outcome. Removing `jcr` from `auditSinks` is an
explicit sink-only deployment: the surviving sinks become the only acknowledgement, and the console
health check reports the durable store as FAIL while it is missing.

SIEM forwarding is the `logger` sink plus the platform's log forwarder: enable it, ship
`io.github.rohithv16.aem.jobmanager.audit.sink` to Splunk/Sentinel, and keep `jcr` on for the
durable store. There is no HTTP audit transport — the only outbound HTTP in this bundle is the
notification relay (§Outbound notifications below).

`auditSinkTimeoutMs` (default 2000) is enforced by the dispatcher: each `accept()` runs on a
bounded pool and a sink that exceeds the budget is counted `failed` and interrupted, so a
third-party synchronous sink cannot stall an action.

Sink health and last error are visible in `/api/diagnostics.model.json` (`sinks[]`) and in the
console health rows.

### Audit retention (F7)

**The nightly task.** `AuditRetentionTask` (`0 30 3 * * ?`, single-runner) removes every day bucket
older than `auditRetentionDays` and logs one line: `Audit retention complete: N day bucket(s), M
record(s) removed; K bucket(s) failed`. A bucket Oak refuses to delete is counted in `K` and logged;
the rest of the purge still runs. Administrators can purge earlier from the Audit view.

**Tamper evidence** is the platform's job, not the repository's. Forward the NDJSON `logger` audit
sink to your log platform (Splunk, Sentinel) and keep that copy as the record an auditor checks; the
JCR rows under `/var/aem-job-manager/audit` are the operator-facing trail, not a WORM store.

**Redaction.** `POST …/api/quarantine {"action":"redact","id":"…","reason":"…"}` clears
`resultMessage`, `stack`, `logTail` and the properties map in place, audited `REDACT`. The response
states whether the node is versionable and repeats the caveat: a repository backup taken earlier still
contains the value.

**Service-user split.** `/api/diagnostics.model.json` → `serviceUser.split[]` (resolved user per
subservice) and `serviceUser.probes[]` (13 `hasPermission` checks executed as that user). All 13
should be `ok:true`; a `false` means the shipped repoinit did not apply or the mapping is stale. A
missing subservice is a FAIL, never a silent fallback.

### Diagnostics

`/api/diagnostics.model.json` is administrator-only and read-only. It reports role derivation,
service-user resolution, CSRF enforcement (reported SKIP: enforced by the platform, not exercised
by a GET), JobManager bounds, catalog size, snapshot freshness, an audit write probe, query-cost
hints and the allowlisted effective settings. The audit probe is the same
`session.hasPermission(ADD_NODE|SET_PROPERTY)` check the readiness doctor uses — it writes nothing,
reports `residue: null`, and cannot PASS for a service user that would fail a real commit. The emitted key list is part of the response (`settingsKeys`);
credential-bearing settings (Slack/Teams webhook URLs, notification recipient addresses) are
excluded by construction. Every string is redacted with the job-detail redactor.

## Request store and elevation record

Two small stores live under `/var/aem-job-manager`, both written only by the service user:

| Path | Purpose |
| --- | --- |
| `/var/aem-job-manager/requests/<requestId>` | Idempotency record for `POST …/api/action`. Claimed `IN_PROGRESS` before the batch, completed `COMPLETED` with the serialised response. A replay returns the stored result; a claim older than 120 s is treated as abandoned so a dead pod cannot block the operator forever. `RequestRetentionTask` (hourly) deletes records older than `requestRetentionHours` (24) |
| `/var/aem-job-manager/elevation/<sha256(userId)[0..40]>` | One break-glass record **per user** (`userId`, `reason`, `ticket`, `grantedAt`, `expiresAt`, `revokedAt`). The child name is a hash because a user id may contain `/`, `@` or a space; the real id is the `userId` property and every read compares it, so a grant never applies to anyone else. `ElevationExpiryTask` clears each lapsed record's properties and audits one `EXPIRED` row per holder; the node is kept because deleting it needs `jcr:removeChildNodes` on `/var/aem-job-manager`, which the service users deliberately do not hold |
| `/var/aem-job-manager/quarantine/<fingerprint>/<jobId>` | Parked failure evidence (F2.5). `QuarantineSamplerTask` captures terminal failures every 60 s; `quarantineRetentionDays` (14) and `quarantineMaxMegabytes` (64) evict old or oversized records. The dedicated `quarantine` subtree is created and granted to the write service user by repoinit |

Scheduled jobs have no store: `GET …/api/scheduled.model.json` reads
`JobManager.getScheduledJobs()` (F2.6), bounded by `scheduleHorizonDays` (default 30). A scheduled job
is an announcement, not a guarantee — it has no job id until it fires.

A request id that is reused for a different action or job set is refused with
`409 REQUEST_ID_REUSED`, not replayed; a live concurrent claim is `409 REQUEST_IN_PROGRESS`. If the
store cannot be written, the action is refused with `503 REQUEST_STORE_UNAVAILABLE` and nothing runs
— an unguarded batch is worse than a refused one.

## Outbound notifications

The one outbound pipeline (`ChatOpsRelay`), its Slack/Teams/email transports, caps and audit
outcomes are documented in [notifications.md](./notifications.md).

## Logs

The author SDK writes to `crx-quickstart/logs/error.log`. The package logs under these loggers:

| Logger | What it tells you |
| --- | --- |
| `io.github.rohithv16.aem.jobmanager.api` | Servlet errors, request failures |
| `io.github.rohithv16.aem.jobmanager.access` | The per-request JSON access line, logged at DEBUG (see §Observability) |
| `io.github.rohithv16.aem.jobmanager.audit.sink` | One NDJSON audit record per line when the `logger` sink is enabled |
| `...service.JobQueryServiceImpl` | JobManager query failures |
| `...service.JobControlServiceImpl` | Stop/retry/remove/requeue failures |
| `...audit.AuditServiceImpl` | Audit store and service-resolver failures |
| `...service.MetricsServiceImpl` | Metric snapshot failures |
| `...service.MetricsSamplerTask` | Sampling scheduled / rejected by the Sling Scheduler, sampler run failures |
| `...service.ElevationExpiryTask` | Elevation expiry scheduled, and the `EXPIRED` transition |

Useful commands:

```bash
LOG=crx-quickstart/logs/error.log

grep -i "aem.jobmanager" "$LOG" | tail -50
grep -i "Unable to write audit\|Unable to obtain the audit" "$LOG"
grep -i "JSC_PARSE_ERROR\|GCCScriptProcessor" "$LOG"
grep -i "Audit retention" "$LOG"
```

### Known log messages

**`Unable to write audit event VIEW` with `No readable ancestor for /var/aem-job-manager/...`**

The audit service user cannot read the parent path. The audit writer walks up to the nearest existing
readable ancestor, so this should not occur after the repoinit ACLs are applied. Re-run the
`ui.config` package or check that `/var/aem-job-manager` exists and is readable by
`aem-job-manager-audit`.

**`Unable to create node at /var/aem-job-manager/audit/<year>`**

The audit service user lacks `jcr:nodeTypeManagement`. The repoinit script grants it; reinstall
`ui.config` if the ACL was created before that grant was added.

**`JSC_PARSE_ERROR` / `GCCScriptProcessor ... 1 error(s)`**

AEM's GCC minifier cannot parse the modern React bundle. The client library sets
`jsProcessor="[min:none]"`. Do not remove it unless you also add a compatible transpile step.

**`Operating on out-of-the-box jobs` / `FORBIDDEN`**

Expected when `allowOotbOperations=false`. Either configure your application topic prefixes, or
explicitly enable OOTB operations.

**Bundle stays in `Installed` state after a package install**

The Sling installer can skip an unchanged bundle version. Restart the bundle from the Felix console
or install the bundle directly (`mvn -pl core org.apache.sling:sling-maven-plugin:install`). In a
real release the version changes, so this is a local-SDK iteration issue, not a production path.

**The job list is empty and no detail opens**

The list endpoint only returns `ACTIVE` and `QUEUED` jobs plus whatever history the Sling
`JobManager` retains. Finished jobs are not a history database. Check the same query directly:

```bash
curl -u admin:admin \
  'http://localhost:4502/apps/aem-job-manager/content/dashboard/jcr:content/api/list.model.json?scope=all&limit=10'
```

If `pagination.available` is `0`, there are no jobs on that instance; the console has nothing to
open. If the list returns a job but the detail page fails, request its detail exporter directly:

```bash
curl -u admin:admin \
  'http://localhost:4502/apps/aem-job-manager/content/dashboard/jcr:content/api/detail.model.json?id=<job-id>'
```

A `400 Invalid recursion selector value 'model'` means the Sling Models exporter is not registered
in the bundle; check that the bundle has a `Sling-Model-Classes` manifest header and that the
`aem-job-manager/components/api/list` and `/detail` resources are installed. A `404` with
`NOT_FOUND` means the job is no longer in the JobManager.

**`Job Manager` does not appear under Tools**

The nav entry is installed with two filters: `update_properties` on
`/apps/cq/core/content/nav/tools/general` and a child filter for
`/apps/cq/core/content/nav/tools/general/aem-job-manager`. The `update_properties` mode is what
keeps the existing General entries (Workflow, Tagging, Templates and so on) intact. Do not replace
it with a plain filter root or the overlay will hide the platform entries.

**`The audit trail requires the administrator role`**

Expected for viewers and operators. Add the user to one of the groups named in `adminGroups`, or use
the local `admin` user. The add-on creates no `aem-job-manager-admins` group; the administrator
group name is whatever your deployment configured.

## Performance

- `maxQueryLimit` (fixed default 1000) bounds the number of jobs fetched per topic query.
- `queryCacheSeconds` (fixed default 3) memoises identical list queries inside the bundle; responses
  themselves are never cached by the browser (`Cache-Control: no-store, private`).
- The UI virtualizes the table, so a 500-row page does not create 500 DOM nodes.
- Auto-refresh is chosen in the header (off / 5 / 10 / 30 / 60 s, default 30 s). While active or
  queued jobs exist it is shortened to at most 5 s; it pauses while the tab is hidden, and `off`
  stops list, stats and job detail polling.
- Audit reads are capped at 90 days per query; the CSV export is capped at `maxExportRows` (fixed
  default 5000) and reports truncation in `X-Audit-Truncated`.

The query and action bounds are fixed defaults in `JobManagerSettings` in this build, not OSGi
settings: `defaultLimit=100`, `maxLimit=500`, `maxQueryLimit=1000`, `queryCacheSeconds=3`,
`maxExportRows=5000`. Changing them requires a code change; check heap and
response time first.

## Freeze procedure

1. Set **Read-only mode** to `true` in the OSGi config.
2. Confirm `/meta` returns `"readOnlyMode": true` and all write capabilities are `false`.
3. Support can still inspect jobs and (as admin) the audit trail.
4. Revert after the freeze; no restart is required.

## Cloud Manager

- Add `aem-job-manager.all` as the deployable package in the `all` module, or upload the release zip
  through the pipeline's package step.
- Keep `.cloudmanager/java-version` at `21` on the pipeline branch unless you are deliberately
  moving the environment to the Java 25 runtime (see Toolchain).
- `ui.config` ships the author configuration only (`config.author` plus the shared `config` tree),
  and `all` sets `cloudManagerTarget=author`. There is no `config.publish`: a publish instance is
  detected at runtime and refuses every write.
- The service users are created by repoinit on install. **No groups are created**: put your own
  group names into `viewerGroups`/`operatorGroups`/`adminGroups`. Grant membership through your
  own config/repoinit, not through this package.

## Uninstall

Removing the package removes the bundle, the dashboard page and the OSGi configs. It does **not**
remove `/var/aem-job-manager` or the created groups/service user (they are repository state). Remove
them manually if required:

```text
/var/aem-job-manager
/var/aem-job-manager/audit
/var/aem-job-manager/metrics
/var/aem-job-manager/requests
/var/aem-job-manager/elevation
/home/groups/.../<your group>   (groups you configured; the package creates none)
/home/users/system/aem-job-manager
```

Audit records are evidence; archive them before deleting the store.

## Edge protection

The console's API is ordinary `.model.json` under the console page, and the stock AEMaaCS filter set
allows exactly that shape:

```
/0101 { /type "allow" /extension "json" /selectors "model" /path "/content/*" }
```

A dispatcher that is not told otherwise will therefore serve job data through the CDN. The
fragment to copy lives in `docs/dispatcher/` — it is documentation, not a Maven module and not
built into the deployment artifact, so nothing in this reactor protects anything by itself. Copy
`ajm_filters.any` into your dispatcher configuration and include it **before** `default_filters.any`;
see `docs/dispatcher/README.md` for the exact include order and why ordering is the whole point.

Every API response also sets `Cache-Control: no-store, private` and
`X-Content-Type-Options: nosniff`. Headers protect users from a shared cache; they are not a
substitute for the deny rules.

### Anonymous reachability, checked from outside

This console does **not** probe its own public URL. An Author JVM curling the CDN URL proves nothing
behind IMS, a VPN or egress rules — the request may never leave the network, or may be refused by
something other than the Dispatcher. Verify anonymity from outside AEM: a CI job or a synthetic
check curls the Dispatcher URL without a session and expects a login redirect or a 401/403. A 2xx
means the API is being served anonymously and the dispatcher filters need fixing.

```bash
# CI: the only trustworthy check
curl -s -o /dev/null -w '%{http_code}\n' \
  https://www.example.com/apps/aem-job-manager/content/dashboard/jcr:content/api/list.model.json
# 200 = exposed; 302/401/403 = protected
```


---

## Orphaned jobs

**What this answers**: why a job can show `ACTIVE` on an instance that no longer exists, what the
console does about it, and why the flag is an observation rather than an action.

### The AEMaaCS reality

Author pods recycle on deployment and scale in and out. A Sling job that was executing on a pod when
it went away stays `ACTIVE` in the job manager until the topology notices, the job is reassigned, or
the retry policy gives up. For that window the console shows work "in progress" that will never
finish on that instance — the classic mid-deployment confusion.

Nothing in the console can fix that: reassignment is the platform's job. What the console *can* do is
say which instance the job belongs to and whether that instance is still reporting.

### The data

`Job` exposes two instance facts (`org.apache.sling.event.jobs.Job`):

| Accessor | Meaning |
| --- | --- |
| `getCreatedInstance()` | The pod that created the job |
| `getTargetInstance()` | The pod the job is pinned to, when it has one; `null` otherwise |

The console already maintains a heartbeat: `InstanceRegistrationImpl` upserts
`/var/aem-job-manager/instances/<slingId>` with `version`, `tier` and `lastSeen` every 15 minutes.
`ReadinessService.activeInstances(withinMillis)` reads those children and returns the ids whose
`lastSeen` is inside the window. The list and detail paths read it once per response — never once per
row — and a read that fails is passed down as `null`, not as an empty set.

### The flag

Each job row carries three instance fields. `createdInstance` and `targetInstance` already existed
(F2.2); this change adds `orphaned` and the read that makes it meaningful:

| Field | Meaning |
| --- | --- |
| `createdInstance` | The creating `slingId` |
| `targetInstance` | The pinned `slingId`, or `null` |
| `orphaned` | `true` when the job is **non-terminal** and its executing instance is not in the active set |

The executing instance is `targetInstance` when the job is pinned. An **unpinned** job is not judged:
the only other fact `Job` carries is `createdInstance`, and that is the pod that *enqueued* it — which
may have scaled down while another pod is running the job perfectly well. Judging the creator produced
false positives, so an unpinned job is never flagged.

### Why `null` means "unknown, never flag"

`activeInstances` is `null` when the registry cannot be read (fresh install, missing path, resolver
failure). In that state `orphaned` is `false` for every job. The alternative — treating "no known
instances" as "every instance is dead" — would paint the whole table red on a bad read, which is
exactly the kind of lying dashboard this console avoids.

### Limits

- The registry only knows instances **running this bundle**. A job created by another product on the
  same instance has a `slingId` that never registered, so it can look orphaned. The pill's tooltip
  says "not in the instance registry", not "instance is dead".
- A 15-minute heartbeat means a pod that died 3 minutes ago is still "active". The window is 30
  minutes in the check, so the flag appears after two missed beats.
- This is a read-side observation. There is no automatic requeue, no automatic stop, and no change to
  the job. Acting on an orphaned job is an ordinary operator decision with the ordinary policy gates.

### In the console

`JobTable` renders an `ORPHAN` pill for `orphaned: true`; the tooltip names the instance id.
`JobDetailPage` shows both ids next to the state, so "which pod is this on" is answerable without
reading the topology.

### Failure modes

| Symptom | Cause |
| --- | --- |
| Everything is flagged | The instance registry was deleted; the heartbeat repopulates within 15 minutes per instance, and the flag clears on the next read |
| Nothing is ever flagged | `activeInstances` is null (the registry is unreadable), or the jobs are all terminal |
| A job stopped by a deployment is not flagged | It was reassigned before the read; the flag is a snapshot, not history |

### Testing it

`JobMapperOrphanTest` pins the three cases: an active job whose instance is unknown is orphaned, a
terminal job is never orphaned, and a null topology snapshot flags nothing.


---

## Vendor mapping

### What a vendor is

A deployment fronts **one** vendor: the external system whose work runs through Sling jobs on this
AEM instance. The vendor is part of the main
`io.github.rohithv16.aem.jobmanager.config.JobManagerConfig` configuration (PID
`io.github.rohithv16.aem.jobmanager.config.JobManagerConfig`), not a factory configuration, and it
only answers three questions:

- which Sling job topics belong to this vendor
- who owns the integration
- what end-to-end SLA applies

There is no vendor console tab, no `/vendors` endpoint and no gateway probing. The mapping feeds the
job list and detail views directly: `topicLabel`, `vendorId`, the vendor column, a vendor chip on the
detail header and the `vendor:<id>` scope in the Jobs filter. `vendorSlaMinutes` is published in
`/meta` for other tools, but this build does not render it as a row warning. With `vendorEnabled`
off (the shipped default) every topic is treated as vendor-less and the scope chip does not appear.

### Configure the vendor

1. Open **Tools → Operations → Web Console → OSGi → Configuration**.
2. Open **AEM Job Manager** (single configuration, not a factory).
3. Set **Vendor enabled**, **Vendor id** (for example `oag`) and **Vendor name**.
4. Set **Vendor topic patterns**, business owner, support contact and SLA minutes.
5. Save. `VendorRegistry` rebuilds its definition on the next request — no restart.

The same values live in `ui.config/.../JobManagerConfig.cfg.json`, so the mapping is versioned with
the repository and survives a Cloud Manager config pipeline.

### Configuration fields

| Field | Meaning |
| --- | --- |
| `vendorEnabled` | Attribute topics to the vendor at all |
| `vendorId` | Stable lowercase id used in the `vendor:<id>` scope, `topicMappings` and audit records |
| `vendorName` | Display name, defaults to the formatted id |
| `vendorTopicPatterns` | Exact topics or prefixes ending in `*` (`com/mandg/oag/*`) |
| `vendorOwner` | Business or engineering owner |
| `vendorContact` | Support contact |
| `vendorSlaMinutes` | Expected end-to-end runtime, published in `/meta`; `0` disables it. Not rendered as a row warning in this build |

### Topic matching

Patterns are matched against the full Sling topic:

- `com/mandg/oag/import` matches the exact topic.
- `com/mandg/oag/*` matches every topic under that prefix.
- `com/mandg/*` is broad; prefer the narrowest pattern that covers the integration.

Topics that match no pattern fall back to a formatted label and no vendor. Per-topic overrides are
still available through `topicMappings` (`topic|Label|vendorId`); the mapping wins over the pattern.

### Where it shows up

| Surface | Effect |
| --- | --- |
| Job table | Vendor column: `vendorId`, or `Internal` when the topic maps to no vendor |
| Job detail | Vendor chip on the job detail header |
| Jobs filter | `vendor:<id>` scope chip listing only this vendor's topics |
| `/meta` and list exporter | `vendors` array with one entry (id, name, owner, contact, SLA, patterns) |

### Not included

Gateway health checks, credential environment variables and per-vendor enable/disable were removed
with the vendor tab. A deployment that needs to know whether an outbound gateway is reachable should
monitor it outside this console.

### Security checklist

- [ ] `vendorTopicPatterns` do not overlap unrelated platform topics.
- [ ] `vendorOwner` and `vendorContact` name a real team, not an individual's mailbox.
- [ ] The vendor mapping is changed through a config pipeline, not by hand on production.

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

1. `ui.frontend` runs `npm ci` and `vite build`.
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
mvn clean install -PautoInstallBundle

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
`docs/permissions.md` for the model and why the shell is readable by `everyone` while the data is
not. No publish configuration ships: a publish instance is detected at runtime and creates no
groups either.

`health.model.json` also carries the readiness doctor (`readiness.checks[]`). A `FAIL` row names the
broken thing and its fix. The same rows are the `AEM Job Manager readiness` Sling health check, so
the platform health console and a monitoring probe see them too.

## Topic scope (Phase 7, Gap #3)

`operatorGroups` is global: an operator can act on every job the console lists. On an instance shared
by several teams that is too broad — Team A can stop Team B's jobs. `topicOperatorGroups` narrows the
*operators* by topic prefix, one entry per prefix:

```text
com/acme|acme-operators,acme-support
com/other-vendor|other-operators
```

- The left of the `|` is a **Sling topic prefix**; the right is a comma-separated list of group ids.
  Prefix matching is on the topic and respects the separator: `com/acme` covers `com/acme` and
  `com/acme/import`, and never `com/acmex/import`. A prefix ending in `/` is the same rule as one
  without.
- When at least one entry is configured, an operator may only act on topics that match one of their
  entries. An operator in none of the listed groups is scoped to **nothing** — every write is
  refused with `TOPIC_NOT_PERMITTED`. That is deliberate: an unmapped operator must not fall back to
  the global permission.
- `adminGroups` members are unrestricted. Read access is not narrowed: topic scope limits *actions*,
  not visibility, so an operator still sees every job and the refusal is per action.
- No entries (the shipped default) keeps the previous global behaviour. The scope is carried in
  `meta.model.json` as `capabilities.topicPrefixes`: `null` means unrestricted, and an empty array
  means "scoped to nothing".
- The entry format is strict on purpose. A line without `|`, without a prefix or without a group is
  ignored rather than guessed at, so a typo cannot widen the scope.

The refusal is the same decision the console renders: `blockedReasons.TOPIC_NOT_PERMITTED` on the
job, HTTP `403` with `TOPIC_NOT_PERMITTED` from `POST /api/action`. Because the check lives in the one
authorization path, a bulk request (or any other caller) cannot route around it.

## Redacting sensitive job properties (Phase 9, Gap #5)

Sling job properties regularly carry tokens, customer data or whole payloads. The console replaces the
**values** of property names that match `redactPropertyPatterns` with `[REDACTED]` and keeps the
**names**, so support can see which keys a job carried without seeing what they held.

```json
{ "redactPropertyPatterns": ["*token*", "*secret*", "*password*", "*passwd*", "*auth*",
  "*credential*", "*apikey*", "*api_key*", "*private*", "*customer*"] }
```

- Patterns are case-insensitive globs; `*` is the only wildcard and a `.` is a literal dot. The whole
  name must match the pattern, so `*token*` matches anything containing "token" (including
  `tokenCountHint`), `apiToken` matches that exact name only, and `*api*` is broader than either.
- The listed defaults ship in the component and are replaced — not extended — when the key is set.
  The built-in credential rule (password/secret/token/key/authorization/cookie/session/DSN and
  similar) applies **on top of** the list, so an empty list does not start printing tokens.
- The list is where the console writes. Redaction happens in the mapper, before the DTO exists, so
  the job popup, `detail.model.json`, the CSV export and the quarantine (Parked) snapshot all show
  `[REDACTED]`. There is no per-endpoint switch to forget.
- Note that `*auth*` also matches ordinary names that begin with "author" (for example `authorEmail`).
  Drop `*auth*` from the list, or add the specific names you need, if that field is support-relevant.
- Restart-free: change the configuration in `/system/console/configMgr`; the next request uses it.
- A quarantine **redrive** re-creates a job from the stored properties, so a redacted value is sent as
  the literal `[REDACTED]`. Redaction is a display guarantee, not a reversible mask: a job whose
  required credential was redacted cannot be redriven faithfully, and that is the intended trade-off.
- Redaction does not reach a repository backup, a TarMK segment still holding the old value, or a
  quarantine record captured before the pattern was configured. The quarantine `redact` endpoint is
  what removes stored evidence.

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
| `service.MetricsSamplerTask` | Programmatic (`scheduler.NOW(-1, interval)`) | `metricsIntervalSeconds` (default 60, clamped ≥ 15) | Calls `MetricsService.recordIfDue` so snapshots land without console traffic |
| `service.ElevationExpiryTask` | Programmatic (`scheduler.NOW(300, 300)`) | Every 300 s | Clears a lapsed elevation record (properties only, the node stays) and audits `EXPIRED` |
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

Both programmatic tasks run on every pod; the single-writer guarantees live in the services
(interval bucket for metrics, a single record node for elevation), not in the scheduler.

## Metrics sampling

The trend charts read `/var/aem-job-manager/metrics`, which is written by
`service.MetricsSamplerTask` (a Sling Scheduler job) rather than by the request that happens to
render `/stats`. Sampling is periodic and independent of console traffic: snapshots keep landing
while nobody has the page open, so a flat section of the chart means the sampler is not running,
not that the console was closed.

- The interval is `metricsIntervalSeconds` (default `60`). Values below 15 are clamped to 15 by
  `JobManagerSettings`. The interval is the sampling resolution: two points are never closer
  together than one interval, and a point is the state at the sample, not "right now".
- `metricsEnabled=false` stops the sampler. The charts then show the history that already exists and
  it stops growing.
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

### One line per API request — not implemented in 1.0

The design was one JSON line per request under `/content/.../jcr:content/api` on the
`io.github.rohithv16.aem.jobmanager.access` logger. **The Sling request filter that produced it was
removed**, and `RequestCorrelation.begin()`/`complete()` have no caller, so nothing is written to
that logger today: `grep 'api.request' error.log` finds nothing.

What does still identify a request:

- `audit.metadata.requestId` on every audit row — the action rows (`STOP`, `RETRY`, `REMOVE`,
  `REQUEUE`, `SCHEDULE`), the `FORBIDDEN` refusal and the SIEM/webhook record. This is the only
  correlation id that exists in 1.0.
- `audit.metadata.idempotencyKey`, when the client sent one.

Client-supplied ids are accepted only as `^[A-Za-z0-9][A-Za-z0-9._:-]{0,63}$`; an unsafe value is
replaced by a UUID (never echoed, never used as a path or node name).

```bash
# The correlation that exists: audit rows for one request id
grep '"requestId":"<id>"' crx-quickstart/logs/error.log
```

Re-wiring this is confined to two places: call `RequestCorrelation.begin(request, response)` at the
start of the servlet/exporter and `complete(...)` when it answers, and let the filter feed
`ConsoleMetrics.api(...)`. Until then the `aem_jobmanager_api_calls_total` /
`aem_jobmanager_api_duration_seconds_*` series stay at zero — see
[docs/api.md](api.md#get-apimetricsmodelson-and-apimetricspron-f61).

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
| `aem_jobmanager_sink_events_total` | counter | `sink` = `jcr`/`logger`/`webhook`/`other`, `result` = `sent` / `failed` / `dropped` / `unknown` |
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

`queueWaitSloMs` (default 300000 = 5 min, floor 60 s) is the target for **created → processing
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
| `webhook` | HMAC-signed POST, bounded queue + short retries, dropped counter |

Write-ahead semantics: **the durable JCR commit is the record of truth.** When `jcr` is enabled (the
shipped default), an action is refused if the `INTENT` row cannot be committed, whatever the side
sinks said; a logger line or an enqueued webhook record is not a durable audit row and is never
allowed to satisfy the gate. Sinks fan out strictly **after** a successful commit; their failures
are counted per sink and surface as a health WARN, but they cannot change an action's outcome.
Removing `jcr` from `auditSinks` is an explicit sink-only deployment: the surviving sinks become the
only acknowledgement, and the console health check reports the durable store as FAIL while it is
missing.

Webhook details:

- Body: the audit JSON (`schemaVersion`, `created`, `action`, `actor`, `role`, `jobId`, `topic`,
  `outcome`, `message`, `remoteIp`, `userAgent`, `durationMs`, `requestId`, `tier`, `regionId`,
  `metadata`).
- Headers: `X-AJM-Event: audit`, `X-AJM-Signature: sha256=<hex HMAC-SHA256 of the body>`,
  and `X-AJM-Request-Id` when known.
- The HMAC secret is **not** an OSGi property. Set the `AJM_WEBHOOK_SECRET` deployment variable (or
  the `ajm.webhook.secret` framework/system property). Without a secret the sink refuses to send
  and reports WARN; records are never posted unsigned.
- `webhookTimeoutMs` (3 s), `webhookQueueSize` (500) and `webhookRetries` (2) bound the side channel.
  A full queue increments `aem_jobmanager_sink_events_total{result="dropped"}` and the action still
  completes. A sink that throws is caught by the dispatcher and never fails the action.
- `auditSinkTimeoutMs` (default 2000) is enforced by the dispatcher: each `accept()` runs on a
  bounded pool and a sink that exceeds the budget is counted `failed` and interrupted, so a
  third-party synchronous sink cannot stall an action.
- The health URL is reported as `scheme://host:port` only. Slack/Teams-style webhook URLs carry the
  credential in the path, so the path is elided (`/…`), not echoed.

Sink health and last error are visible in `/api/diagnostics.model.json` (`sinks[]`) and in the
console health rows.

### Audit integrity operations (F7)

**The seal key.** `auditKeySecret` ships as the placeholder `$[secret:JM_AUDIT_KEY]`. In AEM as a
Cloud Service the platform substitutes it from the Cloud secret; locally it stays literal, so the
console derives a **development** key from the Sling instance id, marks it `production:false` and
logs that once at activation. Consequences to plan for:

- Set `JM_AUDIT_KEY` (Cloud secret / environment variable / `-Dajm.audit.key`) in every non-local
  environment. `GET …/api/auditverify.model.json` reports `key.production`; a `false` there means the
  seal is not an external anchor.
- The key is never logged, never in the response and never written to the repository — only
  `keyId` (a short fingerprint) is.
- The development key is *derived*, not random, so a restart does not invalidate yesterday's seal.

**The nightly task.** `AuditRetentionTask` (`0 30 3 * * ?`, single-runner) seals yesterday's bucket
first, then purges buckets older than `auditRetentionDays`. Each purge writes a receipt and logs one
line: `Audit retention complete: N day bucket(s), M record(s) removed; K bucket(s) blocked by a hold;
receipt <id>`. A bucket covered by a legal hold is skipped and audited as `HOLD_BLOCKED`.

**Verify runbook.** `GET …/api/auditverify.model.json?from=…&to=…`:

| `status` | Means | Do |
| --- | --- | --- |
| `OK` | every chained row matches; the seal (if any) matches | nothing |
| `UNCHAINED_ONLY` | every row predates the chain | nothing; the count is reported |
| `BROKEN` | a record was edited, removed or reordered, or the seal disagrees | **preserve the repository** (do not purge, do not "fix" hashes), note `firstBreakDay` / `firstBreakIndex` / `firstBreakId`, then investigate |
| `UNVERIFIABLE` | a seal exists but no key is available to check it | set the key; do not read this as OK |
| `EMPTY` | no buckets in the range | check the range |

There is no repair endpoint on purpose: rewriting a hash would destroy the evidence the chain exists
to preserve. `POST` on the same resource seals a range (audited `AUDIT_SEAL`), which is what you do
after an incident review, not after a break.

**Receipts.** `GET …/api/audit.model.json` returns the newest receipts under `receipts[]`; the nodes
live at `/var/aem-job-manager/receipts/<id>` and are outside the retention tree, so a receipt
survives the purge it describes. `receiptHash` is SHA-256 over
`receipt1 <id> <requestedFrom> <purgedTo> <buckets> <records> <actor> <chainHead> <blockedDays joined by comma>`
separated by `\u0001`. Recompute it from the node to prove the receipt was not edited; it is not a
signature (the console holds no private key, and the docs say so rather than implying one).

**Holds.** `POST …/api/hold {"scope":"environment"}` stops every purge; `{"scope":"day","from":"…","to":"…"}`
stops the buckets in the range. `DELETE …/api/hold?id=…` releases early (the node is kept with
`releasedAt`/`releasedBy`). Both directions are audited. An environment hold also stops quarantine
eviction, so the size ceiling can be exceeded while it is active — that is the point, and the
eviction log says how many records it held back.

**Redaction.** `POST …/api/quarantine {"action":"redact","id":"…","reason":"…"}` clears
`resultMessage`, `stack`, `logTail` and the properties map in place, audited `REDACT`. The response
states whether the node is versionable and repeats the caveat: a repository backup taken earlier still
contains the value.

**Service-user split.** `/api/diagnostics.model.json` → `serviceUser.split[]` (resolved user per
subservice) and `serviceUser.probes[]` (15 `hasPermission` checks executed as that user). All 15
should be `ok:true`; a `false` means the shipped repoinit did not apply or the mapping is stale. A
missing subservice is a FAIL, never a silent fallback.

### Diagnostics

`/api/diagnostics.model.json` is administrator-only and read-only. It reports role derivation,
service-user resolution, CSRF enforcement (reported SKIP: enforced by the platform, not exercised
by a GET), JobManager bounds, catalog size, snapshot freshness, an audit write probe, query-cost
hints and the allowlisted effective settings. The audit probe is the same
`session.hasPermission(ADD_NODE|SET_PROPERTY)` check the readiness doctor uses — it writes nothing,
reports `residue: null`, and cannot PASS for a service user that would fail a real commit. The emitted key list is part of the response (`settingsKeys`);
credential-bearing settings and the webhook secret are excluded by construction. Every string is
redacted with the job-detail redactor.

## Request store and elevation record

Two small stores live under `/var/aem-job-manager`, both written only by the service user:

| Path | Purpose |
| --- | --- |
| `/var/aem-job-manager/requests/<requestId>` | Idempotency record for `POST …/api/action`. Claimed `IN_PROGRESS` before the batch, completed `COMPLETED` with the serialised response. A replay returns the stored result; a claim older than 120 s is treated as abandoned so a dead pod cannot block the operator forever. `RequestRetentionTask` (hourly) deletes records older than `requestRetentionHours` (24) |
| `/var/aem-job-manager/elevation` | The single break-glass record (`actor`, `reason`, `ticket`, `grantedAt`, `expiresAt`, `revokedAt`). `ElevationExpiryTask` clears its properties after the deadline and audits `EXPIRED`; the node is kept because deleting it needs `jcr:removeChildNodes` on `/var/aem-job-manager`, which the service users deliberately do not hold |
| `/var/aem-job-manager/quarantine/<fingerprint>/<jobId>` | Parked failure evidence (F2.5). `QuarantineSamplerTask` captures terminal failures every 60 s; `quarantineRetentionDays` (14) and `quarantineMaxMegabytes` (64) evict old or oversized records. The dedicated `quarantine` subtree is created and granted to the write service user by repoinit |

Scheduled jobs have no store: `GET …/api/scheduled.model.json` reads
`JobManager.getScheduledJobs()` (F2.6), bounded by `scheduleHorizonDays` (default 30). A scheduled job
is an announcement, not a guarantee — it has no job id until it fires.

A request id that is reused for a different action or job set is refused with
`409 REQUEST_ID_REUSED`, not replayed; a live concurrent claim is `409 REQUEST_IN_PROGRESS`. If the
store cannot be written, the action is refused with `503 REQUEST_STORE_UNAVAILABLE` and nothing runs
— an unguarded batch is worse than a refused one.

## Outbound notifications (F8.11)

Notifications are **off by default**. When enabled, every successful write - an action batch, a
schedule cancel, a redrive, a legal hold, an elevation grant or revocation, an audit purge or seal -
posts one redacted summary to each configured transport:

| Transport | Configuration | What is sent |
| --- | --- | --- |
| Slack | `relaySlackWebhookEnv` names the deployment variable holding an incoming-webhook URL | `{"text": "..."}` |
| Microsoft Teams | `relayTeamsWebhookEnv` names the deployment variable holding a **Workflows** incoming-webhook URL | the Workflows message envelope with one adaptive card |
| Email | `relayEmailRecipients` lists addresses | a plain-text summary through the Day CQ Mail Service |

```json
"relayEnabled": true,
"relaySlackWebhookEnv": "AJO_RELAY_SLACK_WEBHOOK",
"relayTeamsWebhookEnv": "AJO_RELAY_TEAMS_WEBHOOK",
"relayEmailRecipients": ["jobs-oncall@example.com"],
"relayConsoleUrl": "",
"relayTimeoutMs": 3000,
"relayMaxPerInterval": 30,
"relayIntervalSeconds": 3600,
"relayQueueSize": 100
```

- **Slack.** Create an incoming webhook in the target channel and put its URL in the deployment
  variable named by `relaySlackWebhookEnv`. The URL is a secret (the token is in the path) and is
  never stored in OSGi configuration or returned by the API.
- **Teams.** Office 365 connectors are retired. In the channel choose **Workflows → Post card in a
  chat or channel**, copy the workflow's incoming-webhook URL into `relayTeamsWebhookEnv`, and use
  that. The card is plain text: Workflows does not render interactive buttons reliably, so the
  console link is a line of text, not a button.
- **Email.** Configure the **Day CQ Mail Service** (`com.day.cq.mailer.DefaultMailService`) with
  the SMTP host, port, credentials and From address. This bundle never sets the sender and never
  connects to SMTP itself. On AEM as a Cloud Service, SMTP egress needs Advanced Networking with
  port forwarding for 465/587 through the customer proxy. `relayEmailRecipients` only names
  recipients; an empty list disables the email transport.
- **Link.** `relayConsoleUrl` sets the absolute console URL used in every summary. When it is
  empty, the URL is derived from the write request (scheme, host and the dashboard path), so a
  notification never points at another tier.

Delivery mechanics:

- The write thread only builds the redacted payload and offers it to a bounded queue
  (`relayQueueSize`). One daemon thread performs the HTTP/SMTP calls. A slow or dead endpoint can
  never delay or fail a write: the INTENT/outcome audit rows and the HTTP answer are already
  written.
- `relayMaxPerInterval` is a hard cap per `relayIntervalSeconds` across all transports. An
  over-cap summary is not queued and is audited as `RELAY_CAP_REACHED`. A full queue drops the
  summary and audits `RELAY_QUEUE_FULL`; neither case changes the write's result.
- Every string is redacted with the same `JobMapper.redactText` the job detail uses. Webhook URLs
  must be HTTPS; plain HTTP is accepted only for `127.0.0.1`/`localhost` so the unit tests can use
  a local server. A non-HTTPS URL disables that transport with a warning.
- There is no inbound endpoint, no command parser and no chat identity mapping. A link in a
  message opens the console and is an ordinary authenticated session.
- `meta.relay` reports `enabled`, `slack`, `teams` and `email` (configuration presence only).
  Counters and the last error are in the relay's own status map, not exposed as a URL.

Operator-visible evidence is the audit trail: `action=RELAY` with outcomes `RELAY_SENT`,
`RELAY_FAILED`, `RELAY_CAP_REACHED`, `RELAY_QUEUE_FULL` and `RELAY_NOT_CONFIGURED`, and
`metadata.transport` set to `slack`, `teams`, `email` or `all`.

## Logs

The author SDK writes to `crx-quickstart/logs/error.log`. The package logs under these loggers:

| Logger | What it tells you |
| --- | --- |
| `io.github.rohithv16.aem.jobmanager.api` | Servlet errors, request failures |
| `io.github.rohithv16.aem.jobmanager.access` | Reserved for the per-request line; nothing writes to it in 1.0 (see §Observability) |
| `io.github.rohithv16.aem.jobmanager.audit.sink` | One NDJSON audit record per line when the `logger` sink is enabled |
| `...service.JobQueryServiceImpl` | JobManager query failures |
| `...service.JobControlServiceImpl` | Stop/retry/remove/requeue failures |
| `...audit.AuditServiceImpl` | Audit store and service-resolver failures |
| `...service.MetricsServiceImpl` | Metric snapshot failures |
| `...service.MetricsSamplerTask` | Sampling scheduled / rejected by the Sling Scheduler, sampler run failures |
| `...service.ElevationExpiryTask` | Elevation expiry scheduled, and the `EXPIRED` transition |
| `...service.EdgeProbe` | Anonymous-reachability probe failures (debug level) |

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

Expected for viewers and operators. Add the user to `aem-job-manager-admins`.

## Performance

- `maxQueryLimit` bounds the number of jobs fetched per topic query.
- `queryCacheSeconds` (default 3) memoises identical list queries inside the bundle; responses
  themselves are never cached by the browser (`Cache-Control: no-store, private`).
- The UI virtualizes the table, so a 500-row page does not create 500 DOM nodes.
- Auto-refresh is chosen in the header (off / 5 / 10 / 30 / 60 s, default 30 s). While active or
  queued jobs exist it is shortened to at most 5 s; it pauses while the tab is hidden, and `off`
  stops list, stats and job detail polling.
- Audit reads are capped at 90 days per query; the CSV export is capped at `maxExportRows` and
  reports truncation in `X-Audit-Truncated`.

For a busy author, start with `defaultLimit=100`, `maxLimit=500`, `queryCacheSeconds=5`. Increase
only after checking heap and response time.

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
`dispatcher/` module **ships a fragment to copy** — it is `packaging=pom` and is not built into the
deployment artifact, so adding the module to your reactor protects nothing by itself. Copy
`ajm_filters.any` into your dispatcher configuration and include it **before** `default_filters.any`;
see `dispatcher/README.md` for the exact include order and why ordering is the whole point.

Every API response also sets `Cache-Control: no-store, private` and
`X-Content-Type-Options: nosniff`. Headers protect users from a shared cache; they are not a
substitute for the deny rules.

### Anonymous reachability probe

Set `edgeProbeUrl` to the public URL of the API (for example
`https://www.example.com/content/aem-job-manager/dashboard/jcr:content/api/list.model.json`) and the
health endpoint reports what an unauthenticated caller would get:

| Status | Meaning |
|---|---|
| `OK` | redirected to a login page, or refused (401/403) — the edge is protecting it |
| `FAIL` | a 2xx: the API is being served anonymously. Fix the dispatcher filters |
| `WARN` | unreachable, unconfigured, or a 5xx — proves neither protection nor exposure |
| `SKIPPED` | no `edgeProbeUrl` configured |

The probe never reports `OK` for an unreachable URL; "I could not check" is reported as `WARN`.

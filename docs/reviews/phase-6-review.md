# Phase 6 (observability) — review

**Reviewer scope:** F6.1–F6.6 as delivered — `ConsoleMetrics`, `ApiRequestFilter`, `RequestCorrelation`,
`MetricsModel`/`MetricsPromServlet`, `QueueHealthService`/`QueueModel`/`QueueCsvServlet`,
`ConsoleHealthService`/`ConsoleHealthCheck`/`PlatformHealthCheck`/`HealthModel`, `DiagnosticsModel`,
`AuditServiceImpl`, `AuditSinkService` + `AuditSink`/`SinkRecord`/`LoggerAuditSink` and the (since
removed) webhook audit sink,
`MetricsService(Impl)`/`MetricsSamplerTask`, `JobManagerConfig`/`JobManagerSettings`, `ApiSupport`,
dashboard `.content.xml`, `ui.frontend/src/lib/observability.ts`, `AboutView.tsx`, `AuditView.tsx`.

**Method:** static read only. No Maven/npm run, no git operations, no code edits. Line numbers are
from the working tree at ~15:05 IST; **symbols are authoritative**.

**Churn warning:** a second agent is editing `core/` for Phase 5 findings while this review was
written. `AuditServiceImpl` changed at 15:04 (a `withEnvironment()` stamp was added between my first
and second read) and `MetricsServiceImpl`, `JobManagerSettings`, `JobControlServiceImpl`,
`JobActionServlet`, `JobMapper`, `JobQueryServiceImpl` carry staged or unstaged changes. Findings
against those files are marked **unstable at read time**; re-check the symbol, not the line.

---

## Verdict

The Phase 6 *shapes* are right and unusually disciplined: the metric store really is fixed-size
arrays, correlation ids really are sanitised by an allowlist regex, `NO_DATA` really is not a pass,
and the `ConsoleHealthCheck`/`PlatformHealthCheck` split genuinely keeps "AEM slow" out of the
console's CRITICAL state. The defects are not in the design; they are in four places where the
delivery quietly substitutes a cheaper signal for the one it claims:

1. audit durability is traded away the moment a second sink is enabled (P6-01),
2. the highest-value audit rows are the ones that carry no correlation id (P6-02),
3. the queue board samples on the *request* thread, and its cache is shorter than every caller's
   poll period (P6-03),
4. the diagnostics "audit writability" probe cannot fail the way a real audit write fails (P6-04).

Counts: **4 High, 7 Medium, 9 Low**.

---

## Findings

| # | Sev | `file:symbol` | Operator consequence | Minimal fix |
|---|---|---|---|---|
| **P6-01** | **High** | `audit/AuditServiceImpl.java:record` (`return jcrWritten \|\| sideAcknowledged`), gated by `service/JobControlServiceImpl.java:intent` (`boolean recorded = audit.record(...)`) and `:finish` | Enabling the `logger` sink (the documented SIEM path) silently converts audit from fail-closed to best-effort: if the JCR commit fails, the logger returns `true` and the STOP/RETRY/REMOVE still executes. The only surviving record is a rotated log line outside the audit store and its retention policy. With `webhook`, `accept()` returns `true` on **enqueue**, so an action can be "audited" by a record that is later dropped or lost on restart. | Gate on the durable store whenever `jcr` is enabled: `return jcrWritten \|\| (!jcrEnabled && sideAcknowledged)`. If a sink-only mode is wanted, make it an explicit `auditRequired=false` switch, not a side effect of adding a sink. |
| **P6-02** | **High** | `api/JobActionServlet.java:doPost` (`new JobControlService.AuditContext(userId, role, remoteIp, userAgent)`), consumed by `JobControlServiceImpl:intent`/`:finish`/`:execute` FORBIDDEN branch | `POST /api/action` — STOP, RETRY, REMOVE, REQUEUE, SCHEDULE — writes audit rows with **no** `metadata.requestId`, so the new Request column in `AuditView` shows `—` for exactly the rows an operator correlates during an incident. The idempotency key (`request.requestId()`) is also never recorded. Reads (`VIEW`/`LIST` via `ApiSupport.record`) *do* carry it, so correlation works where it matters least. | Put `RequestCorrelation.id(request)` on `AuditContext` (and the idempotency key alongside it) and `metadata.put("requestId", …)` in `intent()`, `finish()` and the FORBIDDEN branch. `SinkRecord` and the webhook header then follow for free. |
| **P6-03** | **High** | `service/QueueHealthService.java:board` → `:sample` (`synchronized`), `CACHE_MS = 10_000`, callers `api/QueueModel.java:initialize`, `service/ConsoleHealthService.java:queueRows`, `api/DiagnosticsModel.java:queueSummary`, `api/QueueCsvServlet.java:doGet` | `board()` re-samples inline whenever the cache is older than **10 s**, while the sampler period is 60 s and `useQueue` polls every **30 s** — so essentially every Queue/About poll and every Sling health-check run performs the full sample (`MAX_QUEUES` 64 × `TOPICS_PER_QUEUE` 16 × 2 query types ≈ 2 048 `findJobs` calls) on a request or health-check thread. `sample()` is `synchronized` with **no double-check inside the lock**, so N concurrent readers run N sequential samples. The comment "refreshed slower than the server's 10 s cache" describes the opposite of what happens. | Let the sampler own sampling: `board()` returns the cached board (or awaits an in-flight future) and never samples. If on-demand sampling is required, use a single-flight future + `CACHE_MS ≥ metricsIntervalSeconds`. |
| **P6-04** | **High** | `api/DiagnosticsModel.java:audit` (create → delete → single `commit()`, then `residue = getResource(probePath) != null`) | The "audit writability" probe is a net-zero transient change, so Oak commits an empty diff, checks no permission, and persists nothing. `residue` is false by construction. A service user with `jcr:read` but no `jcr:addChildNodes` gets **PASS** with the text "Created, deleted and committed a probe node under /var/aem-job-manager/audit", while every action refuses with "The audit store is unavailable". | Don't invent a weaker probe: `ReadinessService` already does the honest one (`session.hasPermission(AUDIT_PATH, ACTION_ADD_NODE \| ACTION_SET_PROPERTY)`). Reuse it here and surface its verdict, or create + **commit**, verify, then delete + commit. |
| **P6-05** | Medium | `audit/AuditSinkService.java:health` + `service/ConsoleHealthService.java:sinkRows` (fallback row "Only the durable JCR sink is enabled") | There is **no** `AuditSink` with id `jcr` (only the NDJSON logger and the webhook audit sink existed), so `health()` never contains a jcr row. When no *enabled* sink row exists — `auditSinks=["webhook"]` with a blank webhook URL setting, or a case-exact typo such as `"JCR"` or `"loger"` (values are trimmed but not lower-cased) — the fallback reports **PASS** while `jcrEnabled()` is false and every write is refused. | Emit a row from `jcrEnabled()` regardless of registered sinks, and make "configured sinks that are all disabled" a FAIL row naming the offending `auditSinks` value. |
| **P6-06** | Medium | `api/HealthModel.java:initialize` (`response.setStatus(available ? 200 : 503)`) | `/api/health.model.json` is `UP`/200 whenever the `JobManager` service exists, even when the console block inside it says `FAIL` (audit store broken, sampler dead). An uptime probe on this endpoint stays green through a total write-path failure; only the Sling HC tags see the truth. | Map `report.status()`: `FAIL → 503 DEGRADED`, `WARN → 200` with `status:"DEGRADED"`, and document which field monitors should key on. |
| **P6-07** | Medium | `service/ConsoleMetrics.java:indexOf` + `sinkIndex` (`SINKS`, `SINK_RESULTS`) | Every allowlist except the sink pair ends with a reserved bucket. `SINKS[last]` is `webhook` and `SINK_RESULTS[last]` is `dropped`, so an unknown sink id is counted as **webhook/dropped**. A customer `AuditSink` named `splunk` that is failing shows up as webhook drops, and `ConsoleMetricsTest.aBurstOfDistinctSinkNamesCannotGrowTheStore` asserts the fold without asserting the labels. The CHANGELOG claim "an unknown value folds into `other` / `unknown`" is false for this pair. | Append `other` to `SINKS` and `unknown` to `SINK_RESULTS` (12 cells, still constant) and assert the resulting label in the test. |
| **P6-08** | Medium | `service/QueueHealthService.java:slo` (`burn5`, `burn60`) | `burnRate` is the *share of sampled jobs over target*, not an error-budget burn rate, and it has no minimum sample size: one breaching job yields `burnRate5m = 1.0`, which `AboutView` renders as "burn 5m 100%". With no sample at all it yields `0.0` next to `NO_DATA` — a reassuring zero for "unknown". | Rename to `breachShare5m/60m` (or compute a real burn rate), return `null` below a minimum n (e.g. 20), and render `—`. |
| **P6-09** | Medium | `service/QueueHealthService.java:percentile` + `row` (`waitP50`/`waitP95`) | `percentile(n=1)` returns that single value, so a one-job queue reports a "p95" that is one observation (asserted as correct in `QueueHealthServiceTest.aWaitingJobPastTheTargetIsABreachWithARealWait`). Note: the observed live combination `waitP95Ms:null` **with** `slo.samples:1` is not producible by this code (`samples == waits.length`, and `percentile` is non-null for n ≥ 1) — investigate that board separately; the defect in the source is the reverse. | Return `null` below a minimum n and label the column "p95 (n ≥ 20)"; add a test that a single sample yields no p95. |
| **P6-10** | Medium | `service/MetricsServiceImpl.java:history` (iterates every child, then filters by `timestamp`) | With the default 168 h retention at 60 s that is ~10 080 children; every `/api/stats` call reads and parses all of them — including the per-node `topics` JSON blob it then discards — to return at most 1 440 points (`JobQueryServiceImpl` embeds `metrics.history(24)`; `useStats` re-runs on the operator's live-refresh interval). | Parse the child **name** (bucket millis) and skip before `getValueMap()`; don't read `topics` on the history path; cap rows. |
| **P6-11** | Medium | `audit/AuditSinkService.java:deliver` (loops `sink.accept()` on the caller thread; no timeout) | Only the shipped webhook is non-blocking (internal bounded queue). The SPI is public and documented as pluggable, and the dispatcher's own javadoc promises a sink "may block for at most its own timeout" — nothing enforces that. A customer sink doing a synchronous HTTP call adds its full timeout to every action, twice (INTENT + outcome). | Wrap each `accept()` in a bounded executor with a timeout, or state "sinks must be non-blocking" as a hard contract in `AuditSink` and fail health when a sink exceeds a budget. |
| **P6-12** | Low | `service/MetricsServiceImpl.java:recordIfDue` (early return when the interval bucket exists) + `ConsoleHealthService.java:snapshotRow` | The snapshot is a cluster singleton; on AEMaaCS with ≥ 2 pods the losing pods never set `snapshotLastWrite`, so their "Metrics persistence" row is `UNKNOWN`, which `ConsoleHealthCheck` maps to **WARN** — a permanent, un-actionable WARN on every pod but one. | Treat "bucket exists" as success for this instance, or leave the row `UNKNOWN` but scope it to `platform` and say "written by another instance". |
| **P6-13** | Low | `api/RequestCorrelation.java:operation` + `ConsoleMetrics.OPERATIONS` (`export`) | `ListCsvServlet`/`AuditCsvServlet` are bound to the `list`/`audit` resource types, so `/list.csv` and `/audit.csv` resolve to `operation="list"`/`"audit"`. The `export` bucket can never be incremented, and a `maxExportRows` export is measured as a cheap list. | Derive the label from the extension/selector (`.csv` → `export`) or add `sling.servlet.selectors=export`. |
| **P6-14** | Low | `api/RequestCorrelation.java:begin` → `putMdc` | `MDC.ajmActor` is populated at filter entry, and `ApiRequestFilter` is registered at order `-700` — the same rank as Sling's authentication filter, so ordering is unspecified and the actor is typically `unknown`/`anonymous` on application log lines. The access line itself is emitted after the chain and is correct. | Populate `MDC_ACTOR` after `chain.doFilter` (in `complete()`), or move the filter to an order that provably runs after authentication. |
| **P6-15** | Low | `audit/<webhook audit sink>.java:redactUrl` | Only userinfo and query are stripped. Slack/Teams-style webhook URLs carry the credential in the **path**, which `health()`/diagnostics echo in full to admins. | Keep `scheme://host:port` only (or hash the path) and say so in the docs. |
| **P6-16** | Low | `api/QueueCsvServlet.java:csv` | Quoting handles `,` `"` `\n` but not formula prefixes: a queue name starting `=`, `+`, `-`, `@` is a spreadsheet formula when the handover CSV is opened in Excel. | Prefix a `'` when the first character is one of `= + - @ \t \r`. |
| **P6-17** | Low | `api/DiagnosticsModel.java:csrf` | Hardcoded `PASS`, claiming enforcement "by Sling POST servlet on every non-GET console endpoint" — the console endpoints are resource-type servlets, not the POST servlet, and `RequestGuard.requireWrite` only checks that a `CSRF-Token` header is *present*. A check that cannot fail is not a check. | Return `SKIP` with "platform-enforced, not exercised", or probe the Granite CSRF filter registration. |
| **P6-18** | Low | `audit/AuditQuery.java` (record fields; `matches`) | No `requestId` field, so the new Request column can only be eyeballed; the documented workflow ("grep the log, find the row") has no server-side entry point. | Add an exact-match `requestId`. |
| **P6-19** | Low | `service/ConsoleMetrics.java:prometheus` (sampler/snapshot gauges) | "Never run" is emitted as `0`, i.e. 1970; `time() - metric` is ~1.7e9, so any staleness alert fires on the first scrape of a fresh instance. | Omit the series when `0`, or add `aem_jobmanager_sampler_present`. |
| **P6-20** | Low | `service/QueueHealthService.java:row` (`drainEta`) | `Math.round(depth / (completionPerMin / 60.0))` cannot overflow (`Math.round` saturates) but is unclamped: 1 completion/hour on depth 100 000 renders "1 666 667 h". A dashboard value that absurd reads as a bug, not as an ETA. | Clamp to a sane horizon (e.g. 30 d) and render "> 30 d". |

### Notes on the priority questions

**Unbounded growth — the claim holds, with two footnotes.** `ConsoleMetrics` is
`AtomicLongArray`×3 sized from `OPERATIONS/OUTCOMES/TIERS` at class-init; `api()`, `sink()` and
`snapshot()` are index arithmetic over those arrays, there is no sweep and no map keyed by input, so
150 or 150 000 distinct paths all land in `operation="other"` and the store cannot grow. `225`
is correct (`15 × 5 × 3`), and the sink store is 9 cells. The two footnotes: the sink pair has no
reserved bucket so unknown ids are *mis*-attributed rather than folded (P6-07), and queue names never
reach the metric store at all (good) — but they do reach `QueueHealthService.states`, which is capped
at 64 with `truncated=true` (also good; queues past the cap have **no row at all**, which is a
"silently missing queue" rather than a bounded one — acceptable but worth a note in the UI).

**Correlation id — sanitisation is sound, propagation is not.** `SAFE` is anchored, length-capped at
64, starts alphanumeric, excludes `/`, whitespace and all control characters; a rejected value is
replaced by a UUID and never echoed; the id is a *value* only — never a node name (the action
idempotency key is a separate, UUID-validated value). Header, MDC, JSON log line and
`audit.metadata` are all consistent for reads. What fails is the async/write path (P6-02) and the MDC
actor ordering (P6-14).

**Health honesty.** `UNKNOWN → WARN` is real in both checks, `NO_DATA` never ranks as PASS, and
`PlatformHealthCheck` cannot return CRITICAL. Where it goes wrong: the console's *own* sinks row can
say PASS when nothing is enabled (P6-05), snapshot freshness is instance-local (P6-12), and
`/api/health` never reflects the console verdict in its status code (P6-06). `PlatformHealthCheck`
does **not** go green while the platform is down: a missing `JobManager` yields an `UNKNOWN` queue
row → WARN. It can go green while the platform is *paused*, though — `queue.isSuspended()` is read
into `QueueRow.suspended` but never becomes a health row, so a fully-suspended queue set with an
empty depth reports PASS until a job ages past `queueWaitSloMs` (default 5 min).

**SLO arithmetic.** No division by zero (`samples5 == 0 ? 0 : …`), and the 60-slot rings are fixed.
The values are still dishonest in two ways: no minimum n for burn (P6-08) and no minimum n for p95
(P6-09). `slo.state` with zero samples is `NO_DATA`, never PASS — that one holds. Board-level
`sloState` takes the *worst* row, but `PASS` outranks `NO_DATA`, so one passing queue plus 63
no-data queues headlines "within SLO"; per-queue rows mitigate it.

**Diagnostics safety.** Admin gate is real (`requireAdmin` on `capabilities.role()`, after
`requireView`), the redactor is applied to every `check()` detail/fix, the settings section is a
positive allowlist (`EFFECTIVE_KEYS`) that a new config property cannot enter by accident, and no
secret key, service-user credential or OS path is emitted. The leaks are smaller than the design:
the audit probe is a false PASS (P6-04), the webhook path survives URL redaction (P6-15), and the
CSRF row is hardcoded (P6-17). `probePath`/`mappingPid` are JCR/PID names, not filesystem paths —
that part is fine.

**Sink isolation.** A throwing sink cannot fail the action (`catch (Exception | LinkageError)`), the
webhook queue is bounded with a dropped counter, timeouts are set, and the daemon thread is named.
Two gaps: the dispatcher enforces no timeout of its own (P6-11), and "accepted" for the webhook means
"enqueued", which P6-01 turns into an audit-durability hazard.

**Regression check (audit fail-closed).** Not a regression *by default* — `auditSinks` defaults to
`{"jcr"}`, so `sideAcknowledged` is false and `record()` still returns `jcrWritten`. It becomes a
regression as soon as any side sink is enabled, which is the documented onboarding step for a SIEM
(P6-01). `recordStore(jcrWritten)` is still called correctly, so the health check does turn red; the
problem is that the action already executed.

---

## Claims that do not hold

| Claim (source) | What the code does |
|---|---|
| "… and in the audit record's metadata (so the detail view can show it next to the audit row)" (`RequestCorrelation` javadoc); "in `audit.metadata.requestId`, which the audit table now renders as a Request column" (CHANGELOG F6.2); "one request produces one log line whose `requestId` matches the audit record" (plan F6.2 acceptance) | True for read rows and for `PURGE`/`ELEVATION`/`SCHEDULE_CANCEL`/`REDRIVE`; **false for every job action** (`JobActionServlet` → `JobControlServiceImpl.intent/finish`). The column shows `—` where it is needed. |
| "An unknown value folds into `other` / `unknown` instead of creating a series" (CHANGELOG F6.1; `ConsoleMetrics` javadoc: "Unknown values are folded into `operation="other"`, `outcome="unknown"` and `tier="unknown"`") | True for the API triple and for sinks' *cardinality*, but the sink pair has no reserved bucket: an unknown sink becomes `webhook`, an unknown result becomes `dropped`. |
| "a sandboxed audit write probe (create + delete + commit, residue verified)" (CHANGELOG F6.5; `docs/operations.md` "an audit write probe (create + delete + commit, verified residue-free)") | Nothing is created in the repository: create+delete in one commit is an empty diff. It verifies **read** access to `/var/aem-job-manager/audit`, and `residue` cannot be true. |
| "consecutive audit/metric write failures" (CHANGELOG F6.3; plan F6.3) | Not consecutive: `auditRow()` compares the last-success timestamp to the last-failure timestamp (`failed > ok`). One failure followed by one success clears it; a failure before any success reads FAIL indefinitely. |
| "Sampled on the metrics tick, so a stopped consumer shows `stalled` within one interval" (CHANGELOG F6.4); "Sampling runs on the metrics tick (60 s by default), so a stopped consumer is visible within one interval" (`docs/operations.md`) | `board()` samples on demand whenever the 10 s cache is stale, so sampling is driven by *readers*, not the tick. Stall detection itself needs two samples (`completionPerMin != null`), i.e. two intervals, not one. |
| "Sampling is capped (50 jobs/topic, 16 topics/queue, 64 queues) and reads no job properties" (CHANGELOG F6.4) | Caps hold, "reads no job properties" holds. But the cap is per queue-pair **and** the call count (≈2 048 `findJobs`) is what lands on the request thread; the docs present the cap as a cost bound. |
| "the queue board … is cached for 10 s" (diagnostics `queryHints`) | Cached *and re-sampled* every 10 s on the caller's thread — the hint implies the cache saves the work, and with a 30 s poll / 60 s tick it almost never does. |
| "A check that cannot decide … is never OK" (README, `docs/operations.md`) | Holds for the two Sling health checks; does not hold for `/api/health.model.json`'s top-level `status`/HTTP code (P6-06) or for the diagnostics sinks row (P6-05) / audit probe (P6-04). |
| "`aem_jobmanager_sink_events_total` — counter, labels `sink`, `result` = `sent` / `failed` / `dropped`" (`docs/operations.md` metric table) | No code path records `sink="jcr"` — there is no `jcr` `AuditSink`. The durable store is invisible in the sink metric, so "which sink took the record" is unanswerable for the only sink that gates a write. |
| "an audit call is acknowledged when at least one enabled sink accepted the record … A sink that throws is caught by the dispatcher and never fails the action" (`docs/operations.md`, CHANGELOG F6.6) | Accurate and honestly disclosed for the *write gate*, but "accepted" silently means "enqueued" for the webhook, and the dispatcher's promise of "may block for at most its own timeout" (`AuditSinkService` javadoc) is not enforced for third-party sinks. |
| "Never logged, never returned in health: presence only" (the webhook audit sink's `secret` javadoc) | True for the secret value; the URL *path* is returned in health and diagnostics (P6-15). |

---

## Could not be determined statically

- **The `p95:null` with `samples:1` board reading.** Not reproducible from this source: `samples`
  and the wait array are the same length, so `p95 == null` implies zero samples. Either the board was
  read mid-edit, or `samples` came from a different field/version. Worth reproducing before filing.
- **Whether the diagnostics probe really commits an empty diff** — depends on Oak's transient
  handling for a create+delete pair. Strongly expected (Oak diffs base vs head), not provable here.
- **Whether `MDC.ajmActor` is always pre-authentication** — depends on the runtime ordering of two
  filters registered at the same `-700` order; unspecified, so it may work on one instance and not
  another.
- **Real `jobManager.findJobs` cost** on a production author (index-backed, but the 2 048-call
  worst case and the Sling HC timeout interaction need measurement).
- **Whether AEMaaCS runs ≥ 2 pods for this service** (decides how visible P6-12 is).
- **`findJobs(type, null, 50, …)` selection order** for the default `*` queue, so the bias in
  `sampleWaits` (a global top-50 filtered by queue name can legitimately return zero samples for a
  deep default queue and report `NO_DATA`) cannot be quantified — only identified.
- **Topic cardinality** for the snapshot-size estimate (P6-10 notes the mechanism, not the MB).
- **Whether the Granite CSRF filter covers the resource-type servlets** — needed to judge P6-17.
- **Behaviour under a (now retired) webhook URL that is not `http(s)`** (`URI.toURL().openConnection()` cast) —
  the exception is caught, but the resulting health text is unverified.

---

## The finding most likely to hurt in week one

**P6-03.** It needs no misconfiguration and no bad luck: deploy, open the console, leave the Queue or
About panel open. `useQueue` polls every 30 s, the server cache lives 10 s, and `board()` samples
synchronously under one monitor — so each open tab issues up to ~2 000 `findJobs` calls per poll on
a request thread, and the same work is triggered by both Sling health checks. The observable symptom
is "the console got slow after we deployed, and the health checks flap" — which is exactly the
failure mode an observability phase must not introduce. P6-01 is the higher-severity finding, but it
needs a JCR failure to bite; P6-03 bites on day one.

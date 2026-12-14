# Phase 6 fix batch — verification

**Scope:** the 20 findings in [`phase-6-review.md`](phase-6-review.md) (4 High, 7 Medium, 9 Low) plus the
group-provisioning product decision, checked against the working tree.

**Method:** static read only. No Maven/npm, no git, no code edits. Line numbers are from the working
tree at ~16:05–16:20 IST on 2026-12-11; **symbols are authoritative**. The fix batch's own summary
(`CHANGELOG.md` → *Fixed — Phase 6 review*) was treated as a lead, not evidence.

**Churn warning — read this before trusting any line number.** A second agent is landing Phase 7
(service-user split, audit chain, legal hold) while this was written:

- `config/JobManagerSettings.java` was modified at **16:16:57** mid-verification and now carries
  `writeSubservice`, `auditSubservice`, `auditKeySecret` (`F7.1`/`F7.2`) alongside the old
  `serviceSubservice`.
- `audit/AuditServiceImpl.java` (15:36), `audit/AuditSinkService.java` (15:40) and
  `audit/<webhook audit sink>.java` (15:42) are the files most likely to move next.
- `audit/AuditServiceImpl.java` still calls `settings.serviceSubservice()` and has **no** chain /
  `prevHash` / `UNCHAINED` code at read time, so the Phase 7 audit chain and the service-user split
  are **not yet** in the writer. The Phase 6 verdicts below are against the code as it stood at
  those mtimes; re-check the symbol, not the line, before acting.

---

## Verdict

The fix batch is real. All 20 findings are closed in the code, and the load-bearing one — audit
durability — is now gated on the JCR commit alone for the shipped (`auditSinks=["jcr"]`) default.
The two unit tests the batch added assert exactly the two directions the review asked for, and the
queue board no longer reaches `findJobs` from a request thread (proved by a test that fails on a
mock call). I found no regression in the tier gate, the CSRF check or the read-only gate.

Two structural notes that are not finding failures but matter operationally:

1. **The side-sink fan-out is still synchronous from the caller's point of view.** `accept()` runs
   on a pool, but `deliver()` blocks the request thread on `future.get(timeout)` once per sink,
   sequentially. A 2 s default × two side sinks can add ~4 s to an action's INTENT and again to its
   outcome. Bounded, but not fire-and-forget.
2. **`/api/health` reports `UP` for an all-`UNKNOWN` console** (`statusFor(true,"UNKNOWN")`), which
   the new test locks in. "Cannot decide is never OK" now holds for the two Sling checks but not for
   the endpoint's top-level status in the all-unknown case.

---

## Finding-by-finding

| # | Status | Code evidence (`file:symbol`) | Reasoning |
|---|---|---|---|
| **P6-01** | **VERIFIED** | `audit/AuditServiceImpl.java:record`; `audit/AuditSinkService.java:deliver`; tests `audit/AuditServiceImplTest.java:aFailedJcrCommitRefusesTheActionEvenWhenALoggerSinkSucceeds` / `aSuccessfulJcrCommitProceedsEvenWhenTheSinkThrows` | `record()` computes `jcrEnabled`, and when true does `jcrWritten = writeJcr(event)`; returns `false` on a failed commit **before** calling `fanout.deliver`; calls sinks strictly after a true commit; ignores their boolean. The sink-only branch (`!jcrEnabled`) is the only place a sink ack satisfies the gate and is an explicit config. Test 1 asserts `record()==false`, `logger.calls==0` (sinks not invoked) and `AUDIT_WRITE_FAILED==1`. Test 2 asserts `record()==true`, `AUDIT_WRITE_OK==1`, and a throwing sink is counted as `webhook/failed==1` without failing the action. Directly the two directions asked for. *Unstable at read time.* |
| **P6-02** | **VERIFIED** | `api/JobActionServlet.java:doPost` (builds `AuditContext` with `RequestCorrelation.id(request)` + `actionRequest.requestId()`); `service/JobControlService.java:AuditContext`; `service/JobControlServiceImpl.java:withRequest`/`intent`/`finish` + the `FORBIDDEN` branch of `execute`; `api/ApiSupport.java:record` | `AuditContext` now carries `requestId` and `idempotencyKey`; `withRequest` writes `metadata.requestId` / `metadata.idempotencyKey` in `intent()`, `finish()` **and** the request-level `FORBIDDEN` row. Elevation/revoke, quarantine redrive, scheduled cancel and audit purge do not build an `AuditContext`; they go through `ApiSupport.record`, which calls `RequestCorrelation.stamp` (`putIfAbsent("requestId", id)`). A missing header is turned into a generated UUID by `RequestCorrelation.resolve`, so the row carries an id; if the filter attribute were absent, `id()` returns `""` and the key is omitted rather than written as `"null"`. `JobControlServiceImplTest` asserts `metadata.requestId=="corr-junit"` and the idempotency key. |
| **P6-03** | **VERIFIED** | `service/QueueHealthService.java:board` / `sample` / `staleAfterMs`; `service/MetricsSamplerTask.java:run`; callers `api/QueueModel.initialize`, `api/QueueCsvServlet.doGet`, `api/DiagnosticsModel.queueSummary`, `service/ConsoleHealthService.queueRows`; test `QueueHealthServiceTest.readingTheBoardNeverSamplesOnTheCallersThread` | `board()` only reads the `volatile cached` snapshot, computes `age`/`stale` against `staleAfterMs()` and returns; it never calls `sample()`. `sample()` is called only from `MetricsSamplerTask.run` (the metrics tick) and tests. `findJobs` is reachable only inside `sample()` (plus the legitimate list/detail query paths). The test verifies `findJobs` is **never** called from `board()` and returns in <1 s. Staleness fields (`stale`, `ageMs`, `staleAfterMs`) are on `Board` and asserted (`staleAfterMs==180_000`). |
| **P6-04** | **VERIFIED** | `api/DiagnosticsModel.audit` | Replaced create→delete→commit with a read-only probe: `session.hasPermission(AUDIT_PATH, ACTION_ADD_NODE)` **and** `ACTION_SET_PROPERTY` on the service resolver. No `resolver.create`, no `commit()`, no transient node; `probe.residue=null`, `probe.sandboxed=false`, `probe.method="session.hasPermission(...)"`. This is the same check `ReadinessService.audit` uses. |
| **P6-05** | **VERIFIED** | `audit/AuditSinkService.health` / `jcrEnabled` / `unregisteredSinkIds`; `service/ConsoleHealthService.sinkRows` | `health()` always emits a `jcr` row from `jcrEnabled()` (not from a registered sink) with `durable:true`; `sinkRows()` maps it to PASS/FAIL, and when no sink is enabled emits a FAIL naming `auditSinks`, and emits a WARN per `unregisteredSinkIds()` entry (typos like `JCR`/`loger`). Tests: `theDurableStoreIsAlwaysReportedEvenWhenNoSinkHasThatId`, `aConfiguredSinkIdNoSinkAnswersToIsReportedAsUnknown`. |
| **P6-06** | **VERIFIED** | `api/HealthModel.statusFor` / `httpStatusFor` / `initialize` | `FAIL→DEGRADED`+503, `WARN→DEGRADED`+200, missing `JobManager`→DEGRADED+503; `monitor.key="status"` and `monitor.degradedValues=["DEGRADED"]` are emitted. `HealthModelStatusTest` asserts all four transitions. Residual: `UNKNOWN→UP`/200 is also asserted, so an all-unknown console reads UP (see risks). |
| **P6-07** | **VERIFIED** | `service/ConsoleMetrics.java:SINKS`, `SINK_RESULTS`, `sinkIndex`; test `ConsoleMetricsTest.aBurstOfDistinctSinkNamesCannotGrowTheStore` / `aShippedSinkKeepsItsOwnLabel` | `SINKS={jcr,logger,webhook,other}`, `SINK_RESULTS={sent,failed,dropped,unknown}` → 4×4=16 constant cells. `indexOf` falls back to the last element, so an unmapped `splunk`/result folds to `other`/`unknown`, not `webhook`/`dropped`. The test asserts the folded labels and the 16-cell cardinality; a second test asserts a shipped sink keeps its label. |
| **P6-08** | **VERIFIED** | `service/QueueHealthService.java:slo` (`MIN_SAMPLES=20`), `row`; `docs/api.md` | `burn5 = samples5 < MIN_SAMPLES ? null : …`, `burn60 = samples < MIN_SAMPLES ? null : …`. `QueueHealthServiceTest.aWaitingJobPastTheTargetIsABreachWithARealWait` (n=1) asserts `burnRate5m==null`, and `aQueueThatStopsCompletingIsStalledWithinOneInterval` asserts null at n=1. `docs/api.md` states the 20-sample minimum and that these are breach *shares*. |
| **P6-09** | **VERIFIED** | `service/QueueHealthService.java:row` (`waitP95 = waits.length < MIN_SAMPLES ? null : percentile(...)`); `QueueHealthServiceTest.aWaitingJobPastTheTargetIsABreachWithARealWait` / `twentySamplesProduceAP95AndARealBreachShare` | p95 is `null` below 20 and non-null at 20; p50 still returns the single value (it is labelled p50, not p95). Docs state "`waitP95Ms` is null below 20 observations". The review's note about a live `p95:null`+`samples:1` board is not reproducible here (expected). |
| **P6-10** | **VERIFIED** | `service/MetricsServiceImpl.history` | `bucketMillis(child.getName())` is parsed and compared to `cutoff` **before** `getValueMap()`; rows are capped by `cap`; the `topics` blob is never read. |
| **P6-11** | **VERIFIED** (caveat) | `audit/AuditSinkService.java:accept` / `deliver` / `timeoutMs`; test `AuditSinkServiceTest.aSinkThatBlocksIsCutOffAtTheConfiguredTimeout` | Each `accept()` is submitted to a bounded `ThreadPoolExecutor` (4 workers, queue 64, daemon threads) and awaited with `future.get(auditSinkTimeoutMs)`; timeout → `cancel(true)` + counted `failed`. The sink *executes* off the request thread and the wait is bounded. Caveat: `deliver()` is called synchronously from `record()`, so the request thread blocks up to `timeout` per sink, sequentially (see risks). |
| **P6-12** | **VERIFIED** | `service/MetricsServiceImpl.recordIfDue` (`snapshotObserved` on bucket-exists); `ConsoleHealthService.snapshotRow` | When the interval bucket already exists, `consoleMetrics.snapshotObserved(now)` is recorded and `snapshotRow()` uses `max(snapshotLastWrite, snapshotLastObserved)`, so the losing pod reports PASS ("written by another instance"), not a permanent UNKNOWN/WARN. |
| **P6-13** | **VERIFIED** | `api/RequestCorrelation.operationFor`; `api/ApiRequestFilter.doFilter` | The filter derives `operation` from `operationFor(request)`, which returns `export` when the extension is `.csv` or a selector is `export`, before falling back to the path segment. Test `aCsvRequestIsLabelledExportEvenThoughItSharesTheReadResourceType`. |
| **P6-14** | **VERIFIED** | `api/RequestCorrelation.putMdc` / `complete` | `putMdc` no longer sets `ajmActor`; `complete()` sets it after `chain.doFilter` (post-authentication) and clears the MDC. The access line consequently carries the real actor. (Mid-request application log lines still have no actor, which is the trade-off of the chosen fix.) |
| **P6-15** | **VERIFIED** | `audit/<webhook audit sink>.redactUrl`; test `AuditSinkServiceTest.theWebhookUrlIsReportedWithoutUserinfoOrQuery` | Returns `scheme://host[:port]` plus `/…` when a path or query exists; userinfo and query are gone. Test asserts `https://example.com/…` and `https://hooks.slack.com:443/…`. |
| **P6-16** | **VERIFIED** | `api/QueueCsvServlet.csv`; test `QueueCsvServletTest` | Prefixes `'` when the first char is `=`, `+`, `-`, `@`, `\t` or `\r`, then applies CSV quoting. Tests cover `=HYPERLINK`, `+SUM`, `-1`, `@cmd`, and a benign name. |
| **P6-17** | **VERIFIED** | `api/DiagnosticsModel.csrf` | The row is now `SKIP` with "the read-only report does not exercise either, so it cannot claim a PASS"; the hardcoded `PASS` and the false "Sling POST servlet" claim are gone. |
| **P6-18** | **VERIFIED** | `audit/AuditQuery` (field, `normalized`, `matches`); `api/AuditRequest.parse` (`?requestId=`); test `AuditQueryTest.requestIdIsAnExactMatch` | `requestId` is an exact-match filter against `metadata.requestId`; `?requestId=` is parsed; absent filter matches everything. |
| **P6-19** | **VERIFIED** | `service/ConsoleMetrics.prometheus`; test `ConsoleMetricsTest.aNeverRunSamplerDoesNotPublishTheEpochAsItsTimestamp` | The sampler/snapshot timestamp series are omitted when `0`, and `aem_jobmanager_sampler_present` is emitted (`0` before the first tick). Test asserts `present 0` and the absence of both timestamp series. |
| **P6-20** | **VERIFIED** | `service/QueueHealthService.row` (`drainEta`, `drainEtaCapped`), `MAX_DRAIN_ETA_SECONDS`; test `anAbsurdDrainEtaIsClampedToThirtyDaysAndFlagged` | `Math.round` saturates (no overflow), and a result over 30 d is set to `MAX_DRAIN_ETA_SECONDS` with `drainEtaCapped=true`. The flag is exposed in JSON and in the CSV header (`drainEtaCapped`). Test uses 1 completion/hour on depth 100 000 and asserts both. |

### Product decision — group provisioning

| Item | Status | Evidence | Reasoning |
|---|---|---|---|
| Default `managedGroups=true` | **VERIFIED** | `config/JobManagerConfig.java:managedGroups() default true`; `config/JobManagerSettings.java:managedGroups` | Both the annotation default and the field initialiser are `true`. |
| Conventional groups in `config.author` | **VERIFIED** | `ui.config/.../config.author/...JobManagerConfig.cfg.json` | `managedGroups:true`, `viewerGroups=[aem-job-manager-viewers]`, `operatorGroups=[aem-job-manager-operators]`, `adminGroups=[aem-job-manager-admins]`. |
| Repoinit creates all three | **VERIFIED** | `ui.config/.../config/...RepositoryInitializer~aem-job-manager.cfg.json` | `create group aem-job-manager-viewers/operators/admins` plus the service user and ACLs. |
| Doctor PASS/FAIL/SKIP per stated rule | **VERIFIED** | `service/ReadinessService.groups` | FAIL only when a group is configured non-empty and absent; empty role set on a read-only (publish) tier → SKIP; empty set on author → WARN naming the consequence; `verified==0` → SKIP; otherwise PASS (naming managed vs BYO). Matches `docs/permissions.md` and `docs/operations.md`. |
| Publish self-sufficient | **VERIFIED** | `config.publish/...RepositoryInitializer~aem-job-manager-publish.cfg.json`; publish `JobManagerConfig.cfg.json` | Publish ships its own repoinit creating `aem-job-manager-viewers` + ACL; the publish config names `viewerGroups=[aem-job-manager-viewers]` and leaves admin/operator empty (SKIPped by the doctor). It does not depend on the author package. |
| BYO without a repoinit edit | **VERIFIED** | `ReadinessService.groups` (managedGroups=false fix text); docs | Setting `managedGroups=false` + own group names works with no repoinit edit. Caveat: the shipped repoinit is unconditional, so the three conventional groups are still created even when `managedGroups=false`; docs say "the console creates no groups", which is inaccurate (the groups are created but unused). |

---

## Regression sweep

| Check | Status | Evidence | Reasoning |
|---|---|---|---|
| Tier gate | **VERIFIED — not weakened** | `api/ConsoleContext.requireWriteTier`; every write servlet calls it (`JobActionServlet`, `ElevationServlet`, `ElevationRevokeServlet`, `QuarantineServlet`, `ScheduledServlet`, `AuditPurgeServlet`) | Present and ordered before CSRF/job resolution in each. |
| CSRF check | **VERIFIED — not weakened** | `api/RequestGuard.requirePost` / `requireWrite` | `requirePost` checks JSON content-type then `requireWrite` (CSRF-Token header + same-origin); HTTP DELETE uses `requireWrite`. Unchanged semantics. |
| Read-only check | **VERIFIED — not weakened** | `api/JobActionPolicy.gate` (`!capabilities.writable() → READ_ONLY`); per-servlet `capabilities.writable()` checks | The request-level gate and the per-item checks still refuse on read-only. |
| "Legacy rows verify as UNCHAINED" | **CANNOT DETERMINE — not present at read time** | `audit/AuditServiceImpl.java` (no `prevHash`/chain/`UNCHAINED`) | The rule is a Phase 7 deliverable and is not in the writer yet (`AuditServiceImpl` mtime 15:36, no chain symbols; Phase 7 keys landed only in `JobManagerSettings` at 16:16). Cannot verify against a moving tree. |
| JSON field renamed or removed | **VERIFIED — none** | `api/QueueModel`, `model/JobDtos`, `ui.frontend/src/api/types.ts` | All Phase 6 field names survive (`burnRate5m/60m`, `waitP95Ms`, `drainEtaSeconds`, `slo`, etc.); the batch **adds** `drainEtaCapped`, `stale`, `ageMs`, `staleAfterMs`, `sampleDurationMs`. `AuditRecord` is unchanged. Frontend `types.ts` matches. The only semantic change is `Health.status` gaining `DEGRADED` (a value, not a rename). |

---

## What the batch introduced that the review did not ask for (and looks risky)

1. **Synchronous wait on the request thread for side sinks.** `AuditSinkService.deliver()` calls
   `accept()` on a pool but does `future.get(timeout)` inline, once per sink, in a loop. The review
   asked for a bounded `accept()`; it did not ask for the caller to still incur the budget. With
   `auditSinkTimeoutMs=2000` and `logger`+`webhook` enabled, an action's INTENT and its outcome can
   each wait up to ~4 s. Bounded, but consider making the post-commit fan-out fire-and-forget (the
   gate is already decided).
2. **`/api/health` returns `UP` for an all-`UNKNOWN` console.** `HealthModel.statusFor(true,"UNKNOWN")`
   is `UP` and the new `HealthModelStatusTest` asserts it. On a fresh/misconfigured instance whose
   every row is UNKNOWN (sampler never ran, no audit attempted, empty queues), an uptime probe keyed
   on `status` sees green. This partially undercuts "cannot decide is never OK" for the endpoint.
3. **`SINKS` gained a `jcr` label that nothing increments.** `AuditSinkService.deliver` skips
   `JCR_SINK_ID`, and `AuditServiceImpl.recordStore` bumps the named `AUDIT_WRITE_*` counters, not
   `sink("jcr", …)`. So `aem_jobmanager_sink_events_total{sink="jcr"}` can never be scraped; the
   docs' "which sink took the record" gap is only half-closed.
4. **`drainEtaCapped` is data-only.** The flag is exposed in JSON/CSV and the docs say "render it as
   `> 30 d`", but `AboutView.tsx` renders `formatDuration(drainEtaSeconds*1000)` (the clamped 30 d)
   with no "capped"/"> " marker. A capped ETA round-trips as an ordinary value in the panel.
5. **`managedGroups` does not gate repoinit.** The repoinit creates the three groups
   unconditionally; `managedGroups=false` only stops the doctor expecting them. Docs
   (`permissions.md`) say "the console creates no groups" — inaccurate on an upgrade/install.
6. **`operations.md` still says a stopped consumer is visible "within one interval."** Stall
   detection needs two samples (`completionPerMin != null`), so it is ~two intervals (60 s default).
   The batch fixed the code/tests but left the sentence in the claims table from the review.
7. **Minor doc-reference error:** `AuditServiceImpl.record` javadoc says sink-only mode is documented
   in `docs/permissions.md`; it is actually documented in `docs/operations.md`. `permissions.md` has
   no `auditSinks` section.

## What could not be determined statically

- **Filter ordering for P6-02.** The correlation id reaching action rows depends on
  `ApiRequestFilter` (`sling.filter.order=-700`) running before the resource-type servlet. If it did
  not, `RequestCorrelation.id()` returns `""` and the key is omitted (renders `—`), never a literal
  `null` — but that would still be a correlation hole. The code cannot prove the dispatch order.
- **Whether the shipped repoinit runs exactly once and leaves the three groups when
  `managedGroups=false`.** Config-level; no runtime probe.
- **Whether Oak's `hasPermission(ADD_NODE|SET_PROPERTY)` on `/var/aem-job-manager/audit` predicts a
  real `resolver.create(...)+commit()`.** This is the same assumption the readiness doctor already
  makes; P6-04 is honest but is a permission proxy, not a commit.
- **Operational cost of the synchronous sink fan-out** (2 s × N on the request thread) — needs
  measurement against a real webhook endpoint.
- **Phase 7 shape.** The service-user split has landed in `JobManagerSettings` (16:16) but
  `AuditServiceImpl` still uses `settings.serviceSubservice()` and has no chain/`UNCHAINED` code.
  Any statement about the chain rule or append-only ACLs would be about a tree that is still moving.

---

## Counts

- Findings: **20 VERIFIED, 0 PARTIAL, 0 NOT FIXED, 0 CANNOT DETERMINE.**
- Product decision: **VERIFIED** (6/6 stated checks; one docs-accuracy caveat on `managedGroups=false`).
- Regression: tier gate **VERIFIED**, CSRF **VERIFIED**, read-only **VERIFIED**, JSON renames **none**;
  the `UNCHAINED` rule is **CANNOT DETERMINE** (Phase 7 in flight, not present at read time).

## Confidence that audit durability can no longer be satisfied by a sink

**High (~0.92), conditional on `jcr` being enabled — which is the shipped default
(`auditSinks=["jcr"]`).** `AuditServiceImpl.record` returns `jcrWritten` and calls `recordStore`
before any sink is touched; on a failed commit it returns `false` and the sinks are never invoked
(asserted by unit test). A sink ack can only satisfy the gate in the explicit `!jcrEnabled` branch,
which is a deliberate, documented sink-only deployment, not a side effect of adding a sink. The
residual 8% is the churn risk: `AuditServiceImpl` is on a Phase 7 edit path and the sink-only branch
is a genuine (if intentional) exception.

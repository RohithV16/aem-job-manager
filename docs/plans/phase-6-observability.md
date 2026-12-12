# Phase 6 — Observability

**Goal:** the console can be operated as a production service: it measures itself, it explains its own failures, and it feeds whatever monitoring stack the customer already owns.
**Depends on:** Phase 1 (F1.7 sampler, F1.8 probe), Phase 5 (topology/identity labels).
**Exit criteria:** all six features DONE; `/api/metrics.prom` (or OTLP) returns real values; a diagnostics call explains a forced misconfiguration.

| # | Feature | Idea | Effort | Status |
|---|---|---|---|---|
| F6.1 | Self-instrumentation | #26 | M | DONE |
| F6.2 | Structured logs + correlation id | #28 | M | DONE |
| F6.3 | Tagged health checks | #29 | M | DONE |
| F6.4 | Queue health board + wait SLO | #30 | L | DONE |
| F6.5 | Diagnostics endpoint | #32 | M | DONE |
| F6.6 | Pluggable sinks / SIEM feed | #31 | L | DONE |

---

## F6.1 — Self-instrumentation
**Steps:** Micrometer `Timer`/`Counter`/`Gauge` around exporters and `JobControlServiceImpl` (`aem.jobmanager.api.duration{tier,operation,outcome}`); registry chosen at runtime (OTLP if the platform agent is present, else a registry-free no-op, plus an optional Prometheus text endpoint); jars embedded via bnd `Embed-Dependency`.
**Acceptance:** an API call increments the counter and records a timer (visible through the endpoint or a debug log); cardinality stays bounded (no topic/job-id tags); absent registry degrades silently.
**Constraint:** no new bundles can be installed on AEMaaCS — everything embedded; tag allowlist enforced in code.

## F6.2 — Structured logs and correlation
**Steps:** MDC `requestId`/`actor`/`operation`/`outcome`/`durationMs`/`instanceId`/`tier`; one JSON line per API call and per write; `X-AJM-Request-Id` response header echoed to the SPA; the same id stamped on the audit record and shown in the detail's audit list; documented field schema in `docs/operations.md`.
**Acceptance:** one request produces one log line whose `requestId` matches the audit record; no payload dumps; bulk operations log one aggregate line.

## F6.3 — Tagged health checks
**Steps:** checks for sampler staleness (WARN beyond 3× interval), consecutive audit/metric write failures, `JobManager` unavailable (ERROR), queue age above SLO (WARN), readiness failures from F5.1 (WARN); all under a dedicated tag so other tooling does not inherit them; same rows rendered in the console.
**Acceptance:** stopping the sampler turns the check WARN without ever ERRORing; the console shows the same status it reports to the platform.

## F6.4 — Queue health board and wait SLO
**Steps:** per queue/topic depth, arrival vs completion rate, wait p50/p95 (`started − created`), service p50/p95, drain ETA, stalled badge (depth>0, no completions for N min), bounded SLO with burn-rate windows exposed as gauges; sampled head for depth (label `sampled=true`); sorted by worst ETA; JSON + CSV.
**Acceptance:** a deliberately stuck queue (consumer stopped) shows stalled within one interval; drain ETA is sane at two different arrival rates; no payload properties are read.

## F6.5 — Diagnostics endpoint
**Steps:** read-only `.../api/diagnostics.model.json`: resolved roles + derivation path, service-user mapping, CSRF, `JobManager` bounds, topic catalog size, snapshot freshness, audit writability (sandboxed probe with guaranteed cleanup), query cost hints; pass/warn/fail rows with remediation text; view permission required.
**Acceptance:** forcing a broken service-user mapping (temporarily) produces a FAIL row naming the mapping; the probe leaves no residue in `/var`; no credential material in the output.

## F6.6 — Pluggable sinks and SIEM events
**Steps:** `AuditSink`/`MetricsSink` SPIs; providers: JCR `/var` (default), NDJSON logger, HMAC-signed HTTP webhook with bounded queue + retries + dropped counter; records carry `tier`/`regionId`/`requestId`/`prevHash` (once F7.1 lands); write-ahead INTENT = "at least one sink acknowledged"; admin view of sink health and last error.
**Acceptance:** with only the logger sink enabled, records appear as one JSON line each; with a webhook pointed at a local mock, delivery + signature verify and a failed delivery increments the dropped counter without blocking the action.

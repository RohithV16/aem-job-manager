# Phase 1 — Correctness and safety floor

**Goal:** the console stops lying. Every state, every action affordance, every "it worked" message and every environment claim is what the repository actually says.
**Depends on:** nothing.
**Exit criteria:** all eight features DONE; `mvn -o clean verify` green; live smoke on 4502; `CHANGELOG.md` entry per feature.

| # | Feature | Idea | Effort | Status |
|---|---|---|---|---|
| F1.1 | Real Sling states | #1 | S | DONE |
| F1.2 | Action-policy matrix | #2 | M | DONE |
| F1.3 | Verified stop outcomes | #3 | S | DONE |
| F1.4 | Query-type targeting | #6 | S | DONE |
| F1.5 | Plan → intent → apply | #5 | M | DONE (store tests deferred to F8.2) |
| F1.6 | Break-glass elevation | #25 | S/M | DONE |
| F1.7 | Traffic-independent sampler | #27 | S | DONE |
| F1.8 | Dispatcher deny + anonymous probe | #24 | S | DONE |

---

## F1.1 — Preserve the real Sling state

**Scope:** `util/JobMapper.java`, `model/JobDtos.java`, `api/ApiParams.java`, `ui.frontend/src/api/types.ts`, `components/JobTable.tsx`, `components/Filters.tsx`, `components/KpiStrip.tsx`, `components/JobDetailPage.tsx`, `docs/api.md`.

**Steps**
1. Add `slingState` (String, nullable → `"UNKNOWN"`) to `JobDtos.Job`; keep `state` as the normalised bucket.
2. `JobMapper.state()` stays the bucket function for filters; add `rawState(Job)` returning `job.getJobState() == null ? "UNKNOWN" : job.getJobState().name()`.
3. Keep `terminal()` false for `UNKNOWN` (a null state must not enable Remove/Requeue).
4. `ApiParams`: accept `state=GIVEN_UP` and `state=DROPPED` as secondary filters that map to `CANCELLED`-class queries plus an in-memory predicate on the raw state; `FAILED` keeps covering `ERROR`/`GIVEN_UP`/`DROPPED`.
5. UI: show the raw state as a secondary chip in the detail header (only when it differs from the bucket) and as an optional table column `Sling state`. Filters get the two new entries under the Failed family.
6. `docs/api.md`: document `slingState`, and that `FAILED` is a bucket.

**Acceptance**
- A job in `GIVEN_UP` reports `state: "FAILED"`, `slingState: "GIVEN_UP"`; `state=GIVEN_UP` returns only it, `state=FAILED` returns it too.
- A job with a null state reports `slingState: "UNKNOWN"` and is not offered Remove/Requeue.
- No existing JSON field renamed.

**Verify**
```bash
B=http://localhost:4502/apps/aem-job-manager/content/dashboard/jcr:content/api
curl -s -u admin:admin "$B/list.model.json?limit=5&includeDetails=true" | python3 -m json.tool | grep -E '"(state|slingState)"'
curl -s -u admin:admin "$B/list.model.json?states=GIVEN_UP" | python3 -c 'import sys,json;print(len(json.load(sys.stdin)["jobs"]))'
```

---

## F1.2 — One action-policy matrix

**Scope:** new `api/JobActionPolicy.java`, `api/JobControlServiceImpl.java`, `util/JobMapper.java`, `model/JobDtos.java`, `ui.frontend/src/api/types.ts`, `components/JobDetailPage.tsx`, `components/JobTable.tsx`, `components/JobsPage.tsx`, `docs/api.md`.

**Steps**
1. `record ActionDecision(Action action, boolean allowed, String reason)` and `JobActionPolicy.decide(Job job, Capabilities caps, TocCatalog catalog)` returning decisions for STOP/RETRY/REQUEUE/REMOVE/RERUN-later.
2. Reasons as stable codes: `OK`, `STATE_NOT_STOPPABLE`, `OOTB_PROTECTED`, `READ_ONLY`, `ROLE_TOO_LOW`, `TERMINAL`, `RETRIES_EXHAUSTED`, `TOPIC_NOT_ALLOWED`.
3. `JobMapper.toDto` derives the four legacy booleans from the matrix, adds `allowedActions[]` and `blockedReasons{}` (action → code).
4. `JobControlServiceImpl.executeOne` consults the same matrix before writing INTENT; the thrown `ApiException` carries the code so the response can distinguish "role" from "policy".
5. UI: action buttons render from `allowedActions`, with a tooltip from `blockedReasons`; the toolbar shows `n of m selected can be stopped` instead of a bare count.

**Acceptance**
- The four booleans still exist and equal the matrix result.
- With `allowOotbOperations=false`, an `com/day/cq/*` job returns `allowedActions: ["RETRY"]` only (or whatever the policy says) and a `blockedReason: OOTB_PROTECTED` for REMOVE.
- In read-only mode every write action is refused with `READ_ONLY` — not `ROLE_TOO_LOW`.
- No UI button is rendered that the endpoint would refuse.

**Verify**
```bash
TOK=$(curl -s -u admin:admin http://localhost:4502/libs/granite/csrf/token.json | python3 -c 'import sys,json;print(json.load(sys.stdin)["token"])')
curl -s -u admin:admin "$B/detail.model.json?id=<id>" | python3 -m json.tool | grep -A8 allowedActions
curl -s -u admin:admin -X POST -H "CSRF-Token: $TOK" -H 'Content-Type: application/json' \
  -d '{"action":"STOP","jobIds":["<id>"],"reason":"test"}' "$B/action"
```

---

## F1.3 — Verified stop outcomes

**Scope:** `api/JobControlServiceImpl.java`, `model/JobDtos.java` (per-item outcome), `ui.frontend/src/components/JobsPage.tsx` (toast copy), `docs/api.md`.

**Steps**
1. After `stopJobById`, re-read up to 500 ms: `JobState.STOPPED` → `STOPPED`; any other terminal → `CANCELLED_OTHER` (carry the observed state); non-terminal → `STOP_REQUESTED` with HTTP 202 semantics in the envelope; second read null → `VANISHED`.
2. Audit outcome records `previousState` and `observedState`.
3. UI toast: "3 stopped · 2 stop requested · 1 already finished".
4. Never call `removeJobById` as a fallback.

**Acceptance**
- Stopping a job that another actor already removed returns `VANISHED`, not success.
- A bulk stop of mixed states returns one outcome per job and a 202 when any item is only requested.

---

## F1.4 — Query-type targeting

**Scope:** `service/JobQueryServiceImpl.java`, `api/ApiParams.java`, `model/JobDtos.java` (warnings), `docs/api.md`.

**Steps**
1. Map requested states to the minimal `QueryType` set; skip excluded types entirely.
2. `ALL`+`HISTORY` only for the unfiltered default.
3. Truncation warning names the topic, the query type and the limit that cut it.
4. Keep the per-topic cap and return `partial: true` with warnings when the budget is exhausted.

**Acceptance**
- `states=FAILED` issues history queries only (no `ALL`), and the warning names what was cut.
- A request whose window is fully covered has no truncation warning.
- Response time for `states=ACTIVE` drops measurably versus the current full scan (record before/after ms in the report).

---

## F1.5 — Plan → intent → apply

**Scope:** `api/JobActionServlet.java`, `api/JobControlServiceImpl.java`, new `api/ActionRequest.java` fields, `model/JobDtos.java`, `ui.frontend/src/api/client.ts`, `components/JobsPage.tsx`, `components/ConfirmDialog.tsx`, `docs/api.md`.

**Steps**
1. `plan()` re-resolves every id, evaluates the policy matrix, returns per-item `{jobId, action, allowed, reason, previousState}`.
2. `POST action` accepts `dryRun: true` → returns the plan, no writes, no audit.
3. `requestId` (client-generated UUID) is accepted; the applied result is stored under `/var/aem-job-manager/requests/<requestId>` by the service user; replay returns the stored result with `replayed: true`.
4. Mixed batch → HTTP 207, `results[]` as today, plus `summary {applied, skipped, failed}`.
5. UI: the confirm dialog shows the dry-run checklist (allowed vs blocked with reasons) before the operator can confirm; the submit button is disabled while `dryRun` is in flight.

**Acceptance**
- `dryRun` creates no audit records and mutates nothing.
- Two identical POSTs with the same `requestId` return the same result and only one INTENT/OK pair is written.
- A batch with one stale id returns 207 with that item `NOT_FOUND` and the rest applied.
- Read-only mode still refuses at apply time even if the plan was made before the toggle.

---

## F1.6 — Break-glass elevation with expiry

**Scope:** new `api/ElevationServlet.java` + content node, `security/RoleResolver.java`, `config/JobManagerConfig.java`/`JobManagerSettings.java`, `ui.config/.../JobManagerConfig.cfg.json`, new scheduled component `service/ElevationExpiryTask.java`, `ui.frontend/src/components/Header.tsx` (banner), `docs/permissions.md`.

**Steps**
1. Elevation record at `/var/aem-job-manager/elevation` — `{actor, reason, ticket, grantedAt, expiresAt, revokedAt}`.
2. `POST api/elevation` (admin only, CSRF, reason required, `minutes` bounded 5–120) writes INTENT/OK and creates the record; `DELETE` revokes early (`DISABLED_EARLY`).
3. `RoleResolver.capabilities()`: effective writable = config `readOnlyMode == false` **or** (config allows elevation **and** active unexpired elevation). A config-level lock (`allowElevation=false`) makes break-glass impossible — that is the point.
4. `ElevationExpiryTask` (Sling Scheduler, 5 min) expires records and audits `EXPIRED`.
5. Header banner: "Writes enabled until 14:35 by admin (CHG-1234)" + countdown; audit row on every write keeps the elevation id.

**Acceptance**
- With `readOnlyMode=true` and `allowElevation=true`, an admin can elevate; actions then work; the banner shows the requester and expiry.
- After expiry the next action is refused with `READ_ONLY` and `EXPIRED` is audited.
- A viewer cannot elevate; a non-admin operator cannot elevate.
- `allowElevation=false` disables the endpoint with `ELEVATION_DISABLED`.

---

## F1.7 — Traffic-independent sampler

**Scope:** `service/MetricsServiceImpl.java`, new `service/MetricsSamplerTask.java`, `service/JobQueryServiceImpl.java` (remove the call-site sample), `config/JobManagerConfig.java` (interval), `docs/operations.md`.

**Steps**
1. `Runnable` registered with the Sling Scheduler at `metricsIntervalSeconds`, running as the service user.
2. Single-execution guard: a `SlingScheduler`-scheduled Sling Job, or a JCR lock node with CAS — one sample per interval cluster-wide.
3. Keep `recordIfDue`'s CAS as the second line of defence; the query path no longer samples.
4. Snapshots still land when nobody has the console open (verify by idle time then reading the trend).

**Acceptance**
- With no requests for two intervals, `/stats` history still shows fresh points.
- Two concurrent requests do not produce duplicate points.
- Purge/retention still works on the snapshot tree.

---

## F1.8 — Dispatcher deny rules and anonymous-reachability probe

**Scope:** new `dispatcher/src/conf.dispatcher.d/filters/` fragment, `pom.xml` (module wiring if the archetype lacks it), `api/HealthModel.java` (probe), `ui.config/.../JobManagerConfig.cfg.json` (probe URL), `docs/operations.md`, `README.md`.

**Steps**
1. Add the dispatcher fragment denying `/content/**/api/**`, `/content/**/*.model.json`, `/bin/aem-job-manager/*`.
2. Ensure every API response sets `Cache-Control: no-store, private`, `X-Content-Type-Options: nosniff`.
3. Health check: unauthenticated GET against the configured public dashboard/API URL — 2xx/3xx → FAIL, login redirect → OK, unreachable → WARN (distinct from FAIL).
4. Console banner when the probe FAILs; About shows the probe result and the tested URL.

**Acceptance**
- With the fragment deployed, an unauthenticated GET to a `.model.json` URL returns 302 to login (or 403), never JSON.
- The probe reports `WARN` when the URL is unreachable rather than claiming protection.
- Documented in `operations.md` with the exact filter fragment an adopter must copy.

---

## Phase 1 report format

For each feature the subagent returns: files changed, endpoint/DTO diff, verification transcript (command + real output), any deviation from this plan, and what the next feature needs to know.

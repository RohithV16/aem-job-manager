# Phase 2 — Triage at scale

**Goal:** a real incident is diagnosable inside the console: why it is stuck, how it differs from its siblings, and what the payload looked like when it failed — without leaving the page or losing the evidence.
**Depends on:** Phase 1 (F1.1 raw state, F1.2 policy, F1.4 truncation honesty).
**Exit criteria:** all five features DONE, verified live, docs updated.

| # | Feature | Idea | Effort | Status |
|---|---|---|---|---|
| F2.1 | Requeue lineage + duplicate guard | #4 | M | DONE |
| F2.2 | Why-not-running explanation | #7 | M | DONE |
| F2.3 | Keyset cursor | #8 | M | DONE |
| F2.4 | Failure clustering | #9 | M | DONE |
| F2.5 | Quarantine + redrive | #10 | L | DONE |
| F2.6 | Scheduled jobs + delayed retry | #75 | M | DONE |

---

## F2.1 — Requeue lineage and duplicate guard

**Scope:** `api/JobControlServiceImpl.java`, `model/JobDtos.java`, `ui.frontend/src/components/JobDetailPage.tsx`, `docs/api.md`.

**Steps**
1. On requeue, add `ajm:requeuedFrom`, `ajm:requeuedBy`, `ajm:requeuedAt`, `ajm:rootJobId` to the new job's properties (never copy `slingevent:*` / `event.job.*`).
2. Before creating, `findJobs(QueryType.ALL, topic, 1, template)` on `ajm:requeuedFrom=<id>`; if found, return `ALREADY_REQUEUED` with the existing clone id instead of creating a second.
3. Detail DTO exposes `requeuedFrom`, `requeuedAt`, `requeuedBy`, `rootJobId`; the detail page shows a "Requeued from …" link (deep-link placeholder until Phase 3) and a "Requeued as …" link on the source.
4. Requeueing a `SUCCEEDED` job requires the `RERUN` capability (default off, separate reason requirement) — no silent side-effect re-execution.

**Acceptance**
- Requeue twice → one clone; the second call returns `ALREADY_REQUEUED` with the same new id.
- Audit stores `rootJobId` so a chain is reconstructable.
- Requeue of a succeeded job is refused with `RERUN_NOT_ALLOWED` unless enabled.

---

## F2.2 — Why a queued job is not running

**Scope:** new `service/QueueInspector.java`, `model/JobDtos.java` (`queueState` block), `util/JobMapper.java`, `ui.frontend/src/components/JobDetailPage.tsx`, `JobTable.tsx` badge, `docs/api.md`.

**Steps**
1. `QueueInspector` wraps `JobManager.getQueues()`: per queue name → `isSuspended()`, `getStatistics()`, `getConfiguration().getTopics()`.
2. `TopicCatalog.handlerTopics()` — scan registered `JobConsumer`/`JobExecutor` services for their topics (`sling.job.topic` / `topic` properties) so a topic with no handler is detectable. Not filtered by configured prefixes.
3. DTO adds `queueState: { name, suspended, topics[], pending, active, noHandler, targetInstance }` and `createdInstance`.
4. Detail header shows a warning block when `noHandler`, `suspended`, or `targetInstance` names an instance that is not in `SlingSettingsService.getInstances()`.
5. List shows a small "queued · suspended" badge; policy can block REQUEUE into a suspended queue with reason `QUEUE_SUSPENDED`.

**Acceptance**
- A job on a suspended queue reports `suspended: true` and the detail page explains it.
- A job whose topic has no registered handler reports `noHandler: true` (verified by removing/installing a consumer bundle locally).
- Nothing claims "broken" — the wording is "not processing now" with the cause.

---

## F2.3 — Keyset cursor

**Scope:** `api/ApiParams.java`, `service/JobQueryServiceImpl.java`, `model/JobDtos.java`, `docs/api.md`.

**Steps**
1. `nextCursor` becomes an opaque base64 of `{sortKey, jobId, asOf}`; `cursorExpired: true` when filters/sort changed or the scan was truncated past the key.
2. Seek by key in the fresh scan instead of slicing at an offset; keep `available`/`windowSize` separate.
3. Deterministic last position for null `created` (unreadable nodes).

**Acceptance**
- Paging a list that mutates between requests neither repeats nor skips a job that is still present.
- A cursor from a different filter/sort returns `cursorExpired` rather than a shifted page.
- Old integer cursors are rejected with a clear error (no silent misinterpretation).

---

## F2.4 — Failure clustering

**Scope:** new `util/FailureFingerprint.java`, `service/JobQueryServiceImpl.java` (grouping), `api/ApiParams.java` (`group=fingerprint`), `model/JobDtos.java`, `ui.frontend/src/components/JobTable.tsx`, `components/JobsPage.tsx`, `docs/api.md`.

**Steps**
1. Fingerprint = `topic` + exception class + normalised `resultMessage` (strip ids, timestamps, `/content/...` paths, numbers) + queue. Hash to 12 chars.
2. `group=fingerprint` returns issues: `{fingerprint, topic, count, firstSeen, lastSeen, sampleJobId, retained: n}`; members via `group=fingerprint&fingerprint=<id>`.
3. UI: a "Group identical failures" toggle collapses rows into issue rows with an expand control; the bulk bar operates on the sample job or on the explicit member set (no hidden expansion).
4. Label groups "N of M retained" when the scan was truncated.

**Acceptance**
- 20 synthetic identical failures collapse to one row with count 20; the sample opens the job.
- Two different exception classes stay separate.
- Grouping does not change the total job count reported in the footer.

---

## F2.5 — Quarantine and redrive

**Scope:** new `service/QuarantineService.java`, `api/QuarantineServlet.java` + content nodes, `config/JobManagerConfig.java` (TTL, byte caps, allowlist), repoinit ACL (admin read), `ui.frontend/src/components/JobsPage.tsx` (Parked tab), `docs/api.md`, `docs/operations.md`.

**Steps**
1. On observing a terminal `FAILED` job (from the sampler or the query path), snapshot: id, topic, queue, state, `resultMessage` (≤1 KB), allowlisted properties (≤32 KB total), stack (≤16 KB), log tail (≤8 KB), handler bundle version, timestamps → `/var/aem-job-manager/quarantine/<fingerprint>/<jobId>`.
2. TTL default 14 days, oldest-first eviction, total-size ceiling with a warning when hit; `propertiesOmitted: true` when the cap truncated.
3. Admin-only read endpoint + **Parked** tab: browse by fingerprint, diff payload against the last successful sibling for the topic, redrive.
4. Redrive creates a *new* job from stored properties under audit (`REDRIVE`), obeying read-only mode, `canRetry`, OOTB protection and the policy matrix.
5. Reading a quarantine record is itself audited (`QUARANTINE_READ`).

**Acceptance**
- A failed job appears under Parked within one sampler interval.
- Redrive produces a new job id, links lineage (F2.1), and refuses in read-only mode.
- Viewers get 403 on the quarantine endpoint; the tree is not readable by the general service user.
- Eviction removes the oldest records first and never exceeds the configured ceiling.

---

## Phase 2 report format

Same as Phase 1: files, DTO/envelope diff, verification transcript, deviations, and the constraint the next feature inherits.

---

## F2.6 — Scheduled jobs and delayed retry (new, from the API gap review)

**Why:** `JobBuilder.schedule()` and `JobManager.getScheduledJobs()` are the only parts of the Sling
Job API this console does not touch, and they are a real operator need: "retry this at 02:00", "requeue
this when the vendor's maintenance window ends", "what is queued to run tonight, and why".

**Scope:** `api/JobControlServiceImpl` (new `SCHEDULE` action), `api/JobActionServlet` (accept
`at`/`in`), new `api/ScheduledModel` + content node, `service/ScheduledJobs.java`, UI
(`JobsPage` segmented control "Now / Scheduled", `ConfirmDialog` time picker), `docs/api.md`.

**Steps**
1. `SCHEDULE` action on a RETRY/REQUEUE-eligible job: `jobManager.createJob(topic).properties(…)`
   `.schedule().at(date)` (or `.in(minutes)` via `at(now + n)`), gated by the same policy matrix,
   read-only mode, reason requirement and audit INTENT/OK.
2. New read endpoint `…/api/scheduled.model.json` (exporter) listing `getScheduledJobs()`:
   topic, next execution, suspended flag, the job properties we are willing to expose (redacted),
   schedule count. Add it to `ApiResources` and the dashboard content.
3. `DELETE`-style cancel endpoint (`POST …/api/scheduled` with `{topic, jobId?}`) calling
   `ScheduledJobInfo.unschedule()`, audited; suspended schedules can be resumed.
4. UI: a "Scheduled" segment beside the job list showing next run times, suspended state and a cancel
   action; the retry dialog gains "Retry now / Retry at…".
5. Guardrails: never expose or accept `slingevent:*` properties; cap the horizon (e.g. 30 days); a
   scheduled job is an *announcement*, not a guarantee — label it "scheduled, not yet queued".

**Acceptance:** scheduling a retry for +2 minutes produces a `ScheduledJobInfo` visible in the new
endpoint, becomes a normal job when it fires, and its cancellation is audited; read-only mode refuses
both schedule and cancel; a viewer can read the list but not change it.

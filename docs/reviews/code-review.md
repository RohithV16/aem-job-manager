# Code review — Phase 1 (F1.1–F1.8), F3.1, F4.1

**Reviewer:** code review subagent · **Date:** 2026-12-11
**Scope:** what is *delivered and deployed*: `core/src/main/java/**`, `core/src/test/java/**`,
`ui.frontend/src/**`, `ui.config/**`, `dispatcher/**`, `docs/{api,permissions,operations}.md`,
`CHANGELOG.md`.
**Method:** reading only. No build, no Maven, no deploy, no git operation, no edit outside this file.
Every claim below was traced to the line that causes it.

**Caveat on line numbers.** `core/.../util/JobMapper.java`, `core/.../api/JobActionPolicy.java` and
`core/.../service/JobControlServiceImpl.java` were being edited (F2.x: queue state, `SCHEDULE`) while
this review ran; their line numbers had already shifted between the first and second read. Citations
for those three files name the symbol as well as the line, so they can be re-found after the next
commit. All other files were stable.

**Rules used as the yardstick:** `docs/plans/README.md` rules 1–10, `docs/plans/phase-1-correctness.md`
(per-feature steps and acceptance) and `docs/api.md`.

---

## Severity summary

| Severity | Count |
|---|---|
| Critical | 1 |
| High | 7 |
| Medium | 10 |
| Low | 11 |
| **Total** | **29** |

---

## Critical

| # | Finding | File:line | Impact | Fix |
|---|---|---|---|---|
| C1 | **A `requestId` retry can execute the batch a second time.** `complete()` swallows every failure (logs, returns `void`), so `execute()` sets `completed = true` and returns a result that was never stored; the claim node stays `IN_PROGRESS` and is deleted as *stale* after `STALE_CLAIM_MS` (120 s), after which the same id is claimed again and the whole batch re-runs. The same happens on the case the design explicitly targets — a pod dying mid-batch: the "stale claim" path re-executes every item, including the ones already stopped/retried/requeued. For REQUEUE that is a duplicated job. F1.5 acceptance ("two identical POSTs … only one INTENT/OK pair is written") and the CHANGELOG's "idempotent submit with replay" hold only when no write ever fails. | `service/JobControlServiceImpl.java:164-178` (`completed = true` after `requestStore.complete`, else `abandon`), `:169`, `service/ActionRequestStoreImpl.java:135-157` (swallows), `:95-102` (stale claim deleted and re-claimed) | Duplicate write actions on production jobs; a duplicated requeued job; audit trail shows two applied batches for one operator intent. | Make `complete()` return `boolean`; if it is false, delete the claim **and** fail the request with `503`/`REQUEST_STORE_UNAVAILABLE` *and* record the applied outcome, so a retry either replays (stored) or is refused. On the stale-claim path, carry a per-job `appliedAt` marker in the claim node and skip ids already marked — never re-execute the whole batch. |

---

## High

| # | Finding | File:line | Impact | Fix |
|---|---|---|---|---|
| H1 | **The request store writes to the wrong parent when `/var/aem-job-manager/requests` is absent.** `ensureParent()` returns the resource at `BASE_PATH` if it exists, otherwise creates `/var/aem-job-manager` and returns **that**, so `resolver.create(parent, requestId, …)` creates `/var/aem-job-manager/<uuid>`. Every subsequent `find()`/`complete()`/`abandon()` looks under `/var/aem-job-manager/requests/<uuid>` and finds nothing — replay silently stops working and the store root accumulates orphan nodes. Repoinit normally creates the folder, so this is a latent failure on any install where repoinit has not run (publish, restored backup, deleted folder), and it fails silently rather than loudly. | `service/ActionRequestStoreImpl.java:103`, `:112`, `:194-205` | The idempotency guarantee degrades to "none" exactly where it is most needed, with no log line and no error. | Create the missing path segment(s) down to `BASE_PATH` (`/var`, `aem-job-manager`, `requests`) instead of returning the grandparent; throw if `requests` cannot be created, so `claim()` fails closed (the caller already maps that to 503). |
| H2 | **Resource-resolver leak on the failed-claim path.** `catch (PersistenceException)` calls `serviceResolver()` inside the `if` purely to log, and never closes the resolver it opens. Every failed claim (a lost create race is the common case on a double submit) leaks one service resolver. | `service/ActionRequestStoreImpl.java:120` | Resolver exhaustion on the author tier after repeated conflicts; leaks show up as `ResourceResolver` pool warnings hours later, far from the cause. | Drop the `serviceResolver() != null` probe (always non-null here) and log unconditionally; or capture the reason from the exception. Never open a resolver for a log line. |
| H3 | **Break-glass elevation is global, and no write records which grant allowed it.** `elevated` is `allowElevation && elevation.active() != null` with no check that the actor holding the request is the actor who granted it — one admin's grant makes `writable` true for every operator and admin on the instance. The audit row for a stop made under elevation carries `reason` and `policyReason` but no elevation id, actor or expiry, so F1.6 step 5 ("audit row on every write keeps the elevation id") is not implemented and an auditor cannot tell a normal write from a break-glass one. | `security/RoleResolver.java:71-72`; `service/JobControlServiceImpl.java:521-536` (`intent`), `:573-598` (`finish` — metadata built, no elevation field); `api/ElevationService.java:30` (`State` has no id) | A single grant silently widens write access for the whole instance and the audit trail cannot attribute a write to the grant that permitted it — the opposite of the feature's purpose. | Give `State` an id (e.g. `grantedAt` epoch as a string) and have `JobControlServiceImpl.finish()`/`intent()` add `elevation=<id>` when the write mode came from a grant (pass a flag in `AuditContext`). Decide explicitly whether elevation is per-actor; if it stays global, say so in `permissions.md` in one sentence. |
| H4 | **Bulk stop blocks a request thread for 500 ms per job.** `stop()` calls `observe()`, which polls `getJobById` every 25 ms until terminal or `STOP_OBSERVE_MS` (500 ms). A 25-job bulk stop (the configured `maxBulkActions`) holds a Sling servlet thread for up to 12.5 s and issues up to 500 extra `getJobById` calls. | `service/JobControlServiceImpl.java:63` (`STOP_OBSERVE_MS`), `:307-330` (`stop`), `:333-346` (`observe`), `:239-282` (sequential loop over ids) | Author-tier thread-pool starvation under a legitimate operator action; the browser fetch times out and the operator retries — which, with C1, is the worst possible pair. | Observe the whole batch once: issue all stops, then a single poll loop over the batch until every id is terminal or the deadline passes. Cap the total observation budget (not per job), and return `STOP_REQUESTED` for the rest. |
| H5 | **`/meta` re-derives the action policy outside `JobActionPolicy`.** `features` is computed as `settings.allowStop() && capabilities.writable()` — no role check. A **viewer** with read-only off receives `"stop": true, "retry": true, "remove": true` while the matrix (and every job's `allowedActions`) says `ROLE_TOO_LOW`. That is exactly the duplicate-rules bug the phase exists to remove, and it is a false statement in the API: anything that trusts `features` (no UI component does today) renders buttons the endpoint refuses. | `api/MetaModel.java:82-89` | Rule violation (one matrix) plus a wrong capability answer for the viewer role; the next screen that reads `features` reintroduces the bug. | Emit `features` from `JobActionPolicy.gate(...)` per action (`gate(Action.STOP, caps, settings).allowed()`), or drop `features` and let clients read `capabilities` + `allowedActions`. Never recompute the conjunction here. |
| H6 | **F1.8's probe is server-side only — the console never shows it.** The edge probe is correct, but `fetchHealth()` is exported and **never called**; `AboutView` renders no probe result or tested URL, and there is no banner on `FAIL`. The plan's acceptance ("Console banner when the probe FAILs; About shows the probe result and the tested URL") is unmet, `docs/api.md` never documents the `edge` block the health model then returned, and the probe URL setting shipped as `""`, so out of the box the probe is `SKIPPED` and nobody can see that either. | `ui.frontend/src/api/client.ts:230-242` (dead), `ui.frontend/src/components/AboutView.tsx` (no probe), `api/HealthModel.java:72-74` (field added), `ui.config/.../JobManagerConfig.cfg.json` (probe URL `""`) | The product's claim "the console tells you when its API is exposed" is not delivered; a `FAIL` is invisible to the only people who could act on it. | Call `fetchHealth()` from `App`/`AboutView` (React Query, 5-min stale), render `status`, `url`, `detail` in About and a dismissible banner for `FAIL`, and add `health.edge` to `docs/api.md`. |
| H7 | **Audit purge deletes more than the confirmation says.** The dialog says "older than the configured retention period", but `runPurge` posts `{days: 90}` and the server takes `max(auditRetentionDays, days)`. On a deployment with `auditRetentionDays=30` the operator confirms "the configured retention period" (30 days) and 90 days of evidence are deleted. | `ui.frontend/src/components/AuditView.tsx:54` and `:151`, `api/AuditPurgeServlet.java:58` | Destructive, irreversible action whose stated scope is narrower than its actual scope. | Send no `days` at all (the server already defaults to `auditRetentionDays`), or surface `auditRetentionDays` in `/meta` and show the real number in the dialog. |

---

## Medium

| # | Finding | File:line | Impact | Fix |
|---|---|---|---|---|
| M1 | `partial` is `!warnings.isEmpty()`, and truncation warnings live in the same set as query failures. The UI banner therefore says **"Some job queries failed"** whenever a scan hits `perQuery` — a routine, healthy truncation. | `service/JobQueryServiceImpl.java:321`, `ui.frontend/src/components/JobsPage.tsx:271-279` | F1.4 was supposed to make truncation honest; it now reports truncation as failure, which trains operators to ignore the banner. | Add a `truncated` (or `warnings[].kind`) distinction: `partial` = a query actually threw; truncation is `pagination.truncated` + the warning text. Banner copy: "The window was capped; narrow the filters." |
| M2 | The per-state summary is counted **before** the state/raw-state filter is applied, while `pagination.available` is `filtered.size()`. Whenever the in-memory filter removes rows (unknown-state fallback, a mixed `HISTORY` scan, a `states`+`rawStates` combination), `summary.total` exceeds the number of rows the table can show, and the KPI strip contradicts the footer. | `service/JobQueryServiceImpl.java:271-272` vs `:288-307` | Two different totals for the same query in the same response; "% of tracked" percentages are computed from the inflated number. | Recompute `summary` from `filtered` after both `removeIf` calls, and derive `pagination.available` from the same list (already done) so the two cannot diverge. |
| M3 | The client half of F1.5 is not wired: `postAction` sends only `{action, jobIds, reason}` — no `requestId`, no `dryRun` — and `ActionOutcome`/`ActionResponse` in `types.ts` do not declare `previousState`, `observedState`, `pending`, `summary` or `replayed`. The confirm dialog therefore cannot show the dry-run checklist (F1.5 step 5) and the toast cannot say "2 stop requested" (F1.3 step 3). | `ui.frontend/src/api/client.ts:192-200`, `ui.frontend/src/api/types.ts:187-203` | The flagship server feature is unreachable from the product; a 202/"stop requested" response is rendered from `message` only. | Generate a UUID in `runAction` (`crypto.randomUUID()`), POST it, pass `dryRun: true` when the dialog opens, render `plan.items`, and add the five missing fields to the TS types. |
| M4 | `CANCELLED_OTHER` is in the server's `APPLIED` set but missing from the UI's applied list, so a job that finished as SUCCEEDED instead of stopping is appended to the "failed" detail of a **success** toast. `docs/api.md:280-281` also omits it from the `success: true` list. | `ui.frontend/src/components/JobsPage.tsx:135`, `service/JobControlServiceImpl.java:53-54`, `docs/api.md:280-281` | The operator reads a green toast with entries that look like errors, for what is a correct outcome. | Add `CANCELLED_OTHER` to the UI list and to the doc sentence; keep `VANISHED` out of it (it is `SKIPPED`). |
| M5 | About tells the user the built-in `administrators` group is a console administrator. `RoleResolver` deliberately refuses that (only `admin` and `adminGroups`), and `permissions.md:37-40` and the CHANGELOG say the opposite of the UI. | `ui.frontend/src/components/AboutView.tsx:37` vs `security/RoleResolver.java:46-54` | A user who is a platform administrator but not in `aem-job-manager-admins` is told they have access they do not have, and files a support ticket instead of asking for the group. | Change the sentence to: "Only the console admin group (and the local `admin` user) grants administrator rights; the platform `administrators` group does not." |
| M6 | Break-glass banner is stale and uninformative. `useMeta` has `staleTime: 5 min` and no `refetchInterval`, so "Writes on until 14:35" stays on screen after 14:35 until the user navigates or acts; there is no countdown and no ticket (plan F1.6 step 5 asks for both). Separately, if `maxElevationMinutes < 15` the window `<select>` renders zero options and the dialog silently sends the stale default 30, which the server clamps to 5. | `ui.frontend/src/components/Header.tsx:103-111`, `ui.frontend/src/hooks.ts:14-21`, `ui.frontend/src/components/ElevationDialog.tsx:72-79` | The header claims writes are enabled after they lapsed — the same class of lie Phase 1 exists to remove. | `refetchInterval` on `useMeta` driven by `expiresAt` (or 30 s while `elevation.active`), render the remaining minutes from `expiresAt` client-side, show the ticket, and build the window options from `[5,15,30,60,120].filter(v => v <= maxMinutes)` so there is always at least one. |
| M7 | Cache-Control is documented three different ways and implemented a fourth. `docs/api.md:59` claims `Cache-Control: private, max-age=30` for `/meta` (the code sends `no-store` and the same doc says `no-store` at :140); `docs/operations.md:336` and plan F1.8 step 2 claim `no-store, private`; the code sends `no-store` only. | `docs/api.md:59`, `docs/operations.md:336`, `api/ApiSupport.java:65-68`, `api/JobApiExportModel.java:78-79` | A caching directive in the API reference that is wrong in the unsafe direction; an accepted plan step (`private`) that was never implemented and is documented as if it were. | Send `Cache-Control: no-store, private` in `ApiSupport.noStore` and in the list/detail exporter (one helper), and delete/repair the `private, max-age=30` line. |
| M8 | CHANGELOG and `permissions.md` still say the service user writes only audit and metrics. Repoinit grants `jcr:read,jcr:write` on `/requests` and `/elevation` as well, and `ActionRequestStoreImpl`/`ElevationServiceImpl` use it for exactly that. | `CHANGELOG.md:115`, `docs/permissions.md:82-83` vs `ui.config/.../RepositoryInitializer~aem-job-manager.cfg.json:12` | A security section that understates the service user's write surface — the first thing a security reviewer checks. | Update both sentences to name all four stores (`audit`, `metrics`, `requests`, `elevation`). |
| M9 | The confirm dialog gates the submit button on `reason.trim().length < 3`, a hardcoded copy of the server's `minReasonLength`. Raise `minReasonLength` to 10 and the dialog enables at 3 characters and the request fails with a 400 the UI could have prevented. | `ui.frontend/src/components/ConfirmDialog.tsx:121` | One rule, two implementations — the exact failure mode F1.2 removed for actions. | Add `minReasonLength` to `/meta` (`limits` or `features`) and use it. |
| M10 | The audit view's own filters cannot express the events F1.6 adds: `ACTIONS` has no `ELEVATION`, `OUTCOMES` has no `EXPIRED`, `CANCELLED_OTHER` or `VANISHED`. | `ui.frontend/src/components/AuditView.tsx:10-11` | The break-glass and observed-stop outcomes are audited but unfilterable, so the "who enabled writes" question cannot be answered from the UI. | Add `ELEVATION` and the three outcomes. |

---

## Low

| # | Finding | File:line | Impact | Fix |
|---|---|---|---|---|
| L1 | `JobActionPolicy.gate()` skips the read-only and role checks entirely when `capabilities == null`, and `JobMapper.toDto(job, catalog, includeDetails)` passes null — so that overload reports actions as allowed for nobody in particular. Only tests call it today. | `api/JobActionPolicy.java:104-107` (gate), `util/JobMapper.java:80-82` | A foot-gun: tomorrow's caller gets a permissive answer with no warning. | Remove the 3-arg `toDto` overload, and make `gate` treat `null` capabilities as `ROLE_TOO_LOW` (fail closed) rather than "skip the gate". |
| L2 | Any 3xx is reported as `OK` ("redirected, therefore protected") without looking at `Location`. A redirect to a marketing page or a CDN 302 that ends in JSON is scored the same as a Granite login redirect. | `service/<edge probe>.java:64`, `:72-75` | The probe can claim protection it did not observe. | Require the `Location` to match `/libs/granite/core/content/login` or contain `resource=`; otherwise `WARN` with the target in `detail`. |
| L3 | `truncated` is set when `jobs.size() >= perQuery`, even when the scan returned exactly `perQuery` and nothing was cut. | `service/JobQueryServiceImpl.java:249-254` | A permanent "window reached the limit" warning on a query that is complete. | Request `perQuery + 1` and treat `size() > perQuery` as truncation. |
| L4 | A mixed batch whose only non-applied items are `STOP_REQUESTED` returns `207`, not `202`; the plan (F1.3 acceptance) asks for 202 "when any item is only requested". `docs/api.md:323-325` documents the implemented behaviour, so the plan and the doc disagree. | `api/JobActionServlet.java:86-98` | Clients keying on 202 for "keep polling" miss the signal on mixed batches. | Either return 202 whenever any item is pending (and keep 207 for genuinely mixed *applied/skipped* batches by looking at `skipped+failed > 0`), or amend the plan. |
| L5 | An unrecognised `state` value is dropped silently: `state=BOGUS` normalises to nothing, so the request becomes unfiltered and returns every job while the URL claims a filter. | `api/ApiParams.java:32-46`, `:78-90` | The API answers a different question than it was asked. | `400` with the list of valid buckets (the response already carries `validStates`). |
| L6 | `route.ts` says its pure half "is unit-tested in `test/route.test.ts`"; that file does not exist. F3.1's deep-link parse/serialise and the back-button contract have no test. | `ui.frontend/src/lib/route.ts:23`, `ui.frontend/src/test/` (no `route.test.ts`) | The comment is a claim about coverage that is false. | Write the test (round-trip `parseRoute`/`serializeRoute`, unknown values, `?job=` normalisation) or delete the claim. |
| L7 | Elevation minutes are bounded 5–240 in code, not the plan's 5–120; the servlet clamps silently (no 400) and the INTENT audit metadata records the **requested** minutes, not the granted ones. | `api/ElevationService.java:23-24`, `api/ElevationServlet.java:54`, `:62`, `:70` | An audit record that says "elevation requested for 600 minutes" against a 120-minute grant; a client that believes it got what it asked for. | Return the granted minutes in the response and record both, or reject out-of-range values with 400. Align with the plan or amend it. |
| L8 | The `dispatcher/` module is `packaging=pom` with install and deploy skipped, so the deny fragment is never built into a pipeline artifact; adoption is a manual copy. The CHANGELOG's opening bullet and `docs/operations.md:311-314` read as if the module protects an installation. | `dispatcher/pom.xml:10-37`, `dispatcher/README.md` | An adopter who adds the module to their reactor and deploys believes the API is denied at the edge; it is not until they copy the fragment themselves. | Keep the module, but state in `operations.md` (not only the README) that the fragment must be copied into the dispatcher config, and make the CHANGELOG bullet say "ships a fragment to copy". |
| L9 | `safeMessage(exception)` returns the raw exception message to the client, truncated to 300 chars. | `service/JobControlServiceImpl.java:665-671` (`safeMessage`), `:284-288` (the catch that returns it) | Internal class names and repository paths can reach a viewer. | Map unexpected failures to a fixed string and keep the detail in the log (the audit record already carries it). |
| L10 | `isSensitive` matches the substring `auth`, so a property named `author`, `authoring`, `authorEmail` is redacted. Over-redaction is the safe direction, but it hides legitimate troubleshooting data. | `util/JobMapper.java` (`isSensitive`, `lower.contains("auth")`) | Details view shows `[redacted]`-shaped absence for benign keys; support loses the field it needs. | Use a word-boundary or prefix match (`^auth`, `authorization`) instead of `contains("auth")`. |
| L11 | The CHANGELOG's security bullet "Out-of-the-box platform jobs are read-only unless `allowOotbOperations` is explicitly enabled" is technically true but reads as a property of the shipped build — and the shipped `config.author` sets it to `true`. `permissions.md:120-124` says so honestly; the CHANGELOG does not. | `CHANGELOG.md:117`, `ui.config/.../JobManagerConfig.cfg.json:29`, `docs/permissions.md:120-124` | A reader auditing the release for safety gets the wrong default. | Add "(the shipped `config.author` enables it; set it to `false` unless support owns platform jobs)" to the CHANGELOG bullet. |

---

## Five behavioural claims checked against the code

| Claim | Source | Verdict |
|---|---|---|
| "Metrics snapshots no longer depend on console traffic … `GET /stats` no longer writes anything … two pods sampling the same interval produce one point." | `CHANGELOG.md:24-29` | **True.** `MetricsSamplerTask` schedules from `settings.metricsIntervalSeconds()` and reschedules on change; `JobQueryServiceImpl.statistics()` contains no write; `recordIfDue` uses the bucket node name plus the in-JVM CAS; `purgeIfDue` runs before the single `commit()`, so retention is not discarded. |
| "`requestId` … idempotent submit with replay … a repeat POST returns the stored result with `replayed: true` and executes nothing." | `CHANGELOG.md:19-20`, `docs/api.md:310-321` | **Partly untrue.** The replay path exists and is correct when the stored result was written; it is not correct when `complete()` failed or when the claim went stale (C1). `docs/api.md` presents the table without that failure mode. |
| "A batch is `success: true` only when every result is in `STOPPED`, `STOP_REQUESTED`, `RETRIED`, `REMOVED` or `REQUEUED`." | `docs/api.md:280-281` | **False.** `CANCELLED_OTHER` is in `APPLIED` (`JobControlServiceImpl:53-54`), so a batch where the job finished as SUCCEEDED reports `success: true` — correctly, but not as documented. |
| "The service user … is used only for audit/metric write access." | `CHANGELOG.md:115`, `docs/permissions.md:82-83` | **False.** It also writes `/var/aem-job-manager/requests` and `/var/aem-job-manager/elevation` (repoinit line 12). |
| "`GET …/api/meta.model.json` … `Cache-Control: private, max-age=30`." | `docs/api.md:59` | **False.** `MetaModel` calls `ApiSupport.noStore` → `Cache-Control: no-store`. The same document contradicts it 80 lines later. |

Two more that were checked and found **sound**: "every endpoint moved off `sling.servlet.paths`"
(no occurrence in `core/src/main`; every handler is bound by `sling.servlet.resourceTypes`, and the
resource nodes ship under `ui.apps`) and "`slingState` … an `UNKNOWN` job is never offered Remove or
Requeue" (`JobMapper.terminal(Job)` returns false for a null state and `JobActionPolicy` denies every
action with `UNKNOWN_STATE`).

---

## Verified correct (checked, found sound)

- **No `sling.servlet.paths`** anywhere in `core/src/main`; all six endpoints are resource-type bound
  and the read endpoints are Sling Models exporters. `docs/api.md`, `AboutView` and the CHANGELOG all
  agree with the code.
- **One policy matrix on the server.** `JobMapper` derives `stoppable/retryable/removable/requeueable`
  from `JobActionPolicy.decide(...)` and adds `allowedActions`/`blockedReasons`; the write path asks
  the same `decide()` per item (`JobControlServiceImpl:260-270`, `executeOne`); the UI (`lib/actions.ts`) *renders*
  the arrays and never re-derives a rule. H5 is the one place the conjunction is recomputed.
- **Reason-code ordering matches the plan:** read-only before role, so a frozen console reports
  `READ_ONLY`, never `ROLE_TOO_LOW` (`JobActionPolicy.gate`).
- **`UNKNOWN` handling is correct end to end:** `rawState` → `"UNKNOWN"`, `terminal(Job)` → false,
  every action denied with `UNKNOWN_STATE`, and the DTO's `terminal` flag is false.
- **CSRF and origin on every mutating verb.** `POST /action`, `POST /audit`, `POST /elevation` use
  `requirePost` (JSON content type + CSRF + origin); `DELETE /elevation` uses `requireWrite` (CSRF +
  origin). No mutating handler is missing the guard, and `RequestGuard` prefers `Host` over
  `X-Forwarded-Host`, strips ports and keeps IPv6 literals intact.
- **`requestId` is validated against a strict UUID regex before it becomes a node name**
  (`JobControlServiceImpl.REQUEST_ID`), so there is no path traversal into `/var`.
- **Redaction:** property-name matching plus the same scrub applied to `resultMessage` and every
  progress-log line; `MAX_PROPERTIES`/`MAX_PROPERTY_LENGTH` caps are applied.
- **Query-type push-down matches the documented table**, including the raw-state replacement of the
  `FAILED` expansion and the wide-scan fallback for an unknown state.
- **Elevation reads fail closed:** `readState` returns null for a revoked or unexpired-less record,
  `active()` re-checks `expiresAt` on every cache hit, `revoke()` clears the cache, and
  `allowElevation=false` makes `writable` false regardless of any record. `ElevationExpiryTask`
  audits `EXPIRED` and unschedules on deactivate.
- **Audit purge is write-ahead and floors at retention**; the day/empty-parent prune is done in two
  phases so live iterators are never mutated; the CSV export neutralises `=+-@` and strips line
  breaks; `X-Audit-Truncated`/`Total`/`Returned` are set.
- **Metrics retention commits its deletes** (purge before the single commit) and the interval
  boundary is handled by comparing bucket starts rather than `now - interval`.
- **No hook-order bug** in `App.tsx`, `JobsPage.tsx`, `JobDetailPage.tsx`, `ConfirmDialog.tsx`,
  `ElevationDialog.tsx`, `AuditView.tsx`, `Filters.tsx` or `Header.tsx`: every hook is above every
  early return. The React #310 class of defect is absent from the delivered components.
- **F3.1 route contract:** `parseRoute`/`serializeRoute` are pure, unknown values fall back instead of
  throwing, `pushState` for deliberate moves and `replaceState` while typing, `closeJob` steps history
  back only when this document pushed the job entry, and `AuditView.isoDate` builds the local calendar
  date (the IST `toISOString()` trap is avoided).
- **F4.1 motion:** tokens are on the shell, decorative animation is declared only inside
  `@media (prefers-reduced-motion: no-preference)`, the OS cap is applied in
  `resolveEffectiveMotion`, and `off` still gets the loading pulse.
- **Bulk eligibility never over-claims:** the dialog and the request only carry rows the matrix
  allows, the selection is pruned to visible rows on every refresh, and the toolbar states
  "n of m selected can be …" with the first blocking reason.

---

## Highest-risk untested behaviour

Ordered by blast radius, with the code under test:

| Behaviour | Code under test | Why it matters |
|---|---|---|
| Stop outcome classification (`STOPPED` / `CANCELLED_OTHER` / `STOP_REQUESTED`+`pending` / `VANISHED`), and that `removeJobById` is never used as a fallback | `service/JobControlServiceImpl.java:307-346` | The whole of F1.3 is this method; it has no unit test at all. A regression here reports a lie to the operator. |
| Idempotency: claim / replay / `REQUEST_ID_REUSED` / `REQUEST_IN_PROGRESS` / stale claim / the missing-`requests`-folder path | `service/ActionRequestStoreImpl.java:81-177`, `service/JobControlServiceImpl.java:148-198` | C1 and H1 live here and nothing covers them. |
| Read-only refusal at apply time for a plan made before the toggle | `service/JobControlServiceImpl.java:132-138` (gate before any job is read) | Explicit F1.5 acceptance criterion; untested. |
| `RoleResolver.capabilities`: `writable` with/without elevation, `allowElevation=false`, viewer → no write capability | `security/RoleResolver.java:64-84` | H3's blast radius is decided here. |
| Elevation expiry and revocation (`expireIfDue`, `revoke`, revoke-then-read) | `service/ElevationServiceImpl.java:107-177` | An elevation that survives revocation is a write window nobody can close. |
| Same-origin guard (present/absent `Origin`, IPv6 `Host`, port stripping) | `api/RequestGuard.java:61-107` | One of two write guards; only the CSRF half is exercised indirectly. |
| Edge probe status mapping (`FAIL` on 2xx, `OK` on login redirect, `WARN` on unreachable) | `service/<edge probe>.java:52-92` | The feature's entire value is that it does not over-claim. |
| Summary vs. available consistency under a state filter | `service/JobQueryServiceImpl.java:221-325` | M2; a KPI strip that contradicts the table is a Phase-1 regression. |
| F3.1 deep links: `parseRoute`/`serializeRoute` round-trip, unknown values, `?job=` normalisation | `ui.frontend/src/lib/route.ts:60-129` | The comment claims coverage that does not exist (L6). |
| Bulk eligibility + selection pruning | `ui.frontend/src/components/JobsPage.tsx:110-126`, `:181-188` | The "n of m" promise F1.2 makes to the operator. |

---

## Not reviewed (deliberately out of scope)

- **Phase 2 in-flight work.** `core/.../util/JobMapper.java`, `core/.../api/JobActionPolicy.java` and
  `core/.../service/JobControlServiceImpl.java` were being modified during this review
  (`QueueState`, `queueSuspended`, a `SCHEDULE` action, `scheduledAt`), and other Phase 2 files in
  `core/` and `ui.frontend/` may be mid-edit. I reviewed the Phase 1 / F3.1 / F4.1 behaviour those
  files expose, not the Phase 2 additions.
- **`ui.apps`** beyond the fact that the `jcr:content/api` resource nodes exist: no HTL/component
  review, no client-library review.
- **`ui.frontend/src/api/mock.ts`**, `Charts.tsx`, `Charts`/`ProgressBar`/`StatusPill`/`Toast`
  presentation, `styles.css` beyond the motion media queries.
- **`site/`**, `reference/mandg/**`, `docs/website-*`, `docs/plans/phase-2..8` — not delivered scope.
- **Build, tests and live behaviour.** Nothing was compiled, executed or deployed (per the review
  rules), so no claim in this file rests on runtime output.

## What could not be determined without running the app

1. Whether **Granite's CSRF filter** actually covers the resource-type-bound servlets on a real
   instance. `RequestGuard` requires the header itself, so the write path is guarded either way, but
   whether AEM's own filter rejects a token-less POST before the servlet runs is unverified.
2. Whether **impersonation** is recorded. `ApiSupport.userId()` reads the effective resolver user and
   no code inspects an impersonator attribute, so a break-glass grant or a stop made while
   impersonating is attributed to the impersonated account. I could not confirm what AEM exposes
   without a running instance; it is worth a check before the audit trail is called attribution-grade.
3. Whether `JobManager.stopJobById` ever un-persists a job such that `observe()` returns null and the
   operator sees `VANISHED` for a stop that actually succeeded — the code is honest either way, but
   which case dominates in practice needs a live SDK.
4. Whether `create` on the same node path under `/var/aem-job-manager/requests` reliably throws
   `ItemExistsException`-as-`PersistenceException` on the second pod (the claim race) rather than
   succeeding twice. The code assumes it throws; only a clustered run can confirm it.
5. Whether the Sling Scheduler accepts `scheduler.NOW(-1, period)` on the target SDK build for
   `MetricsSamplerTask` (the component logs a WARN and degrades rather than failing, so this shows up
   as an empty trend chart, not an error).

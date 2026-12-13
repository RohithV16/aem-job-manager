# Fix verification — the 26/28-finding batch

**Verifier:** fix-verification subagent · **Date:** 2026-12-11
**Method:** reading only. No build, no Maven, no npm, no git operation, no edit outside this file.
`ui.frontend/src/**` was being edited by a Phase-3 agent while this was read; frontend evidence below
is limited to the items that are cheap and unambiguous (ConfirmDialog, About, client request bodies,
types, filter lists). Nothing in `core/` was being edited.

**Count discrepancy.** The batch is reported as "26 findings", but the list names **28** ids:
C1, H1–H7 (7), M1–M10 (10), L1/L8/L4/L5/L6/L9/L10/L11 (8), plus L2/L3 (2). All 28 are checked below.
L7 (elevation minutes 5–240, requested vs granted) was never claimed and is out of scope here.

---

## Verdicts

| id | status | code evidence | reasoning |
|---|---|---|---|
| C1 | **PARTIAL** | `ActionRequestStoreImpl.complete()` `:225-250` returns `boolean`; `execute()` `:187-196` abandons + throws `503 REQUEST_STORE_UNAVAILABLE`; `APPLIED` marker `:54`, skip branches `:232-235` (non-stop) and `:383-386` (stop), markers written `:239-241`, `:447-455`; stale re-claim in place `:116-134`; `ActionRequestStoreImplTest`:51-112, `JobControlServiceImplTest`:100-163 | Every mechanism the review asked for is present and the three unit tests exist and assert exactly that. **But** `abandon()` `:253-262` deletes the node and therefore the `applied` markers, and the 503 text `:193-195` says "Nothing will be executed a second time: retry with the same requestId" — retrying then creates a **fresh** claim with no markers and re-executes the whole batch (a duplicate REQUEUE clone is possible). The silent 120 s reclaim duplicate is closed; the client-instructed retry duplicate is not. |
| H1 | **VERIFIED** | `ensureParent()` `:313-331`: creates `/var/aem-job-manager` `:324` and `requests` `:328`, throws when `/var` is absent `:320`; `claim()` maps that to `IllegalStateException` `:139-146`, caller to 503 `execute():175-180`; tests `ActionRequestStoreImplTest`:79-112 | No grandparent fallback remains; a missing/denied path fails loudly and closes the write path. |
| H2 | **VERIFIED** | `claim()` catch `:139-146` logs with only the caught exception; `grep` for `serviceResolver() == null \| != null` in `core/src/main` returns nothing; the six `serviceResolver()` calls in this class each own exactly one `close()` `:92,168,188,220,248,268` | No resolver is opened for a log line and no close is missing. |
| H3 | **VERIFIED** | `ElevationService.State(String id, …)` `:33`; `grant()` sets `id = epochMilli` `:71`; `withElevation()` `:849-863` adds `elevation` + `elevationActor`, called from `intent()` `:694` and `finish()` `:762`; instance-wide wording in `docs/permissions.md:122-123`; `ElevationServiceImpl.grant` `:61-99` | Id exists, both write paths carry it, and the doc states the global scope in one sentence — the review's accepted alternative. |
| H4 | **VERIFIED** | `apply():227-229` routes STOP to `stopBatch()` `:374-407`; single `deadline` `observeStops():416`; `STOP_OBSERVE_MS=500` `:69`, poll 25 ms `:70`; test `JobControlServiceImplTest`:142-163 asserts 25 stops in <2 s | No per-job 500 ms sleep; all stops are issued first (`:395`) and observed in one loop. |
| H5 | **VERIFIED** | `MetaModel`:88-92 iterates `Action.values()` and calls `JobActionPolicy.gate(action, capabilities, settings).allowed()`; `gate()` `:104-121` returns `ROLE_TOO_LOW` before the role check passes. A viewer has `writable` from `RoleResolver:72` but fails `roleAllows` `:114` → `false` | `features.stop/retry/remove` is the matrix answer; a viewer cannot be told `true`. |
| H6 | **VERIFIED** | `HealthModel`:72-74 emits `edge`; `docs/api.md`:78-95 documents the block; `AboutView`:7-8, :68-73 renders status/url/detail; `App.tsx`:124-161 renders a dismissible `FAIL` banner; `hooks.ts`:33-36 `useHealth` | Every part of the F1.8 acceptance is wired, including the tested URL and the SKIPPED default. |
| H7 | **VERIFIED** | `client.ts`:296-301 posts `{}`; `AuditView.tsx`:58-64 and `:157-158` state `${meta.limits.auditRetentionDays} days` in the dialog; `MetaModel:84` supplies it | The confirmation and the server default are now the same number, and no narrowing `days` is sent. |
| M1 | **PARTIAL** | `partial = failedQuery` `JobQueryServiceImpl`:251-255, `:363`, `:442`; truncation warning `:269-274`; separate banner `JobsPage.tsx`:382-400 | The conflation M1 named is fixed. **But** `pagination.truncated` is now `truncated \|\| hasMore` (`:347-349`, `:429-431`), so the "The window was capped" banner and the footer's "result window truncated" fire on ordinary page-1-of-many — and `docs/api.md`:132-134 shows `hasMore: true, truncated: false`, a response the code can no longer produce. |
| M2 | **VERIFIED** | `summary` computed at `:323` from `filtered` after both `removeIf` calls `:308-319`; `pagination.available` from `sorted.size()` `:347` built from the same list | One list, one total; the KPI strip and footer cannot diverge. |
| M3 | **VERIFIED** | `newRequestId()` `client.ts`:207-217; `postAction` sends `requestId`/`dryRun` `:219-235`; `planAction` `:236-252`; dialog renders the plan `ConfirmDialog.tsx`:142-156; caller `JobsPage.tsx`:158, :686-745; five fields in `types.ts`:326-346 | Client half is wired end to end. |
| M4 | **VERIFIED** | `APPLIED_OUTCOMES` includes `CANCELLED_OTHER` `JobsPage.tsx`:50-53; server `APPLIED` `JobControlServiceImpl`:56-61; `docs/api.md`:399-401 | UI list, server set and doc sentence agree; `VANISHED` stays out. |
| M5 | **VERIFIED** | `RoleResolver`:46-54 grants ADMIN only for `admin` + `adminGroups`; `AboutView.tsx`:41-43 now says the platform group does **not**; `docs/permissions.md`:37 | The UI sentence matches the code and the doc. |
| M6 | **VERIFIED** | `hooks.ts`:28 `refetchInterval` 30 s while `elevation.active`; `Header.tsx`:49-55 derives remaining minutes from `expiresAt`, `:110-116` renders minutes + ticket; `ElevationDialog.tsx`:37 filters `[5,15,30,60,120]` to `<= maxMinutes` | Banner expires with the grant, countdown and ticket are shown, at least one window option always exists. |
| M7 | **VERIFIED** | `ApiSupport.noStore` `:70-72` sends `no-store, private`; `JobApiExportModel:79` uses it; `docs/api.md`:68, :216; `docs/operations.md`:281, :343 all say the same | One helper, one directive, three docs agreeing. |
| M8 | **VERIFIED** | `docs/permissions.md`:96-97 names `audit, metrics, requests, elevation`; `CHANGELOG.md`:166 same | Both statements now match repoinit's four subtrees. |
| M9 | **VERIFIED** | `minReasonLength` in `/meta` limits `MetaModel:83`; `ConfirmDialog.tsx`:34, :171 uses the prop; callers pass `meta.limits.minReasonLength` `JobsPage.tsx`:698, :717, :740 | One rule, one source; the dialog enables at the server's number. |
| M10 | **VERIFIED** | `AuditView.tsx`:10 `ELEVATION`; `:11-15` `EXPIRED`, `CANCELLED_OTHER`, `VANISHED` | The events F1.6/observed-stop add are filterable. |
| L1 | **VERIFIED** | `gate(null)` → `ROLE_TOO_LOW` `JobActionPolicy:104-109`; every `JobMapper.toDto` overload `:90-123` requires `capabilities` (the 3-arg overload is gone); `decide` still fails closed via `gate` `:154-157` | No permissive null-capabilities path remains. |
| L2 | **VERIFIED** | the edge probe (lines 73-86 before its removal): 3xx is `OK` only when `Location` contains `/libs/granite/core/content/login` or `resource=`, else `WARN` with the target | The probe no longer scored an arbitrary CDN redirect as protection. |
| L3 | **VERIFIED** | `probe = perQuery + 1` `:241-243`; truncation only when `jobs.size() > perQuery` `:269` | A scan that lands exactly on the limit is no longer called truncated. (See "cannot determine" — depends on Sling honouring `limit+1`.) |
| L4 | **VERIFIED** | `JobActionServlet.status()` `:90-103`: `202` when `applied > 0 && pending`; `207` when mixed applied/skipped; `200` otherwise | `STOP_REQUESTED ∈ APPLIED`, so "any item pending" always implies `applied > 0`; the intended 202 is reached. |
| L5 | **VERIFIED** | `ApiParams.requireKnownStates()` `:83-91` throws 400 naming valid states; called from `JobApiExportModel:149` before the query | An unknown state can no longer silently become "unfiltered". |
| L6 | **VERIFIED** | `ui.frontend/src/test/route.test.ts` exists, 6 tests: round-trip `:27-50`, `?job=` normalisation `:57-60`, unknown values `:66-67` | The comment's coverage claim is now true. |
| L8 | **VERIFIED** | `CHANGELOG.md`:40-41 "ships a deny fragment … to copy"; `docs/operations.md`:338-341 states `packaging=pom`, not in the artifact, copy it | The adopter is told the truth outside the README too. |
| L9 | **VERIFIED** | `safeMessage()` `:840-843` returns a fixed sentence; used at `:313` and `:401`; the exception is logged `:312`/`:400` and carried in the audit record | No exception text or repo path reaches the caller. |
| L10 | **VERIFIED** | `isSensitive` `JobMapper:353-365` uses `lower.startsWith("auth")` + `contains("authorization")`, no `contains("auth")` | `author`/`authoring`/`authorEmail` are no longer redacted. |
| L11 | **VERIFIED** | `CHANGELOG.md`:175-176 adds "(the shipped `config.author` enables it; set it to `false` …)" | The bullet no longer reads as a property of the shipped build. |

**Counts:** VERIFIED 26 · PARTIAL 2 (C1, M1) · NOT FIXED 0 · CANNOT DETERMINE 0.

---

## Risky things this batch introduced that the review did not ask for

1. **The 503 message after a failed `complete()` invites the duplicate it claims to prevent**
   (`JobControlServiceImpl:187-195` + `ActionRequestStoreImpl.abandon():253-262`). Abandoning deletes
   the only record of which ids ran, so the instructed retry re-executes everything. Either keep the
   node with a `FAILED_STORE` status and refuse replays of it, or change the message to "this request
   cannot be replayed; verify in the audit trail before retrying with a new id".
2. **`markApplied()` is called for failed/skipped items, not just applied ones**
   (`:239-241` unconditional after `executeOne`, `:447-455` for every non-null STOP result). A
   transient `ERROR` (`retryJobById` returning null), a `FORBIDDEN` or a `NOT_FOUND` is then replayed
   as `ALREADY_APPLIED` — an audit row saying "already updated by an earlier attempt" for a job that
   was never touched, and a request id that can never re-attempt it. Mark only `APPLIED` outcomes.
3. **`pagination.truncated` now includes `hasMore`** (`JobQueryServiceImpl:348`, `:430`). This makes
   the M1 banner ("The window was capped; narrow the filters") and the footer "result window
   truncated" appear on any multi-page result, and contradicts `docs/api.md`:132-134. Truncation
   should stay `windowTruncated` only; `hasMore` already has its own footer text.
4. **`ALREADY_APPLIED` placed in `APPLIED`** (`:56-61`) makes a stale-claim replay report
   `success: true` even when this attempt performed zero writes. Defensible (the intent was honoured),
   but it means `success` no longer means "this call changed something" — worth a line in `api.md`.
5. **STOP markers are written only after the whole observation loop** (`:447-455`). If the loop throws
   (audit store failure), a reclaim re-issues stops for jobs already stopped. Benign for STOP,
   asymmetric with the per-item marking the non-STOP path does.
6. **Elevation ids are epoch millis** (`ElevationServiceImpl:71`); two grants in the same millisecond
   share an id. Trivial, but the id is now audit-grade evidence.

## What could not be determined statically

- **Test counts** ("95 core, 31 frontend") — nothing was executed. What is confirmable: the three
  named C1 tests exist in `JobControlServiceImplTest` and the five H1/C1 store tests in
  `ActionRequestStoreImplTest`, and they assert the behaviour described above.
- **Whether a claim create race throws `PersistenceException` on the second pod** — assumed by
  `claim():158-163`; needs a clustered run.
- **Whether Sling honours a `limit + 1` request** — L3's `jobs.size() > perQuery` is only observable
  if the provider returns the extra row; if it silently caps at the requested window, truncation is
  never detected. Only a live SDK settles this.
- **Whether `/var` itself is always present and writable for the service user** on a restored backup —
  H1 now throws when it is not, which is the intended failure, but the frequency is a runtime fact.
- **Frontend Phase-3 edits**: `ui.frontend/src/**` was being modified during this read; the frontend
  rows above were stable at read time but may have moved since.
- **Whether the 400 for an unknown state is reached on every read path** — only
  `JobApiExportModel:149` calls `requireKnownStates`; any future exporter that reads `state` directly
  would bypass it (no such exporter exists today).

## C1 confidence

**High that the specified fix is implemented** (boolean `complete`, 503 on false, in-place stale
re-claim, `applied` markers, skip in both the STOP and non-STOP loops, three tests).
**Medium that "a retry can never duplicate a write" is true.** The automatic duplicate — the 120 s
stale reclaim re-running the whole batch — is genuinely gone. The remaining window is the one the
code itself opens: on `complete() == false` it deletes the markers and tells the client to retry with
the same id, which executes the batch again. That path needs a commit failure on the result *and* an
operator following the message; narrower than the original defect, but it is the one that can
duplicate a production REQUEUE.

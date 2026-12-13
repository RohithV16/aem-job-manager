# Java and JavaScript issue report — resolution

Date: 2026-12-13

**Status: resolved, with eleven findings deliberately not applied.** Every diagnostic in the
inventory below was checked against the code before it was touched. Where the rule was right, the
code was changed; where obeying the rule would have changed behaviour, narrowed the accepted input,
or traded one platform type for another, the finding is recorded as *kept* with the reason. A
scanner report is a list of candidates, not a work queue.

The previous revision of this file said the inventory was incomplete: it covered 18 Java files out
of 209 and was collected through the IDE, whose diagnostics do not carry rule ids. That caveat is
now resolved differently — see [Verification](#verification) — the project-scoped scanner is the
supported path and it runs on every file.

## What changed

| Area | Change |
| --- | --- |
| Audit calendar | New `audit/AuditDates` names the day-bucket zone once. Thirteen bare `LocalDate.now()` calls across `AuditServiceImpl`, `AuditQuery`, `AuditRetentionTask`, `AuditModel`, `AuditRequest`, `HoldServlet` and `AuditVerifyServlet` now go through it, so the reader calendar cannot drift from the writer's. |
| `JobQueryServiceImpl` | The topic × query-type scan loop is now one `scan(...)` returning a `Scan` record, shared by the list path and the facet pass — the two definitions of "a job in this window" can no longer diverge. The raw-state switch became `QueryType.valueOf`, the refusal message is one constant, an unused `cursor` parameter is gone, and the two nested clamps became `Math.clamp`. |
| `ExplainModel` | The three `factsOnly` writers collapsed into one helper, the response keys became constants, the nested ternary became `missingParameterMessage`, and the unused `settings` parameter was removed from `failingCheck`/`verdict` (17 call sites in tests updated). |
| `RequestCorrelation` | `line(...)`'s nine positional strings became an `Access` record — the actor and the tier can no longer be swapped silently. `unknown`/`export` are named once. |
| `ElevationServiceImpl` | The `volatile State` + `volatile long` pair became one immutable `Snapshot`, so a reader cannot see a fresh state beside a stale timestamp. The duration ceiling is a `Math.clamp`. |
| `JobMapper` | State labels are constants and the pass-through cases use `state.name()`; two nested ternaries became branches; two clamps; the phase loop has one guard instead of two `continue`s; `Collectors.toList()` → `toList()`; the unused `Pattern` import is gone. |
| `RoleResolver` | "No path" returns an empty list instead of `null`, and the three warnings that compute `loggable(userId)` (a regex) are guarded by `isWarnEnabled`. |
| `ListCsvServlet` | `@Reference` fields are `transient` (the servlet base is `Serializable`), and the environment label is one method instead of a two-level ternary. |
| `AuditRequest` | One `UNCONFIGURED` constant; the loop variable `record` (a restricted identifier) is `auditRecord`. |
| `JobDtos` | The orphaned "Parked list" Javadoc moved onto `QuarantinePage`, the record it actually describes. |
| `JobApiExportModel` | Nested clamp → `Math.clamp`; the unused `intParam` helper is deleted (also a compiler warning). |

## Findings

Line numbers are the original ones; the code has moved since.

### Java production files

| File | Line | Finding | Resolution |
| --- | --- | --- | --- |
| `AuditRetentionTask` | 44 | `LocalDate.now()` without a zone | **Fixed** — `AuditDates.today()` |
| `PhaseLog` | 69 | `[0-9]` → `\d` | **Kept** — `\d` also matches non-ASCII digits (Arabic-Indic, Devanagari). The parser must accept the ASCII form Sling writes and reject the rest; `docs/phase-log-format.md` states the format as ASCII. Concise syntax would widen the accepted input. |
| `AuditModel` | 83 | `LocalDate.now()` without a zone | **Fixed** — `AuditDates.today()` |
| `AuditModel` | 68 | Cognitive complexity 20 | **Kept** — the method is one linear response assembly (records, chain, seal, receipt, holds); the complexity is breadth of payload, not branching. Splitting it would scatter one JSON contract across helpers. |
| `ExplainModel` | 155 | Cognitive complexity 17 | **Fixed** — the two nested ternaries and the three `factsOnly` blocks were the complexity; both extracted. |
| `ExplainModel` | 164–170, 196 | Duplicate literals `factsOnly`, `allowed`, `reason`, `failingCheck`, `message`, `source` | **Fixed** — `KEY_*` constants |
| `ExplainModel` | 173 | Nested ternary | **Fixed** — `missingParameterMessage(action, jobId)` |
| `ExplainModel` | 223 | Unused parameter `settings` | **Fixed** — removed from `failingCheck` and `verdict`, 17 call sites updated |
| `JobApiExportModel` | 160 | Nested `Math.min`/`Math.max` | **Fixed** — `Math.clamp` (`maxLimit` is floored at `defaultLimit` in `JobManagerSettings`, so `min ≤ max` holds) |
| `JobApiExportModel` | 178 | Unused private method `intParam` | **Fixed** — deleted |
| `ListCsvServlet` | 40, 43 | Fields should be `transient` or serializable | **Fixed** — both `transient` |
| `ListCsvServlet` | 64 | Nested ternary | **Fixed** — `environmentLabel()` |
| `AuditRequest` | 37, 38, 64 | `LocalDate.now()` without a zone | **Fixed** — `AuditDates.today()` |
| `AuditRequest` | 48 | Duplicate literal `unconfigured` | **Fixed** — `UNCONFIGURED` |
| `AuditRequest` | 67 | Variable name `record` is a restricted identifier | **Fixed** — `auditRecord` |
| `RequestCorrelation` | 121, 184 | Duplicate literals `unknown`, `export` | **Fixed** — `UNKNOWN`, `EXPORT` |
| `RequestCorrelation` | 205 | Nine parameters (limit seven) | **Fixed** — `Access` record; the two call sites and the test were updated |
| `JobDtos` | 409 | Dangling Javadoc | **Fixed** — attached to `QuarantinePage`, the record it documents |
| `RoleResolver` | 65 | Logging argument evaluated unconditionally | **Fixed** — `isWarnEnabled()` guard (the argument runs a regex) |
| `RoleResolver` | 236 | Return an empty collection instead of `null` | **Fixed** — `List.of()`, caller checks `isEmpty()` |
| `ElevationServiceImpl` | 1 | Use `java.time` instead of legacy date types | **Kept** — `Date` is only the JCR DATE mapping (`ValueMap.get(name, Date.class)`); `java.time` has no JCR property type. The code already crosses to `Instant` immediately. |
| `ElevationServiceImpl` | 46 | `volatile` alone does not make the type thread-safe | **Fixed** — the state/timestamp pair became one immutable `Snapshot` in a single `volatile` field, which is the real fix the rule points at |
| `ElevationServiceImpl` | 64 | Nested `Math.min`/`Math.max` | **Fixed** — two `Math.clamp` calls (ceiling first, so `min ≤ max` always holds) |
| `JobQueryServiceImpl` | 57 | Duplicate state literals | **Partly fixed** — the raw-state switch now uses `QueryType.valueOf` and the state labels come from `JobMapper`; `VALID_STATES` stays a literal list because it is the documented contract of the endpoint, not an internal comparison |
| `JobQueryServiceImpl` | 103 | Duplicate access-denied message | **Fixed** — `ACCESS_DENIED` |
| `JobQueryServiceImpl` | 166–188 | Duplicate map keys (`active`, `queued`, …) | **Kept** — these are the JSON keys of the response. A constant per key hides the wire contract from the reader and makes a rename look safe when it is a breaking change. |
| `JobQueryServiceImpl` | 180, 318, 1014 | Loop with more than one `break`/`continue` | **Partly fixed** — the two scan loops (318, 1014) collapsed into one `scan(...)`/`collect(...)`, which removed the nested-continue shape entirely. 180 is a filter loop where the alternatives are deeper nesting or a lambda chain. |
| `JobQueryServiceImpl` | 265 | Cognitive complexity 73 | **Fixed** — the scan, the truncation warnings, the failure accounting and the row filter moved into `scan(...)`/`collect(...)`; the list path now reads as scope → scan → filter → page |
| `JobQueryServiceImpl` | 268, 273 | Duplicate literals `vendor`, `custom` | **Kept** — they are scope names from the public `scope=` contract, compared once each per branch; naming them adds indirection without removing a coupling |
| `JobQueryServiceImpl` | 283, 914 | Nested `Math.min`/`Math.max` | **283 fixed** (`Math.clamp`); 914 was in the code the scan extraction moved — re-measured with the extraction |
| `JobQueryServiceImpl` | 406, 407 | Duplicate literals `total`, `stopped`, `succeeded` | **Kept** — response keys again |
| `JobQueryServiceImpl` | 432 | Thirteen parameters | **Partly fixed** — the unused `cursor` parameter is gone (twelve). The remaining eleven are the response's own inputs; grouping them into a record would move the list rather than shorten it, and the method has two call sites. |
| `JobQueryServiceImpl` | 432 | Cognitive complexity 25 | **Kept** — `groupedResponse` is a linear map-build; its complexity is the shape of the response |
| `JobQueryServiceImpl` | 439 | Unused parameter `cursor` | **Fixed** — removed |
| `JobQueryServiceImpl` | 612 | Unnecessary `@SuppressWarnings("unchecked")` | **Fixed** — the cast of `null` to a generic array produces no warning |
| `JobQueryServiceImpl` | 1001 | Cognitive complexity 31 | **Fixed** — `facetCounts` is now three lines over the shared `scan(...)` |
| `JobMapper` | 1 | Use `java.time` | **Kept** — the class converts Sling's `Calendar`/`Date` to `Instant` at the boundary (which is the recommended pattern); the legacy types are what the platform hands over |
| `JobMapper` | 23 | Unused `Pattern` import | **Fixed** — removed |
| `JobMapper` | 43, 46–48 | Duplicate state literals | **Fixed** — `ACTIVE`/`QUEUED`/`SUCCEEDED`/`FAILED` constants; pass-through cases use `state.name()` |
| `JobMapper` | 118, 137 | Eight and nine parameters | **Kept** — `toDto` is the mapping function every read path calls; a parameter record would touch every call site to shorten one signature. Recorded as a follow-up rather than smuggled into this pass. |
| `JobMapper` | 137 | Cognitive complexity 17 | **Partly fixed** — one nested ternary is now a branch; the remainder is field-by-field mapping |
| `JobMapper` | 147, 224 | Nested ternary | **Fixed** — explicit `if` branches, with the "a running job has no finish date" reasoning kept |
| `JobMapper` | 256 | Loop with more than one `break`/`continue` | **Fixed** — one guard |
| `JobMapper` | 352 | Loop with more than one `break`/`continue` | **Kept** — `sanitize` is a filter pipeline; removing the `continue`s means nesting the whole body four levels deep |
| `JobMapper` | 268, 296 | Nested `Math.min`/`Math.max` | **Fixed** — `Math.clamp` |
| `JobMapper` | 410 | Regular expression complexity 21 (limit 20) | **Kept** — this is the phase-line pattern; simplifying it is how a tested format gets broken. It is documented in `docs/phase-log-format.md` and covered by `PhaseLogTest`. |
| `JobMapper` | 423 | `collect(Collectors.toList())` | **Fixed** — `toList()`; the list is only read |

### Java test files

| File | Line | Finding | Resolution |
| --- | --- | --- | --- |
| `ExplainModelAemContextTest` | 216, 231 | Unnecessary `throws Exception` | **Fixed** |
| `ElevationServiceImplTest` | 140, 163, 374 | Unchecked `ArgumentCaptor` | **Fixed** — `ArgumentCaptor.captor()`: a `Class<Map>` captor can never be checked for a generic `Map`, and a raw declaration only trades one warning for another. `javac -Xlint:all` on the file is clean, no suppression added. |
| `ElevationServiceImplTest` | 155, 231, 316 | Unnecessary `throws Exception` | **Fixed** |
| `ElevationServiceImplTest` | 208, 248 | Mock created inline as an argument | **Fixed** — local variable |
| `ElevationServiceImplTest` | 209, 249, 341 | Static import for `doThrow` | **Fixed** |
| `ElevationServiceImplTest` | 225 | Redundant `eq(...)` | **Partly fixed** — the all-literal call was de-wrapped; the two `eq(...)` beside `any(...)`/`eq(parent)` are kept, because removing a matcher from a mixed call throws `InvalidUseOfMatchersException` (verified, then reverted) |
| `ElevationServiceImplTest` | 271, 275, 287, 312 | Static import for `never` | **Fixed** |
| `ElevationServiceImplTest` | 356 | Method name `record` | **Fixed** — renamed |
| `JobQueryServiceImplBehaviourTest` | 3 | Unused `FailureFingerprint` import | **Fixed** |
| `JobQueryServiceImplBehaviourTest` | 112–130, 215 | Lambda with multiple invocations that may throw | **Fixed** — setup hoisted out of the lambda so only the expected call is inside it |
| `JobQueryServiceImplBehaviourTest` | 145 | Redundant `eq(...)` | **Partly fixed** — `forTopic(TOPIC, true)` de-wrapped; the sites that mix with `any()`/`eq()` are kept for the same matcher-count reason |
| `JobQueryServiceImplBehaviourTest` | 851 | Static imports for `times`, `verify` | **Fixed** |

### JavaScript files

| File | Line | Finding | Resolution |
| --- | --- | --- | --- |
| `load/load-test.mjs` | 33 | Nested template literals | **Fixed** — intermediate `const`; byte-equality proven against the pre-edit expression over six samples (plain, `p@ss:w0rd`, unicode, empty, long, trailing space) |
| `load/load-test.mjs` | 170, 171 | `await` inside a loop | **Kept, with a comment** — `wait` is the per-slot pacing and `one()` issues exactly one request for a slot allocated from a shared counter; `issued`/`results` are mutated per call. Concurrency already comes from `Promise.all(workers)` and failures are contained inside `one()`'s own `try`/`catch`, so this `await` cannot abort the run. Parallelising it would break the target rate schedule. |
| `load/load-test.mjs` | 221 | Prefer top-level `await` to a promise chain | **Fixed** — `try`/`catch` with top-level `await`; exit code 0/1 for pass/fail and 2 for a throw are unchanged |
| `ui.frontend/scripts/publish-clientlib.mjs` | 38 | `await` inside a loop | **Fixed** — checked rather than assumed: the loop writes distinct directory names into an already-cleaned `target/`, shares no state between iterations, and each element keeps its own `try`/`catch`, so it became `await Promise.all(...)` over a pre-built list. There is no overwrite interaction to lose. |

## Verification

| Check | Result |
| --- | --- |
| `mvn -o -B -ntp -pl core clean verify` | **1084 tests**, 0 failures, 0 errors; "All coverage checks have been met." |
| `npx tsc --noEmit` / `npx vitest run` | clean / **571 passed** |
| `scripts/sonar-local.sh --no-tests` | **0 issues**, 312 duplicated lines (**0.8%**), 29728 ncloc |
| `javac -Xlint:all` on the two edited test classes | **zero warnings**, no `@SuppressWarnings` added |
| `ElevationServiceImplTest` + `JobQueryServiceImplBehaviourTest` | **61 tests** (22 + 39, the pre-change counts), 0 failures |
| `node --check` on both `.mjs` files | exit 0 |
| `publish-clientlib.mjs` executed | idempotent — five output hashes unchanged, `js.txt`/`css.txt` regenerated to the same bytes |

The IDE and the local server do not report the same numbers, and that is expected: SonarQube for IDE
uses its own rule set and evaluates files you open, while the local server analyses the whole
project with the profile configured in `sonar-project.properties` (which excludes generated
coverage and the foreign `reference/` checkout). The server reporting 0 issues therefore does not
contradict this inventory — it is a different rule set. Both are useful: the IDE finds style and
complexity per file, the server is the gate.

To re-run either:

```bash
export JAVA_HOME=/opt/homebrew/opt/openjdk@25
mvn -o -B -ntp -pl core clean verify      # tests + coverage floors + architecture rules + DTO contract
scripts/sonar-local.sh                    # start if needed, rebuild reports, scan, gate
```

## Follow-ups deliberately not done here

- `JobMapper.toDto` (8/9 parameters) and `JobQueryServiceImpl.groupedResponse` (12): both want a
  parameter record across many call sites. Worth doing as its own change with its own review, not
  folded into a scanner pass.
- The JSON-key literals (`active`, `queued`, `total`, `failed`, …): if the payload ever needs
  renaming, the constants to introduce are the *transport* keys, defined next to the DTO and shared
  with `ui.frontend/src/api/types.ts` — not local constants in the service.

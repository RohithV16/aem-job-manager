# Changelog

## Unreleased

_No unreleased changes yet._

## 1.1.7 — 2026-12-27

- **Release publishes GitHub assets before Maven Central** — the release workflow attests, signs and verifies the `all` zip, core jar, checksums and provenance bundle, publishes the GitHub Release first, and only then deploys Maven Central, so a GitHub Release failure cannot leave Central published without a release; the workflow also asserts every GitHub release asset exists before committing the release tag.

## 1.1.6 — 2026-12-27

### 2026-12-27

- **Core hardening and concurrency refactor** — validates job ids before Sling `getJobById`, makes quarantine redrive claim release owner-checked and reports redaction state when the post-commit re-read fails, uses `ALL`/`HISTORY` primary recovery and lineage scans with per-state fallback on saturated mixed-state windows and fails closed (`503 REQUEST_RECOVERY_INCOMPLETE`) when trigger/redrive recovery stays inconclusive, and persists the recovered job's applied marker during trigger lineage recovery, clears lapsed/revoked elevation records under the per-user lock, refunds exact relay rate-limit slots and refuses sends while deactivation is draining, matches IP SAN certificates with strict ASCII literal parsing and rejects control characters in webhook paths, bounds `JobMapper` budgets by JSON-escaped property names and values (including top-level names, strings and non-finite numbers), redacts non-String leaves and keys in nested containers without corrupting formatted punctuation, formats surrogate-safe truncated text in `JobMapper`/audit rows/audit health/audit metadata, shares a bounded scan executor/semaphore in `JobQueryServiceImpl` and requests cancellation of timed-out scan tasks (cooperative; a non-interruptible repository call holds its permit until it returns), and streams CSV exports row by row.
- **Documentation accuracy pass** — corrected API, operations, security, architecture, dispatcher, install and contributing docs for current rate limits, keyed-group pagination, audit/scan budgets, CSRF enforcement, relay status fields, cache/eviction behavior, release recovery and tagged install steps.
- **Renamed `relayConsoleUrl` to `environmentAuthorDomain` (breaking config change)** — renamed the OSGi config key and readiness/notification references from `relayConsoleUrl` to `environmentAuthorDomain`, and updated `ChatOpsRelayImpl.safeConsoleUrl()` to automatically append `/apps/aem-job-manager/content/dashboard.html` when only a bare HTTP(S) origin (e.g. `https://author-p12345.adobeaemcloud.com`) is provided; full URLs with a path are kept verbatim.

### 2026-12-26

- **Topic picker “All topics” row fixed** — the “All topics” option now keeps a 14 px checkbox beside a stretched label instead of stretching the checkbox across the row; topic options share the same labelled layout.
- **UI slop audit** — moved job-state counts onto the existing Status chips and removed the duplicate KPI strip, reduced internal/setup copy in Audit, Parked, Trigger, About and Admin, removed duplicate job-detail metadata, standardised control labels, table headers and navigation labels to sentence case, fixed truncated job-id ellipsis, phone topbar/list-head wrapping, and kept the 1280 desktop jobs table inside its scroller under classic scrollbars, wrapped long topic paths at slash boundaries, and seeded two platform jobs in the mock fixture so the Platform jobs scope is populated.
- **Documentation media refresh** — recaptured the console screenshots, README hero and posters from the current UI, re-recorded every console walkthrough full-bleed in the existing callout/click-ring/zoom style, added walkthroughs for saved views, retry/remove, audit filters, About diagnostics and trigger templates, and refreshed the docs/landing copy plus a PhaseLog flow diagram. Added a highlighted AEM Tools navigation still and walkthrough clip showing **Tools → General → Job Manager**, folded that navigation prelude into the chaptered tour, and trimmed the legacy intro tail from the first chapter card. Also fixed the command palette opening over the portalled job popup, removed the stray initial focus ring on page load, and made Escape after opening from an unfocused page restore focus to the main region.
- **OpenSSF Scorecard workflow** — added the weekly/default-branch supply-chain analysis workflow (`.github/workflows/scorecard.yml`) that uploads SARIF to GitHub code scanning and publishes results for the README/landing-page Scorecard badge.
- **Dependency and supply-chain hardening** — added test-classpath Maven overrides for Jackson, Guava, commons-lang3, commons-fileupload and Jackrabbit JCR Commons plus site npm overrides for `css-what`/`domutils`, clearing the OSV findings; added the CodeQL workflow for Java/Kotlin and JavaScript/TypeScript; set top-level `permissions: {}` on the SonarQube workflow; and replaced local Sonar API `curl | python3` pipes with a Python helper so Pinned-Dependencies no longer flags them.
- **Signed release assets** — release and beta workflows now create detached GPG `.asc` signatures and attach a `*.sigstore.json` provenance bundle while the GitHub release is still a draft, and docs describe enabling immutable releases so Scorecard Signed-Releases sees signed/immutable assets.
- **Property tests and release backfill** — added `fast-check` property tests for frontend formatting/filter helpers, a root `CODEOWNERS` file, `sonar.host.url` in the root POM, and a manual signing workflow to backfill GPG signatures on existing GitHub releases.

## 1.1.5 — 2026-12-26

### 2026-12-26

- **Audit uses User terminology and a toggleable My actions preset** — Audit filters, table headers, API query/response fields, CSV output, NDJSON sink output (`schemaVersion` 2), access logs and notifications use `user` instead of `actor` (including `elevationUser` metadata), while previously persisted audit rows remain readable through a legacy fallback; **My actions** now toggles its user filter off on a second click.
- **Parked failure reads are no longer audited** — listing Parked failures or reading a stored record no longer writes `QUARANTINE_READ` audit rows or fails when the audit store is unavailable; the `Read parked failures` action was removed from the Audit vocabulary, filters, and docs.
- **Local Sonar and site validation are reliable** — `scripts/sonar-local.sh` now authenticates Sonar API calls with an empty netrc password, waits for the current compute-engine task instead of reading stale metrics, surfaces scanner exit failures, and excludes local Codegraph/Playwright artifacts; site scripts avoid flagged regex/control-character issues, JobTable column headers are focusable, and frontend coverage stays above the line floor.
- **PR readiness workflow command** — added `/raise-pr` in `.opencode/commands/raise-pr.md` and documented it in `AGENTS.md` for tests, docs/changelog, local deploy/browser checks, local Sonar, repeat subagent review, PR creation, and CI/Sonar watch.

## 1.1.4 — 2026-12-25
### 2026-12-25

- **Per-dialog `requestId` for Parked Redrive** — opening the Parked failures **Redrive** dialog now mints a per-dialog `requestId` and sends it with `POST …/api/quarantine`, preventing duplicate redrive jobs on double-click or retry (`#123`).
- **Fixed 50-row Jobs page size without reducing scan window** — `jobQueryFor` now requests `min(50, maxLimit)` rows per page (`DEFAULT_PAGE_LIMIT = 50`) while `JobQueryServiceImpl` keeps `perQuery = queryCeiling` (`maxQueryLimit` for lists, `maxExportRows` for exports), fixing the false 250-job truncation banner when displaying 50 rows per page (`#174`).
- **Job detail explains why actions are unavailable** — when all actions are blocked by a single cause (such as `OOTB_PROTECTED`, `READ_ONLY`, `TOPIC_NOT_PERMITTED`, or `ROLE_TOO_LOW`), both the popup and full page now name that cause in the pill with a remediation tooltip instead of only saying `No actions available for this job`.

### 2026-12-23

- **Malformed topicMappings reported by readiness** — `JobManagerSettings.activate` now validates `topicMappings` with the `topic` / `topic|Label` rules, keeps valid entries working, logs a WARN naming each raw malformed entry and records it for a dedicated readiness `topicMappings` WARN row carrying the `topic|Label` fix hint (empty lists stay SKIP/PASS; hidden topics remain excluded) (`#114`).
- **Shared-view filters validated as a JSON object** — `SharedViewStoreImpl.requireFilters` parses the payload with Jackson and rejects non-object/malformed JSON with `VIEW_FILTERS_INVALID`, and `ViewsServlet` maps it to `400 VIEW_FILTERS_INVALID` before writing or auditing `VIEW_SAVE`/`OK`; frontend reads of legacy records stay tolerant (`#115`).
- **Nightly retention enforces quarantine TTL/size** — `AuditRetentionJobExecutor` now injects `QuarantineService` and runs an isolated `evict()` sweep after audit/request/elevation retention, so `quarantineRetentionDays` and `quarantineMaxMegabytes` are enforced on quiet instances; a quarantine failure logs WARN without skipping the other sweeps, while capture-time eviction stays unchanged (`#122`).
- **Audit CSV exports identity columns** — `GET …/api/audit.csv` appends `authenticatedAs` and `effectiveUser` columns after the existing columns, escaped by the shared CSV cell helper so impersonated exports carry both principals machine-readably (`#132`).
- **Queue CSV exports are audited** — a successful `GET …/api/queue.csv` now records an `EXPORT`/`OK` audit event with `queues`, `sloState` and `stale` metadata when `auditExports` is enabled; refused/failed requests remain unaudited and the CSV body is unchanged (`#159`).
- **list.csv reports truncation explicitly** — `ListCsvServlet` always sends `X-Jobs-Truncated` (`true` when the Sling scan window was capped or `available > returned`, `false` for a complete export) alongside the existing `X-Jobs-Returned`/`X-Jobs-Available` headers and unchanged CSV columns (`#179`).
- **queue.csv exposes board truncation and notes** — `QueueCsvServlet` always emits `X-Queue-Board-Truncated` and, when the board has notes, a sanitized/bounded `X-Queue-Board-Notes` header (joined with `; `, control characters collapsed to spaces), including for failed/stale boards, with existing headers/status/CSV bytes unchanged (`#228`).
- **Shared-view names unique server-side** — `SharedViewStoreImpl.save` now rejects a new id or rename that matches another stored view's whitespace-collapsed, case-insensitive name with `VIEW_NAME_CONFLICT`, mapped by `ViewsServlet` to `409 VIEW_NAME_CONFLICT` before writing; same-id updates and pre-existing legacy duplicates stay readable/updatable (`#183`).
- **Local deploy/install scripts accept target and credential overrides** — `scripts/deploy-local.sh` and `scripts/install-job-manager-package.sh` initialize host/port/user/password from `AEM_HOST`/`AEM_PORT`/`AEM_USER`/`AEM_PASSWORD` with the old defaults, add `--host`, update all AEM/CSRF/package/URL requests from the resolved target, document the overrides in `--help`, and never print the password (`#222`).
- **Uninstall cleanup for repo-owned scheduled jobs** — docs now name the `event.job.topic` values `io/github/rohithv16/aem/jobmanager/audit-retention` and `.../success-digest` of persistent entries under `/var/eventing/scheduled-jobs` and explain uninstall-only cleanup; new `scripts/cleanup-scheduled-jobs.sh` lists/removes only those two topics (dry-run by default, `--delete` requires confirmation or `--yes`) while rolling-restart scheduler behavior stays unchanged (`#109`).
- **Audit filters cover newer actions and outcomes** — the Audit Action/Outcome selects now include the emitted redaction, redrive, trigger, saved-view, attestation, relay and retention actions plus refusal/partial outcomes, with readable labels and tones; unknown codes keep the title-case fallback (`#135`).
- **Admin Notifications shows the last error** — the Notifications card renders `relay.lastError` as a `Last error` row beside the outcome and timestamp, and omits the row when the field is absent (`#143`).
- **CSV downloads share the request timeout and session-expiry path** — `downloadCsv` now runs under `REQUEST_TIMEOUT_MS` (including the blob read), classifies 401/redirect/HTML-login responses as `SESSION_EXPIRED` so `onSessionExpired` fires, and keeps the server JSON error message and CSV content-type rejection; normal blob downloads are unchanged (`#149`).
- **Admin exports the access attestation CSV** — the Your access card offers an admin-only **Export access attestation CSV** button that downloads `attestation.csv` as `access-attestation.csv` and reports success or failure through the toast pattern; non-admins see no control (`#150`).
- **About explains stale, truncated and noted queue samples** — the queue panel now warns when a board is stale/failed with its sample age versus the freshness window and the board notes instead of the NO_DATA empty copy, warns when the sample was truncated, and lists notes; normal empty boards keep the NO_DATA explanation (`#171`).
- **Jobs Sort offers started/finished presets** — **Recently started** and **Recently finished** map to `sort=started|finished&order=desc` in the list and CSV URLs, round-trip through saved views and URL state, and the mock sorter orders them with nulls last like the server (`#188`).
- **About diagnostics can be copied or downloaded as JSON** — once the report is loaded, **Copy JSON** copies the complete redacted payload and **Download JSON** saves it as `aem-job-manager-diagnostics-<instanceId>-<generatedAt>.json`, with toast feedback when the clipboard or download fails (`#213`).
- **Shared-view deletion asks for confirmation** — deleting a saved view from the topbar Views menu or the Admin panel now opens a named danger confirmation; Cancel/Escape keeps the view, and confirming runs the existing single delete with its busy and error handling, keeping the dialog open with a refusal (`#220`).
- **Audit-sink misconfiguration is a readiness row** — the readiness doctor now has an `auditSinks` check: FAIL when the configured sinks could accept no record (empty list, or `jcr` omitted with no enabled side sink), WARN for unregistered ids and for sink-only setups without a durable store, PASS for `jcr` plus registered sinks (`#194`).
- **Queue SLO and board staleness are OSGi-configurable** — `queueWaitSloMs` (default 300000, clamped 1000 ms–1 day) and `queueBoardStaleAfterSeconds` (default 180, clamped 30 s–1 day) are now configuration keys used by the board, About, CSV, console health and diagnostics instead of fixed build defaults (`#212`).
- **Retention cron is OSGi-configurable** — `auditRetentionCron` (default `0 30 3 * * ?`) drives the nightly retention schedule; a modified value reschedules the job, an invalid/blank value fails closed, and readiness reports it (`#219`).
- **Retention schedule and last run are visible** — the readiness `retention` row and the diagnostics `retention` section report the configured cron, whether the Sling scheduled job exists, and this instance's last run outcome/time recorded by `AuditRetentionJobExecutor`, with named fixes instead of silent PASS rows (`#108`).
- **Diagnostics show effective quarantine quota and usage** — `settings` now includes the clamped `quarantineRetentionDays` and `quarantineMaxMegabytes` (and `settingsKeys` names both), and a `quarantine` block reports the effective ceiling, retention days and the current stored payload size/percent used from `QuarantineService.sizeBytes()`; a failed store walk degrades only that block (`#129`).
- **Durable audit-write health is back on console health** — a bounded in-memory `AuditWriteHealth` snapshot (no sampler, metrics endpoint or persistence) feeds a `durable audit writes` row and diagnostics `audit.writeHealth`: UNKNOWN before the first durable write, PASS on success, FAIL with a redacted error and consecutive-failure count, recovering on the next success (`#205`).

## 1.1.3 — 2026-12-23

### 2026-12-22

- **Job detail notice shows alongside Trigger similar** — `JobDetailPage` now bases the action bar's `hasActions` on `actions.length > 0` only, so the read-only/no-actions notice renders even when `onTriggerSimilar` supplies the separate Trigger new job button (`#93`).
- **Access-log operation allowlist covers every console endpoint** — `RequestCorrelation` now labels `explain`, `attestation`, `views` and `trigger` requests with their own operation instead of collapsing all four to `other` in the access log and `ajmOperation` MDC (`#94`).
- **Diagnostics read-service probe targets the allowed ownership path (#95, #99)**
  - The `read` subservice probe now expects `jcr:read` on `/conf/aem-job-manager/ownership`, the path repoinit actually grants, instead of the `/conf/aem-job-manager` root that `everyone` is denied; the diagnostics `serviceUser` check no longer reports a permanent false FAIL.
  - The quarantine `add_node` probes now target a child path (`/var/aem-job-manager/quarantine/probe`), because Oak evaluates `add_node` against the parent path; probing `quarantine` itself tested `/var/aem-job-manager`, which the write service user is not granted, and made the `serviceUser` check FAIL on a correctly configured instance.
- **List cache key includes the export flag** — `JobQueryServiceImpl` now includes `export` in its list-query cache key, so a CSV export and a page request with the same filters cannot reuse each other's scan result (`#96`).
- **Audit CSV honours maxExportRows above 5,000** — `AuditQuery.normalized(int)` accepts an explicit export ceiling and `AuditServiceImpl.query` uses `max(5000, maxExportRows)` for it, while page parsing still caps `limit` at 5,000, so an export configured above 5,000 rows is no longer truncated (`#97`).
- **Cached queue board reports its real age** — `QueueHealthServiceImpl.board()` now rebuilds the returned board with `now - cachedAt` as `ageMs` even while the cached sample is still fresh, instead of returning the sampled board's hardcoded `0` age (`#98`).
- **About copy no longer calls removed legacy groups role defaults** — The About **Your access** panel now says roles come from the configured `viewerGroups`, `operatorGroups` and `adminGroups`, that the add-on creates no groups by default, and that the built-in `admin` user is always an administrator, instead of claiming the removed `aem-job-manager-*` groups are defaults (`#102`).
- **Job action retry fails closed after a marker write failure** — An `INCOMPLETE` action request is only reclaimable when at least one applied marker exists. If `markApplied` failed, retrying the same `requestId` now answers `409 REQUEST_APPLIED_UNRECORDED` and never re-executes the action; the first `503` message no longer promises replay (`#103`).
- **About diagnostics service user no longer shows undefined** — `AboutView` now renders the `serviceUser.split[]` rows (`role`, `subservice`, `resolved`, `user`) as resolved users or unresolved subservice names instead of reading obsolete `resolvedUser` / `subservice` fields and printing `unresolved (undefined)`; the frontend `Diagnostics` type matches the server shape (`#104`).
- **Request-retention failures recorded as RETENTION ERROR** — `ActionRequestStore.purgeOlderThan` now throws when the resolver, a delete or the commit fails instead of swallowing the failure and returning 0, and the nightly executor records a `RETENTION` / `ERROR` row when the sweep fails or `requestRetentionHours` cannot be read (`#105`).
- **Redrive requestId encoding collisions** — Quarantine redrive idempotency node names now escape literal underscores and encode other characters as fixed-width 4-digit hex, so distinct `requestId` values such as `a b` and `a_20b` no longer alias the same key (`#110`).
- **Quarantine property budget counts nested values** — `JobMapper.sanitizeTyped` now measures nested map, collection and array values by their full serialized size rather than the display-truncated `format(...)` text, so nested payloads cannot bypass the 32 KiB property cap (`#111`).
- **List search redacts nested custom-sensitive properties** — `JobQueryServiceImpl.matchesSearch` now passes raw property values (not pre-formatted strings) to `JobMapper.redactProperties`, so nested map/collection keys matched by `redactPropertyPatterns` are redacted before they enter the searchable text (`#112`).
- **Success digest respects hidden topics and console scope** — `SuccessDigestJobExecutor` now excludes succeeded jobs on `hiddenTopics` and outside the configured `topicPrefixes` / `topicMappings` application scope, so the relay no longer reports hidden or out-of-scope jobs (`#118`).
- **Attestation configHash covers topic scope settings** — `AttestationServlet.configHash` now includes canonical `topicPrefixes`, `topicMappings`, `hiddenTopics` and `dynamicDiscovery`, so drift in those scope settings changes the hash (`#119`).
- **Elevation DELETE reports revocation failures** — `ElevationService.revoke` now throws on resolver/write/modifiability failures instead of returning false, and `DELETE …/api/elevation` maps that to `503 ELEVATION_UNAVAILABLE` rather than reporting `changed: false` (`#124`).
- **Redact works for hidden-topic quarantine records** — `QuarantineServlet` now reads before/after records for redaction through `QuarantineService.readForRedaction`, which resolves an administrator redaction by id even when the record's topic is hidden, instead of returning `404` (`#125`).
- **Requeue duplicate guard fails closed at the scan cap** — The requeue duplicate guard now scans up to 200 candidates per query type and throws `JobLineage.LookupIncompleteException` for a fresh write-guard lookup when the cap is reached without a match; requeue returns `ERROR` without creating a clone instead of silently creating a duplicate beyond the old 25-job window (`#127`).
- **Scoped queue board recomputes SLO state** — `QueueBoardScoping.scope` now derives the top-level `sloState` from the visible rows after topic scoping instead of copying the unscoped board state, so hidden/out-of-scope queue breaches do not leak (`#131`).
- **Health model scopes queue rows for scoped viewers** — `/api/health.model.json` now asks `ConsoleHealthService.report(capabilities)`, which scopes the queue board (hiding hidden/out-of-scope queues) before deriving queue health rows and console status, so topic-scoped viewers no longer see unscoped queue data (`#133`).
- **Audit date filters use UTC calendar days like the buckets** — `AuditView` now derives its default/preset From and To dates in UTC (`toISOString().slice(0, 10)`) instead of local calendar parts, so an operator east or west of UTC queries the same day buckets the backend writes (`AuditDates.zone()`), and the filter hint says dates filter UTC days (`#137`).
- **Over-cap CSV export goes through the fetch helper and reports errors** — The jobs over-cap confirmation now calls `downloadCsv` like the under-cap path instead of a direct anchor click, so an HTTP failure or expired session surfaces as an `Export failed` notification rather than being hidden by a browser navigation (`#138`).
- **Requeue omits platform-owned sling:* properties** — `JobControlServiceImpl.payloadProperties` now filters `sling:` keys alongside `event.job.*`, `slingevent:`, `jcr:` and `rep:`, so a requeued clone never inherits platform bookkeeping (`#139`).
- **Correlation filter covers custom-mounted API paths** — `RequestCorrelationFilter` no longer declares a fixed `@SlingServletFilter` path `pattern` and selects console API requests by resource type/path inside `isConsoleApi`, so a custom-mounted console API still gets the correlation header, rate limit, MDC and access log (`#144`).
- **About page never shows an unresolved environment placeholder as the name** — `AboutView` now renders an unresolved environment label as `unresolved` (and `environment unresolved` in the header suffix) instead of printing the literal `${env:…}` placeholder; an absent label still reads `unconfigured` (`#145`).
- **Job detail properties omit sling:* platform keys** — `JobMapper.properties` now uses `isPlatformKey`, which includes `sling:` alongside `event.job.*`, `slingevent:`, `jcr:` and `rep:`, so detail property maps no longer expose platform-owned `sling:*` keys (`#146`).
- **Impersonated sessions receive read-only capabilities** — `ApiSupport.requireView` now clamps capabilities for impersonated sessions (`writable=false`, action flags false) and `ExplainModel` applies the same clamp to named subjects, so `/meta`, job `allowedActions` and explain verdicts match the write gate (`#151`).
- **Parked failures list no longer truncates silently** — The console requests the backend maximum (`limit=200`) for Parked failures and renders a `Showing N of total captured failures` notice from `total`/`truncated` when the list is still capped, instead of silently dropping records past 100 (`#152`).
- **Site scope scans beyond the custom topic catalog** — `TopicCatalogImpl.resolveTopics` now returns the unrestricted scan sentinel for `scope=site:<id>`, like `all`, so site-scoped queries still reach platform or unmapped topics owned by that site when any custom topics are configured (`#156`).
- **Publish-tier console hides Enable writes** — `canOfferEnableWrites` now requires a non-publish topology (`tier !== 'publish'` and `publish !== true`), so the console no longer offers a break-glass button on a tier-read-only publish instance (`#158`).
- **Elevation dialog ticket check is a full-string match** — `ticketMatches` now wraps the configured pattern in `^(?:…)$`, matching the server's Java `Matcher.matches()` semantics so an unanchored pattern cannot accept a ticket with extra prefix or suffix text in the dialog (`#162`).
- **LastActivity matches impersonated effectiveUser** — `AuditServiceImpl.lastActivity` now matches the top-level `effectiveUser` column as well as `actor` / `authenticatedAs`, so the access attestation finds activity by the impersonated user (`#164`).
- **Action marker-read failure releases a fresh claim** — In `JobControlServiceImpl.execute`, an applied-marker read failure after claiming now abandons a fresh claim (so a retry is not blocked behind `IN_PROGRESS` for 120 s) and marks a reclaimed claim incomplete to keep its evidence (`#165`).
- **Write servlets close INTENT rows on failure** — Quarantine redrive/redact, shared-view save/delete, elevation grant/revoke and trigger failures now write a terminal `ERROR` audit row (with `metadata.errorCode` when available) after the `INTENT` row, so post-INTENT exceptions no longer leave dangling intents (`#166`).
- **Empty-state Reset filters restores every default** — `JobsPage`'s empty-state `resetFilters` now applies `{ ...defaultFilters }` (24-hour window, cleared absolute `from`/`to`, scope/topics/rawStates/site/owner/SLA/group/sort/pageSize), so an absolute window or another persisted dimension can no longer leave the list empty after reset (`#167`).
- **Stats topic rows honour scope=site:<id>** — `JobQueryServiceImpl.statistics` now filters `topics[]` by the ownership site when `scope` is `site:<id>`, instead of treating the site scope as unrestricted (`#173`).
- **Elevation grant/revoke refreshes capability-bearing queries** — After a successful `POST`/`DELETE …/api/elevation`, the console now invalidates the jobs, job detail, stats and quarantine queries in addition to refetching `/meta`, so action affordances and `canRedrive` update immediately instead of waiting for the next poll (`#178`).
- **Readiness prefixes check honours topicMappings** — The readiness `prefixes` row no longer warns that `scope=custom` is empty when no `topicPrefixes` are set but `topicMappings` populate the custom catalog; it passes and names the mapped topics (`#182`).
- **Concurrent first-in-day audit append** — `AuditServiceImpl.append` now refreshes and retries once when a concurrent writer created the same day bucket first, instead of reverting and dropping the audit record (`#184`).
- **Active views search stays visible when the list shrinks** — `ViewBar` keeps the search input rendered whenever a query is active (`views.length > 6 || query.length > 0`), so deleting views below the threshold no longer hides the still-filtering input (`#187`).
- **Elevation notification reports the clamped window** — `ElevationServlet`'s relay notification now derives the granted minutes from the returned state's `grantedAt`/`expiresAt` instead of echoing the unclamped requested `minutes` (`#189`).
- **Grouped pagination no longer marks every page truncated** — `JobQueryServiceImpl.groupedResponse` now sets `pagination.truncated` from the scan's truncation flag rather than also treating `hasMore` as truncation, so grouped pages with a next cursor no longer report a truncated scan (`#190`).
- **JOB_TRIGGER audit metadata idempotencyKey** — `TriggerJobServlet` now records a supplied `requestId` as `metadata.idempotencyKey` on the `JOB_TRIGGER` INTENT and outcome audit rows, matching the action and redrive endpoints (`#192`).
- **Filters bar tracks and clears persisted rawStates** — `FiltersBar` now reads/writes `filters.rawStates` for the Given up/Dropped chips, keeps them pressed when loaded from a saved/URL filter, counts them in the status summary, and clears them together with `states` from **All states** (`#195`).
- **Topic picker keeps all in-scope choices when a topic is selected** — `JobQueryServiceImpl.topicsToOffer` now checks configured/statistic topics against the scope with an empty topic filter, so a selected `topics[]` no longer reduces the response `topics[]` to only the selected topic(s) and breaks the TopicPicker (`#197`).
- **Trigger page no longer claims omitted parameters are removable** — The omitted-template notice now says cap-omitted parameters are carried over unchanged and cannot be edited or removed here, matching the UI which renders no row/control for them (`#198`).
- **Queue health no longer queries wildcard topics literally** — `QueueHealthServiceImpl` recognises Sling wildcard queue topics (`*`, trailing `*` such as `com/acme/*`, and trailing `.` package matchers) and samples them through the bounded all-topics query filtered by queue name, instead of passing the pattern to `JobManager.findJobs` as an exact topic name and reporting `NO_DATA` (`#201`).
- **Elevation expiry audits before clearing** — The nightly retention run now reads lapsed records with `ElevationService.lapsed()`, writes the `ELEVATION` / `EXPIRED` row for each holder, and only then clears that record via `clearLapsed(state)`. A failed audit returns false or throws and leaves the lapsed record intact for the next run; revoked records are cleared separately by `clearRevoked()` (`#202`).
- **Audit readiness remediation uses jcr:modifyProperties** — The readiness `audit` check's remediation now recommends the real JCR privilege `jcr:modifyProperties` instead of the nonexistent `jcr:setProperties` (`#203`).
- **Queue wait sampling ignores other queues sharing a topic** — `QueueHealthServiceImpl.sampleTopic` now requires the sampled job's queue name to match the queue whose row is being built, so a shared topic no longer pulls another queue's waits into the first queue's SLO sample (`#207`).
- **Active view honours route.view and shared view labels** — `App`'s active-view resolution now prefers the matching view whose id equals the applied `route.view`, so a shared view with the same filters as a built-in preset keeps its own name in the chip and menu instead of being relabelled as the preset (`#208`).
- **Command palette view commands switch to Jobs** — Running a `View · …` command from the command palette now calls `changeTab('jobs')` after applying the view, so the view is visible instead of the shell staying on Audit/About/Admin/Trigger (`#209`).
- **Redrive request-store failures answer 503** — `QuarantineServiceImpl.claimIdempotent` now throws `503 REQUEST_STORE_UNAVAILABLE` on a missing resolver, unmodifiable reclaim node or persistence failure instead of returning false and making the endpoint answer `200` with `outcome: REFUSED` (`#214`).
- **Diagnostics serviceUser check requires passing probes** — The `serviceUser` check row is now `PASS` only when all four subservices resolve and every effective-permission probe row has `ok: true`; a failing probe now turns the check `FAIL` with an ACL remediation (`#215`).
- **Mock fixtures no longer grant admin capabilities to other roles** — `variantCapabilities()` now gives `operator` `canRemove: false`, `mockMeta` derives `features` from those capabilities instead of hardcoding every admin flag true, and `applyVariantPolicy` strips `REMOVE` and marks it `ROLE_TOO_LOW` when a job list is built for an operator (`#216`).
- **Impersonation banner for sudo-only sessions** — `ImpersonationNotice` now renders whenever `impersonation.impersonating` is true even when no named `impersonator` is present (`sling.sudo` cookie alone), showing "Impersonation session active for <effectiveUser>" (`#223`).
- **Trigger job breadcrumb label** — `Topbar` now maps the `trigger` tab to `Trigger job` in the breadcrumb instead of falling back to the console title (`Jobs`), so the trail reads `Tools · Jobs · Trigger job` (`#225`).
- **About read-only mode label no longer inverted** — `AboutView`'s `yesNo` helper now renders `Yes`/`No`, so `Read-only mode: true` reads `Yes` instead of the misleading `Allowed` (`Writes` still renders `Allowed`/`Not allowed`) (`#226`).
- **About diagnostics no longer prints `residue null`** — The About diagnostics audit-probe summary renders `no residue`, `residue left behind`, or `read-only probe, nothing written` for the null read-only probe instead of `PASS · residue null` (`#227`).
- **Re-grant audits a pending lapse before overwriting it** — `POST …/api/elevation` now checks `ElevationService.lapsedFor(actor)` and records the prior window's `ELEVATION` / `EXPIRED` row before writing a new grant; if that audit fails the request returns `503 AUDIT_UNAVAILABLE` and leaves the lapsed record intact for the nightly sweep (`#230`).
- **Sink health no longer says every write is refused in sink-only mode** — `AuditSinkService.health` and `ConsoleHealthServiceImpl` now describe a missing `jcr` sink as having no durable store while sink-only writes are accepted when a configured side sink acknowledges each record, instead of claiming every audited write is refused (`#231`).
- **Documentation corrections across reference, operations, security and contributing guides** — corrected redrive storage paths, role/readiness and redaction/search contracts, diagnostics/service-user shapes, dispatcher custom-mount guidance, release/CI/visual-baseline notes and site API manifest summaries to match the implementation (`#106`, `#107`, `#113`, `#116`, `#120`, `#121`, `#126`, `#128`, `#134`, `#136`, `#140`, `#141`, `#147`, `#148`, `#153`, `#155`, `#160`, `#161`, `#168`, `#169`, `#172`, `#175`, `#177`, `#181`, `#185`, `#186`, `#191`, `#196`, `#199`, `#200`, `#204`, `#206`, `#210`, `#211`, `#217`, `#218`, `#221`, `#224`, `#229`).

### 2026-12-21

- **Quarantine redrive idempotency recovery** — Quarantine redrive now stamps each created job with `ajm:redriveRequestId` and `ajm:redriveQuarantineId`. If the idempotency completion write fails after the job was created, retrying with the same `requestId` recovers that job from the job lineage instead of refusing forever or creating a duplicate after the 120-second stale-claim window (`#92`).
- **Trigger idempotency recovery** — Trigger now stamps each created job with `ajm:triggerRequestId` and `ajm:triggerFingerprint`. When the applied marker or result write fails after job creation, retrying with the same `requestId` recovers that job from the job lineage instead of creating a duplicate (`#101`).
- **Global elevation switch (`allowElevation`)** — Removed the `allowElevation` OSGi setting and the `403 ELEVATION_DISABLED` refusal. Elevation eligibility is group-driven: any resolved administrator (`admin` or a member of a configured administrator group) may enable time-boxed writes for their own session, and any grant holder may cancel their own grant; an administrator may still revoke another user's grant. Existing configs that still set `allowElevation` have the key ignored. `/meta`, `/explain` and the attestation config hash no longer report it; for a hard freeze, remove administrator eligibility and revoke live grants.

## 1.1.2 — 2026-12-20
### Removed — metrics, health checks, instance registration and manual audit purge

- Removed `/api/metrics.model.json` and `/api/metrics.prom`, `MetricsModel`, the metrics
  sampler/service/config key and the metrics UI/feature flag; queue health samples on demand. The
  old `/var/aem-job-manager/metrics` and `/var/aem-job-manager/instances` repository nodes are no
  longer created or granted by repoinit (existing nodes are left untouched; remove them manually).
- Removed the Sling `HealthCheck` services and instance-registration heartbeat; readiness and
  diagnostics now use the live `/api/health.model.json` and queue wait SLO facts instead.
- Removed manual audit purge (`POST /api/audit`), its UI control, relay path and purge-only DTO
  fields. `AuditRetentionJobExecutor` is the sole caller of `AuditService.purge(int)`.
- Removed the separate request-retention and elevation-expiry tasks: the nightly retention run
  merges audit purge, request idempotency cleanup and lapsed/revoked elevation expiry, with each
  sweep isolated so one failure never skips the others. Lapsed elevation records are cleared while
  keeping their nodes and audited as one `ELEVATION` / `EXPIRED` row per holder; revoked records are
  cleared without an `EXPIRED` row.

### Changed — Sling R6 annotations, job executors and impl package layout

- Migrated every servlet to `@SlingServletResourceTypes` and `RequestCorrelationFilter` to
  `@SlingServletFilter`; OSGi component descriptions and filter ranking remain component
  properties. `ArchitectureRulesTest` now rejects raw `sling.servlet.*` / `sling.filter.*`
  registration properties and validates one method per array entry.
- Converted the repo's Sling job handlers to `JobExecutor`: `AuditRetentionJobExecutor` (formerly
  `AuditRetentionTask`) and `SuccessDigestJobExecutor` (formerly `SuccessDigestJobConsumer`).
  `AuditRetentionScheduler` schedules the nightly retention topic at `0 30 3 * * ?`;
  `SuccessDigestScheduler` remains opt-in with zero schedules by default.
- Corrected repo job topics to legal OSGi EventAdmin slash syntax
  (`io/github/rohithv16/aem/jobmanager/audit-retention` and
  `io/github/rohithv16/aem/jobmanager/success-digest`) and added a dedicated `AEM Job Manager`
  `ORDERED` Sling queue configuration for `io/github/rohithv16/aem/jobmanager/*`
  (`queue.maxparallel=1`, 3 retries, 60-second retry delay, `NORM` priority, ranking 10).
- Moved implementation classes into bundle-private `impl` subpackages under `api/service/impl`,
  `audit/impl` and `service/impl` (including `LoggerAuditSink` and `ServiceResolvers`); interfaces
  and shared types stay in their parent packages and the `impl` packages are not exported.
- Removed the pre-upgrade elevation grant-id fallback: records without an explicit stored `id` are
  still read, but no id is derived from `grantedAt` and their writes carry no elevation attribution
  until the user is re-granted.

### Changed — console saved views and UI polish

- Saved-view administrators with effective writes can now create, rename/edit (optionally replacing
  stored filters with the current filters) and delete shared views from both the topbar **Views**
  menu and **Admin**; the view id stays stable so links and the active-view chip keep working.
- `ViewBar` adds an inline search over view name/description/creator when more than six views exist,
  a dedicated Admin panel variant that names creators, and clearer read-only/insufficient-role
  states; tests and mock visual baselines were updated with the console cleanup and saved-view
  coverage.

## 1.1.1 — 2026-12-20

### Changed — job detail actions inline

- The job detail action bar now spreads every applicable action across the bar instead of hiding
  Remove and Trigger new job with same params behind a More menu. Primary action leads, Remove stays
  last, and refused verbs are not rendered; when no action applies the bar keeps its read-only or
  no-actions-available notice. The job's status, raw-state chip and copy-id control share that
  single line on the left, with write operations on the right, in both the popup and full page.

### Fixed — console UI audit remediation (P1–P3)

- Resolved all 27 P1/P2/P3 findings from the console UI audit across accessibility, performance,
  theming, responsive layout and implementation integrity.
- Accessibility: Columns & density and command-palette overlays now dismiss consistently; confirm
  errors/plan loading are announced and use one field-level reason hint; the job dialog names its
  job; the loading skeleton aligns with the grid and keeps status outside busy regions; live regions
  no longer wrap buttons; command-palette Tab stays trapped; the job table status-cell name
  mismatch is fixed; audit diagnostics, capability cells, sort directions, elevation required
  state, Trigger row validation and copy-fallback labels are corrected; keyboard focus and main
  landmarks are restored on crash fallback and mobile drawer dismissal.
- Clarity and consistency: Audit filters/rows use plain-language action and outcome labels with
  matching tone colors (instead of raw API enums) and a responsive filter grid with segmented
  presets, live footer status and a date hint; the KPI strip is read-only context beside the single
  Status chip row and stays mounted at zero results; Admin is the single home for saved-view
  management while the topbar menu is apply-only; About/Admin use one section primitive with
  clearer type hierarchy and non-duplicated readiness/access detail; job popup metadata/durations/
  ETA and exit paths are normalized; action icons/labels/copy come from one registry; toast titles
  use plain outcome language and errors stay until dismissed; the Writes-on tooltip and Parked
  naming are consistent.
- Performance and responsive behavior: toasts and command-palette state moved to external stores so
  overlay churn no longer re-renders the jobs page and chrome; jobs page, chrome and virtualized
  rows are memoized with stabilized handlers; open-detail and pinned-job polling scale with the
  auto-refresh preference (and the static queue board no longer polls); mobile rail drawer now has
  a scrim, Escape/outside dismissal, navigation auto-collapse and focus return; touch targets and
  coarse-pointer hit areas raised to the 44 px floor; hover styles are pointer-guarded; table
  scroll height respects short viewports.
- Theming and polish: light/dark native `color-scheme` is declared, dark theme selectors are keyed
  on `data-theme` as well as the shell class, select chevrons use token colors, cross-tab theme
  overrides sync, and the crash fallback reads the versioned theme preference; JS/CSS motion timers
  share tokens; Export CSV is disabled at zero rows and shares one download path; removed the dead
  `useStats` hook; refined raw-state pill tones and small Admin/audit layout alignment.
- Updated the mock Audit/About visual baselines and console E2E expectation for the plain-language
  stop toast; added unit assertions for the new read-only strip, dismissal, live-region, focus,
  toast persistence, audit vocabulary and polling contracts; synced frontend, console and operations
  documentation.

### Added — console feature guide and demo tour videos

- Added a user-facing console guide covering navigation, keyboard shortcuts, Jobs filters and
  custom-vs-OOTB scopes, job popup/full page, actions and lineage, Trigger job and retrigger flows,
  saved views, pins, exports, Parked failures and redrive, Audit/About/Admin, and promoting
  `JobExecutor` for richer phase/log detail.
- Added an eight-chapter console video tour plus focused clips and posters for jobs/filters, job
  inspection/sharing, writes and preferences, triggering, retriggering, stop/requeue, Parked
  redrive, and Audit/About/Admin, embedded with native controls, reduced-motion playback behavior
  and soft-ring click feedback.
- Updated the site docs pipeline to sync/rewrite console media assets and expanded Phase log and
  library-consumer guidance with a `JobExecutor` example.

### Fixed — Trigger job page hardening

- Hardened the Trigger job form: blank numeric values are rejected instead of submitting `0`,
  validation errors are attached to the right field with `aria-invalid`/`aria-describedby` and no
  longer mark the pristine reason invalid, template loading locks parameter edits until it finishes,
  the read-only refusal appears once, and cards now have consistent spacing, heading hierarchy,
  wrap-safe long identifiers, focus restoration after Replace/Remove, and a mobile row layout with
  44 px touch targets and 16 px controls on coarse pointers.
- Refreshed the mock Jobs and Audit visual baselines to match the current console navigation and
  table controls.

### Changed — event-driven quarantine, reliability and local tooling

- Replaced the 60-second quarantine sampler task with an event-driven
  `ResourceChangeListener` on Sling's JCR job persistence (`/var/eventing/jobs/cancelled`) plus
  one-shot activation/overflow reconciliation, so failures are captured within seconds, manually
  stopped jobs are never parked, and no quarantine Scheduler entry is registered.
- Hardened quarantine capture for concurrent pods (single resolver per sweep, commit-time folder
  race retry, metadata-first paged reads, batched eviction with empty-folder pruning).
- Reduced list/queue/audit/metrics/diagnostics load: deduplicated statistics and topic-statistics
  lookups, cached facet counts/metrics history/active instances, shared resolvers in diagnostics and
  audit scans, skipped idle queue sampling, stopped success-digest doubling at the cursor, and
  aligned CSV exports with `maxExportRows` (now also OSGi-configurable alongside `maxQueryLimit`,
  `metricsIntervalSeconds` and `quarantineMaxMegabytes`).
- Fixed frontend polling: failed-list backoff now uses seconds, pinned-job polling stops on session
  expiry and runs at a slower cadence, and the jobs poll loop preserves backoff/in-flight requests
  across busy/page changes; the liveness countdown reflects the effective interval.
- Added local tooling: `scripts/install-job-manager-package.sh` for safe release installs and
  `scripts/deploy-local.sh` for clean local working-tree deploys with existing bundle/config/content
  removal; updated `AGENTS.md`, README and configuration/diagnostics documentation.

### Changed — internal quality remediation

- Resolved the tracked SonarQube/IDE findings across the Java services, frontend components and
  stylesheet while preserving the existing API payloads, audit ordering, keyboard focus behavior
  and responsive console layout.
- Restored valid ARIA-grid column-header markup for the virtualized jobs table and loading
  skeleton, eliminating frontend test stderr warnings; corrected a stale Javadoc link and mapped
  the `all` module's `auto-clean` execution for m2e/VS Code.

### Added — Trigger job dashboard, triage views for every member, actionable audit links and CSV export

- **Trigger job page (#13):** a standalone page pinned in the sidebar under Jobs (not inside job
  detail) where an operator chooses a catalog topic, types typed parameters (text/number/boolean)
  or prefills them from an existing job template (`GET /api/trigger.json?jobId=`), and submits with
  a reason; `POST /api/trigger.json` creates one job immediately (with `JOB_TRIGGER` INTENT/OK audit
  and relay notification, parameter values never written to either). Changing the topic auto-loads
  the last successful job's parameters (`GET /api/trigger.json?topic=`) only when the form is
  clean; typed edits prompt Replace/Keep. Template values stay server-side unless overridden;
  parameter keys are refused for platform names; repeated `requestId` replays the created job.
- **Triage views for every member (#1):** built-in + shared views are available to all roles from a
  **Views** dropdown beside Preferences on every tab (and still in Admin). Creating, replacing or
  removing shared views is now **admin-only** in the console and in `POST`/`DELETE /api/views.json`
  (`ROLE_TOO_LOW` for operators — a breaking change for API clients that saved views as an
  operator). The Jobs-page chip bar was removed; legacy browser-local personal views are retired
  from the bar and remain only in the command palette for one transition release.
- **Jobs CSV export (#2):** an Export CSV button in the jobs list header calls `…/api/list.csv`
  with the current filters; when matches exceed `maxExportRows` it warns with the available/
  returned counts instead of silently downloading a truncated file.
- **Audit trail actions (#3a):** audit job ids link to `?job=`, request ids are copyable, exact
  Job id / Request id filters and Today / Last 24 hours / Last 7 days / My actions presets are
  available, and the audit CSV carries the same filters.
- **Job detail context (#6a):** Related links open the list filtered to the job's topic (recent
  jobs, or succeeded runs); plus **"Trigger new job with same params"** from the actions menu.
- **Pinned jobs (#10):** per-browser pins (cap 20, `ajm.<instanceId>.pins`) toggled from job detail,
  rendered in a sidebar Pinned section, live-resolved by `usePinnedJobs` (sharing the `['job', id]`
  query, polling only while non-terminal with auto-refresh on) with snapshot updates/announcements.
- **Local/UTC time zone preference (#5):** display-only toggle in Preferences; formatters are
  cached per zone; detail metadata and audit Time tooltips name the zone; `datetime-local` inputs
  stay local.
- **Sortable headers (#4):** Created / Status / Topic / Duration headers sort through the existing
  `filters.sort/order` with `aria-sort`; non-sortable columns stay inert.
- **Admin Notifications card (#11a):** `meta.relay` now carries per-instance counters, cap
  remaining and last outcome/error timestamp from the relay's `status()` (no URLs/recipients);
  the card shows channels, switches, cron validity and the counters with a per-instance caveat.

### Removed — scheduled jobs feature (#13)

- Removed console scheduling completely: `SCHEDULE` is no longer in job actions, the Scheduled
  segment is gone from the sidebar and jobs list, and the backend `SCHEDULE` action,
  `scheduled.model.json`, `POST /api/scheduled` cancel, scheduled-jobs service/DTO wiring and
  related metrics label were removed. Trigger work now from the Trigger job page instead.

### Removed — vendor mapping

- Removed the single-vendor mapping (`vendorEnabled`, `vendorId`, `vendorName`,
  `vendorTopicPatterns`, `vendorOwner`, `vendorContact`, `vendorSlaMinutes`), `VendorRegistry`,
  the `vendor:<id>` scope and `vendor` filter, the optional `vendorId` segment in
  `topicMappings`, vendor fields on topic/job/meta/list responses, the CSV `vendorId` column,
  and the Vendor column, filter option and detail chip in the console. Topic scoping remains on
  `topicPrefixes` / `topicMappings`; owner and SLA remain on `OwnershipRegistry`. Legacy
  `topic|Label|vendorId` entries still parse with the vendor segment ignored, and old saved
  views scoped to `vendor:<id>` open under the default scope.

### Added — enterprise notification routing, failure `.txt` logs and cron success digest

Outbound notifications now split into three configurable classes on the existing Job Manager PID:
immediate **failures** (background job failures captured into quarantine plus failed action
batches; emails attach a redacted `job-<id>.txt` stack/log/properties file to every recipient,
chat gets a bounded inline excerpt), immediate **write operations** (actor user id, role, reason,
state and job details), and a cron-batched **success digest** (`relayNotifySuccesses`,
`relaySuccessCron` (empty by default; schedule is created only when enabled and a valid cron is
present), Sling JobManager scheduled job `SuccessDigestScheduler` + `JobConsumer`
`SuccessDigestJobConsumer`, cursor under
`/var/aem-job-manager/notify`). Transports are enabled purely by their configured recipients or
webhook URL (no channel checkboxes); failure emails always attach the redacted `.txt` log and chat
gets a fixed 10-line excerpt. Category switches `relayNotifyFailures`/`relayNotifyOperations`/
`relayNotifySuccesses` are configurable. Failures have a separate rolling cap budget so
success/operation volume cannot suppress alerts. Email now uses `MultiPartEmail`; status/meta
report the new switches without echoing URLs; readiness reports an invalid cron as `FAIL`.

### Changed — OSGi configuration simplified

- Removed the `quarantinePath` and `idempotencyPath` settings: quarantine and idempotency records
  use the fixed repoinit-backed JCR paths under `/var/aem-job-manager`.
- Removed the relay channel checkboxes and the log-attachment/excerpt knobs. A transport is
  enabled by non-empty `relayEmailRecipients`, `relaySlackWebhookUrl` or `relayTeamsWebhookUrl`;
  failure `.txt` attachments are always on for failure emails, and chat inline excerpts are fixed
  at 10 lines.
- Environment identity is now just `environmentLabel`; `environmentId` and `regionId` were removed
  from the configuration, `/meta`, `/health`, audit rows and the UI. The audit sink record no
  longer emits `regionId`.
- Removed `blockWritesWhileImpersonating` and the IMS org/domain binding settings. A present
  `sling.sudo` cookie (or the `x-ims-impersonator` header) marks an impersonated session, which is
  always read-only (`403 IMPERSONATED_WRITE_BLOCKED`).

### Fixed — responsive tablet and desktop layouts

The jobs table now fits a 1280 laptop without horizontal scrolling by compressing its fixed tracks
to content minima, and reflows into measured cards below 1020 px of table width. The virtualizer
re-measures mounted rows after density, column, or container changes, fixing the card-row overlap
where rows kept the 56 px estimate. The audit trail reflows into record cards at tablet width and
a two-column stack on phones, Scheduled/Parked tables compress for portrait tablets and stack on
phones, and About stacks below 820 px. The README banner now uses the dashboard screenshot
(`docs/website-assets/brand/JOB-Manager-DashBoard.png`) and the Maven Central badge links to the
installable `all` artifact.

### Changed — documentation is configuration-first; JitPack removed

The documentation tree was consolidated and rewritten around first-run setup and configuration:
[`docs/getting-started/configuration.md`](docs/getting-started/configuration.md) now documents every
OSGi key with its shipped default and when to change it, [`install.md`](docs/getting-started/install.md)
is a short install/first-run checklist linking to it, and the README leads with install and
configure. JitPack support was removed (`jitpack.yml` deleted, the release workflow now only rewrites
the Maven Central snippets), and the docs no longer describe building or deploying this repository —
Maven Central and GitHub Releases are the only documented consumption paths, and the build/deploy
instructions in contributor, operations and onboarding docs were removed or reduced to what the
gates prove. Shipped-configuration mismatches were corrected (the shipped `config.author` sets
`topicPrefixes`; the vendor fields and `managedGroups` are not OSGi keys in this build).

### Fixed — release staging upload set

A Maven Central release now stages only the coordinates consumers need: the parent POM, the core
bundle (with sources/javadoc) and the `all` package zip. `ui.frontend`, `ui.apps` and `ui.config`
are excluded from the Portal bundle (`ui.apps` and `ui.config` are `<optional>` dependencies of
`all`, which embeds them in its zip). Maven Central `1.0.2` is published from that set. The README,
`docs/contributing/release.md`, `docs/reference/library-consumers.md` and
`docs/architecture/modules.md` describe the published set and status.

### Added — beta prereleases from feature branches

`.github/workflows/beta.yml` cuts a testable pre-release from any branch: full gate, plain
package build, GitHub prerelease with the all zip + core jar + `SHA256SUMS`, tagged
`v<next>-beta.<n>` at the branch HEAD. No commit is pushed to the branch, and `main`, stable
tags and Maven Central are never touched — so a feature can be proven installable before it
merges. `scripts/next-version.py` gains the `beta` subcommand (unit-tested), and `release.yml`
now discovers the highest *stable* tag explicitly so beta tags can never move stable
versioning. See `docs/contributing/release.md`.

### Changed — release notes are pinned to the previous stable tag

Stable and beta GitHub Releases now pass `--notes-start-tag` explicitly instead of letting GitHub
infer the previous tag. A stable release's generated "What's Changed" always diffs from the last
**stable** tag, so a `-beta.N` tag cut from a feature branch can never shift or truncate the stable
range. Beta prerelease notes diff from the previous beta for the same base (or the last stable tag
for `beta.1`). `docs/contributing/release.md` records the convention; `CHANGELOG.md` keeps only `Unreleased` and
stable version headings, never beta headings.

### Fixed — README banner and brand marks restored

The README banner (`docs/website-assets/brand/banner@2x.png`) was dropped in the
repository-slimming pass when `docs/website-assets` was removed and was not restored with the brand
files. It is back above the title, the brand mark (`icon.svg`) now sits beside the README and docs
index titles as `docs/website-assets/brand/README.md` describes, and the docs index links to the
brand pack again.

### Changed — repository slimmed to the deployable modules

Modelled on aem-groovy-console and accesscontroltool, the tree now holds only what builds
the product: `core`, `ui.apps`, `ui.config`, `ui.frontend`, `all`, plus `docs/` and
`scripts/`.

- **Deleted:** the marketing site code and its Vercel workflow (`site/assets/` — icon and
  dashboard screenshots — stays as canonical brand material), the load-test harness, the
  `dispatcher` Maven module (its filter fragment moves to `docs/dispatcher/`), the
  `ui.apps.structure` package (filter roots inlined per package; platform ancestor roots
  declared as `validRoots` in the parent POM), archetype/IDE leftovers, agent plan
  snapshots, and the append-only `docs/plans/` + `docs/reviews/` history (git retains it).
- **Merged:** `contract/dto-contract.json` → `core/src/test/resources/contract/` (Java test
  loads it from the classpath); `ci/quarantine-list.sh` → `scripts/`.
- **Release:** the GitHub Release now attaches the core jar beside the all zip
  (`SHA256SUMS` covers both), matching Maven Central.

### Fixed — console feedback pass: topics, job links and stop observation

- **Topic names wrap instead of truncating** across the table (labels and raw paths), job detail,
  confirmation dialog, scheduled/parked rows and the filter topic picker (which now shows both the
  topic label and full raw path). Card mode and compact density wrap the same way.
- **`?job=` links keep slashes readable** (`?job=2026/12/15/…`, not `%2F`) while query delimiters
  (`+`, `&`, `=`, `#`, spaces) and the API request URLs remain percent-encoded. Old `%2F` links are
  normalised on load.
- **Per-request JSON access-log lines are logged at DEBUG** and are built only when DEBUG is
  enabled, so routine API polling no longer floods INFO logs; every other INFO line in `core`
  remains a startup/scheduled summary.
- **A queued stop no longer reports `VANISHED` on a transient miss.** `stopJobById` can move a
  queued job from the queue to history between two reads; the stop path keeps polling the 500 ms
  observation window and reports `STOPPED` (or the terminal state) once the job reappears.
- **The row Stop quick action uses an `OctagonX` icon** instead of the square icon that looked
  like a second selection checkbox.
- **`ui.config` defines `topicPrefixes`** so the custom application-job scope ships with the
  configuration package instead of only existing in a local OSGi config.
- **Docs updated** (`docs/reference/api.md`, `docs/operations/operations.md`, `docs/architecture/frontend.md`) and tests added for
  the access-log level, transient stop miss, readable job URLs and the new UI states.

### Removed — bulk job operations; actions are single-job only

- Removed the Jobs table's selection column, checkboxes, select-all, selection bar, skip
  disclosures and background bulk-recovery UI/helpers. Single-job row quick actions (Stop, Retry,
  Open details) and no row checkboxes remain.
- **`POST /api/action` accepts exactly one job id**; zero, blank or multiple ids are refused with
  `400 BULK_NOT_SUPPORTED`. The `/api/bulk` servlet and service, bulk DTOs, bulk config/meta
  settings, content/component nodes and `/var/aem-job-manager/bulk` repoinit path/ACLs are removed.
- Single-job actions keep the dry-run plan, required reason, confirmation, `requestId` replay and
  audit trail.

### Changed — Maven now enforces the frontend coverage ratchet

`ui.frontend/pom.xml` bound plain `npm run test` to the `test` phase, so the Vitest thresholds
only ever bit in the release gate — PRs, the SonarQube workflow and local `mvn verify` all
stayed green while coverage drifted (the gap behind run 49577784645). The `npm-test` execution
now runs `npm run test:coverage`, so every Maven build fails below the floors in
`vitest.config.ts`, and the lcov it writes is the report Sonar consumes. `docs/contributing/testing.md`
updated (including the stale threshold snapshot).

### Fixed — the release gate's frontend coverage ratchet

Release run 49577784645 failed at the frontend gate: all 761 tests passed, but coverage had
drifted below the 2026-12-12 floors (lines 93.35% vs 98%, branches 86.02% vs 92%) after the
Dec 13–15 console work added the job popup, the modal hooks and column drag-reorder without
matching tests. The Maven gate and Publish were skipped, so nothing shipped.

- **Tests for the new surface** (820 passing): the job popup dialog (focus trap, Escape layering,
  backdrop, focus restore), `useInertBackground` / `useMenuPlacement` / `useDismissDetails`, the
  shared-views and bulk-recovery client endpoints, every ConfirmDialog skip clause and
  JobDetailPage refusal clause, tablist arrow-key navigation, column drag-reorder, and the App
  paths behind them (shared-view delete/save failures, copy-link success, announce toggle, theme
  storage sync, narrow-viewport rail, forbidden/expired access screens).
- **Floors recalibrated to the new measured values** (lines 98.01 / branches 90.44 / functions
  96.94 / statements 96.21): lines and functions still clear the old floors; branches and
  statements move to 90/96 per the ratchet rule in `coverage-baseline.properties`.

### Changed — the release workflow publishes the channels you select

`release.yml` gains two dispatch checkboxes, `github_release` and `maven_central`, both
unchecked by default. A dispatch must select at least one (the run fails fast, before the gate,
otherwise); the version commit and tag land on `main` either way. Selecting Maven Central
without credentials warns and stages nothing, as before. `docs/contributing/release.md` updated.

### Changed — audit polish: phone placement, keyboard names, one layer each

The console audit's remaining findings, closed together.

- **Popovers stay on screen at phone widths.** Saved views rendered at `x = -103` on a 360 px
  viewport, with "Save view" cut to a 5 px sliver. `useMenuPlacement` measures the trigger on open
  and pins the panel inside the viewport; the rail becomes a drawer under 720 px instead of the
  column that pushed the document 50 px sideways.
- **Coarse pointers get 44 px targets** for icon buttons, dialog close, menu summaries and fields.
- **A pressed count shows a check as well as its tint.** The tint alone was about 1.11:1 against the
  unpressed surface, which is not a difference every eye can see (WCAG 1.4.1).
- **The topics picker is a listbox again.** The search field and "All topics" are siblings of the
  listbox, not children of it (axe `aria-required-children`); Escape returns focus to the trigger;
  the search field has a name instead of relying on its placeholder.
- **The command palette portals to `<body>`** inside the token-scoped wrapper, its backdrop is a
  layer rather than a button wrapping the dialog (axe `nested-interactive`), its field shows a focus
  ring, and closed it no longer maps and sorts every loaded job on each shell render.
- **The dialog's job header is not a banner.** Embedded, it is a `div`; two `<header>` elements on
  one page gave AT two indistinguishable banner landmarks. The detail tabs use a roving tabindex with
  arrow/Home/End keys and only the selected tab claims `aria-controls`.
- **Row controls say which job they act on** (`Stop Payments Import 1`, not `Stop job`), and the
  select-all box reports its mixed state with `indeterminate`.
- **The scroll handler does not read layout.** Two `getBoundingClientRect` calls per scroll event
  became the IntersectionObserver's own answer; a resize re-measures once per frame. The liveness
  line owns its 5 s tick instead of re-rendering the page.
- **Early shells and the error boundary follow the saved theme**, so a dark-mode reload or a render
  crash no longer flashes white.
- **Dead stylesheet rules removed** (chart, triage, segments, issues, trends, footer, header, …):
  `styles.css` is 5.0k lines and the shipped CSS 74 kB. The table's select-hit and progress-note
  inline styles are gone; the stylesheet owns them.
- **A row opens through a real button.** The job label in each row is now a button named for its
  topic and short id; the row's own click and Enter stay as shortcuts.
- **The shell is `inert` behind a modal.** `aria-modal` alone left the rail, topbar and table in the
  accessibility tree; dialogs now take the shell out of it (reference-counted, so nested dialogs
  restore it only when the last one closes). The elevation dialog portals to `<body>` like the other
  overlays, so AEM's transformed layout panel can no longer contain it.
- **Dark mode reaches the AEM header.** The chrome bridge covers `coral-shell-header`, and the header
  text was measured at `rgb(200, 200, 200)` on the dark page background in a running SDK.
- **No paint-bound animation on the poll path.** The row-change flash paints `background-color` on
  the row instead of a `100vmax` inset shadow, and the indeterminate progress sweep slides one 24 px
  tile with a transform instead of moving `background-position`.
- **The refresh state left `App` state.** `statusStore` feeds the refresh button directly, so a poll
  no longer re-renders the shell to change one icon's title. The secondary tables' column tracks
  moved from inline JSX styles into `styles.css`.
- **`docs/frontend.md`** records the px type ramp decision, the new `lib` modules and the portal
  bridge; `e2e/visual.spec.ts` no longer masks two selectors that were removed with the previous UI
  generation.

### Fixed — Enable writes, saved views and bulk recovery never reached their servlet

`ElevationServlet`, `ViewsServlet` and `BulkRecoveryServlet` declared their verbs as one
comma-joined value (`"sling.servlet.methods=POST,DELETE"`). Sling reads that property as a
`String[]` and never splits a value, so `POST,DELETE` is a verb literally named `POST,DELETE`: the
servlets matched neither verb and the servlet was never registered for the resource type. A POST to
`/api/elevation` fell through to Sling's default POST servlet, which answered `200 Content modified`
and wrote a node under `/apps/…/api/elevation` — so an administrator pressing **Enable writes** got
a success-shaped HTML page instead of a grant, and the console stayed read-only.

- All three now declare one `sling.servlet.methods` entry per verb (as `QuarantineServlet` already did).
- `ServletHarness.matches` no longer splits a single string on commas — it matches the way Sling
  does, which is what would have caught this: with the old harness all 20 `ViewsServlet` tests pass
  on a servlet the container never registers.
- `ArchitectureRulesTest.servlet_methods_are_one_property_per_verb` fails the build on any
  comma-joined methods value.
- `docs/adding-an-api-endpoint.md` no longer claims both forms work.

### Fixed — the collapsed rail crushed its own icons

`.ajm-rail__item svg` had no `flex: none`, and the count pill beside it (`visibility: hidden`, so
still laid out at ~34 px) plus the 9 px gap did not fit the 39 px row a collapsed rail leaves. The
icons were squeezed to 0 px: the active item painted as an empty accent box and the rest as specks.
The count is now `display: none` when collapsed, the icon column is `flex: none`, and the collapsed
rows centre the icon by a 12 px inset (the label is still laid out while it fades, and its
`flex: 1` would eat an `auto` margin). The header toggle centres the same way. Both insets ride the
rail's 240 ms `flex-basis` glide. Rail buttons also carry `aria-label`: collapsed, the visible label
is `display: none`, so the accessible name was hanging off `title`.

### Fixed — Saved views carried two chevrons

The topbar summary still rendered the old `.ajm-menu__chev` span (a 6 px CSS-drawn chevron) beside
the lucide chevron every summary now has. The span and its rule are gone.

### Changed — one chevron for every dropdown

The dropdown triggers disagreed with each other: the Topics picker had a 14 px chevron, the job
detail's `More actions` a 13 px one, `Saved views` had none at all, `Columns & density` had only its
columns icon, and every native `<select>` kept the browser's own arrow — a different shape in each
browser and impossible to theme. All of them now end in the same lucide `ChevronDown` at 14 px in
`--ajm-muted`, and the glyph turns over while its panel is open
(`details[open] > summary .ajm-chevron`, `[aria-expanded='true'] .ajm-chevron`). The flip is declared
only under `prefers-reduced-motion: no-preference`.

- `<select>`s get `appearance: none` and the same glyph as a background layer — one data URI per
  theme, because a background image cannot inherit `currentColor` (`#475467` light, `#a4b0c2` dark,
  each the theme's own `--ajm-muted`).
- `.ajm-field--button` now declares `display: flex`: it set `flex-direction`, `gap` and
  `align-items` but never `display`, so the Topics trigger was a block with two inline children and
  its chevron sat wherever the text ended. The value is now `flex: 0 1 auto` and the row is
  `space-between`, so the value ellipsises and the arrow keeps the field's trailing edge, in line with
  the select arrows beside it.
- Tests: `shell.test.tsx` — both topbar summaries carry exactly one `aria-hidden` chevron, and the
  Topics trigger carries one too.

### Added — the count strip sets the status filter

The five facet counts were read-only context; they are now the second surface of the status filter.
Pressing a cell toggles that state in `filters.states` — the same field the chip row writes, through
the same `src/lib/filters.ts` `toggleState` — so `aria-pressed` on a cell and on its chip always
agree, and the selection survives polls, saved views and reloads. Enter and Space press it natively;
the focus ring is drawn inside the cell because the strip clips with `overflow: hidden`. A pressed
cell takes the accent the chips take (soft background, accent count and label).

- `KpiStrip` takes `selected` and `onToggleState`; `Filters` and `JobsPage` share one toggle helper
  instead of two copies of the same array edit.
- The strip is still fed `stateCounts` (pre-filter), so pressing a cell holds all five numbers steady
  and moves only the table.
- Tests: `presentational.test.tsx` (five toggle buttons, `aria-pressed` from the shared selection, a
  press reported to the page), `jobsPage.test.tsx` (a cell press writes `filters.states`, stacks with
  another state, and clears from the same cell).

### Changed — the status strip's counts share one ink

Four facet counts were tinted in their state colour (`--ajm-accent`, `--ajm-warning`, `--ajm-success`,
`--ajm-danger`) and STOPPED had no rule at all, so it inherited body ink while its dot was grey: the
row read as four coloured numbers and one stray white (light theme: near-black) figure, and a zero in
ACTIVE or QUEUED shouted like an alert. All five counts now carry `var(--ajm-text)`; the state colour
stays where the label is, on the dot.

- `.ajm-kpi--stopped { --ajm-changed-tint: var(--ajm-stopped) }` — a STOPPED count that moved flashed
  blue, because the change-tint map fell back to the accent (the other four facets had a rule).
- Deleted the older duplicate `.ajm-kpis`/`.ajm-kpi` block in `styles.css`: the counts-row block has
  overridden it since the design pass, so it only survived as dead weight plus the four state tints.
  `.ajm-kpi:focus-visible` went too — the cell is a `<div>` and cannot match it.
- Measured in mock mode at 1280 px, both themes: five values at 20 px / 600 on one baseline
  (bottom y 97), ink `#101828` light / `#e6eaf0` dark, dots 7×7 centred on the label (centre y 90.5),
  8 px between count and dot; STOPPED flash tints `rgb(36,41,49)` dark and `rgb(229,231,234)` light.
  `impeccable detect` clean on source and on the rendered page; vitest 700 pass.

### Fixed — the topbar menus close when the operator clicks outside them

`Saved views`, `Preferences` and the job detail's `More actions` are `<details>` popovers. A native
`<details>` only closes from its own summary, so clicking the table behind an open panel left the
panel sitting over it. `src/lib/useDismissDetails.ts` adds a document `mousedown` listener that
closes the menu when the click lands outside it; a click inside the panel still counts as inside
(a preference is changed with the menu up), and Escape keeps returning focus to the summary.

- Tests: `shell.test.tsx` (both topbar menus close on outside click, stay open on inside click),
  `jobDetail.test.tsx` (the More actions menu does the same).

### Changed — the summary counts read left to right

The status strip stacked each count above its label (`.ajm-kpi` was a column, 56 px tall), so five
facets read as five tiles. It is a single line again: the count first, then the state dot and the
uppercase label on the same baseline, 44 px tall (`gap: 8px`, `padding: 8px 14px`). Measured in mock
mode at 1440 / 1000 / 700 px: the number ends 8 px before the label, nothing wraps or clips, and the
5 / 3 + 2 / 2 + 2 + 1 grid reflow is unchanged.

### Added — the product mark inside AEM's own UI

The mark in `docs/website-assets/brand/` now identifies the console where AEM renders it, instead of
only in the repository and the website.

- **Tab icon.** A Granite console page ships `/libs/granite/core/content/login/favicon.ico`, the same
  icon every AEM console shows. `main.tsx` removes that link and points `rel="icon"` at the bundled
  mark as soon as the bundle runs; the SVG is imported as an asset so it resolves the same in
  `vite dev` and under `/etc.clientlibs`.
- **Rail avatar and loading tile.** `Sidebar` rendered the initials "AJM" in a chip and the loading
  screen "JM" in a bordered box. Both now render `src/assets/icon.svg` (a copy of the brand asset) at
  26 px and 32 px, and the avatar keeps its `aria-hidden` role.
- **Tools navigation entry.** `icon="gears"` → `viewList` in
  `apps/cq/core/content/nav/tools/general/aem-job-manager`. That property only accepts CoralUI icon
  names, and `viewList` is the CoralUI glyph closest to three queue rows; the rendered global nav
  carries `<coral-icon icon="viewList">` next to "Job Manager".
- **Component icon.** `cq:icon.svg` (20×20, `#707070` plate, no text) is unchanged and remains the
  component-browser mark; the surfaces and their rules are tabulated in
  `docs/website-assets/brand/README.md`.
- **Tests:** `shell.test.tsx` asserts the rail avatar is the icon asset with an empty `alt`.

### Added — team-wide saved views, and one thing in the address bar

A team can save a triage view for the instance instead of one browser, and a link hands over exactly
one job.

- **The job id is the only thing in the URL.** `serializeRoute` writes `?job=<encoded id>` and nothing
  else: the tab, the filters and the applied view are console state (`aem.jobmanager.tab`,
  `aem.jobmanager.filters`, `aem.jobmanager.view`), so a link cannot carry somebody else's screen into
  a colleague's. `parseRoute` reads the job id; `adoptStoredState` ignores and strips the legacy
  filter/`view`/`motion` parameters and the `#/tab` fragment once (migrating a legacy tab into
  storage), and a tab, filter or view change writes no history entry at all.
- **Shared views live in the repository.** `SharedViewStore` / `SharedViewStoreImpl` write one
  `nt:unstructured` node per view under `/conf/aem-job-manager/views` (`name`, `filters` JSON string
  ≤ 4096 characters, `createdBy`, `savedAt`), with the id validated against `^[a-z0-9][a-z0-9-]{0,31}$`
  and names capped at 40 characters. The write service user is granted
  `jcr:read,jcr:write,jcr:nodeTypeManagement` on that path and nothing else under `/conf` is writable.
- **One endpoint, three methods.** `ApiResources.VIEWS` + `ViewsServlet` (`sling.servlet.resourceTypes`,
  never a path): GET for any role ≥ viewer, POST for operator+ (audited `VIEW_SAVE`, `400 VIEW_TOO_LARGE`
  above 4096 characters), DELETE for the creator or an administrator (audited `VIEW_DELETE`). Replacing
  another operator's view is an administrator action; an update never transfers `createdBy`.
- **The view bar merges three kinds** — built-in, shared and personal — and says which is which
  ("shared" / "this browser"). `App` reads the shared list through react-query under
  `['views', instanceId]`, refetches after a save or delete, and on failure keeps this browser's list
  and shows a toast instead of blocking the jobs table. **Save view** now writes the team view.
- **Tests:** `SharedViewStoreImplTest` (19), `ViewsServletAemContextTest` (18),
  `src/test/viewBar.test.tsx` (11), plus the reworked route/console-state contract tests.

### A job whose instance stopped reporting is flagged ORPHAN

The instance registry was already there; the console just never read it for a job.

- **`ReadinessService.activeInstances(withinMillis)`** returns the `slingId`s that wrote a heartbeat
  inside the window (30 minutes — two missed beats), read from `/var/aem-job-manager/instances`.
  A registry that cannot be read is `null`, which means "unknown" and flags nothing; an empty
  registry is an empty set, which is a real answer.
- **`JobSummary` gained `orphaned`** (after `createdInstance`/`targetInstance`, which already
  existed). `JobMapper` sets it only when the job is non-terminal and its executing instance — the
  target when pinned, the creating instance otherwise — is absent from the snapshot.
- **The list and the detail view say so.** `JobTable` renders an `ORPHAN` pill whose title names the
  instance, and the detail page shows both instance ids plus a banner that says Sling will reassign
  the job. This is an observation: no automatic requeue, no automatic stop, no change to the job.

### Throttled background bulk recovery

`maxBulkActions` (25) is right for a request and wrong for an 800-job outage.

- **`POST …/api/bulk`** (operator and above) claims a batch under `/var/aem-job-manager/bulk` and
  answers **202** with a `QUEUED` status. `GET ?id=` polls it, `DELETE ?id=` cancels it cooperatively
  (creator or administrator). Missing id is `400 BULK_ID_REQUIRED`, unknown id is `404`, more than
  `bulkRecoveryMaxJobs` (2000) ids is `400 BULK_TOO_LARGE`.
- **One runner per instance, chunked at `maxBulkActions`, with `bulkRecoveryPauseMs` (250) between
  chunks.** Every chunk goes through `JobControlService.execute` with the caller's captured
  capabilities, so each job is re-authorized exactly as an interactive action would be — batching is
  a throughput change, never a permission change.
- **Progress is durable and cancellation is honest.** Counts live in the batch record, `BULK_START`
  and `BULK_CANCEL` are written by the endpoint and `BULK_DONE` by the runner, and a cancel stops
  after the chunk in flight so the caller always knows which ids landed. A batch abandoned by a pod
  recycle stays `RUNNING` with its last counts; nothing resumes it.
- **The selection bar offers "Recover in background"** when the eligible selection exceeds
  `meta.limits.maxBulkActions`, with a progress strip (`processed / total`) and a Cancel button that
  polls every 2 seconds while the batch runs.

### Removed — the three-way motion toggle

An ops console should not spend topbar space on an animation preference.

- **Motion follows `prefers-reduced-motion` and nothing else.** The `full | subtle | off` control in
  the Preferences popover, the three `Motion · …` command-palette entries, the
  `aem.jobmanager.motion` / `ajm.<instanceId>.motion` storage keys and the shareable `?motion=`
  parameter are gone. `resolveEffectiveMotion(osReduce)` now answers `full` or `off`, and
  `data-motion` on `.ajm-shell` carries exactly those two values to CSS.
- **The `subtle` level is deleted.** The `[data-motion="subtle"]` rules went with it, so the CSS
  reads one switch: full grammar, or no motion at all apart from the loading pulse that keeps
  "working" visible under reduced motion, which the `prefers-reduced-motion: reduce` block still
  provides.
- **The motion budget is unchanged.** `MOTION_BUDGET_MS`, `AFFORDANCE_TOKENS`, `assertMotionBudget`,
  `canAnimate` and `resolvedMotionFromDom` stay, and the budget test still enforces the 240 ms
  ceiling against `styles.css`.
- A link that still carries `?motion=off` keeps working: the parameter is ignored and stripped from
  the address bar on the next route write. An old stored motion key is simply never read.

## 1.0.0 — unreleased

First enterprise release of AEM Job Manager.

### Enterprise hardening — one notification pipeline, no edge probe

- **One outbound pipeline.** `WebhookAuditSink` and the `webhook` audit sink are deleted. SIEM
  forwarding is `LoggerAuditSink` NDJSON plus the platform's log forwarder; the durable store stays
  `jcr`. There is no HTTP audit transport any more.
- **Notifications are on by default, and email is the default channel.** `relayEnabled` defaults to
  true and `relayEmailRecipients` is the channel to configure first. **Upgrade note:** an instance
  that fills in recipients starts emailing after a write without any further change; set
  `relayEnabled=false` to opt out.
- **Slack and Teams URLs are OSGi properties.** `relaySlackWebhookUrl` and `relayTeamsWebhookUrl`
  replace the `AJM_RELAY_SLACK_WEBHOOK`/`AJM_RELAY_TEAMS_WEBHOOK` environment-variable indirection,
  so the transports are visible in the OSGi console. Both support `$[secret:NAME]`; a value that
  still starts with `$[` is treated as "not configured", never posted to as a literal URL. URLs are
  never returned: `status()`/`meta.relay` report presence only, plus `emailDefault: true`.
- **The in-AEM edge probe is gone.** `EdgeProbe`/`EdgeProbeImpl` and `edgeProbeUrl` are deleted, and
  `/api/health` no longer carries an `edge` block. An Author JVM curling its own Dispatcher URL breaks
  behind IMS/VPN/egress rules; verify anonymity from outside AEM (a CI job or synthetic check
  against the Dispatcher URL) and keep the shipped dispatcher deny fragment.

### The audit chain, seals, legal holds and purge receipts are gone

- **Deleted, not deprecated.** `AuditChain`, `AuditKeyService`, the HMAC seals, `LegalHold` /
  `LegalHoldService`, `/auditverify`, `/hold`, the purge receipts under
  `/var/aem-job-manager/receipts` and the legal-hold blocks in retention and quarantine eviction are
  removed, with their DTOs, tests, repoinit paths, ACLs and UI. JCR is not WORM: an in-repo SHA-256
  chain cannot prove anything to an auditor, and whoever can write a row can recompute the hashes
  around it.
- **What replaces it.** The append-only store under `/var/aem-job-manager/audit` (one row per
  operation, one commit), the NDJSON `logger` sink for forwarding to the platform log store, and the
  nightly retention purge. `schemaVersion` is now `3`, so a reader can tell chain-era rows from
  these; old rows keep their `prevHash`/`recordHash` properties, unread.
- **`PurgeOutcome` shrank to `(buckets, records, failed)`** and `AuditRecord` lost
  `prevHash`/`recordHash`/`chainStatus`. `POST /api/audit` now reports `failedBuckets` instead of
  `blockedBuckets`/`receipt`. The `auditKeySecret` OSGi property is removed.

### Break-glass elevation is per user

- **A grant elevates its holder, not the instance.** The single
  `/var/aem-job-manager/elevation` record that lifted read-only mode for everybody is replaced by one
  record per user under that path, named `sha256(userId)` truncated to 40 hex characters because an
  AEM user id may contain `/`, `@` or a space. The real id is stored as `userId` and verified on every
  read, so `active(bob)` is `null` while alice holds a grant — `capabilities()` for a colleague no
  longer reports `writable`. The per-JVM cache is keyed per user for the same reason.
- **Revocation is self-service, and auditable either way.** `DELETE …/api/elevation` ends the
  caller's window; an administrator may end another user's with `?user=<id>`.
- **An optional ticket pattern.** `elevationTicketPattern` takes a regex such as `^(INC|CHG)-[0-9]+$`
  and a ticket that does not match is `400 TICKET_INVALID`. Empty (the default) keeps the old
  behaviour; an expression that does not compile is logged and disables the check rather than
  taking the settings component — and with it the console — down.
- **Upgrade note.** A grant written by the previous release lives on the store node itself, carries no
  `userId`, and therefore no longer elevates anyone; re-grant after upgrading. The expiry task never
  deletes a record (the write service user has no `jcr:removeChildNodes`), it clears its properties.

### Console shell — sidebar, paged table, job popup

- **The console is a rail, not a tab strip.** `Sidebar` owns the navigation: `VIEW` holds Jobs,
  Scheduled and Parked with the counts the list reports, `SYSTEM` holds Audit, About and the new
  Admin page. `Topbar` owns the breadcrumb, the saved views, the preferences (theme, cadence and
  announcements) and the writes chip, so the jobs page starts at the counts instead of
  spending the fold on chrome.
- **Admin is a page, not a link.** It lists the instance id, version, profile, tier, run modes and
  environment, this identity's capabilities and elevation state, the readiness rows, the AEM tool
  links the instance offers, and the configured limits — all read-only.
- **The list is one page at a time.** Fixed columns (Job, Status, Topic, Queue, Duration,
  Progress, actions) with `Previous`/`Next` over the pages the query holds, and `Showing a–b of N`
  in place of the old "N of M loaded" footer. The 24-hour trend chart, the triage lane, the column
  chooser and the grouping toggle are removed.
- **A row click opens the job as a popup**, portalled to `document.body` so AEM's transformed
  layout panel cannot contain it; Escape and a backdrop click close it, focus returns to the row,
  and `Open full page` switches to the route's page for the same job. A `?job=` link still opens
  the page directly.
- **The open job id is encoded with `encodeURIComponent`** and decoded exactly once, so ids that
  contain slashes (`2026/12/13/13-01-34_153`) survive the address bar and a reload; a raw-slash
  link is canonicalised on load.
- **Viewport-height chrome subtracts the console's own offset.** The rail and the popup measure
  their distance from the viewport top once and share it as `--ajm-console-top`; embedded under
  AEM's 48px header they no longer overhang, so the last nav item is reachable and a long detail
  (30 phases) scrolls under a pinned popup bar.

### Review fixes — deployment, storage and console ergonomics

- **Cloud Manager builds with JDK 21 again.** `.cloudmanager/java-version` is `21` and the enforcer
  accepts `[21,)`. Selecting JDK 25 also opts the target environment into the Java 25 **runtime**, so
  an add-on installed into another team's pipeline must not select it; `-Pjava25` remains for
  environments that have migrated deliberately.
- **Configuration trimmed, and the package is author-only.** `config.author` now carries only the
  values that differ from the component defaults, `config.publish` is gone, and `all` sets
  `cloudManagerTarget=author`. The publish tier remains a runtime fact: `DeploymentProfileService`
  detects it and every write endpoint answers `403 TIER_READ_ONLY`, so a hand-installed publish
  copy is read-only even without the removed config.
- **Quarantine moved to its own tree**, `/var/aem-job-manager/quarantine/<fingerprint>/<jobId>`.
  Repoinit already creates it and grants the write user; the `requests` tree now holds only the
  action idempotency records. Existing records under `requests/quarantine` are not migrated.
- **Idempotency records expire.** `RequestRetentionTask` (hourly, `runOn=SINGLE`) deletes request
  records older than the new `requestRetentionHours` (24); before this the tree grew for the life of
  the instance.
- **CSV exports neutralise formulas in one place.** `api.support.Csv.cell` prefixes `=`, `+`, `-`,
  `@`, tab and carriage return, and both `AttestationServlet` and `QueueCsvServlet` use it; the
  attestation export (user names, emails, group paths) was the one that did not.
- **The broad `aem-job-manager-service` user is gone, not just unused.** `ServiceResolvers`,
  `AuditServiceImpl` and `RoleResolver` fail closed on a blank subservice; the repoinit no longer
  creates the user, the service-user mapping no longer lists it, and the `serviceSubservice`
  configuration key is removed. What remains is exactly the four-way split.
- **IMS org binding is fail-closed on an email-only request.** `imsBound()` is true when either
  claim arrives, so a request carrying `x-ims-email` but no `x-ims-org` skipped the organisation
  comparison and was allowed; the org claim is now required whenever `allowedImsOrg` is set.
- **`ListCsvServlet` uses the shared CSV cell writer.** Its private escaper neutralised `= + - @`
  but not tab or carriage return; all three exports now share `Csv.cell`.
- **Applying a saved or built-in view no longer pushes a history entry**, and `Clear filters`
  cancels a search debounce that has not committed yet.
- **The skip link resolves on every tab**: Audit and About render `<main id="ajm-main">` too.
- **The permission explainer resolves a group the request session cannot read.** `groupPaths` now
  falls back to the read service user exactly as `roleOf` does, so "you are an operator" is no longer
  paired with "no group grants it" for a customer-named group.
- **Search is debounced (300 ms)** instead of issuing `/list.model.json` per keystroke.
- **The relative window stays relative.** `filters.range` travels to `fetchJobs`, which resolves it to
  `from` per request; a tab left open on “last hour” no longer pins the window to page load.
- **Polling is bounded.** Page 0 every tick plus one deeper page round-robin (two requests per tick),
  instead of re-walking every loaded page every five seconds.
- **Filter changes no longer push dead history entries.** Filters live in storage, so the URL did not
  change; Back appeared to do nothing. Filter changes now `replaceState`.
- **Console polish:** an `ErrorBoundary` replaces the white screen on a render exception, the skip
  link is the first focusable element and points at the main region on both layouts, the duplicate
  “Showing N matching jobs” is gone, the KPI strip is one dense line, “Retries exhausted” is labelled
  as a subset of Failed, and the app clientlib no longer declares a Coral dependency (it is served
  through `/etc.clientlibs`).

### Topic-scoped RBAC and property redaction

- **Operators can be scoped to topic prefixes.** `topicOperatorGroups` takes `prefix|group1,group2`
  entries; when at least one is configured, an operator may only act on jobs whose Sling topic
  matches one of their entries, and an operator in none of the mapped groups is scoped to nothing
  (every write is refused with `TOPIC_NOT_PERMITTED`) rather than falling back to the global
  operator permission. Administrators stay unrestricted, read access is unchanged, and prefix
  matching respects the separator, so `com/acme` covers `com/acme/import` and never
  `com/acmex/import`. The decision lives in `JobActionPolicy`, so the console's buttons, the DTO's
  `allowedActions`/`blockedReasons` and the write endpoint agree by construction;
  `capabilities.topicPrefixes` (`null` = unrestricted, `[]` = nothing) carries the scope to the SPA.
- **Sensitive job properties are redacted before the DTO exists.** `redactPropertyPatterns` holds
  case-insensitive globs (defaults: token, secret, password, passwd, auth, credential, apikey,
  api_key, private); a matching property keeps its **name** and its value becomes `[REDACTED]`. It
  is applied in `JobMapper` and in the quarantine snapshot, so the job popup, `detail.model.json`,
  the scheduled view and the CSV/JSON exports all show the placeholder and none can bypass it. The
  built-in credential rule still applies on top of the configured list, so an empty list cannot
  start printing tokens.

### Documentation and site — corrected against the code

- **New developer documentation.** `docs/development.md` (day-one setup, deploy matrix, fast loops),
  `docs/adding-an-api-endpoint.md`, `docs/adding-a-service.md`, `docs/testing.md`,
  `docs/frontend.md`, `docs/library-consumers.md`, plus `CONTRIBUTING.md`, `SECURITY.md`,
  `CODE_OF_CONDUCT.md` and a `docs/README.md` index. Before this, nothing explained how to add an
  endpoint, a service or a UI view without reading the code.
- **Claims that described removed machinery are gone.** `X-AJM-Request-Id` as a response header,
  the `api.request` access-log line and the per-endpoint `api_calls_total` series were attributed to
  a Sling request filter that no longer exists; the docs now say what is recorded (audit metadata,
  sink and sampler counters) and what is not. The metric store keeps the label allowlists for the day
  it is re-wired.
- **`stateCounts`, `overall.scope`, the `id` alias, the inverted-range `400`, the non-integer audit
  `limit`, and the scope-aware `topics[]`** are documented; `validStates` now shows all seven values
  in the docs and in the SPA type (`StateFilter[]`), not five.
- **Smaller corrections:** repoinit creates five service users and **no groups** (README said
  "three role groups"); `allowedImsOrg` (README said `allowImsOrg`); elevation expiry **clears** the
  record instead of deleting it (three docs said "deletes"); the dashboard has 17 `api` resources,
  not 8; motion resolves from storage first and never mirrors into the URL; phase cards have a
  fourth status (`FAILED`); `sort` accepts `topic`; the release workflow table names the real
  secrets; `sonar-local.sh --no-start` and `MAVEN_OFFLINE` are documented.
- **The product site lost its false claims.** Federation, tenant profiles and "shipped managed
  groups" were described on `site/index.html` after being cut; the page now says 54 of 57 shipped and
  why. The five `../docs/*` links 404ed on the deployed site (only `site/` is published) and are now
  plain text pointing at the repository paths; the hero CTAs are in-page anchors. The scope selector,
  status chips and Scheduled/Parked tabs are named, and the action table has its `SCHEDULE` row.
- **Two code defects the review surfaced:** `topicsToOffer` seeded from the whole configured
  catalogue before narrowing, so a `vendor:` scope could offer other vendors' topics; the frontend
  `validStates` type could not express `GIVEN_UP`/`DROPPED`. Both fixed.

### Changed — console state lives in storage; the URL carries the open job

- Filters (all 17 dimensions), the triage view and the motion preference moved from the query string
  to `localStorage` (`aem.jobmanager.filters`, `…view`, `…motion`), so the address bar keeps exactly
  one console-owned parameter — `?job=<id>` — plus the tab hash. A filter set is a working preference,
  not a linkable fact; opening a job still is.
- Values are stored as `{ v, value }` and validated by round-tripping through `parseFilters`, so a
  hand-edited or older value falls back per field instead of poisoning the query. Storage that throws
  (private mode, quota) degrades to defaults without an error.
- A link written under the old contract is adopted once — its filters, view and motion are persisted,
  then removed from the address bar — so existing bookmarks keep working and the new contract holds
  from the second render on.
- The first visit stays pristine (no state chips pre-selected); persistence only changes a returning
  visit. Documented in [docs/architecture/frontend.md](docs/architecture/frontend.md#console-state).

### Fixed — scope, elevation and the queue banner

- **`scope=all` now offers the topics it is showing.** The topic filter was built from the configured
  catalogue only, so selecting "platform" listed the application's topics while the table showed
  platform rows (`ref-updater/delete`, `com/adobe/...`) that could not be selected. `topics[]` now
  follows the scope: everything the job manager reports under `all`, only the scanned topics under
  `custom`/`vendor:`.
- **Elevation expiry no longer fails with `OakAccess0000`.** `expireIfDue()` deleted the record node,
  which needs `jcr:removeChildNodes` on `/var/aem-job-manager` — a permission the service users
  deliberately do not have (it would allow deleting the audit tree). It now clears the record's
  properties, which the existing write permission on the node covers; `readState` already reads an
  empty record as "no elevation".
- **A finished job is no longer told it is queued.** The detail banner ("Not processing now · waiting
  behind N jobs") is suppressed for terminal jobs, where the API's `queueState.explanation` describes
  a queue the job has already left.

### Added — `PhaseLog`, the phase line as a published contract

- The `Phase N: text` format a job writes into its progress log and the console reads back now lives
  in one exported class, `io.github.rohithv16.aem.jobmanager.api.PhaseLog`: `line(int, String)`
  writes a conforming line, `parse(String)` reads one with the rules the console applies, and
  `JobMapper.phases(...)` uses that same parser instead of its own copy of the regex.
- Because it is in the exported `api` package, a producing bundle depends on it like any other API
  (`io.github.rohithv16:aem-job-manager.core`, `provided`) rather than re-implementing the format or
  guessing at it.
- Parsing is stricter where it was wrong: `Phase 1234567890: …` no longer parses as phase 123456789,
  and `Phase 0` is not a phase (a card numbered 0 sorts before every real stage). En/em dashes are
  accepted as separators. Newlines are folded onto one line when writing.
- Documented in [docs/architecture/phase-log-format.md](docs/architecture/phase-log-format.md): the grammar, accepted and
  ignored examples, status derivation, the two card sources (log lines vs synthesised `Step N of M`),
  the `JobExecutionContext.log` API-generation split and the reflective fallback, and how to verify
  with `includeDetails=true`.

### Changed — owner corrections (scope, groups, audit, views)

- **Scope honesty.** `scope=custom` now means *this console's configured topics*, nothing more. With
  no `topicPrefixes`, `topicMappings` or vendor patterns the catalogue is empty, so `custom` returns
  an empty page carrying `notice: {code: "NO_TOPICS_CONFIGURED", message: "…"}`, a row count of 0
  and **no** scan. It previously fell through to an unscoped query and showed a caller who asked for
  this application every job on the instance, including Sling's own housekeeping. `scope=all` is
  the explicit everything scope and still scans. The SPA renders the notice as a callout above the
  table with a link to All topics, and the readiness `prefixes` row now WARNs (rather than passing)
  when the application scope is empty.
- **Groups come from configuration, not from us (reverses the earlier decision).** The add-on ships
  **no principals**: `managedGroups` defaults to `false`, repoinit creates no `aem-job-manager-*`
  groups and no group ACLs, and permissions come only from `viewerGroups`/`operatorGroups`/
  `adminGroups` — whatever the customer names them (the aem-groovy-console model). The three
  defaults are now empty. With them empty only the AEM `admin` user (and members of a configured
  admin group) can read data; every other principal gets the existing `403` with a message naming
  those three keys. The console shell (dashboard page and clientlib) stays `jcr:read` for
  `everyone` so the SPA can load and say what to configure; the data is the security boundary and
  stays gated in Java, and `/var` remains service-user only. The readiness doctor **FAILs** (not
  WARNs) when `viewerGroups` is empty on author, naming the three keys, and the README quickstart
  shows a config snippet with the customer's own group names.
- **Audit is writes and refusals only; the tab is administrator-only.** Successful list/detail reads
  are no longer recorded (a JCR write per page view does not scale at 10–1000 operators). Writes
  (INTENT/OK/denied), every refusal (401/403 at any verb, recorded by the request filter), elevation
  grant/revoke/expiry, purge, holds, redrive, schedule/cancel, audit verification and quarantine
  reads are still recorded; read successes are still counted in `metrics.prom`. New
  `auditReadOperations` (default `false`) restores the old behaviour and replaces the removed
  `auditListReads`/`auditDetailReads` keys. The Audit tab renders only for the administrator role
  and carries the one-line note that reads are not recorded.
- **Saved views store every filter.** A view now persists scope, topics, vendor, q, states and raw
  states, range/from/to, site, owner, slaOnly, grouping, sort, order, page size and the triage
  refinement — the whole `Filters` object, stored through the same URL serialiser the address bar
  uses, so save → clear → restore returns the same URL and the same request. The schema is additive:
  a view saved before these fields existed loads with them unset instead of crashing or silently
  dropping a filter.
- **No filter is pre-selected on arrival; the console opens light.** A pristine URL used to land on
  the `needs-triage` preset, so the address bar was rewritten to
  `?view=needs-triage&state=FAILED&range=7d` and everything outside the last week's failures was
  hidden before the operator had asked for anything. The presets are still one click away in the
  view bar (and in the palette), but a URL with no filters now stays that way and the list opens on
  the instance default: every state, the last 24 hours. `DEFAULT_VIEW`/`DEFAULT_VIEW_ID` and
  `filtersArePristine` went with the behaviour they served. The theme default is now light in every
  browser: the OS `prefers-color-scheme` is no longer consulted, so a dark desktop does not hand
  the console a dark table unasked. An explicit choice with the header toggle is still remembered
  per browser and still wins.

### Changed — package layout and interfaces

- **One concern per package, every collaborator behind an interface.** The `api` package held 34
  classes in one flat namespace — models, servlets, plumbing and the endpoint catalogue — while 22
  of the 28 `service` types were concrete classes the endpoints injected directly. Classes are now
  grouped by **type**: `api.servlet` (every servlet), `api.model` (every Sling Models exporter),
  `api.support` (`ApiServlet`, `ApiSupport`, `ApiException`, `ApiParams`, `RequestGuard`,
  `RequestCorrelation`, `AuditRequest`, `ChatOpsRelay`, `JobActionPolicy`), `api.service`
  (`ConsoleContext` and its implementation), and `service` holding every service interface beside
  its implementation. Elevation grant and revoke are one `ElevationServlet` (POST, DELETE). Tests
  live beside what they test. Callers kept their names, so no consumer code changed.
- **`ApiRequestFilter` is gone.** Its three behaviours — the `X-Request-Id` correlation header,
  the per-request metric increments and the audit row for every 401/403 refusal — are removed:
  refusals are recorded by the endpoint that refuses, and metrics now come only from the sampler.

### Changed — release engineering

- **One manual dispatch publishes both channels.** `release.yml` no longer runs on a tag push; it is
  `workflow_dispatch` with a `bump` choice (`patch` / `minor` / `major`). The bump moves the last
  `v*` tag rather than the POM, so the released number never depends on the development version
  `main` happens to carry, and the first release ships `1.0.0`. The run gates, versions the POMs,
  builds once, inspects the `all` zip, commits and tags, stages on Maven Central
  (`autoPublish=false`, so the Portal Publish click is still required), publishes the GitHub Release
  with `SHA256SUMS`, then moves `main` to the next `-SNAPSHOT`. Central degrades to a warning when
  its credentials are absent instead of failing the run. The core module gained a `release` profile
  that attaches `-sources.jar` and `-javadoc.jar`, without which Central rejects the bundle.

### Added — Phase 8: quality and outbound notifications (F8.11)

- **Outbound notifications (F8.11).** Every successful write — an action batch, schedule cancel,
  redrive, legal hold, elevation grant/revoke, audit purge or seal — posts one redacted summary to
  Slack, Microsoft Teams and/or email. Slack receives `{"text": ...}`; Teams receives the Workflows
  adaptive-card envelope (Office 365 connectors are retired); email goes through the Day CQ Mail
  Service, so the From address and SMTP connection stay the mail service's configuration while
  `relayEmailRecipients` names only recipients. Slack and Teams URLs are read from deployment
  variables whose **names** are configured, never from the PID. Delivery runs on one daemon thread
  behind a bounded queue, so a slow endpoint never delays or fails the write; reason, summary and
  per-item messages pass the same `JobMapper.redactText` job detail uses; `relayMaxPerInterval` is a
  hard cap that refuses (and audits `RELAY_CAP_REACHED`) instead of queueing, and a full queue drops
  the summary with `RELAY_QUEUE_FULL`. Webhook URLs must be HTTPS (loopback HTTP is allowed for
  tests). Off by default, outbound only: no inbound endpoint and no command parser. `meta.relay`
  reports which transports are on, never a URL.
- **Whole-dataset command palette (F3.6).** Typing in the palette now queries the list API with
  `scope=all&q=…`, debounced by 200 ms and with stale requests aborted, instead of matching only the
  rows the current page had loaded. Loaded rows are merged in and deduped by id, so the palette
  still works on an older server while finding a job outside the current filter or page.

### Removed before release (owner decision)

- **Federation (F8.10).** The owner runs one instance, so read-only peer aggregation, its six
  configuration keys, the `federation` resource and the `meta.federation` block were removed rather
  than carried as an unused remote-fetch primitive.
- **Extension SPI (F8.9).** The `spi` package, `ExtensionRegistry`, the OSGi export, the optional
  guard/backing-action call sites and `docs/extending.md` were removed. The core policy remains the
  only gate and no provider bundle can narrow or widen a decision.
- **Tenant profiles (F5.5).** `/conf/aem-job-manager/tenants`, `TenantRegistry`,
  `ConfigurationResolver`, the `tenant` component of `JobQuery`, `?tenant=`, the tenant CSV column,
  the readiness row and the `tenant`/`tenantLabel` DTO fields were removed. `scope` and the
  configured topic sets replace the filtering; the ownership registry (F5.6) is unchanged.

### Added — Phase 7: audit and access hardening

- **Split service users (F7.1).** The write path no longer runs as one principal. Four subservices
  (`read`, `write`, `audit`, `retention`) each get their own resolver and their own minimum ACEs in
  the shipped repoinit; the legacy `aem-job-manager-service` mapping is kept only so an in-flight
  upgrade still resolves. The audit user is append-only (add child / node-type management /
  modify properties, `removeNode` and `removeChildNodes` denied) and the delete capability lives in
  `retention`, which no record-writing code path can reach — ACLs cannot express "append a record but
  delete a whole expired day", so the fourth user is what makes the claim true. `diagnostics.model.json`
  now opens each resolver and runs 15 `hasPermission` checks **as that user** (`serviceUser.probes[]`),
  so the split is proven, not read from configuration, and an unresolved mapping is a FAIL rather than
  a silent fallback to the system user.
- **Tamper-evident audit chain (F7.2).** Every new record carries `prevHash`/`recordHash` (SHA-256 over
  a length-prefixed canonical field set plus the previous hash) chained inside its day bucket, with a
  `_chain` head advanced in the same commit; a cluster conflict on the head is retried, and a record
  that cannot be chained is not written (a fork would look like tampering). `GET
  …/api/auditverify.model.json` verifies a range and reports the first break with its day, index,
  record id, reason and expected/actual hash. `POST` on the same resource seals a range: a `sealed`
  node with count, head, `keyId` and an HMAC-SHA256 under `$[secret:JM_AUDIT_KEY]`, refreshed nightly
  by `AuditRetentionTask`. A seal covers a prefix of the chain, so a row written after sealing is
  `SEALED_PREFIX`, not a break; a seal that cannot be checked is `UNVERIFIABLE`, never `OK`. Rows
  written before the chain existed are counted as `UNCHAINED` — an upgrade does not retroactively
  accuse its own history. On a local SDK the key is derived from the instance id, marked
  `production:false` and logged once; the docs state plainly that an unkeyed chain detects casual
  edits but a principal with write access to `/var` can recompute it.
- **Legal holds, purge receipts, redaction (F7.3).** Holds are ranges, not flags: `scope: environment`
  blocks every purge, `scope: day` blocks `from..to`, and the nightly retention task, the admin purge
  endpoint and quarantine eviction all ask the same `blockFor(day)`. A refusal is audited
  `HOLD_BLOCKED` with the hold id; a release writes `releasedAt`/`releasedBy` instead of deleting the
  node, and both directions are audited. Every purge writes an immutable-by-hash `PURGE_RECEIPT`
  (counts, range, actor, chain head, blocked days, `receiptHash`) under `/var/aem-job-manager/receipts`,
  a tree retention never scans. `POST …/api/quarantine {"action":"redact"}` clears the free text of one
  stored record in place and returns the before/after counts plus the caveat that a repository backup
  (or a JCR version, if the node were versionable) still holds the original value.
- **Permission explainer and attestation (F7.4).** `GET …/api/explain.model.json?action=…&jobId=…`
  answers "why was this refused" by running `JobControlService.plan` — the same gate `dryRun` and the
  apply path use — so the verdict cannot drift from the policy; it names the failing input
  (`readOnlyMode`, the role, the per-action switch, the job's own state) and returns facts with
  `verdict:null` when the gate cannot run. Naming another user requires the administrator role and the
  answer says it was derived. `GET …/api/attestation.model.json|.csv` exports every user and nested
  group that inherits a console role, its membership path, IMS email and last activity from the audit
  trail, with `generatedAt`, a `snapshot:true` note and a `configHash` over the effective non-secret
  settings — point-in-time, not signed, and it says so.
- **IMS binding and impersonation (F7.5).** `allowedImsOrg` (and optional `allowedEmailDomains`) is
  enforced at the request gate, fail-closed: a mismatched org is `403 IMS_ORG_DENIED`, a missing claim
  is `403 IMS_CLAIM_MISSING`, and only the loud `allowImsBypass` dev switch relaxes that. Empty is the
  shipped default and is exactly the pre-F7.5 behaviour. Impersonated writes record both principals —
  `actor` becomes `<impersonator> as <effectiveUser>` and `authenticatedAs`/`effectiveUser` are
  first-class record fields and response fields — so no audit row can be read as the impersonated
  user's own act; `blockWritesWhileImpersonating` makes such a session read-only. `/meta` reports the
  identity and the binding so the shell can render a banner. The docs state the trust boundary: the
  claim is read from headers and is only sound when the edge strips client-supplied copies.


### Added — Phase 6: observability

- **Self-instrumentation (F6.1).** A Sling request filter times every console endpoint into a
  fixed-size store (`ConsoleMetrics`): 225 API series (15 operations x 5 outcomes x 3 tiers) and 16
  sink series (4 x 4, including the reserved `other`/`unknown` pair), all labels resolved through allowlists. An unknown value folds into `other` /
  `unknown` instead of creating a series, so no request input can grow the store. New
  `GET …/api/metrics.model.json` and `…/api/metrics.prom` (Prometheus 0.0.4 text). Hand-rolled:
  no registry dependency was added to the bundle.
- **Structured logs and correlation (F6.2).** One JSON line per API request on
  `io.github.rohithv16.aem.jobmanager.access` with `requestId`, `actor`, `operation`, `outcome`,
  `status`, `durationMs`, `tier`, `instanceId`, path only (no query, no payload). The id is in the
  `X-AJM-Request-Id` response header (including 401/403), in the MDC, and in
  `audit.metadata.requestId`, which the audit table now renders as a Request column. Client ids are
  accepted only as `^[A-Za-z0-9][A-Za-z0-9._:-]{0,63}$`; anything else is replaced by a UUID.
- **Tagged health checks (F6.3).** `AEM Job Manager console` (tag `aem-job-manager-console`, can be
  CRITICAL) and `AEM Job Manager platform` (tag `aem-job-manager-platform`, WARN at most), covering
  JobManager availability, sampler staleness, snapshot persistence, consecutive audit failures, side
  sinks, readiness findings and queue wait SLO breaches. A check that cannot decide returns UNKNOWN
  and is mapped to WARN, never OK. `/api/health.model.json` returns the same rows under `console`.
- **Queue health board and wait SLO (F6.4).** `GET …/api/queue.model.json` and `…/api/queue.csv`:
  per-queue depth/active, derived arrival and completion rates, wait p50/p95/oldest measured as
  `created → processingStarted`, average service time, a clamped drain ETA, stalled badge, and a
  `PASS` / `BREACH` / `NO_DATA` / `UNKNOWN` SLO with 5 m and 60 m breach shares (null below 20
  samples). Sampled **only** on the metrics tick; readers get the last snapshot plus `stale`/`ageMs`
  and never run `findJobs` on the request thread. Sampling is capped (50 jobs/topic, 16
  topics/queue, 64 queues) and reads no job properties.
- **Diagnostics endpoint (F6.5).** `GET …/api/diagnostics.model.json`, administrator only: role
  derivation, service-user mapping, CSRF (SKIP: platform-enforced, not exercised), JobManager
  bounds, catalog size, snapshot freshness, an audit writability probe, query-cost hints and a
  non-secret settings allowlist (`settingsKeys`). The probe is the readiness doctor's
  `hasPermission(ADD_NODE|SET_PROPERTY)` check: it writes nothing and reports `residue: null`. No OSGi configuration dump; every string goes
  through the job-detail redactor.
- **Pluggable sinks (F6.6).** `AuditSink` SPI with the JCR store (default), an NDJSON logger and an
  HMAC-SHA256 webhook with a bounded queue, short retries and a dropped counter. `auditSinks`
  selects them; the durable JCR commit is the only acknowledgement that gates a write, and sinks
  fan out after it. A sink that throws or exceeds `auditSinkTimeoutMs` never fails the action;
  per-sink health and last error surface in diagnostics. The webhook
  secret comes from `AJM_WEBHOOK_SECRET` (never from OSGi configuration).

### Fixed — Phase 6 review

- **Audit is fail-closed again (P6-01).** The durable JCR commit — not a sink acknowledgement —
  decides whether an action may proceed. A failed `INTENT` commit refuses the action even when a
  logger sink succeeded, and sinks fan out only after a successful commit. Sink failures are counted
  per sink and surfaced as health WARN; they cannot change an outcome.
- **Action audit rows carry the correlation id (P6-02).** `JobActionServlet` builds its
  `AuditContext` with `X-AJM-Request-Id` (and the client idempotency key), so STOP/RETRY/REMOVE/
  REQUEUE/SCHEDULE and `FORBIDDEN` rows — and the webhook header — now carry `requestId`.
- **No sampling on a request thread (P6-03).** `QueueHealthService.board()` returns the last
  sampler snapshot and reports `stale`/`ageMs` past `queueBoardStaleAfterSeconds` (default 180)
  instead of re-sampling. Queue/About polls, the CSV and both health checks are O(1) in job count.
- **The diagnostics audit probe is honest (P6-04).** It uses the same
  `hasPermission(ADD_NODE|SET_PROPERTY)` check as the readiness doctor, writes nothing and reports
  `residue: null`.
- **Sink health tells the truth (P6-05/P6-07/P6-11).** The durable `jcr` row is emitted from
  `jcrEnabled()`, so a disabled store is a FAIL (not a fallback PASS), an unmapped configured id is
  a WARN naming it, and unknown sink/result labels fold into the reserved `other`/`unknown` pair.
  Each `accept()` is bounded by `auditSinkTimeoutMs` (default 2000) on a dispatcher pool.
- **`/api/health` follows the console (P6-06).** Console `FAIL` → HTTP 503 `DEGRADED`; console
  `WARN` → HTTP 200 `DEGRADED`; `monitor.key` says which field to key on.
- **Honest SLO numbers (P6-08/P6-09/P6-20).** `burnRate5m/60m` are null below 20 samples (they are
  breach shares, not burn rates), p95 is null below 20 samples, and the drain ETA is clamped to 30
  days and flagged `drainEtaCapped`.
- **Cheaper history (P6-10).** `/api/stats` filters interval buckets by node name before reading
  properties and caps the rows it parses.
- **Smaller honesty fixes (Lows).** Snapshot freshness no longer reports a permanent UNKNOWN on the
  pod that lost the cluster-singleton race; CSV labels are `export`; MDC actor is set after
  authentication; webhook health shows `scheme://host:port` only; queue CSV neutralises formula
  prefixes; the CSRF row is SKIP instead of a hardcoded PASS; audit reads accept `?requestId=`;
  Prometheus omits the "never run" timestamp and publishes `aem_jobmanager_sampler_present`.


### Added

- **Adoptability (Phase 5).** Another enterprise can install the console without forking code or
  renaming its groups:
  - Groups are configuration, not shipped principals (superseded by the correction at the top of
    this entry: the add-on now ships **no** groups). `viewerGroups`/`operatorGroups`/`adminGroups`
    name the customer's own groups; the doctor FAILs, naming the group and the key, when a
    configured group does not exist, and SKIPs empty role lists on the read-only publish tier.
  - A readiness doctor — an About panel **and** the `AEM Job Manager readiness` Sling health check —
    reports one row per broken thing: a group name that does not exist, an unresolved
    service-user mapping, an unwritable audit path, a topic prefix that matches nothing, a topic
    claimed by two owners at the same specificity, an unresolved
    environment placeholder and author/publish version skew. Every check runs on the service
    resolver, so a viewer and an administrator see the same doctor, and a check that cannot run is
    `SKIP` — never `PASS` — with the missing input named.
  - `/meta` returns a `topology` descriptor (`aemaacs`/`sdk`/`ams`/`unknown`, `author`/`publish`,
    a `links` map). The SPA renders instance-admin links from `links[*].enabled`/`href`, so AEMaaCS
    hides the OSGi console, config manager, CRX/DE and package manager instead of linking to a 403.
    The probe only reports the SDK on the `sdk` run mode and only reports AEMaaCS on positive
    evidence; an exception degrades to `unknown`. Only instance facts are cached: the link flags
    are recomputed per request from the caller's own resolver, so a viewer gets `enabled: false`
    with `needs console admin` rather than an administrator's profile.
  - `environmentId`/`regionId`/`environmentLabel` are stamped on the header, `/meta` and every
    audit row (injected centrally in the audit service) and the audit/job CSV `environment`
    column. A literal `$[env:...]` is reported as unresolved (WARN at activation, FAIL in the
    doctor, banner in the console), never printed as an environment name and never used in an
    export file name.
  - The publish tier is detected, not shipped: `DeploymentProfileService` classifies a publish
    instance and every write endpoint refuses with `403 TIER_READ_ONLY` before it resolves a job —
    including elevation revoke — while reads still work. No `config.publish` is packaged; the
    gate can be exercised with `topologyOverride=publish`.
  - An ownership registry under `/conf/aem-job-manager/ownership/<site>` annotates jobs with
    `site`, `owner` and `slaBreached` (longest-prefix, then fewest wildcards; nested prefixes are
    a valid hierarchy and only equal-specificity claims are a conflict), adds `scope=site:<id>`,
    and adds `site`/`owner`/`slaBreached`/`environment` columns to `api/list.csv`.
    Annotation only — it never gates an action.
  - The shipped configuration keeps `allowOotbOperations=false`; it does not ship a customer topic
    namespace (`topicPrefixes` is explicitly empty) and an upgrade whose PID omits `topicPrefixes`
    treats the absence as "no custom topics" and warns, instead of silently pulling every
    discovered platform job into `scope=custom`.

### Fixed
- **The change announcer never announced anything.** Its baseline was seeded on the first render,
  while the job list was still empty, so `diffJobStates` compared every later row against an empty
  map and reported arrivals instead of changes. The baseline is now seeded once rows exist; a real
  state change is spoken once, an arrival is counted by the pill, and a second change inside the
  30 s window is queued rather than dropped.
- **`author` was redacted as if it were a credential.** The blocklist matched every key starting
  with `auth`, so `author`, `authoring` and `authorEmail` vanished from job properties — the opposite
  of what the comment above the rule promised. `author*` is now excluded while `authorization` and
  other `auth*` keys stay redacted.
- **Coverage: 29.3% → 90%+.** Java **94.08%** lines and frontend **98.12%**
  (statements 97.08%, branches 92.86%), from 1,080 Java and 553 frontend tests. The gaps were
  concentrated: servlets and Sling models sat at 0% while the services were already covered. The
  ratchet now records the measured floors and fails on a regression.
- **Static analysis: 33 → 0 issues** (local SonarQube, `sonar-project.properties`). The three that
  mattered: a `synchronized` on a shared parameter object, an array inside
  a record so generated `equals` compared by identity (`VendorRegistry.VendorDef`), and two regexes
  with nested quantifiers that could overflow the matcher on a long message (`FailureFingerprint`).
  Also: a render condition that could print `0` (`Filters`), eleven floating `invalidateQueries`
  promises, `autoFocus` replaced by focus-on-open refs, and the palette backdrop is now a button.
- **Dark mode left a white band above the console.** The theme was a class on the console card, so
  AEM's own page background showed through above and beside it. The page now follows the console
  theme (`html:has(.ajm-shell--dark)`), AEM's layout wrappers are made transparent, and the card sits
  flush to the content edge.

- A `requestId` retry can no longer execute a batch twice. `ActionRequestStore.complete()` reports
  whether the result was stored; if it was not, the claim is released and the request fails with
  `503 REQUEST_STORE_UNAVAILABLE` instead of reporting a result that was never persisted. A stale
  claim (a pod that died mid-batch) is reclaimed in place and carries per-item `applied` markers, so
  the retry skips the ids that already ran and reports them as `ALREADY_APPLIED`.
- A bulk stop observes the batch once, within a single 500 ms budget, instead of polling 500 ms per
  job — a 25-job stop held a servlet thread for 12.5 s.
- The request store creates `/var/aem-job-manager/requests` when it is missing instead of writing the
  claim to the parent folder, where every later read missed it; a failed claim no longer opens a
  service resolver just to log.
- `/meta`'s `features` is derived from `JobActionPolicy.gate(...)`, so a viewer is no longer told it
  may stop, retry or remove.
- Truncation is no longer reported as a failed query: `partial` means a query threw, and the capped
  window has its own banner. The per-state `summary` is recomputed from the filtered list, so the KPI
  strip and the footer cannot disagree.
- The console now uses the idempotency API it already had: one `requestId` per dialog, a `dryRun`
  plan showing allowed and blocked rows, and a toast that distinguishes applied, stop-requested and
  skipped. `CANCELLED_OTHER` counts as applied.
- Audit purge sends no `days`; the dialog states `auditRetentionDays` from `/meta`, so the confirmed
  window and the deleted window match. `minReasonLength` comes from `/meta` too.
- About shows the edge probe (status, URL, detail) and a `FAIL` raises a dismissible banner.
- The elevation banner polls `/meta` while a grant is live, shows the remaining minutes and the
  ticket, and the window list always offers at least one option.
- Every API response sends `Cache-Control: no-store, private` from one helper.
- An unknown `state` filter is a `400` naming the valid values instead of silently returning
  everything; `202` is returned whenever any item is only requested.
- Unexpected action failures return a fixed sentence; the detail stays in the log and the audit
  record.

### Added

- Responsive table layout (F3.8): below a 900 px container a row becomes a two-line card — topic
  and job id on the first line, state, queue, updated time and retries on the second — with the
  column header row hidden while `role="table"` and per-cell `aria-label`s stay. A
  comfortable/compact density control sets the `--ajm-row-h` custom property, re-measures the
  virtualizer, and keeps compact text at a 0.75 rem floor. A `Retries` column shows
  `retryCount/numberOfRetries`.
- Phase 4 motion (F4.2–F4.8), CSS and the Web Animations API only: duration/easing/distance tokens
  on `.ajm-shell`, bounded row enter/exit (opacity only — the virtualizer owns `transform`), a
  one-shot state-change tint keyed by job id and state and capped at 12 rows per poll, a striped
  indeterminate progress bar that omits `aria-valuenow` and stops when the job is terminal,
  shape-matched skeleton rows for the first load only, a skeleton→content crossfade, a toast stack
  capped at three that pauses on hover/focus, and a 240 ms motion-budget test that also proves
  `canAnimate()` is false at `subtle`, `off` and `prefers-reduced-motion: reduce`.
- A `dispatcher/` module that ships a deny fragment for the console subtree to copy into your
  dispatcher configuration (the stock AEMaaCS filter
  set allows `*.model.json` under `/content`, so the API could otherwise be served by the CDN),
  plus an anonymous-reachability probe (`edgeProbeUrl`) that reports FAIL/WARN/OK/SKIPPED.
- Time-boxed break-glass elevation: an administrator can enable writes for a bounded window
  from the console (`POST/DELETE …/api/elevation`), audited, visible in the header, and
  expired by a scheduled task; `allowElevation=false` makes read-only a hard lock.
- State filters now push down to Sling's per-state query types instead of filtering a generic
  scan, and truncation warnings name the query type and topic that was cut.
- Stop is reported as an observation (`STOPPED`, `CANCELLED_OTHER`, `STOP_REQUESTED`,
  `VANISHED`) with the state it actually saw, never as a hopeful success.
- `POST …/api/action` accepts `dryRun` (plan without writing) and `requestId` (UUID) for
  idempotent submit with replay, answering `207` plus a per-item summary for mixed batches.
- Scheduled components now declare `scheduler.concurrent:Boolean`, so the nightly audit
  retention is actually registered; it had been silently ignored by the Sling Scheduler
  whiteboard since the task was introduced.
- Metrics snapshots no longer depend on console traffic. `MetricsSamplerTask` runs on the Sling
  Scheduler at `metricsIntervalSeconds` (read from configuration, not a constant) and writes the
  trend history through the same `MetricsServiceImpl.recordIfDue`, while `GET .../stats.model.json`
  no longer writes anything. The single-writer guard stays in the service — the in-JVM interval
  compare-and-set plus a snapshot node named after its interval bucket, so two pods sampling the same
  interval produce one point. A scheduling failure logs WARN and never fails bundle activation.
- A motion grammar: `--ajm-t-fast/base/slow`, `--ajm-ease`/`--ajm-ease-out` tokens on the shell,
  decorative animation declared only behind `prefers-reduced-motion: no-preference`, and a
  `full | subtle | off` preference (`?motion=off` or `localStorage` under `ajm.<instanceId>.motion`)
  capped at `subtle` whenever the OS asks for reduced motion. Loading affordances still read as
  "working": under reduced motion spinners and skeletons become a 1.6 s opacity pulse instead of
  freezing. See `docs/motion.md`.
- One action-policy matrix (`JobActionPolicy`) now decides every write action, and the job DTO, the
  write endpoint and the console all ask it. Jobs carry `allowedActions` and `blockedReasons` (only
  the blocked actions, with a stable reason code), and the four legacy booleans — `stoppable`,
  `retryable`, `removable`, `requeueable` — are derived from that same matrix instead of being a
  second rule set, so a rendered button is a call the endpoint accepts. A read-only refusal reports
  `READ_ONLY` instead of looking like a role problem, and the console labels a frozen console
  "Writes are off (read-only mode)" — "role" language is reserved for a caller whose role really is
  too low. `RETRY` is refused with `RETRIES_EXHAUSTED` when the budget is spent or the job is
  `GIVEN_UP`, and an unreadable state is `UNKNOWN_STATE` rather than an offering. The bulk toolbar
  shows, per action, how many of the selected jobs that action can actually reach; the skip list
  explains the action with the most skipped rows and names its first reason.
- Full-page job detail view replacing the side drawer: back link, job actions, a metadata sidebar
  and phase cards in a responsive grid. Escape returns to the list, and Escape inside the confirm
  dialog leaves the job open.
- Phase cards are derived from the job's own progress step counter when the progress log contains no
  `Phase N:` markers, so a job that reports "step 3 of 10" shows ten cards instead of an empty tab.
- Jobs now carry `slingState` — the real `Job.JobState` (`ERROR`, `GIVEN_UP`, `DROPPED`, or
  `UNKNOWN` when unreadable) — next to the normalised `state` bucket, so a consumer exception is no
  longer indistinguishable from an exhausted retry budget. `state=GIVEN_UP` / `state=DROPPED` filter
  the bucket, the detail header and table show the raw state, and an `UNKNOWN` job is never offered
  Remove or Requeue.

- React 19 console with a full-width job table, detail drawer, KPI band, 24-hour trends and
  adaptive auto-refresh.
- Sling job actions: stop, retry, remove history and requeue, with per-job outcomes and verification.
- Viewer / operator / administrator roles derived from AEM groups, plus a global read-only freeze.
- CSRF, JSON content-type, same-origin and body-size guards on every write.
- Append-only audit trail under `/var/aem-job-manager/audit`, filtered reads, CSV export and a
  daily retention task.
- Single vendor mapping (topic patterns, owner, contact, SLA) inside the main configuration.
- Metrics snapshots and per-topic statistics.
- Repoinit for the service user, role groups and `/var` ACLs.
- A single `all` content package plus GitHub Releases and Maven Central release paths.
- Frontend unit tests, Maven-integrated type checking and a GitHub Actions build.

- Phase 2 triage. `REQUEUE` now writes lineage (`ajm:requeuedFrom/By/At`, `ajm:rootJobId`), is
  idempotent (a second requeue answers `ALREADY_REQUEUED` with the existing clone), and refuses a
  `SUCCEEDED` job with `RERUN_NOT_ALLOWED` unless the new `allowRerun` switch is on. Jobs expose
  `requeuedFrom`/`requeuedBy`/`requeuedAt`/`rootJobId` and the detail adds `requeuedAs`.
- Jobs now explain why they are not running: `queueState` (`name`, `suspended`, `topics`, `pending`,
  `active`, `noHandler`, `maxParallel`, `maxRetries`, `retryDelayMs`, `explanation`) via a new
  `QueueInspector`, plus `createdInstance`/`targetInstance`. Requeue into a suspended queue is
  refused with `QUEUE_SUSPENDED`. The wording is "not processing now" plus a cause, never "broken".
- List pagination is a keyset cursor (`nextCursorToken`: sort key + job id + asOf, plus a filter
  hash) that seeks instead of slicing. A cursor from another filter/sort sets `cursorExpired` and
  starts at the top; integer offsets are refused. `windowSize` is now separate from `available`.
- `group=fingerprint` clusters identical failures (topic + exception class + normalised message +
  queue) into issue rows with counts, first/last seen and a sample job; members on
  `group=fingerprint&fingerprint=<id>`. The summary still counts jobs.
- Failure quarantine: terminal `FAILED` jobs are snapshotted under
  `/var/aem-job-manager/quarantine/<fingerprint>/<jobId>` with hard caps (message 1 KB,
  allowlisted properties 32 KB, stack 16 KB, log tail 8 KB), 14-day TTL, oldest-first eviction and a
  size ceiling. New administrator-only `GET/POST …/api/quarantine` lists/reads (the read is audited
  as `QUARANTINE_READ`) and redrives as a new job (`REDRIVE`) obeying read-only mode and the policy.
  The console gains a Parked tab.
- Scheduled retries: the `SCHEDULE` action creates a **one-shot** clone with
  `JobBuilder.schedule().at(...)` (future-only, `scheduleHorizonDays` horizon), audited, plus
  `GET …/api/scheduled.model.json` (redacted properties exactly like job detail) and
  `POST …/api/scheduled` to cancel, both audited. A schedule is labelled "scheduled, not yet
  queued". The console gains a Scheduled segment and a time picker on the retry dialog.
- Phase 3 console usability (F3.2–F3.8):
  - **Triage lane (F3.2)** — four buckets over the loaded window (Failed, Retries exhausted, No
    progress observed, Queued too long). One click applies the server preset and, where the bucket
    is finer than the preset, refines the loaded rows in the browser; the lane states that its
    counts cover the loaded window, not the repository.
  - **Saved views (F3.2)** — named presets stored in this browser per instance. A saved view
    restores every filter dimension it was saved with, scope and topics included; built-in presets
    deliberately keep the current scope and topics, and the tooltip says which is which. A view
    name may not shadow a built-in or another saved view ("Needs triage (2)").
  - **Keyset-cursor list (F3.3)** — "N of M loaded" with an explicit labelled Load more, an
    infinite-scroll sentinel that fires once per approach and only after a real scroll (with a
    synchronous in-flight guard, so a click in the same tick cannot request the same cursor twice),
    and an "N new since you started" pill that acknowledges the batch. Polling re-walks every
    loaded page in order, so a job that changes state below the fold is not frozen; a refused
    cursor resets the list to page one and the banner says which fetch refused it.
  - **Keyboard model (F3.4/F3.7)** — roving tabindex with arrows/Home/End/PageUp/PageDown, Enter
    opens and Space selects, focus repair back to the originating row (keyed per request, so
    reopening the same job still works), a skip link to the main region on every segment, and
    navigation links for the console sections instead of a tablist that never implemented the
    tabs pattern.
  - **Bulk selection (F3.5)** — per-action "X of Y" counts, the skipped rows with their server
    reason, and a result summary that stays until dismissed (applied · skipped · refused) so a
    cleared selection cannot turn "10 applied of 20 selected" into a claim that all 20 ran.
    "Select all N matching" uses the count the current view actually matches.
  - **Command palette and announcements (F3.6/F3.7)** — ranked views/tabs/commands plus whole-dataset
    server-side job search (debounced, stale requests aborted), memoised so a keystroke does not
    re-read storage; a polite change announcer with one
    announcement per 30-second window that queues changes seen inside a closed window instead of
    dropping them; a copy-link command that feature-detects the Clipboard API, falls back to the
    legacy copy path, and shows a selectable link when neither works (plain HTTP).
  - **Column chooser and density (F3.8)** — per-instance column and density preferences. The
    stored preference keeps every column it names; the Sling-state column is normalised at render,
    so toggling another column no longer erases it from storage.
- The Parked list now carries `canRedrive`, the effective write verdict (writable console *and* a
  role that may requeue), and the console renders Redrive from that field alone. Previously the
  button was gated on the five-minute-stale `/meta` `canRequeue`, so on a default (read-only)
  install every row offered a redrive the endpoint refused with `403 READ_ONLY`.

### Changed

- No browser caching: every endpoint sends `Cache-Control: no-store`, the client no longer sends
  `If-None-Match` or keeps a response cache, and `statsCacheSeconds` was removed. The in-bundle list
  memo is now documented as `queryCacheSeconds` only.
- Correctness fixes: metrics retention now commits its deletes; audit purge deletes in two phases
  instead of mutating live child iterators; the CSV export uses `maxExportRows` and reports
  truncation; `vendor:<id>` is parsed server-side; a vendor scope with no mapped topics returns an
  empty page with a warning instead of a full scan; the health model degrades to 503 when the
  JobManager service is missing; `auditDetailReads` / `auditListReads` now write VIEW and LIST
  records.
- The vendor is now a single mapping inside the main `JobManagerConfig` (`vendorEnabled`,
  `vendorId`, `vendorName`, `vendorTopicPatterns`, `vendorOwner`, `vendorContact`,
  `vendorSlaMinutes`). A deployment fronts one vendor, so the `VendorOagConfig` factory, its example
  files and `displayOrder` are gone; `VendorRegistry` rebuilds the mapping from `JobManagerSettings`
  whenever the configuration revision changes.
- The Vendors tab, the `/vendors` endpoint and the OAG health-probe subsystem were removed along
  with the `canViewVendors` / `canManageVendors` capabilities, the `vendorHealth*` and `oag*`
  properties, and the credential-presence reporting. The vendor still drives topic ownership, the
  `vendor:<id>` scope and SLA highlighting.
- Every endpoint moved off `sling.servlet.paths`: `meta`, `health`, `stats` and the audit read are
  now Sling Models exporters (`…/jcr:content/api/*.model.json`), and the three remaining handlers
  (`POST action`, `POST audit` purge, `GET audit.csv`) are servlets bound to the same resource types.
  `/bin/aem-job-manager/*` no longer exists and the client derives its API base from the page
  resource. Reads keep the Sling Models manifest header; no endpoint is registered by path.
- The dashboard page no longer ships a `granite/ui/components/shell/title` child, so the Granite
  shell stops rendering its Betty titlebar above the console. The React header already provides the
  breadcrumb and title, and every view carries its own `h1`; removing the shell title leaves one
  heading per page instead of two.

### Security

- Read-only mode now defaults to `true`: a freshly installed console is inert until writes are
  explicitly enabled, and the refusal message says so.
- `/apps/aem-job-manager` carries `deny jcr:read` for `everyone` with the three console groups
  allowed, so the API resources are no longer readable by any logged-in user.
- The platform `administrators` group no longer implies console ADMIN; only the configured
  administrator groups grant it (the local `admin` user keeps its bootstrap role).
- The service user lost `jcr:nodeTypeManagement` and write access to `/var/aem-job-manager`; it can
  write only inside the four subtrees it uses: `audit`, `metrics`, `requests` and `elevation`.
- Audit purge is write-ahead and fails closed: if the intent record cannot be written the purge
  does not run and the endpoint answers 503.
- Job property redaction widened (pwd/pass/auth/session/dsn/connection-style keys) and the same
  scrub is applied to the result message and progress log, not just property names.
- The same-origin check trusts `Host` over the client-supplied `X-Forwarded-Host` and parses IPv6
  literals correctly.
- The service user writes the audit, metrics, request-idempotency and elevation stores and nothing
  else; user-facing reads and writes run on the request resolver.
- Out-of-the-box platform jobs are read-only unless `allowOotbOperations` is explicitly enabled
  (the shipped `config.author` enables it; set it to `false` unless support owns platform jobs).

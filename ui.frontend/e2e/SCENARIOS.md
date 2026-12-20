# Playwright scenario inventory

Status of every user-facing scenario against the Playwright suite in this
directory, after the 2026-12-20 gap-fill. Read this before adding a spec:
if a scenario is marked **Remaining**, the fixture or environment blocker
named in its row is the work, not just a new test.

## How the projects map to environments

| Project | Specs | Needs | Runs in CI |
| --- | --- | --- | --- |
| `mock` | `mock/console.spec.ts`, `mock/flows.spec.ts`, `mock/journeys.spec.ts`, `mock/axe.spec.ts`, `mock/responsive.spec.ts`, `mock/visual.spec.ts` | Vite dev server, `?mock=1` fixtures (`src/api/mock.ts`) | Yes — `.github/workflows/e2e-mock.yml` runs the whole project **including `@visual`** (darwin + linux baselines committed; linux set generated in the Playwright Docker image) |
| `normal` | `console.spec.ts`, `axe.spec.ts` | Live AEM with the `all` package | No — local SDK only, fails fast via `requireLiveInstance` |
| `api` | `api.spec.ts` | Live AEM HTTP endpoints | No — local SDK only |
| `visual` | `visual.spec.ts` | Live AEM + baselines | No (mock visual gates in CI; live visual has darwin baselines only) |
| `webkit` | repeats `normal` | WebKit browser installed | No |
| `firefox` | repeats `normal` | Firefox browser installed | No |

Verified 2026-12-20: `npm run e2e:mock` → **62 passed** on macOS (darwin
baselines) and in the Linux Playwright container (the CI shape, linux
baselines). Live projects against a local SDK: `api` → **24 passed**
(including the mutating trigger→stop→remove lifecycle), `normal` →
**9 passed**, `firefox` → **9 passed**, `webkit` → **9 passed**,
`visual` → **4 passed** (darwin baselines regenerated against the current
build). Vitest → **865 passed**. Re-run `npm run build` after touching
`src/api/mock.ts`/`client.ts` — the Maven frontend build type-checks them.
Rebased onto `origin/main` 2026-12-20 (PR #84 backward-compat removal,
PR #87 goldfish defect fixes, PR #88 console UI audit fixes); specs were
adapted to the merged detail action bar, Admin-only view management,
humanized audit vocabulary, and plain-language action toasts.

## Scenario matrix

Status key: **Covered** = Playwright asserts it; **Unit-only** = Vitest/Java
covers the logic but no browser/integration proof; **Remaining** = neither,
or blocked by a fixture gap named in the row.

### Jobs list, filters, and sorting

| Scenario | Status | Where |
| --- | --- | --- |
| Table renders from fixtures; virtualization keeps DOM rows < total | Covered | `mock/console.spec.ts` renders the job table |
| Search narrows by id/topic/label; unmatched term → empty state with reset | Covered | `mock/console.spec.ts` search narrows… |
| Status chip filters to a bucket; `All` chip clears | Covered (bucket) | chips in both console specs; `All` clear is Unit-only |
| Scope: Application / Platform / All | Covered | `mock/flows.spec.ts` scope Platform… (Platform is empty: every fixture job is on a `com/` topic) |
| Topic picker: single-topic filter, Escape closes, focus returns to trigger | Covered (filter + Escape) | `mock/flows.spec.ts` topic picker… |
| Window: last hour / 6h / 24h / 7d / all retained | Covered (1h boundary) | `mock/flows.spec.ts` window filter… (fixtures are 7 min apart from load, so 1h = 8 jobs) |
| Sort: newest / oldest / longest / status / topic | Covered (oldest) | `mock/flows.spec.ts` sorting oldest…; the mock now honours `sort`/`order` (`mock.ts` `sortJobs`) |
| Queue filter | Remaining | No queue control on the jobs bar today; mock honours `queue` param if one lands |
| Failure clustering (`group=fingerprint`) | Remaining | No UI control drives it in mock specs; clustering render is Unit-only |
| Keyset pagination / infinite scroll | Unit-only | Mock honours cursor-as-offset (`mock.ts`), but no spec scrolls to load page 2 |
| Column show/hide and density | Unit-only | `columns.test.ts`; no browser spec |
| Saved/shared views: apply preset (topbar), save new + delete own (Admin) | Covered | `mock/flows.spec.ts` shared view… (management moved to Admin; topbar menu applies only and offers no Save) |
| Shared view created by another operator is not deletable by a plain operator | Covered (surface) / Unit-only (rule) | Operator has no management surface at all (`mock/journeys.spec.ts`); the delete-refusal rule itself stays in `views.test.ts`/`viewBar.test.tsx` |
| Pins: pin from detail, rail entry, unpin | Covered | `mock/flows.spec.ts` pinning from detail… |
| Pin limit (20) refusal toast | Unit-only | `appShell.test.ts` |

### Job detail, popup, and tabs

| Scenario | Status | Where |
| --- | --- | --- |
| Deep link (`?job=`) renders full page; Back restores list | Covered | `mock/console.spec.ts`, live `console.spec.ts` |
| Row Open opens the modal popup over the list; Escape closes, list scroll kept | Covered | `mock/flows.spec.ts` row Open control… |
| Phases / Logs / Properties tabs switch panels; arrow keys move between tabs | Covered (click) / Unit-only (keys) | click in flows spec; `detailTabTarget` keys in Vitest |
| Copy job id (title attribute + clipboard) | Covered (title) / Unit-only (clipboard write) | deep-link tests assert `title="Copy job id …"` |
| Refresh button reloads the job | Remaining | trivial, add with next detail touch |
| Unknown job id → “This job is no longer available” + history message | Covered | `mock/flows.spec.ts` unknown job id… |
| Refused actions are not offered at all (no overflow menu; notice only when nothing applies) | Covered | `mock/flows.spec.ts` refused actions are not offered… |
| Orphaned-job pill/banner (pod recycled mid-job) | Covered | `mock/journeys.spec.ts` orphaned fixture… (`[data-orphaned]` on job-0002-sync detail) |
| Redacted property values (`[REDACTED]`) in Properties tab | Unit-only | Java mapper tests; mock properties carry no credential-shaped key |

### Write actions

| Scenario | Status | Where |
| --- | --- | --- |
| STOP from row: dry-run plan → reason → “Job stopped” toast | Covered | `mock/console.spec.ts` stopping a queued job… |
| RETRY from row on a FAILED job → “Job retried” toast | Covered | `mock/flows.spec.ts` retrying a failed job… |
| REQUEUE from detail on a terminal job → “Job requeued” toast | Covered | `mock/flows.spec.ts` requeueing a succeeded job… |
| REMOVE inline on detail (all applicable actions inline, Remove last) → “Job removed” toast, detail closes | Covered | `mock/flows.spec.ts` removing a succeeded job… |
| Cancel confirmation (Escape) applies nothing, no toast | Covered | `mock/flows.spec.ts` cancelling a stop… |
| Reason below `minReasonLength` refuses | Unit-only | `confirmDialog.test.tsx`; mock `minReasonLength` is 3 |
| One-job-at-a-time rule (`BULK_NOT_SUPPORTED`), idempotent `requestId` replay | Remaining (API) | Documented in `api.md`; live spec would need a real write — see Remaining work |
| Dry-run matrix (allowed/blocked per action) | Covered (STOP) | `api.spec.ts` action dry run… — **needs a `Referer` header**: `page.request` sends none and Granite answers 403 HTML (fixed in the spec, 2026-12-20) |
| Blocked-reason matrix for RETRY/REMOVE/REQUEUE dry-runs | Covered | `api.spec.ts` dry run evaluates the RETRY/REQUEUE/REMOVE matrix… |
| Full lifecycle: trigger (template replay) → STOP → terminal/quarantined → REMOVE + audit | Covered (live, mutating) | `api.spec.ts` trigger → stop → remove lifecycle…; needs elevation granted. A vanished detail is only settled when quarantine holds the job — a bare 404 is transient (in-memory loss before retained history catches up, verified live) |
| Action outcome toasts for partial failure (VERIFIED/VANISHED/CONFLICT) | Unit-only | `actions.test.ts` |

### Trigger dashboard

| Scenario | Status | Where |
| --- | --- | --- |
| Submit disabled until topic chosen and reason ≥ minimum | Covered | `mock/flows.spec.ts` submit stays disabled… (boundary: 2 chars disabled, 3 enabled at mock minimum) |
| Add typed parameter (name/value), reason, submit → success toast | Covered | `mock/flows.spec.ts` triggering with a typed parameter… |
| Trigger from detail (“Trigger new job with same params”) lands on Trigger page | Covered | `mock/flows.spec.ts` Trigger new job… |
| Load template by job id; redacted rows are display-only until Replace | Covered | `mock/journeys.spec.ts` loading a template… (mock template fixtures: job properties + synthetic redacted `apiToken` + numeric `delayMs`) |
| Topic auto-prefill from last successful job | Covered | Selecting a topic with a SUCCEEDED fixture prefills rows (exercised by `mock/flows.spec.ts` trigger test, which now scopes to the last row) |
| Prefill prompt when topic changes with dirty rows (Replace mine / Keep mine) | Covered | `mock/journeys.spec.ts` changing topic… Keep mine |
| Parameter validation: duplicate name, platform-owned name (`ajm:*`, `slingevent:`), non-numeric number value | Unit-only | `triggerJobPage.test.tsx` |
| Topic with no successful job (`NO_SUCCESSFUL_JOB` hint) | Covered | `mock/journeys.spec.ts` manual-entry hint… (Vendor Ingest has no SUCCEEDED fixture) |
| Idempotent replay (“Already triggered”) | Unit-only | Server-side replay keyed by `requestId`; live trigger with a reused UUID is a safe follow-up but creates a real job |
| Post-submit navigation to the created job | Covered | Mock stub job `mock-triggered-job` now has a detail (`mockDetail` synthesises it, not in the 12-job list) |

### Parked failures (quarantine)

| Scenario | Status | Where |
| --- | --- | --- |
| Parked segment appears (feature-flagged), lists captured failures | Covered | `mock/flows.spec.ts` Parked segment… (mock meta now sets `features.quarantine`, `mock.ts` serves one record per FAILED fixture) |
| Redrive: confirm with reason → record shows “redriven” | Covered | Same test |
| Already-redriven record shows state, no second Redrive button | Remaining | Needs a fixture record with `redriveJobId` preset |
| Redact a parked record | Remaining | No UI control drives redact today; API coverage in Java tests |
| Fingerprint filter narrows the list | Remaining | `fetchQuarantine(fingerprint)` supported by mock; no UI spec yet |
| Failures outside console scope withheld (`filteredOut` note) | Unit-only | `jobsPageBranches.test.tsx` |

### Audit, About, and Admin pages

| Scenario | Status | Where |
| --- | --- | --- |
| Audit tab renders records table | Covered | `mock/console.spec.ts` Audit and About tabs… |
| Audit filters: action / outcome / actor narrow records (human labels: Stopped, Retried) | Covered | `mock/flows.spec.ts` audit filters… (select values stay wire enums) |
| Audit presets (My actions), job-id and request-id filters | Covered | `mock/journeys.spec.ts` audit My actions preset… (mock honours `jobId`/`requestId`; Today/24h/7d presets set dates the mock ignores — client wiring is Unit-only) |
| Export CSV button points at `audit.csv` with current filters | Covered (href) | `mock/flows.spec.ts` audit filters… (live download asserted in `api.spec.ts`) |
| Purge retention confirm dialog | Unit-only | Mock `purgeAudit` is a stub; the server window must match `auditRetentionDays` |
| About page renders; readiness rows visible | Covered (render) | Rows themselves are Unit-only (`aboutAudit.test.tsx`) — FAIL-row text depends on instance config |
| Admin page reports elevation availability | Covered | `mock/console.spec.ts` elevation is advertised… |
| Admin diagnostics / relay status content | Remaining (browser) | `diagnostics.model.json` is asserted live in `api.spec.ts`; no spec reads the Admin cards |

### Elevation, roles, and read-only mode

| Scenario | Status | Where |
| --- | --- | --- |
| Enable-writes trigger hidden when already writable; “Elevation is available” shown | Covered | `mock/console.spec.ts` elevation is advertised… |
| Grant elevation (reason/ticket/minutes) → writes on; revoke → writes off | Covered | `mock/journeys.spec.ts` elevation… (`&readonly=1` mock variant; grant state is module-level in `mock.ts`) |
| Read-only instance: no write actions offered, banner states why | Covered (mock + live branch) | `mock/journeys.spec.ts` viewer…; live `console.spec.ts` stoppable job row… branches on `meta.capabilities.writable` (seeds its own job when writable — pre-seeded ACTIVE rows drain too fast to anchor on) |
| Viewer role: no Audit/Admin tabs, reads still work, writes refused, cannot save views | Covered (mock) | `mock/journeys.spec.ts` a viewer reads jobs… (`&role=viewer`) |
| Operator: no Audit/Admin tab; applies shared views but has no management surface | Covered (mock) | `mock/journeys.spec.ts` an operator can apply… (`&role=operator`, user `operator2` vs fixture creator `operator`) |
| Operator topic-scoping: lists/details scoped, out-of-scope job 404/hidden | Remaining (live) | Mock operator is unscoped; needs a topic-scoped live user/fixture. Java-side covered |
| Impersonated session is always read-only | Remaining | Needs an impersonation-capable instance config |
| Break-glass expiry (window lapses → writes off again) | Remaining | Time-based; would need clock control or a short-window fixture |

### Keyboard, preferences, and accessibility

| Scenario | Status | Where |
| --- | --- | --- |
| `/` focuses search (when not typing); `⌘K`/`Ctrl+K` opens palette; Escape closes | Covered | `mock/flows.spec.ts` slash focuses… |
| Palette finds a job by typing; Enter runs it | Covered | `mock/console.spec.ts` palette… (find); `mock/journeys.spec.ts` palette Enter… |
| Roving tabindex: arrows move row focus; Enter opens; Esc closes innermost first | Unit-only | `keyboard.test.ts` |
| Topic picker listbox arrows, Escape returns focus to trigger | Covered (ArrowDown+Escape) | `mock/journeys.spec.ts` topic picker arrows…; Home/End remain Unit-only |
| Theme toggle light↔dark | Covered | `mock/console.spec.ts` theme toggle… |
| Dark theme passes axe (serious/critical = 0) | Covered | `mock/flows.spec.ts` dark theme still passes axe |
| Time zone pref (Local/UTC), auto-refresh interval, announce toggle | Covered (zone + refresh) | `mock/flows.spec.ts` time zone and auto-refresh… |
| Axe on Jobs / Audit / About / Job detail / palette / Trigger / Parked | Covered | `mock/axe.spec.ts` (7 scans), live `axe.spec.ts` (4) |
| Axe on an open confirm dialog (portalled overlay) | Covered | `mock/journeys.spec.ts` open confirm dialog passes axe… (`scanA11y` includes `.ajm-portal` when present); elevation-dialog axe remains Unit-only |
| Visual regression: jobs / audit / about / detail / trigger / parked | Covered (darwin baselines) | `mock/visual.spec.ts` (6), live `visual.spec.ts` (4); **not gated in CI** until `-linux` baselines exist |
| `prefers-reduced-motion` behaviour | Unit-only | Config sets `reducedMotion: 'reduce'`; motion rules in Vitest |

### Responsive layout

| Scenario | Status | Where |
| --- | --- | --- |
| Jobs rows become non-overlapping cards at 360 / 768 / 887 / 1024 | Covered | `mock/responsive.spec.ts` (real geometry, not CSS assertions) |
| Audit table reflows without clipped columns at tablet and phone widths | Covered | Same file |
| 1280 desktop fits default columns without horizontal scroll | Covered | Same file |
| Job popup at phone width stays inside the viewport | Covered | `mock/journeys.spec.ts` job popup stays inside… |
| Live-instance responsive | Remaining | Responsive project is mock-only by design (geometry is markup-driven) |

### HTTP API (live `api` project)

| Endpoint | Status | Notes |
| --- | --- | --- |
| `meta.model.json` | Covered | user, capabilities, limits |
| `list.model.json` | Covered | pagination window invariants |
| `list.csv` | Covered | content-type + header row |
| `detail.model.json` | Covered | fields + `allowedActions`; unknown id → 404 (new) |
| `explain.model.json` | Covered | subject + verdict shape (new) |
| `health.model.json` | Covered | UP/DEGRADED + instanceId + `jobManagerAvailable` (new) |
| `stats.model.json`, `audit.model.json`, `queue.model.json` | Covered | top-level shape |
| `audit.csv` | Covered | content-type + `X-Audit-Total-Records` (new) |
| `diagnostics.model.json` | Covered | non-empty checks (new) |
| `metrics.model.json` / `metrics.prom` | Covered | `series[]`; prom contains `aem_jobmanager_info` (new) |
| `views.json` (GET) | Covered | `{views: []}` shape (new) |
| `attestation.model.json` | Covered | `snapshot: true`, users, configHash (new) |
| `action` dry-run (all four actions) | Covered | Needs `Referer` (see Write actions) |
| `action` real write + `requestId` replay | Covered (write) / Remaining (replay) | Lifecycle test writes STOP/REMOVE for real; replay-by-requestId assertion still open |
| `trigger.json` GET template by jobId / POST create | Covered | Template GET shape; POST only inside the lifecycle test (template replay) |
| `trigger.json` GET by topic | Remaining (live) | Covered in mock (`NO_SUCCESSFUL_JOB` hint); live needs a topic with/without a SUCCEEDED job |
| `elevation` POST/DELETE | Covered (mock) / Remaining (live) | Mock grant→revoke in `journeys.spec.ts`; live grant was used manually to enable the lifecycle run, not asserted in a spec |
| `quarantine` GET shape; POST redrive | Covered (shape live, redrive mock) | Live POST redrive needs a seeded parked failure — the lifecycle's quarantined branch covers detection, not redrive |
| `views.json` POST/DELETE | Covered | Create → list → delete → list-clean, with `finally` cleanup |
| `queue.csv`, `attestation.csv` | Covered | Content-type + header/comment content |
| `audit` purge POST | Remaining | Destructive by design; needs a dedicated test instance with old buckets |
| CSRF: missing token → 403 | Covered | `api.spec.ts` write POST without a CSRF token… (wrong content-type refusal remains Unit-only) |
| Rate limit: 429 after 60 scan / 30 export / 30 write per user per minute | Unit-only (Java) | **Observed live 2026-12-20**: repeated `api` runs tripped HTTP 429 `TOO_MANY_REQUESTS`. A browser spec must not hammer the shared instance to prove this — keep it in Java tests (`ApiSupport`) |
| Relay status inside `meta` (`relay.*`, no URL ever echoed) | Covered | `enabled` boolean + zero `*Url` keys asserted in the meta test |

### Error and edge states

| Scenario | Status | Notes |
| --- | --- | --- |
| Empty jobs list (legitimate) | Covered (mock empty-state reset; live asserts row **or** empty) | Live assertion is intentionally weak — an empty instance cannot prove rows render |
| No-element page errors fail any test | Covered | `pageErrors` fixture in `support.ts` asserts zero uncaught errors |
| API failure banner (list/audit/detail fetch rejects) | Unit-only | Mock mode has no HTTP to intercept; live route-abort spec is possible (`page.route`) but nondeterministic against a shared SDK |
| Session expiry mid-use → 401/403 surfaces as banner | Remaining | Needs a live spec that drops cookies mid-test |
| Long topic/result text truncation, orphan pill, SLA-breach styling | Unit-only | Presentational Vitest |

## Remaining work, in priority order

Done since the first inventory: read-only/viewer/operator mock variants
(elevation grant→revoke, viewer hiding, shared-view delete refusal),
trigger-template fixtures + stub-job detail, live negative CSRF and
dry-run matrix, Linux mock visual baselines + CI visual gate, seeded live
lifecycle (trigger→stop→remove/quarantine), Firefox project. What is left:

1. **Live visual Linux baselines.** Mock-linux baselines exist and gate CI;
   the *live* `visual` project still has darwin baselines only. Generate on
   a Linux host against a live instance (or in Docker with
   `host.docker.internal` as `AJM_E2E_BASE_URL`).
2. **Topic-scoped operator + impersonation (live).** Needs users/groups
   provisioned on the test instance; mock operator is deliberately unscoped.
3. **Request-id replay + by-topic template (live).** Reuse a `requestId`
   and assert `replayed: true`; by-topic template needs a topic with and
   without a SUCCEEDED job on the instance.
4. **Session expiry + API-failure banners (live).** Drop cookies mid-test /
   `page.route` abort — feasible but nondeterministic against a shared SDK;
   prefer a dedicated test instance.
5. **Browser coverage for columns/density, failure clustering, queue
   filter.** No UI control drives clustering or queue filtering on the
   jobs bar today; columns/density are Unit-only.

## Edge cases already encoded (do not regress)

- **Reason-length boundary**: submit/action confirmations enable exactly
  at `minReasonLength` (mock: 3). Tests assert both sides of the boundary.
- **Dry-run POST needs `Referer`**: Granite referer check 403s
  `page.request` calls without one; the live spec passes `page.url()`.
- **Rate-limit window**: live suites share one admin user — 60 scan
  requests/minute. Running `api` + `normal` back-to-back can trip 429;
  wait out the 60 s window rather than retrying in a loop. Polls against
  `detail`/`audit` must use slow intervals (≥1 s) and tolerate 429s —
  `expect.poll`'s default ~100 ms cadence exhausts the budget in seconds
  and then fails unrelated tests (`requireLiveInstance` is TTL-cached
  and retries 429 with backoff for the same reason — back-to-back
  `api` → `normal` runs in the same minute still pass, just slower).
- **Fixture clock**: mock timestamps are relative to module load, so
  window/sort assertions must use relative expectations (8 jobs in 1h;
  oldest fixture on top), never absolute times. Visual specs mask every
  rendered clock.
- **Strict-mode names**: rail Unpin and detail Unpin share an accessible
  name — always scope pin/unpin locators to their container.
- **Mock variant capture**: `role`/`readonly` are captured once at module
  load in `mock.ts`; the app router rewrites the query string with filter
  state, so re-reading `location.search` later loses the variant.
- **Mock action policy**: non-writable variants strip `allowedActions`
  (all blocked `READ_ONLY`) in `mockJobs`/`mockDetail`, mirroring the
  server matrix — the UI's `canAct` does not check `writable` itself.
- **Detail 404 is transient live**: a finishing job can 404 between leaving
  the in-memory manager and the retained history catching up. Settled =
  terminal state, or 404 *with* a quarantine record — never a bare 404.
- **REMOVE keeps the retained detail**: after a successful REMOVE the
  detail endpoint still answers (retained history) — assert the `REMOVED`
  outcome + audit record, not a 404.
- **Live seed states are transient**: consumers drain QUEUED in seconds,
  and ACTIVE jobs finish within a minute — the live row spec therefore
  seeds its own job via template replay and asserts immediately (and
  needs no seed at all on a read-only instance).
- **Missing-vs-load-failed detail states**: the page distinguishes a 404
  (`ApiError` status 404 → “no longer available”) from a generic load
  failure. Mock detail errors are wrapped into `ApiError` in
  `client.fetchJob` (`mockCall`) so mock mode hits the same branch.
- **Live instance degradation**: after sustained live runs the SDK can
  start answering exporter 500s (“Could not yet find an adapter factory
  for …MetaModel”) while the bundle still reports Active. A clean
  `./scripts/deploy-local.sh` reinstall restores 200s — check this
  before debugging specs against a 500ing `meta`.
- **Docker baseline runs**: delete macOS `._*` AppleDouble files from any
  tarball fed to a Linux container — Playwright discovery matches
  `._visual.spec.ts` and fails parsing it.

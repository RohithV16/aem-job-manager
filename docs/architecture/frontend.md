---
title: "Frontend"
description: "React console layout, hooks, console state, shared views and styling rules."
category: "Architecture and security"
order: 3
---
# Frontend

The React console: how it is organized, where data comes from, where state lives, and where a new
field, hook, view or tab belongs. **The address bar names one job; `localStorage` holds how you are
looking at the queue** (the split is under [Console state](#console-state)). For the operator-facing
feature tour, keyboard shortcuts and requeue/retrigger workflows, see
[Using the console](../getting-started/console.md).

React 19 + TypeScript, TanStack Query for server state, TanStack Virtual for the job table, no
router library (routing is `lib/route.ts` over `history`), no CSS framework. The build is a single
IIFE bundle shipped inside an AEM clientlib. Package scripts live in `ui.frontend/package.json` and
run through CI; this guide covers structure and rules.

## Directory roles

| Path | Contains | Notes |
| --- | --- | --- |
| `src/api/client.ts` | Every HTTP call, `ApiError`, `jobQueryString`, CSV/export URL builders | The only module that calls `fetch` |
| `src/api/types.ts` | TypeScript mirror of `JobDtos` | Renames here fail `src/test/dtoContract.test.ts` |
| `src/api/mock.ts` | Hand-written responses for `?mock` | Development only (`import.meta.env.DEV`), tree-shaken from production (`api/mockVariant.ts` is imported at top level for variant query params) |
| `src/hooks.ts` | Most console query and mutation hooks, one file | Exceptions: shared-views query/writes and elevation mutations are called directly in `App.tsx`, and template fetches in `TriggerJobPage.tsx`; query keys, polling, timeouts and invalidation otherwise live here |
| `src/lib/*` | Logic and small browser helpers, one concern per module (`route`, `urlState`, `views`, `motion`, `columns`, `elevation`, `format`, `cursor`, `palette`, `actions`, `auditVocabulary`, `storage`, `announce`, `clipboard`, `keyboard`, `observability`, `rowmarks`, `topology`, `query`, `filters`, `toastStore`, `paletteStore`, ...) | Mostly pure; a few `use*` modules wrap DOM APIs and the toast/palette stores are small external stores. Behavior suites live under `src/test/` |
| `src/components/*` | One component per file, `.ajm-` class names | `App.tsx` composes `Sidebar`, `Topbar`, the pages (`JobsPage`, `AuditView`, `AboutView`, `AdminView`, `TriggerJobPage`); `JobsPage` mounts `JobDetailDialog`; `ToastHost` subscribes to the toast store |
| `src/styles.css` | The single stylesheet, tokens included | |
| `src/test/*` | Vitest suites, `setup.ts`, `fixtures.ts`, `apiClientMock.ts` | See [testing.md](../contributing/testing.md) |

Domain logic belongs in `src/lib` (mostly pure and callable without React; a few `use*` helpers
wrap DOM APIs); rendering belongs in `src/components`. `columns.ts` owns the grid template and
`query.ts` owns the single `Filters` → `JobQueryParams` mapping.

## Data flow

- **Route state** is parsed once by `useRoute()` (`lib/route.ts`); components read route state from
  that hook rather than parsing `window.location` themselves (other uses are non-routing: reload,
  sign-in link, copy-link and export URLs).
- **Server state** is TanStack Query only. No Redux/Zustand, and no component copies a server
  response into `useState` except as a derived projection.
- **Preferences** (filters, view, tab, theme, time zone, refresh interval, columns, density,
  announcer, pins) live in `localStorage` behind helpers. Motion follows the OS and is not stored.
- **Transient overlay and status state** lives in three small external stores: `lib/paletteStore.ts`
  for the command palette, `lib/toastStore.ts` for toasts, and `lib/statusStore.ts` for refresh/busy
  status in the topbar. Opening, dismissing or updating them therefore does not re-render `JobsPage`
  or `App`; `ToastHost` is the only toast subscriber.
- `?mock` mode serves shaped fixtures from `api/mock.ts` for the fetch paths it covers, gated on
  `import.meta.env.DEV`; `isMockMode(search, dev)` is the pure helper.

## Adding an API field

Five files, in order. The Java side is in
[testing.md](../contributing/testing.md#worked-example-add-a-field-to-topic).

1. **`src/api/types.ts`** — add the field, optional (`field?: T`) unless always sent.
2. **`src/api/client.ts`** — only for a new request parameter or endpoint; a response-only field
   needs nothing here.
3. **`src/hooks.ts`** — if caching or polling is affected, change the query key or `refetchInterval`.
4. **Component** — read it, and guard derived UI on server-sent capabilities/flags instead of
   re-deriving: `lib/actions.ts` consumes `allowedActions` and `blockedReasons` and never recomputes
   them.
5. **`core/src/test/resources/contract/dto-contract.json`** — if the field is on a DTO, update the
   fixture entry too or `dtoContract.test.ts` fails.

## Adding a hook

Most hooks live in `src/hooks.ts`, one per endpoint plus one per mutation (exceptions above).

- **Query key = resource + parameters.** `['meta']`, `['health']`, `['queue']`, `['diagnostics']`,
  `['quarantine']` are singletons; `['jobs', params]`, `['audit', params]`, `['job', id]` and
  `['views', instanceId]` carry parameters. Mutations invalidate by the first key element
  (including the retired `['stats']` prefix).
- **Singleton probes set `retry: 0`.** `useMeta`, `useHealth`, `useQueue`, `useDiagnostics` and
  shared views do not retry, so a failed poll cannot add latency to the next one; list, detail,
  audit, quarantine and pinned queries inherit the QueryClient default of one retry.
- **Polling is a function of visibility, payload and the auto-refresh preference, never a fixed
  timer.** Use `refetchInterval: () => (document.hidden ? false : interval)`. `useJob` stops once
  terminal, does not keep previous data (the popup must not show another job's actions while
  loading), and scales its non-terminal cadence with the preference
  (`min(10 s, max(5 s, autoRefresh))`). `usePinnedJobs` polls non-terminal pins at
  `max(10 s, autoRefresh)` and stops on a hidden tab, auto-refresh off or session expiry;
  `useMeta` polls at 30 s only while an elevation grant is live; `useJobs` runs a page-chain refresh
  (page 0 each tick plus one deeper page round-robin); `useQueue` is read once per static About
  visit without a background interval; `useDiagnostics` is `enabled`-gated.
- **Mutations invalidate; they do not patch the cache** (`['jobs']`, `['stats']`, `['quarantine']`,
  `['audit']`, each affected `['job', id]`).
- **Errors are `ApiError`.** `request()` throws `ApiError(status, code, message)` with the server's
  `error.code` (or `HTTP_<status>`), so callers branch on `status`/`code`, not message text. A 401, a
  redirect, or a 2xx HTML login page becomes `ApiError(401, 'SESSION_EXPIRED')`; other malformed
  2xx responses become `MALFORMED_RESPONSE`. `onSessionExpired` returns the shell to sign-in from any query,
  including CSV downloads (`downloadCsv` shares the timeout and session-expiry classification).
  `App.tsx` keeps the sign-in link's `resource` (page path plus `?job=`) so the open job survives
  signing in. Requests time out at `REQUEST_TIMEOUT_MS` (25 s); the list poll backs off on failure.
- **Mutating requests carry CSRF.** `request()` fetches `/libs/granite/csrf/token.json` and caches
  the token for ten minutes. A non-GET `403` is retried once only when it is an explicit CSRF
  rejection (`CSRF_INVALID` / `CSRF_UNAVAILABLE` or a CSRF error message); authorization `403`s
  (`ROLE_TOO_LOW`, `READ_ONLY`, `TOPIC_NOT_PERMITTED`, etc.) and non-JSON proxy `403`s are never
  replayed, and GETs never use the CSRF retry branch.

## Adding a filter, view or tab

**Filter dimension** (`lib/urlState.ts` owns `Filters`, `defaultFilters`, `FILTER_KEYS`;
`lib/query.ts` owns the request mapping): add it to `Filters`/`defaultFilters`, round-trip it in
`applyFilters`/`parseFilters` (and the explicit field list in `coerceFilters`), add it to
`FILTER_KEYS`, map it in `jobQueryFor` and `JobQueryParams`/`jobQueryString` in `api/client.ts` only
if the endpoint accepts it, and add a control in `Filters.tsx`. The persisted `owner`, `slaOnly` and `site` fields are round-tripped for stored
filters/saved views for compatibility, but `jobQueryFor` currently ignores them and no UI control
applies them; if site filtering is wired later, map `filters.site` to the server's `scope=site:<id>`
and document that behavior. `sameFilters` compares the serialized
query, so a new dimension counts as a change automatically.

**View**: built-in presets live in `BUILTIN_VIEWS` (`lib/views.ts`), ids matching the route's
`VIEW_PATTERN`; `applyViewFilters` keeps the current scope and topics. Team views live in the
repository store; there are no browser-local saved views. The selected view id and filters live in
`aem.jobmanager.view` / `aem.jobmanager.filters`, never in the URL. The command palette reads
`allViews(shared)`; the topbar **Views** dropdown lets every console role apply views and gives
administrators with effective writes the same save/edit/delete controls as Admin's saved-views
panel (non-admins see a disabled Save view button and the administrator-managed summary). Shared views are under
[Shared views and job links](#shared-views-and-job-links).

**Tab**: add the id to `TABS` in `lib/route.ts`, the `readTab()` whitelist in `lib/urlState.ts`,
the rail entry in `components/Sidebar.tsx` (Audit and Admin are gated on the administrator role or
`meta.capabilities.canViewAudit`; Trigger job is pinned directly under Jobs), the role guard and
render branch in `App.tsx`, and `TAB_LABEL` in `components/Topbar.tsx` for the breadcrumb. The
command palette iterates `TABS` automatically, subject to its Audit/Admin guard. Detail sub-tabs
(`phases`, `logs`, `properties`) are local state in `JobDetailPage.tsx`.

## Storage rules

| Key | Encoding | Owner / reader |
| --- | --- | --- |
| `aem.jobmanager.filters` | `{ v: 1, value: <Filters> }` | `lib/urlState.ts` via `lib/storage.ts` |
| `aem.jobmanager.view` | `{ v: 1, value: "<view id>" }` | `lib/route.ts` via `lib/storage.ts` |
| `aem.jobmanager.tab` | `{ v: 1, value: "jobs" \| "trigger" \| "audit" \| "about" \| "admin" }` | `lib/urlState.ts` via `lib/storage.ts` |
| `aem.jobmanager.theme` | `{ v: 1, value: "light" \| "dark" }` — explicit override only | `lib/theme.ts` |
| `aem.jobmanager.timezone` | `{ v: 1, value: "local" \| "utc" }` — display-only preference | `lib/timezone.ts` via `lib/storage.ts` |
| `spectrumTheme` | Spectrum's own JSON, e.g. `{"3782162603":"darkest"}` | AEM / Spectrum (read-only), `lib/theme.ts` |
| `aem.jobmanager.refresh` | `{ v: 1, value: <seconds> }` | `App.tsx` via `lib/storage.ts` `readStored`/`writeStored` |
| `ajm.<instanceId>.columns` / `.density` / `.announce` / `.pins` | JSON array / `comfortable`\|`compact` / `on`\|`off` / JSON array (cap 20) | `lib/columns.ts`, `lib/announce.ts`, `lib/pins.ts` |

- **The `{v, value}` envelope belongs to `lib/storage.ts`** (`STORAGE_VERSION = 1`); a different
  version is ignored, not half-read.
- **Theme follows Spectrum unless overridden.** An explicit `aem.jobmanager.theme` wins; otherwise
  `spectrumTheme` containing `darkest`/`dark` selects dark; the OS appearance is not consulted.
  `storage` and `focus` re-resolve the theme from storage, so an override set, changed or cleared
  in another tab is followed too (an override still wins over Spectrum).
- **Refresh** defaults to `30`; only `[0, 5, 10, 30, 60]` are accepted (stored in the versioned
  envelope).
- **Instance-scoped keys** use `ajm.<instanceId>.…` (default `unknown` before meta loads).
- **Never throw.** Every accessor is wrapped in `try/catch` with a default — private mode, a full
  disk or a malformed value is caught and falls back.
- **No `storage` events for data preferences.** A change in one tab does not re-filter another; only
  theme (both explicit overrides and `spectrumTheme`) and time zone are followed across tabs.
- A new preference: instance-specific → an `ajm.` key helper next to its owner; console-wide → use
  the `{v, value}` helpers from `lib/storage.ts` and define the key beside its owner. Do not invent
  a third pattern.

## Styling rules

One stylesheet, `src/styles.css`, imported once from `src/main.tsx`. No CSS modules, runtime
CSS-in-JS or utility framework.

- **Tokens are custom properties on `.ajm-shell` and `.ajm-portal`**, with the dark variant under
  `.ajm-shell--dark` / `.ajm-shell[data-theme='dark']` (and
  `html:has(.ajm-shell--dark) .ajm-portal` / `html:has(.ajm-shell[data-theme='dark']) .ajm-portal`).
  Component rules use `var(--ajm-…)`; a new color goes in both blocks. The shell declares
  `color-scheme: light` and dark switches both the shell and root to `dark`; native select chevrons
  are token-colored gradients rather than hex data URIs.
- **Scoping**: selectors are `.ajm-`-prefixed under the shell so the clientlib cannot restyle
  Granite. Outside that, the stylesheet only paints the `html`/`body` page background, the
  `html:has(.ajm-shell--dark)` bridge darkening AEM chrome, and a zero margin on the layout panel's
  shell. `.ajm-portal` wraps content portalled to `<body>` and re-establishes token scope.
- **Dark mode is keyed on both `.ajm-shell--dark` and `[data-theme='dark']`** (the shell sets both);
  motion is carried by the `data-motion="full|off"` attribute on `.ajm-shell`. Hover styles live
  under `@media (hover: hover) and (pointer: fine)` so taps do not latch hover tints.
- **Type tokens and row-height variables are rem; spacing uses px.** The type ramp is `--ajm-fs-2xs`
  … `--ajm-fs-xl` (0.6875/0.75/0.8125/0.9375/1.125/1.25 rem, i.e. 11/12/13/15/18/20 px at the default
  16 px root); `--ajm-fs-2xs` is the floor for functional text. There are no ad-hoc font sizes; the
  only literal `font-size: 16px` is the coarse-pointer trigger-input override.
- **Motion follows the OS only.** Decorative animation lives inside
  `@media (prefers-reduced-motion: no-preference)`; `[data-motion='off']` narrows it further. There
  is no stored motion preference or URL parameter. The motion budget (`lib/motion.ts`, enforced by
  `motion-budget.test.ts`) caps hand-written state-transition durations at 240 ms; continuous
  affordance tokens (`--ajm-t-spin`/shimmer/pulse, 900/1400/1600 ms) are exempt.
- **The row is a CSS grid** from `lib/columns.ts` (`gridFor(ids)`); hiding a column removes its
  track. Columns can be hidden/reordered from the Columns & density panel; `actions` stays trailing,
  required columns (`job`, `status`, `actions`) cannot be hidden, and order persists per instance.

The status filter is one control surface over two fields: `filters.states` (normalized buckets) and
`filters.rawStates` (raw Sling states, for the `Given up`/`Dropped` chips), both through
`lib/filters.ts` (`toggleState`). The five KPI count cells are read-only context (a
`role="group"` per count, no `aria-pressed` toggle) and count the window *before* the state filter
(`stateCounts`), so selecting Failed keeps the other four numbers steady. The strip remains mounted
with zero counts when a filter matches nothing, keeping its height stable. When a count moves,
`KpiStrip` marks the cell `data-changed="true"` for 240 ms in the facet's state color, unless
`summary.total` changed (the window changed, so the whole strip stays quiet). The first render never
marks; the tint survives reduced motion as a flat color. The mock computes `stateCounts` the same
way the server does.

**Responsive layout:** the console targets desktop (≥ 1280) first, then tablets (768–1199); below
900 px the rail auto-collapses, and the 720 px phone breakpoint keeps the same layouts in a narrower
column. At ≤720 px the expanded rail is an overlay drawer with a scrim: it closes on outside click,
`Escape` (returning focus to the toggle) and navigation. Coarse pointers get 44 px hit targets for
small controls, including search clear, preference selects, saved-view delete, pin removal and
columns move buttons.

- **Jobs table:** most fixed tracks in `lib/columns.ts` are `minmax(min, nominal)` pairs (the
  `sling` track is 104 px and `retries` 84 px), so a 1280 laptop compresses the eight default columns
  to their content minima (1004 px total) without horizontal scrolling or clipping Progress under
  Actions. Below 1020 px of table the row becomes
  a measured flex card (`@container (max-width: 1020px)`): job title/id + actions, then the topic
  path, then status/queue/age/retries/progress; secondary columns are hidden and cell `aria-label`s
  keep the grid semantics. The virtualizer re-reads mounted rows after `measure()` on density,
  column or container changes — calling `measure()` alone reset rows to the 56 px estimate and
  made card rows overlap.
- **Secondary tables:** below 1020 px the audit trail hides its header and lays each record out as
  a three-line grid (time/action/outcome/duration, actor/job/request, message); at 620 px it stacks
  into two columns. Parked compresses its four `minmax` tracks on tablets and becomes cards at
  620 px.
- **Other surfaces:** About stacks at 820 px, the rail auto-collapses at 900 px, and the job dialog
  is sized to the viewport.

**Overlay layers:** the console sits under `coral-shell-header` (`z-index: 10010`). Four tokens
carry the full-page overlay stack, and `--ajm-z-skip` lifts the skip link above AEM's header;
the mobile rail drawer and scrim still use local literal z-index values (35/34), and other
intra-shell layers use local literal values (2, 3, 12, 20, 30, 40):

| Token | Value | Element |
| --- | --- | --- |
| `--ajm-z-popup` | 10020 | job popup (`.ajm-dialog`) |
| `--ajm-z-palette` | 10030 | command palette backdrop |
| `--ajm-z-scrim` | 10040 | confirm / elevation dialogs |
| `--ajm-z-toast` | 10050 | toasts |
| `--ajm-z-skip` | 10060 | skip link |

Overlay Escape handling is bound in the **capture phase on `document`** (AEM's shell stops body-level
propagation); one shared `dialogIsOpen` predicate (`lib/keyboard.ts`) covers the console modals
(confirm/elevation), job popup, command palette and an open `coral-dialog`; `/` does not reach the
search box behind any of them while ⌘K may open the palette over the job popup. Dialogs are
portalled to `<body>` because
AEM's layout panel transform traps `position: fixed`. Dropdown triggers share one `ChevronDown` glyph
that flips while open; the collapsing rail stays anchored rather than re-centering its rows.

## Build and publish

CI builds the frontend in the Maven reactor; there is no manual publish step. Vite builds one IIFE
with stable names (`js/app.js`, `css/app.css`, `base: './'`, `cssCodeSplit: false`,
`inlineDynamicImports: true`, `target: 'es2022'`). Dynamic entry points are unsupported:
`scripts/publish-clientlib.mjs` clears `js/`, `css/` and `assets/` in
`ui.apps/.../clientlibs/jobmanager-dashboard/`, copies `dist/js/app.js` and `dist/css/app.css` (plus
optional `dist/assets/` if present), rewrites `js.txt`/`css.txt`, and prints raw and gzip sizes.

The clientlib descriptor sets `categories="[aem.jobmanager.dashboard]"`,
`jsProcessor="[min:none]"` and `allowProxy="{Boolean}true"`, and declares no `dependencies` — the
Granite/Coral libraries come from the dashboard page's clientlib `<head>` include. `min:none` is
deliberate: the bundle is already minified by Vite. `allowProxy` serves assets through
`/etc.clientlibs/aem-job-manager/clientlibs/jobmanager-dashboard/…`, while the console page lives
under `/apps/aem-job-manager/content/dashboard`. The Maven build binds the dependency audit
(`verify`), frontend build (`generate-resources`), typecheck and Vitest coverage (`test`) into the
reactor; the DTO contract suite runs inside Vitest. Building the `all` package therefore regenerates
the clientlib and fails on a failing test or coverage regression.

The generated clientlib (`js/`, `css/`, `js.txt`, `css.txt` under
`ui.apps/.../clientlibs/jobmanager-dashboard`) is gitignored and rebuilt on every Maven build:
`ui.frontend` runs the frontend build, which writes the bundle through
`ui.frontend/scripts/publish-clientlib.mjs` before `ui.apps` is packaged. Only the hand-written
`.content.xml` is tracked, so there is no committed copy that can go stale.

## Console state

| In the URL | In `localStorage` |
| --- | --- |
| `job=<job id>` — the open job, and **the only production state in the URL** | filter state (`aem.jobmanager.filters`) — filters are console state, never a link |
| `mock` — development-only (`import.meta.env.DEV`, compiled out of production) and preserved | tab last open (`aem.jobmanager.tab`), last applied view id (`aem.jobmanager.view`) |
| — | theme, time zone, refresh cadence, columns, density, announcer, pins |

**A URL is a link to one job; everything else belongs to the console.** Filters change constantly
and a shared URL would silently re-filter the recipient; shared triage screens are a *view* (see
[Shared views and job links](#shared-views-and-job-links)). Motion is neither stored nor in the URL:
the console follows the OS `prefers-reduced-motion` query.

`Filters` covers `scope`, `topics`, `states`, `rawStates`, `q`, `range`, `from`, `to`,
`site`, `owner`, `slaOnly`, `group`, `sort`, `order`, `pageSize`, `triage` (`site`, `owner` and
`slaOnly` are persisted but currently ignored by `jobQueryFor`; no control applies them). It is stored as one
object and validated on read by `coerceFilters`/`parseFilters` in `lib/urlState.ts`, so a corrupt or
foreign value falls back per field. Shared views store `JSON.stringify(filters)`; `filtersToQuery`
backs canonical comparisons (`sameFilters`, the filter bar's pristine check), and
`filtersFromQuery` is its test inverse.

- **First visit is pristine.** No stored filters → `defaultFilters`: no state filter, `range=24h`,
  `sort=state asc`, empty query string.
- **A returning visit lands where it left off.**
- **The URL is never console state.** `serializeRoute` writes `job` (and preserves dev-only `mock`)
  and nothing else; other query parameters do not affect the filters, tab or view.
- **Only the open job touches the URL.** Filters, tab and view update state and storage only;
  opening pushes a history entry, closing replaces it. Back never steps through filter keystrokes.
- **A history step keeps console state.** `popstate` re-reads the job id (forcing the Jobs tab when
  one is open) and leaves on-screen filters untouched.
- **Corrupt values fall back per field** through `parseFilters`.
- **Storage failure is not an error.** Every read returns `null`, every write is swallowed, and the
  console runs from defaults (plus any job named in the URL).
- **Each tab has its own copy.** `storage` events are not followed for data preferences.

Values are readable JSON (`JSON.parse(localStorage.getItem('aem.jobmanager.filters'))`); to reset
everything the console remembers, remove every `localStorage` key starting with `aem.jobmanager.` or
`ajm.`. The `{ v, value }` envelope ignores values from another schema version.

| Concern | File |
| --- | --- |
| Safe, versioned storage | `ui.frontend/src/lib/storage.ts` |
| Filters ⇄ stored/saved encoding | `ui.frontend/src/lib/urlState.ts` |
| Route (tab, filters, job, view) and history writes | `ui.frontend/src/lib/route.ts` |
| Motion level (OS-driven, not stored) | `ui.frontend/src/lib/motion.ts` |
| Contract tests | `ui.frontend/src/test/consoleState.test.ts`, `route.test.ts` |

`writeFilters()` persists filters; `serializeRoute` manages only the job parameter (preserving
other parameters such as `mock`). `route.ts` persists tab, filters and view on every state commit
and rewrites the URL only when the job id changes, so screen, storage and address bar cannot
diverge.

## Shared views and job links

A team's triage views are curated by administrators; `/conf/aem-job-manager/views` stores them and
**every console member** sees and applies the built-ins + shared views from the topbar **Views**
dropdown beside Preferences (available on every tab) and from the command palette; running a view
command from the palette also switches the shell to the Jobs tab so the applied view is visible. A link carries only the job id
(`?job=<id>`, percent-encoded so `+` survives; `/` stays readable because Sling job ids are date
paths), so a shared screen means the same rows and a shared link means exactly one job.
`serializeRoute` rewrites only console-owned parameters, so `?mock=1` survives.

| Kind | Stored | Who sees it | Editable |
| --- | --- | --- | --- |
| Built-in (`needs-triage`, `running-now`, `todays-failures`) | Code (`ui.frontend/src/lib/views.ts`) | Everyone | No |
| Shared | `/conf/aem-job-manager/views/<id>` | Everyone on the instance | **Admin with effective writes** (create/edit/remove) |

`ViewBar` groups saved entries under a "shared" heading. Only an administrator with effective write mode creates,
replaces or removes shared views; an administrator without writes sees the management controls
disabled with the reason, and non-admins see a disabled Save view button plus the
administrator-managed summary. `AdminView` mounts the management panel (`variant="panel"`, naming
each view's creator) and the topbar Views dropdown also wires save/edit/delete when the shell passes
the callbacks. Editing renames a saved view and can optionally replace its stored filters with the
current filters; the view id stays the same so the stored selection and active-view chip keep
working. When more than six views exist `ViewBar`
shows an inline search over name, description and creator. The servlet refuses `ROLE_TOO_LOW`
regardless. Built-in presets keep the current scope and topics; saved views restore every
dimension they were saved with.

A shared record stores `name`, `filters` (JSON string, max 4096 chars), `createdBy` and `savedAt`;
`id` is a slug (`^[a-z0-9][a-z0-9-]{0,31}$`). The server validates that `filters` parses to a JSON
object (`400 VIEW_FILTERS_INVALID` for malformed JSON, arrays, primitives or `null`, with no view
written; missing or blank fields are `400 BAD_REQUEST`)
and enforces case/whitespace-normalized name uniqueness across stored views against every id except
the record being updated (`409 VIEW_NAME_CONFLICT` before writing; legacy duplicate records stay
readable and same-id saves keeping their own name keep working). The console also keeps ids unique
against built-ins and existing views, giving name collisions a numeric suffix; names are capped at 40
and ids at 32. The **write** service user reads and writes the store (repoinit grants
`jcr:read,jcr:write,jcr:nodeTypeManagement` on that path only); the servlet exposes `GET` to any
viewer.

The endpoint is the `ApiResources.VIEWS` resource type
(`aem-job-manager/components/api/views`) with `@SlingServletResourceTypes(extensions = "json")`, so the client calls
`…/api/views.json` (a 404 on the bare path is expected). Full method/error contract:
[api.md — Shared views](../reference/api.md). In short: `GET` any viewer; `POST` upsert and
`DELETE` require the administrator role plus effective write mode (`403 ROLE_TOO_LOW` for
operators/viewers, `403 READ_ONLY` in read-only mode), `400 VIEW_TOO_LARGE` above 4096 chars,
`400 VIEW_FILTERS_INVALID` when `filters` is not a JSON object (malformed JSON, array, primitive or
`null`; missing/blank fields are `400 BAD_REQUEST`), `409 VIEW_NAME_CONFLICT` when another stored id already uses the same normalized name
(case-insensitive, whitespace collapsed; same-id updates and legacy duplicates keep working);
audited `VIEW_SAVE` / `VIEW_DELETE` INTENT-first; ids that fail the slug rule on save are
`400 VIEW_ID_INVALID`, bad names `400 VIEW_NAME_INVALID` (over 40 chars after normalization;
blank fields are `400 BAD_REQUEST`), unwritable stores
`503 VIEW_STORE_UNAVAILABLE`. An administrator may replace any view and the original `createdBy` is
preserved.

If the endpoint fails, the console keeps the built-in views available and shows a toast; it does not
block the jobs list or pretend shared views are empty, and a failed save is not queued. A shared view
is per-instance and respects each recipient's role/topic scope; filters are shared, permissions are
not. Covered by `route.test.ts`, `views.test.ts`, `viewBar.test.tsx`, `SharedViewStoreImplTest` and
`ViewsServletAemContextTest`.

## Trigger dashboard

The **Trigger job** page is a top-level tab (`TABS` includes `trigger`) pinned in the sidebar rail
directly under Jobs; it is a standalone `<main>` (`components/TriggerJobPage.tsx`) and is never
rendered inside `JobDetailPage` (page or popup). The operator picks a catalog topic (filtered to
`topicPrefixes`), optionally loads a template by job id or from a detail's "Trigger new job with
same params" handoff, edits typed parameter rows (text/number/boolean) and submits with a reason.
Changing the topic auto-prefills the last successful job on that topic when the form is clean
(empty, or untouched template rows); with typed edits it asks Replace mine / Keep mine instead of
overwriting. Template values are redacted/truncated by the server
(same `JobMapper` rules as job detail); untouched rows are not submitted — only edits travel as
overrides, with removed template rows in `removeKeys`, and the server merges against raw values.
Permission refusal reasons disable the whole form (viewer → role; read-only → mode). The page never
schedules anything.

The console does not schedule future work: `SCHEDULE` is not in `JOB_ACTIONS` and the backend
`scheduled` endpoint does not exist. The **Views** group is Jobs / Trigger job / Parked (Parked only
when quarantine is enabled); Audit, About and Admin are under **System**. The Trigger dashboard is
the only console path that creates a job from a chosen topic and parameters (Retry/Requeue act on
existing jobs).

## Pins, time zone, and sorting

- **Pins.** this browser's watch list (`lib/pins.ts`, `ajm.<instanceId>.pins`, cap 20). The
  pin toggle is on the job detail; `usePinnedJobs` resolves live state sharing the `['job', id]`
  query and polls only while non-terminal with auto-refresh on, at
  `max(10 s, autoRefresh)` rather than a fixed 10 s fan-out. The sidebar renders a Pinned section
  with open/unpin controls; a state change updates the snapshot and announces through the live
  region when announcements are enabled.
- **Time zone.** Preferences has a Local/UTC select (`lib/timezone.ts`); `lib/format.ts`
  caches `Intl.DateTimeFormat` per preference (UTC or browser local) and formats absolute stamps
  only. `AuditView`'s date-only filters use UTC calendar dates to match audit day buckets,
  independent of the display time zone. `formatDateZoned` supplies the
  zone-named tooltip `title` on detail Created/Started/Finished metadata and the audit Time cell.
- **Sortable headers.** only the columns with a server sort key (Created, Status, Topic,
  Duration) render a header button; they write the same `filters.sort/order` as the Sort select and
  set `aria-sort` on the active header. The header div stays the drag-reorder handle (the button
  stops `mousedown`). Non-sortable columns stay inert.
- **Triage views.** Team views apply for all roles from the topbar Views dropdown; administrators
  with effective writes can create, edit and remove saved views from both the dropdown and Admin.
  Status filters live in the filter bar's chip row; the KPI strip is read-only context.
- **Jobs CSV.** Export CSV in the jobs list header calls `…/api/list.csv` with the same filter
  query and is disabled when there are zero rows; over `limits.maxExportRows` it confirms with the
  cap and the available count before downloading the server-truncated file. Both paths fetch through
  `downloadCsv`, so HTTP/session/error responses are reported as an export failure notification.
- **Audit.** job id links open `?job=`; request id has a copy control; exact Job id /
  Request id inputs and Today / Last 24 hours / Last 7 days / My actions presets (a segmented
  control) set the existing filters; the CSV URL carries the same params. Filters and rows show
  human labels and tone classes from `lib/auditVocabulary.ts` (`List jobs`, `Stop requested`,
  `Cancelled (other)`, `Vanished`, `Expired`, `Elevation`, ...) instead of raw API enums; the
  responsive filter grid keeps Limit with the other fields, the footer is a live status, and a
  date hint explains that dates filter UTC calendar days (matching the audit day buckets) while
  timestamps render in the display time zone.
- **Notifications.** the Admin Notifications card renders `meta.relay` (channels configured,
  switches, cron validity, per-instance counters and last outcome; optional when not reported →
  "not reported"); no URLs or recipients are ever shown.
- **About and Admin.** About carries the read-only access summary and the detailed readiness,
  console-health, queue, diagnostics and reference panels. Admin is the detailed home for access
  capabilities, saved-view management and notifications, with a readiness summary pointing to
  About for the full rows. Both pages share the `.ajm-panel` section primitive and type scale.

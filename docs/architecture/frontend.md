# Frontend

The React console: how it is organised, where data comes from, where state lives, and where a new
field, hook, view or tab belongs. One sentence to hold onto: **the address bar names one job,
`localStorage` holds how you are looking at the queue** (the full split is in [Console state](#console-state)).

React 19 + TypeScript, TanStack Query for all server state, TanStack Virtual for the job table, no
router library (routing is `lib/route.ts` over `history`), no CSS framework. The build is a single
IIFE bundle that ships inside an AEM clientlib.

## Directory roles

| Path | Contains | Notes |
| --- | --- | --- |
| `src/api/client.ts` | Every HTTP call, the `ApiError` class, `jobQueryString`, the CSV/export URL builders | The only module that calls `fetch` |
| `src/api/types.ts` | The TypeScript mirror of `JobDtos` — interfaces consumed by the contract fixture | Renames here fail `src/test/dtoContract.test.ts` |
| `src/api/mock.ts` | Hand-written responses used when the URL has `?mock` | Development only: `?mock` is gated on `import.meta.env.DEV` and the module is tree-shaken from a production bundle |
| `src/hooks.ts` | **All** query and mutation hooks, in one file (there is no `hooks/` directory) | Query keys, polling policies, poll timeouts/backoff and invalidation all live here |
| `src/lib/*` | Pure logic, one concern per module: `route`, `urlState`, `views`, `motion`, `columns`, `elevation`, `format`, `cursor`, `palette`, `actions`, `storage`, `announce`, `clipboard`, `keyboard`, `observability`, `rowmarks`, `topology`, `query`, `filters`, `useDismissDetails`, `useMenuPlacement`, `useInertBackground`, `statusStore` | Behaviour suites live under `src/test/` |
| `src/components/*` | One component per file, `.ajm-` class names | `App.tsx` composes the shell: `Sidebar` (navigation and counts; Admin and Audit are admin-only), `Topbar` (preferences, writes, static signed-in identity chip — no saved views menu), the page (`JobsPage`, `AuditView`, `AboutView`, `AdminView`, which owns saved views under its admin-only settings); `JobsPage` mounts `JobDetailDialog` around `JobDetailPage` for the popup |
| `src/styles.css` | The single stylesheet, tokens included | 5.0k lines |
| `src/test/*` | Vitest suites, `setup.ts`, `fixtures.ts`, `apiClientMock.ts` | See [testing.md](../contributing/testing.md) |

`src/lib` is where logic goes, `src/components` is where it is rendered. A piece of behaviour that a
test should be able to call without React belongs in `lib/`: this is why `columns.ts` owns the grid
template and `query.ts` owns the single `Filters` →
`JobQueryParams` mapping.

## Data flow

```mermaid
flowchart LR
    URL["window.location"] --> Route["lib/route.ts<br/>RouteState {tab, filters, jobId, view}"]
    Route --> App["App.tsx"]
    App --> Meta["useMeta / useHealth"]
    App --> Jobs["JobsPage"]
    Jobs --> Hooks["useJobs(filters)<br/>hooks.ts (TanStack Query)"]
    Hooks --> Client["api/client.ts"]
    Client --> API[".model.json reads<br/>POST / DELETE servlets"]
    Jobs --> Views["JobTable · FiltersBar · KpiStrip<br/>JobDetailPage / JobDetailDialog · ConfirmDialog"]
    App -.->|"AdminView (admin-only)"| ViewBar["ViewBar → saved views"]
```

* **Route state** is parsed once by `useRoute()` (`lib/route.ts`) and passed down as props; components
  never read `window.location` themselves except through `lib/route.ts` and `lib/motion.ts`.
* **Server state** is TanStack Query only. There is no Redux/Zustand, and no component keeps a copy of
  a server response in `useState` except as a derived, memoised projection.
* **Preferences** (filters, view, tab, theme, refresh interval, columns, density, announcer)
  live in `localStorage` behind helpers, never inline in a component. Motion follows the OS and is
  not stored.

## Adding an API field

Five files, in this order. The Java side is in [testing.md](../contributing/testing.md#worked-example-add-a-field-to-topic);
the frontend half is steps 3–4 here.

1. **`src/api/types.ts`** — add the field to the interface, optional (`field?: T`) unless the server
   always sends it. `Capabilities`, `Job`, `ListResponse`, `Meta`, `Stats` are the big ones.
2. **`src/api/client.ts`** — only if the field needs a new request parameter or a new endpoint. For a
   response-only field there is nothing to do: `request<T>()` returns the parsed JSON body typed as
   `T`, so the interface is the contract.
3. **`src/hooks.ts`** — if the field affects caching or polling, change the query key or the
   `refetchInterval` function there, not in a component.
4. **Component** — read it. Guard derived UI on the capability/flags the server already sends rather
   than re-deriving rules: `lib/actions.ts` renders `allowedActions` and `blockedReasons` and never
   recomputes them, because a second copy of the policy is how the console used to show a button the
   endpoint would refuse.
5. **`core/src/test/resources/contract/dto-contract.json`** — if the field is on a DTO, the fixture entry changes too, or
   `dtoContract.test.ts` fails.

`?mock` mode exists for frontend work without an instance: `api/mock.ts` returns shaped responses for
every fetch. It is available only in a development build (`import.meta.env.DEV`); in production the
flag is compiled out and the module is tree-shaken from the bundle. `isMockMode(search, dev)` is the
pure helper and `isMockMode()` is exported so a component can tell.

## Adding a hook

Hooks live in `src/hooks.ts`, one per endpoint plus one per mutation. Conventions:

* **Query key = resource + parameters.** `['meta']`, `['health']`, `['queue']`, `['diagnostics']`,
  `['scheduled']`, `['quarantine']` are singletons; `['jobs', params]`, `['stats', params]`,
  `['audit', params]`, `['job', id]` carry the parameters in the key so a filter change is a new cache
  entry. A mutation invalidates by the *first* key element, so `['jobs']` covers every parameter set.
* **`retry: 0` on reads.** A failed poll must not add latency to the next one; the UI shows the error.
* **Polling is a function of visibility and of what the payload says**, never a fixed timer:

```ts
export function useQueue() {
  return useQuery({
    queryKey: ['queue'],
    queryFn: fetchQueue,
    staleTime: 15_000,
    refetchInterval: () => (document.hidden ? false : 30_000),
    retry: 0,
  });
}

export function useJob(id: string | null, autoRefresh = 0) {
  return useQuery({
    queryKey: ['job', id],
    queryFn: () => fetchJob(id as string),
    enabled: Boolean(id),
    // No keepPreviousData here on purpose: carrying the previous job into the drawer would show
    // another job's actions while the next detail loads.
    refetchInterval: (query) => {
      if (autoRefresh <= 0 || document.hidden) return false;
      const job = query.state.data;
      if (!job || job.terminal) return false;
      return 4_000;
    },
    refetchIntervalInBackground: false,
  });
}
```

  `useMeta` polls at 30 s *only while an elevation grant is live*;
  `useJobs` does not use the query's own interval at all — it runs a page-chain refresh in an effect:
  page 0 every tick, plus one deeper page per tick round-robin, so a deep scroll costs two requests
  per tick instead of one per page and the tail still converges (see the `useJobs` javadoc);
  `useDiagnostics` is `enabled`-gated because it is an administrator-only probe.
* **Mutations invalidate; they do not patch the cache.**

```ts
export function useJobAction() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: ({ action, jobIds, reason, at, requestId }) =>
      postAction(action, jobIds, reason, at, { requestId }),
    onSuccess: (_data, variables) => {
      void queryClient.invalidateQueries({ queryKey: ['jobs'] });
      void queryClient.invalidateQueries({ queryKey: ['stats'] });
      void queryClient.invalidateQueries({ queryKey: ['audit'] });
      variables.jobIds.forEach((id) => { void queryClient.invalidateQueries({ queryKey: ['job', id] }); });
    },
  });
}
```

* **Errors are `ApiError`.** `request()` throws `new ApiError(status, code, message)` with the server's
  `error.code` (or `HTTP_<status>` when the body has none), so a caller branches on `status` and
  `code`, not on message text. A 401, a redirected response, or a 2xx that is not JSON (AEM's expired
  session serves a 200 HTML login page) becomes `ApiError(401, 'SESSION_EXPIRED')`; `onSessionExpired`
  notifies the shell, which returns to the sign-in screen from any query, not only the first meta load.
  `App.tsx` keeps the sign-in link's `resource` (the page path plus `?job=`) so the open job survives
  signing in. Requests are bounded by `REQUEST_TIMEOUT_MS` (25 s) and the list poll backs off on
  failure. The elevation dialog shows `error instanceof ApiError ? error.message : "The elevation failed."`.
* **Mutating requests carry CSRF.** `request()` fetches `/libs/granite/csrf/token.json`, caches the
  token for ten minutes, retries once on a 403 for a non-GET, and never retries a GET.

## Adding a filter dimension

`lib/urlState.ts` owns the `Filters` interface, `defaultFilters` and `FILTER_KEYS`; `lib/query.ts`
owns the mapping to the request. To add `dimension`:

1. `Filters` + `defaultFilters` in `lib/urlState.ts`.
2. `filtersToQuery` / `filtersFromQuery` so it round-trips through storage and a saved view.
3. `FILTER_KEYS` so the delete-and-rewrite pass clears it.
4. `jobQueryFor` in `lib/query.ts` — and only if the endpoint accepts it. Dimensions the endpoint
   cannot filter on (`owner`, `slaOnly`, `site`) deliberately stay client-side refinements of the
   loaded window; inventing a server parameter for them would be a filter that does nothing.
5. A control in `Filters.tsx` that calls `onFilters`.

`sameFilters` compares the *serialised* query, so a new dimension automatically counts as a change —
that is why the comparison is not a hand-written field list.

## Adding a view

A **view** is a named filter preset, not a server object. Two kinds:

* **Built-in** — add an entry to `BUILTIN_VIEWS` in `lib/views.ts`. The id must match the route's
  `VIEW_PATTERN` (`^[a-z0-9][a-z0-9-]{0,31}$`); `applyViewFilters` keeps the current scope, so a view
  applied while looking at one vendor stays on that vendor.
* **Saved** — created by the operator and stored in this browser under `ajm.<instanceId>.views`
  (`readSavedViews`/`writeSavedViews`, cap `MAX_SAVED_VIEWS = 12`, name cap 40 chars). Nothing to add
  in code.

`ViewBar` renders `allViews(saved, shared)` and marks one `aria-current="page"`; the command palette
picks the same list up from `allViews` in `App.tsx`, so a new built-in appears in both places with no
extra wiring. The applied view id and its filters live together in console state (`aem.jobmanager.view`
and `aem.jobmanager.filters`), never in the URL: a shared link names only `?job=<id>`.

## Adding a tab

Five places, plus one automatic:

1. **`lib/route.ts`** — add the id to `TABS` (`['jobs', 'audit', 'about', 'admin'] as const`). `Tab`,
   `normalizeTab` derives from it, so an unreadable stored tab falls back to `jobs`.
2. **`lib/urlState.ts`** — add the id to the `readTab()` whitelist (it hardcodes the four ids today),
   otherwise a stored tab of the new id is read back as `jobs`.
3. **`components/Sidebar.tsx`** — the `pages` array in the System navigation (`audit` is gated on
   `meta.capabilities.canViewAudit`; jobs segments live in the `views` array).
4. **`App.tsx`** — the render branch (`tab === 'audit' ? <AuditView .../> : ...`). The default branch
   renders `JobsPage`.
5. **`components/Topbar.tsx`** — add the label to `TAB_LABEL`, which the breadcrumb reads; without
   it the crumb falls back to the console title.
6. **Automatic** — the command palette iterates `TABS`, so "Go to <tab>" appears for free.

A new *section inside* the jobs tab is different: `JobsPage.tsx` owns the table, the filters, the
paged table and the popup mount (`JobDetailDialog`); `JobDetailPage.tsx` owns the detail tabs
(`phases`, `logs`, `properties`) and renders either as the route's page or inside `JobDetailDialog`,
holding the selected tab in local `useState` because that choice is not worth a URL entry.

## Storage rules

Two namespaces, and which one you use depends on the lifetime of the value.

| Key | Encoding | Written by | Read by |
| --- | --- | --- | --- |
| `aem.jobmanager.filters` | `{ v: 1, value: <Filters> }` | `lib/urlState.ts` via `lib/storage.ts` | `lib/urlState.ts` |
| `aem.jobmanager.view` | `{ v: 1, value: "<view id>" }` | `lib/route.ts` via `lib/storage.ts` | `lib/route.ts` |
| `aem.jobmanager.tab` | `{ v: 1, value: "jobs" \| "audit" \| "about" \| "admin" }` | `lib/urlState.ts` via `lib/storage.ts` | `lib/urlState.ts` |
| `aem.jobmanager.theme` | `{ v: 1, value: "light" \| "dark" }` — explicit operator override only | `lib/theme.ts` via `writeThemeOverride` | `lib/theme.ts` via `readThemeOverride` |
| `spectrumTheme` | Spectrum's own JSON, e.g. `{"3782162603":"darkest"}` | AEM / Spectrum (read-only to the console) | `lib/theme.ts` via `isSpectrumDarkest` |
| `aem.jobmanager.refresh` | plain integer seconds | `App.tsx` via `writeRaw` in `lib/storage.ts` | `App.tsx` via `readRaw` |
| `ajm.<instanceId>.views` | JSON array of saved views | `lib/views.ts` | `lib/views.ts` |
| `ajm.<instanceId>.columns` | JSON array of column ids | `lib/columns.ts` | `lib/columns.ts` |
| `ajm.<instanceId>.density` | plain `comfortable` \| `compact` | `lib/columns.ts` | `lib/columns.ts` |
| `ajm.<instanceId>.announce` | plain `on` \| `off` | `lib/announce.ts` | `lib/announce.ts` |

Rules that follow from that table:

* **The `{v, value}` envelope belongs to `lib/storage.ts`** (`readStored`/`writeStored`/`removeStored`,
  `STORAGE_VERSION = 1`). It covers the three console-wide structured preferences — filters, the
  last applied view and the tab. A value from a different version is ignored, not half-read.
* **Theme follows Spectrum, unless the operator overrides it.** `lib/theme.ts` resolves the initial
  theme: an explicit `aem.jobmanager.theme` override (`light` or `dark`, written only when the
  operator uses the toggle) wins; otherwise a `spectrumTheme` value carrying `darkest` (or `dark`)
  selects the dark theme, and anything else defaults to light. The OS appearance is still not
  consulted. With no explicit override, the shell re-reads `spectrumTheme` on `storage`/`focus`.
* **Refresh is a bare-value exception**: `App.tsx` reads and writes it as a plain number through the
  guarded `readRaw`/`writeRaw` helpers in `lib/storage.ts`; a missing/blank refresh value defaults
  to `30`, `[0, 5, 10, 30, 60].includes(stored) ? stored : 30`.
* **Anything that can differ between two consoles on one origin is instance-scoped**, keyed
  `ajm.<instanceId>.…` and defaulting to `unknown` when meta has not loaded. Saved views, column
  layout, density and the announcer are in this family. Motion is not stored.
* **Never throw.** Every accessor is wrapped in `try/catch` and falls back to a default: Safari private
  mode, a full disk and a hand-edited value all throw from `localStorage`, and none of them is a reason
  for the console to stop loading.
* **No `storage` events for data preferences.** A change in one tab does not re-filter another: an
  operator watching a live queue should not have it move underneath them. The only listener watches
  `spectrumTheme` (and the theme override key) so an operator without an explicit override follows
  an AEM shell theme change.

A new preference: if it can differ per instance, add a `…StorageKey(instanceId)` helper next to its
owner (the `ajm.` family); if it is console-wide and structured, add a key to `lib/storage.ts`. Do not
invent a third pattern.

## Styling rules

One stylesheet, `src/styles.css`, imported once from `src/main.tsx`. No CSS modules, no runtime CSS-in-JS,
no utility framework.

* **Design tokens are custom properties declared on `.ajm-shell`**, and the dark variant is the same
  block re-declared under `.ajm-shell--dark`. `--ajm-bg`, `--ajm-surface{,-2,-3}`, `--ajm-border{,-strong}`,
  `--ajm-text/-muted/-faint`, `--ajm-accent{,-soft,-ink}`, `--ajm-success/-warning/-danger/-stopped`
  (each with a `-soft`, the ink colours for filled badges), `--ajm-radius`, `--ajm-shadow`, `--ajm-mono`,
  the timing tokens `--ajm-t-*`/`--ajm-ease*`/`--ajm-d-*` and `--ajm-row-h`. A component rule uses
  `var(--ajm-…)`; a new colour is added to **both** blocks, never inlined.
* **Scoping**: every selector is `.ajm-`-prefixed and lives under the shell, so the clientlib cannot
  restyle Granite. The only unprefixed rules are at the end of the file: the `html, body` background
  reset and the `html:has(.ajm-shell--dark) …` bridge that darkens the AEM chrome
  (`#GraniteShell`, `coral-shell`, `coral-shell-header`, `foundation-layout-panel`) — that bridge is
  the one place the console is allowed to touch the page around it. `.ajm-portal` is a wrapper, not
  a bridge: the job dialog and the command palette are portalled to `<body>` (AEM's layout panel
  carries a transform, which traps `position: fixed` inside it), and the wrapper re-establishes the
  token scope so the same rules style them outside `.ajm-shell`.
* **State is attributes, not classes**, where a stylesheet needs to branch: `data-theme="dark"` and
  `data-motion="full|off"` are set on `.ajm-shell` by `App.tsx`, and the shell also gets
  `ajm-shell--dark` for the token override.
* **Type is px, spacing is rem.** The type ramp (`--ajm-fs-2xs` … `--ajm-fs-xl`) is declared in
  `px` on purpose: the console is embedded in Granite's 13 px chrome and a root font-size change
  (200% zoom emulation) would otherwise leave the labels at 11–13 px while `--ajm-row-h: 3.5rem`
  doubled the rows to 112 px, which is a broken compromise rather than a graceful zoom. Rem rooms
  keep their scale with the operator's browser setting; the table's own density control covers the
  row height. Revisit this only together with a full rem ramp.
* **Motion follows the operating system and nothing else.** Decorative animation is declared only
  inside `@media (prefers-reduced-motion: no-preference)`, and `[data-motion='off']` — set when the
  OS asks for reduced motion — narrows it further. There is no stored preference, no URL parameter
  and no topbar control: the console cannot override what the operator's machine already asked for.
  The motion budget (`lib/motion.ts`, enforced by `motion-budget.test.ts`) still caps every
  hand-written duration at 240 ms.
* **The row is a CSS grid** whose template comes from `lib/columns.ts` (`gridFor(ids)`), so hiding a
  column removes its track instead of leaving a gap. The operator can hide columns and move any
  middle column up or down from the Columns & density panel, or drag a middle column header onto
  another header; `select` stays leading, `actions` trailing, and the order persists per instance.
  Table headers are static labels (no header sort controls); the Sort select in the filter bar
  remains the way to change ordering.

### One selection, two surfaces

The status filter is one value — `filters.states` — and two surfaces set it: the chip row in
`Filters` and the five count cells in the strip. Both write it through `lib/filters.ts`
(`toggleState`), so a press on a cell and a press on its chip are the same action with the same
result, and neither can show a selection the other does not have. The strip was read-only for a
while (F3) because its cells were buttons holding their own `aria-pressed`: there were fourteen
ways to set one filter, and a click on a cell persisted nothing, since the cell was never the thing
holding the filter. The fix was one owner, not an inert cell — `KpiStrip` now takes `selected` and
`onToggleState`, and `JobsPage` passes the same `filters.states` the chips read. A cell that is
selected is `aria-pressed="true"` and takes the accent the chips take.

What the strip must not do:

* **Click a count to clear everything.** The Total cell is gone rather than relabelled: it printed a
  fourth copy of the row count and wore it as the unlabelled "clear every status filter" button (F22).
  Clearing stays the labelled `All` chip.
* **Count the filtered list.** Every cell is counted over the window *before* the state filter
  (`stateCounts`), so selecting Failed cannot blank the other four. Clicking a cell therefore keeps
  all five numbers steady and moves the table underneath them.

### What the strip says when a count moves

`KpiStrip` compares the new `summary` with the last one it rendered and marks the cells that moved
with `data-changed="true"` for `MOTION_MS.flash` (240 ms). Two rules decide whether it marks at all:

* the first render is never a change, so nothing flashes on arrival;
* if `summary.total` changed, the **window** changed — a query, a topic, a new 24 hours — and the
  whole strip is new by construction. Marking it would acknowledge the operator's own action, so it
  stays quiet. The marker is for the other case: the same window, re-counted, and a job moved.

The marker paints `background-color` in the facet's own state colour (`--ajm-changed-tint`, mixed
14 % over the surface) and fades through a `background-color` transition inside the motion gate. It
is a colour, not a keyframe: an earlier `box-shadow` keyframe restarted whenever a poll landed
mid-flash and the cell blinked out for a frame, which is a transition's problem to not have. Under
reduced motion the same rule paints the tint flat with no animation, so the fact survives every
motion level.

The mock (`api/mock.ts`) therefore computes `stateCounts` over the window *before* the state filter,
exactly as the server does — without it the strip hides in every mock-mode session and none of the
above can be seen or captured.

### One chevron per dropdown

Every dropdown trigger ends in the same glyph — lucide's `ChevronDown` at 14 px in `--ajm-muted` —
and it flips while the panel it owns is open (`details[open] > summary .ajm-chevron`,
`[aria-expanded='true'] .ajm-chevron`). That covers the topbar menu (`Preferences`),
`Columns & density`, the job detail's `More actions` and the `Topics` trigger, plus the three filter `<select>`s (Scope, Window, Sort), which now carry the same
inline `ChevronDown` inside `.ajm-field__control--select`. Native `<select>`s cannot hold a
pseudo-element, so they get `appearance: none` and the same glyph from the component.

### The rail is anchored, not re-centred

`.ajm-rail` animates `flex-basis` 200 ↔ 56 px. What it must **not** do is move its rows: a collapsed
state that re-centres each item (`justify-content: center` + a narrower width) yanks every row to the
middle of the rail before the rail has moved, so the icons teleport ~144 px ahead of their container
and the labels shear to an ellipsis. The item keeps its left inset in both states, the rail clips
with `overflow: hidden` (its rows never scroll internally; the rail stays fixed while the content
column scrolls), and the label fades out at 90 ms while the rail is still ~100 px wide, so
the two motions read as one. The content column does re-flow when the rail hands it 176 px — that is
the layout doing its job, not a second animation.

### Overlay layers

The console is an embedded page under AEM's chrome, and `coral-shell-header` owns `z-index: 10010`.
Anything the console floats has to clear that instead of sitting inside the shell's stacking order: at
`1000`/`1100` the confirm scrim painted *under* the header, so an open dialog left the AEM search, app
launcher and avatar at full brightness — and clickable — over it. Four tokens carry the whole stack,
and no floating layer writes a literal `z-index` (in-flow stacking — a sticky table header, the rail,
the phone rail drawer — stays in the 2–40 range, far below AEM's chrome):

| Token | Value | Element |
|---|---|---|
| `--ajm-z-popup` | 10020 | job popup (`.ajm-dialog`) |
| `--ajm-z-palette` | 10030 | command palette backdrop — ⌘K still opens over the popup |
| `--ajm-z-scrim` | 10040 | confirm / elevation dialogs (`.ajm-modal-backdrop`) |
| `--ajm-z-toast` | 10050 | toasts, so a result announced from a dialog stays readable |

Two rules go with the stack:

* **Escape is bound in the capture phase, on `document`** — `ConfirmDialog`, `ElevationDialog`,
  `JobDetailDialog`, `JobDetailPage`. AEM's shell binds a body-level `keydown` handler that calls
  `stopPropagation`, so a bubble-bound listener on `document` never ran and Escape did nothing in a
  confirm dialog (a synthetic event closed it, a real key press did not). Capture runs ahead of the
  shell; the modal handlers still call `stopPropagation` so the key cannot also close the drawer
  underneath. One shared predicate (`dialogIsOpen` in `lib/keyboard.ts`) covers the confirm modal
  (`.ajm-modal`), the job popup (`.ajm-dialog__panel[aria-modal=true]`), the command palette
  (`[data-ajm-palette]`) and a `coral-dialog[open]` (the shell keeps one mounted permanently, so only
  `open` means it is showing); the job popup ignores itself while still yielding to a dialog/palette
  above it. `/` does not reach the search box behind any of them, while ⌘K may open the palette over
  the job popup.
* **Overlays are portalled to `<body>`** (`JobDetailDialog`, the action dialogs). AEM's Granite layout
  panel carries a transform, and a transformed ancestor turns `position: fixed` into a box positioned
  inside that panel instead of the viewport.

### Type scale

The console carries one six-step type ramp and nothing outside it:

| Token | Size | Used for |
|---|---|---|
| `--ajm-fs-2xs` | 11px | uppercase labels, pills, badges, table data, progress numerals — the floor for functional text |
| `--ajm-fs-xs` | 12px | secondary prose, `<small>`, chips, controls, detail lines under a row label |
| `--ajm-fs-sm` | 13px | body copy, table headings, page subtitles |
| `--ajm-fs-md` | 15px | section headings inside a panel |
| `--ajm-fs-lg` | 18px | page title |
| `--ajm-fs-xl` | 20px | the job detail title and the KPI values |

Rules that keep it a scale rather than a pile of numbers:

* **No literal `font-size` in a component rule.** Before this scale the file carried fifteen values —
  8, 9, 9.5, 10, 10.5, 10.56, 11, 11.44, 11.5, 11.52, 12, 12.5, 13, 13.33, 13.5 and 19px — and five of
  them sat inside one point of each other, so the hierarchy read as a single mushy size. A new value
  means a new step in the token block, argued for in the PR, not a number in a selector.
* **11px is the floor for anything functional.** Labels, table data, pills, timecodes and control
  text do not go below it, whatever the density. Writing a smaller number on the ramp does not launder
  the legibility problem.
* **`.ajm-mono` is a size, not a ratio.** It was `0.88em`, so it shrank with its parent and table data
  landed at 10.56px. Monospace here marks data, so it holds `--ajm-fs-xs` wherever it appears.
* **`<small>` is styled once**, on `.ajm-shell`/`.ajm-portal`, or it renders at the browser's 13.3333px
  — a size no step of the scale owns.

Two consequences worth knowing before changing it: the KPI strip keeps its value and its label on
one line — the count first, then the dot, then the uppercased state — so the five facets read left to
right as one row of numbers, and every count carries the same ink (`--ajm-text`) while the dot beside
the label carries the state colour, so a colour means one thing everywhere (status) and a zero is not
an alarm. The status chips carry the same dots as the pills for the same reason. A cell whose count
moved is tinted in its own state's colour (`--ajm-changed-tint`, STOPPED included).

## Design checks

The console is also checked as an interface, not only as code. [Impeccable](https://impeccable.style)
ships the detector:

```bash
npm run design:check                                   # source rules (JSX/TSX/CSS pattern rules)
npx impeccable detect http://localhost:5173/?mock=1    # rendered rules: tiny text, contrast, targets
```

The source scan cannot see contrast, rendered font sizes or tap targets; those need the dev server,
which serves the whole console from `src/api/mock.ts` when the URL carries `?mock` — no AEM instance
required. Run both before a UI change lands: the source scan reads pattern rules (stray accent bars,
banned palettes), the URL scan reads the pixels. `.impeccable/` holds the config and ignores; keep it
out of the clientlib.

## Build and publish

```bash
npm run build        # tsc --noEmit && vite build && node scripts/publish-clientlib.mjs
npm run dev          # vite on :5173, proxying the API and CSRF endpoint to localhost:4502
npm run preview      # serve dist/
```

`vite.config.ts` builds one IIFE with stable names — `js/app.js`, `css/app.css`, `base: './'`,
`cssCodeSplit: false`, `inlineDynamicImports: true`, `target: 'es2022'`. Dynamic entry points are not
supported: adding one means editing `js.txt` by hand.

`scripts/publish-clientlib.mjs` then copies `dist/js/app.js` and `dist/css/app.css` into
`ui.apps/src/main/content/jcr_root/apps/aem-job-manager/clientlibs/jobmanager-dashboard/`,
regenerates `js.txt` (`#base=js\napp.js`) and `css.txt` (`#base=css\napp.css`), and prints the raw and
gzip size of each. It deletes `js/`, `css/` and `assets/` first, so a removed asset does not linger.

The clientlib descriptor sets `categories="[aem.jobmanager.dashboard]"`,
`jsProcessor="[min:none]"` and `allowProxy="{Boolean}true"`; it declares no `dependencies` — the
Granite/Coral libraries come from the dashboard page's `<clientlibs categories="[coralui3,
granite.ui.coral.foundation,aem.jobmanager.dashboard]"/>` trey. `min:none` is deliberate: the bundle
is already minified by Vite, and a second pass through the clientlib minifier would rewrite it.
Because `allowProxy` is true, AEM serves the assets through `/etc.clientlibs/aem-job-manager/
clientlibs/jobmanager-dashboard/…`, while the console page itself lives under
`/apps/aem-job-manager/content/dashboard`.

In the Maven build, `ui.frontend/pom.xml` runs `npm ci --ignore-scripts` and `npm run build` at
`generate-resources`, `npm run typecheck` plus `npm run test:coverage` at `test`, and
`npm audit --audit-level=high` at `verify`, so `mvn clean install` regenerates the clientlib and
fails on a red test or a coverage regression. A frontend change therefore never needs a separate deploy step: build the
`all` package.

## Before you open the PR

```bash
npm run typecheck
npm test
npm run test:coverage    # must clear the thresholds in vitest.config.ts
```

The contract fixture check is part of `npm test` (`src/test/dtoContract.test.ts`), and the Java half runs
in `mvn -o -B -ntp -pl core test`. [testing.md](../contributing/testing.md) explains which layer should carry a new
behaviour.


---

## Console state

Where the console keeps what the operator has set, what the URL says, and what is left in
`localStorage`.

### The contract

| In the URL | In `localStorage` |
| --- | --- |
| `job=<job id>` — the open job, and **the only thing in the URL** | the filter state (`aem.jobmanager.filters`) — the filters are console state, never a link |
| `mock` — a development-only flag (`import.meta.env.DEV`; compiled out of production) | the tab last open (`aem.jobmanager.tab`), the last applied view id (`aem.jobmanager.view`) |
| — | the personal view list (`ajm.<instanceId>.views`), theme, refresh cadence, columns, density, announcer |

The rule the console follows: **a URL is a link to one job; everything else belongs to the console.**
An operator hands a colleague one job — `?job=<encoded id>` — and nothing else travels. Filters are
deliberately *not* in the address bar: an operator's filter choices are their own working state, they
change constantly while triaging, and encoding them in the URL means every screen an operator shares
silently re-filters the recipient. Shared triage screens are a *view* (a named, stored preset — see
[Shared views and job links](#shared-views-and-job-links)), not a URL full of parameters.

Motion is neither: it is not stored and not in the URL. The console follows the operating system's
`prefers-reduced-motion` query (`lib/motion.ts`), so there is no Motion control in the preferences
popover and no `?motion=` to adopt. A link that still carries one is ignored and the parameter is
dropped on the next route write.

#### The filter dimensions

`scope`, `topics`, `states`, `rawStates`, `vendor`, `q`, `range`, `from`, `to`, `site`, `owner`,
`slaOnly`, `group`, `sort`, `order`, `pageSize`, `triage` — the whole `Filters` object. It is stored
as one object through `writeStored`/`readStored` and validated on read by
`coerceFilters`/`parseFilters` in `lib/urlState.ts`, so a corrupt or foreign value falls back per
field instead of throwing. `filtersToQuery`/`filtersFromQuery` are used where a canonical query
string is needed — canonicalising view filters and route equality (`sameFilters` in `lib/route.ts`) —
not as the storage format. Neither encoding ever reaches the address bar.

### Storage keys

The key/encoding/writer table lives under [Storage rules](#storage-rules). Two points belong to the
state contract: the envelope `{ v, value }` covers filters, the tab, the last view and the theme
override (a value from another schema version is ignored rather than half-read), and team-wide views
are **not** in `localStorage` — they live under `/conf/aem-job-manager/views` (see
[Shared views and job links](#shared-views-and-job-links)).

### Behaviour

- **First visit is pristine.** No stored filters → `defaultFilters`: no state chips selected,
  `range=24h`, `sort=state asc`, and an empty query string. The console never pre-selects a preset
  before the operator asks for one.
- **A returning visit lands where it left off.** The stored filters are what loads, whether the URL
  is bare or names a job.
- **The URL is never console state.** `serializeRoute` writes `job` and nothing else; a `scope`,
  `state`, `q`, `view`, `motion` parameter or a `#/audit` fragment in an incoming link is legacy, is
  stripped from the address bar once, and the values that still have a home are migrated first
  (`adoptStoredState`): legacy filter parameters are written into `aem.jobmanager.filters`, and a
  legacy `#/audit` fragment is migrated into `aem.jobmanager.tab`, so an old bookmark keeps its
  filters and still opens the trail. `view` and `motion` are dropped; a hand-edited `#/tab` after load
  is also honoured through `hashchange`.
- **Only opening a job touches the URL.** Filters, the tab and the view update state and storage only;
  opening a job pushes a history entry so Back returns to the list, and closing one replaces it. Back
  never steps through filter keystrokes or tabs, because they were never entries.
- **A history step keeps the console state.** `popstate` re-reads the place (tab, job id) and leaves
  the filters exactly as they are on screen — reading them from the URL or from storage there would
  undo a filter the operator changed after that entry was written.
- **Corrupt or foreign values fall back per field.** `states: "FAILED"` (a string instead of a list)
  becomes `[]`; `range: "nonsense"` becomes the default; a valid `q` in the same object is kept. This
  is one validator — `parseFilters` — round-tripping the stored object through the same parameter bag
  the URL used.
- **Storage that refuses to work is not an error.** Private mode, a full disk and a disabled store all
  make `localStorage` throw; every read returns `null`, every write is swallowed, and the console runs
  from its defaults (plus whatever job the URL names). Every module that owns a key follows that rule —
  `lib/storage.ts` for the shared `aem.jobmanager.*` keys (including `App.tsx`'s theme and refresh
  cadence via `readRaw`/`writeRaw`), `lib/views.ts`, `lib/columns.ts` and `lib/announce.ts` for theirs.
- **Each tab has its own copy.** A change in one tab does not re-filter another; `storage` events are
  deliberately not followed, because an operator watching a live queue should not have it move
  underneath them.

### Editing a stored value by hand

The values are readable JSON, so a broken state can be inspected instead of guessed at:

```js
JSON.parse(localStorage.getItem('aem.jobmanager.filters'))
```

To reset everything the console remembers:

```js
Object.keys(localStorage)
  .filter((key) => key.startsWith('aem.jobmanager.') || key.startsWith('ajm.'))
  .forEach((key) => localStorage.removeItem(key));
```

### Where this lives in the code

| Concern | File |
| --- | --- |
| Safe, versioned storage | `ui.frontend/src/lib/storage.ts` |
| Filters ⇄ the stored/saved encoding | `ui.frontend/src/lib/urlState.ts` |
| Route (tab, filters, job, view) and the history writes | `ui.frontend/src/lib/route.ts` |
| Motion level (OS-driven, not stored) | `ui.frontend/src/lib/motion.ts` |
| Contract tests | `ui.frontend/src/test/consoleState.test.ts`, `route.test.ts` |

`writeFilters()` persists the filters; `serializeRoute` writes only the job id. `route.ts` calls both on
every commit, so what is on screen, what is stored and what the address bar says cannot diverge — and
the address bar can never carry a filter, because nothing writes one.

### Compatibility note

Personal views (`ajm.<instanceId>.views`) still store filters as a serialised object, which is why
`filtersToQuery`/`filtersFromQuery` remain. That is an internal encoding, not the URL contract — a view
saved before this change still loads, because the encoding it uses is unchanged.


---

## Shared views and job links

**What this answers**: how a team saves a triage view that another engineer can use, where those views
live, what a link carries, and what happens when the server is unavailable.

### The incident this fixes

An L2 engineer staring at "commerce jobs, last 6 hours, failed" during an outage needs the L1 engineer
on the other side of the call to see the same rows. Two things make that work, and neither of them is a
URL full of filter parameters:

1. **The screen is a view.** `POST /api/views.json` saves it under `/conf/aem-job-manager/views`, and
   every operator on the instance sees it in the view bar and the command palette — one click, the same
   filters, on any browser.
2. **The URL carries one thing: the job id.** `?job=<id>` is how one job is handed over. Anything an
   operator types into a filter box is their own working state and stays out of the address bar
   ([Console state](#console-state)), so a shared screen means the same rows for everybody, and a shared link
   means exactly one job.

### The link contract

| Parameter | Meaning |
| --- | --- |
| `job` | The open job (percent-encoded with `encodeURIComponent`, so `+` inside an id survives; `/` stays readable because Sling job ids are date paths) — the only thing a link carries |

That is the whole contract. `serializeRoute` writes `job` and nothing else, and rewrites only the
parameters the console owns, so `?mock=1` and other debugging parameters survive a job open. Applying a
view writes the filters to storage; it writes nothing to the URL. A legacy link that carries `scope`,
`state`, `q`, `view` or `motion` is migrated once on load (`adoptStoredState`): legacy filter
parameters are parsed and written into `aem.jobmanager.filters`, and a legacy `#/tab` fragment into
`aem.jobmanager.tab`; the parameters are then stripped so old bookmarks converge on the one contract.
`view` and `motion` are dropped.

### Views: three kinds

| Kind | Stored | Who sees it | Editable |
| --- | --- | --- | --- |
| Built-in (`needs-triage`, `running-now`, `todays-failures`) | Code (`ui.frontend/src/lib/views.ts`) | Everyone | No |
| Shared | `/conf/aem-job-manager/views/<id>` | Everyone on the instance | Operator+ (own), admin (any) |
| Personal | `localStorage` under `ajm.<instanceId>.views` | That browser | The operator (delete; **Save view** now writes a shared view) |

The bar says which is which ("shared" / "this browser"), because "where did my view go" is a
different question on another machine. A personal view whose name is taken by a shared one is not
shown twice: the shared record is the one the team sees.

The ViewBar is mounted only inside Admin settings (`AdminView`), which is visible to administrators;
the topbar no longer carries a Saved views menu, and non-admin roles neither see the control nor
query the views endpoint.

Built-in presets keep the list's current **scope and topics** when applied: an operator looking at one
vendor who clicks "Needs triage" means that vendor. Saved views restore every dimension they were
saved with.

### The shared store

```
/conf/aem-job-manager/views/<id>
    name      Commerce failures
    filters   {"scope":…,"states":["FAILED"],…}   (JSON string, max 4096 chars)
    createdBy alice
    savedAt   1765670400000
```

- `id` is a slug of the name (`^[a-z0-9][a-z0-9-]{0,31}$`), unique against built-ins and existing
  views; name collisions get a numeric suffix so two buttons never read the same.
- Names are capped at 40 characters, ids at 32.
- Written by the **write** service user (`aem-job-manager-write`), which the repoinit grants
  `jcr:read,jcr:write,jcr:nodeTypeManagement` on that path — nothing else under `/conf` is writable.
- Read by any authenticated viewer: the read service user already has `jcr:read` on
  `/conf/aem-job-manager`.

#### Endpoint

Everything lives on the `ApiResources.VIEWS` resource type (`aem-job-manager/components/api/views`),
registered with `sling.servlet.extensions=json` — so the client calls `…/api/views.json`. There is no
`sling.servlet.paths` binding anywhere in the bundle.

| Method | Behaviour |
| --- | --- |
| `GET …/api/views.json` | `{"views":[…]}` — any role ≥ viewer |
| `POST …/api/views.json` with `{id,name,filters}` | Upsert; requires the **operator role** (not an action flag — `canStop` is false whenever `allowStop` is off, and saving a view has nothing to do with stopping jobs) **and the effective write mode** (`readOnlyMode` off or a live per-user elevation; otherwise `403 READ_ONLY`); `400 VIEW_TOO_LARGE` above 4096 chars; audited `VIEW_SAVE` |
| `DELETE …/api/views.json?id=<id>` | The creator (or an admin), requires the effective write mode (`403 READ_ONLY` otherwise); audited `VIEW_DELETE` |

The servlet is registered with `sling.servlet.extensions=json`, so the path carries a `.json` suffix —
unlike the other write endpoints, which answer the bare resource path. The client uses the suffix
consistently (`api/client.ts`), and a 404 on the bare path is expected, not a deployment fault.

`filters` is the serialised filter object as a string, so the server never has to know what a filter
is and the console parses one format. An id that is not link-safe is refused with
`400 VIEW_ID_INVALID`, a blank or over-long name with `400 VIEW_NAME_INVALID`, and a store that cannot
be written with `503 VIEW_STORE_UNAVAILABLE` — the operator is told, and nothing is claimed to have
been saved.

A viewer may therefore *use* a shared view but not create one — the same line the console draws for
every other write. Replacing a view another operator created is an administrator action: the store
keeps the original `createdBy` on an update, so a view is never handed over.

### Degradation

If the views endpoint fails, the console keeps the personal list and shows a toast; it does not block
the jobs list and it does not silently pretend the shared views are empty. A shared view saved while
the endpoint is down is not queued for later — the operator is told it failed.

### Migration

The address-bar-filters release wrote filters (and `?view=`) into the URL. On load after this change,
`adoptStoredState` migrates them: legacy filter parameters are parsed and written into
`aem.jobmanager.filters` via `writeFilters`, and a legacy `#/tab` fragment is written into
`aem.jobmanager.tab` via `writeTab`. The parameters and fragment are then stripped from the address
bar, so an old bookmark opens with the filters and tab it named (plus the job it named). `view` and
`motion` have no stored home and are dropped; stored filters and saved views were always the durable
copy.

### Failure modes

| Symptom | Cause |
| --- | --- |
| A pasted link shows different rows | The recipient has a different `topicPrefixes` scope or role — filters are shared, permissions are not |
| Shared view missing for a colleague | They are looking at a different instance; `/conf/aem-job-manager/views` is per instance |
| `403` saving a view | The caller is a viewer, or replacing another operator's view by id |
| `400 VIEW_TOO_LARGE` | The serialised filter object exceeded 4096 characters — usually an enormous `q` |
| `503 VIEW_STORE_UNAVAILABLE` | The write service user cannot reach `/conf/aem-job-manager/views` (repoinit or the service mapping) |
| A toast saying shared views are unavailable | The `views.json` request failed; the bar falls back to this browser's list and the jobs table is unaffected |

### Testing it

- `ui.frontend/src/test/route.test.ts` — filters round-trip through the URL, a link beats stored
  filters, and a bare URL still uses them.
- `ui.frontend/src/test/views.test.ts` — slugging, name collision, sanitising an old saved view.
- `ui.frontend/src/test/viewBar.test.tsx` — the three kinds render in one bar, the shared payload is
  parsed, a personal duplicate is not shown twice, and a refused save keeps the form open.
- `SharedViewStoreImplTest` — create/list/reject a bad id, the size cap, ownership on update.
- `ViewsServletAemContextTest` — viewer `403` on save, operator `200`, cross-user delete `403`,
  admin delete `200`, plus the audit rows and the 503 path.

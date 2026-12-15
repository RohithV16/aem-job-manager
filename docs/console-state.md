# Console state: the job id in the URL, everything else in storage

Where the console keeps what the operator has set, what the URL says, and what is left in
`localStorage`.

## The contract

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
`docs/shared-views.md`), not a URL full of parameters.

Motion is neither: it is not stored and not in the URL. The console follows the operating system's
`prefers-reduced-motion` query (`lib/motion.ts`), so there is no Motion control in the preferences
popover and no `?motion=` to adopt. A link that still carries one is ignored and the parameter is
dropped on the next route write.

### The filter dimensions

`scope`, `topics`, `states`, `rawStates`, `vendor`, `q`, `range`, `from`, `to`, `site`, `owner`,
`slaOnly`, `group`, `sort`, `order`, `pageSize`, `triage` — the whole `Filters` object. It is stored
as one object through `writeStored`/`readStored` and validated on read by
`coerceFilters`/`parseFilters` in `lib/urlState.ts`, so a corrupt or foreign value falls back per
field instead of throwing. `filtersToQuery`/`filtersFromQuery` are used where a canonical query
string is needed — canonicalising view filters and route equality (`sameFilters` in `lib/route.ts`) —
not as the storage format. Neither encoding ever reaches the address bar.

## Storage keys

Shared across every console on the origin:

| Key | Value |
| --- | --- |
| `aem.jobmanager.filters` | `{ v: 1, value: <Filters> }` — the filter state the console opens with |
| `aem.jobmanager.tab` | `{ v: 1, value: "audit" }` — the tab the console opens on (`jobs` when absent or unreadable) |
| `aem.jobmanager.view` | `{ v: 1, value: "needs-triage" }` — the preset last applied |
| `aem.jobmanager.refresh` | the auto-refresh interval in seconds — a bare number, `0`/`5`/`10`/`30`/`60` (default 30 when absent, blank or not in the list) |
| `aem.jobmanager.theme` | `{ v: 1, value: "light" \| "dark" }` — explicit operator override; absent means follow `spectrumTheme` (`darkest` → dark, otherwise light) |
| `spectrumTheme` | AEM/Spectrum's own theme JSON; the console reads it but never writes it |

Per instance (`ajm.<instanceId>.<key>`, `unknown` when `meta` has not loaded):

| Key | Value |
| --- | --- |
| `ajm.<instanceId>.views` | **personal** views: id, name and the serialised filter object |
| `ajm.<instanceId>.columns` | visible column ids, order included |
| `ajm.<instanceId>.density` | `comfortable` \| `compact` |
| `ajm.<instanceId>.announce` | `on` \| `off` — the screen-reader announcer |

The envelope `{ v, value }` covers the three console-wide settings that need schema migration —
filters, the tab and the triage view — plus the theme override. The rest are a bare string, number
or JSON array. Refresh is still written through the guarded `readRaw`/`writeRaw` helpers in
`lib/storage.ts` (never raw `localStorage` calls), so `lib/storage.ts` remains the only module that
writes the shared `aem.jobmanager.*` keys; `lib/views.ts`, `lib/columns.ts` and `lib/announce.ts` own their own `ajm.*`
keys. A value from a different schema version is ignored rather than half-read: starting from
defaults is always safe, interpreting a stale shape is not. An old `aem.jobmanager.motion` or
`ajm.<instanceId>.motion` key is simply never read again (motion follows the OS).

Team-wide views are **not** here: they live under `/conf/aem-job-manager/views` and every operator
sees them (`docs/shared-views.md`). Nothing new was added to `localStorage` for them.

## Behaviour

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

## Editing a stored value by hand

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

## Where this lives in the code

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

## Compatibility note

Personal views (`ajm.<instanceId>.views`) still store filters as a serialised object, which is why
`filtersToQuery`/`filtersFromQuery` remain. That is an internal encoding, not the URL contract — a view
saved before this change still loads, because the encoding it uses is unchanged.

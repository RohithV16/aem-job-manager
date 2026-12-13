# Console state: the address bar first, storage as the fallback

Where the console keeps what the operator has set, what the URL says, and what is left in
`localStorage`.

## The contract

| In the URL | In `localStorage` |
| --- | --- |
| `scope`, `topic`, `state`, `raw`, `q`, `range`, `from`, `to`, `vendor`, `site`, `owner`, `slaOnly`, `group`, `sort`, `order`, `pageSize`, `triage` — the filter state | the last filter state, used **only** when a URL names no filter at all |
| `view=<id>` — the preset that produced those filters | the personal view list (`ajm.<instanceId>.views`) |
| `job=<job id>` — the open job | the theme, the refresh cadence, columns, density, the announcer |
| `#/audit`, `#/about`, `#/admin` — the page (a fragment, not a parameter) | — |
| `mock` — a development flag | — |

The rule the console follows: **the address bar is the view; storage only remembers where you left
off.** A filter set is a linkable fact: an L2 engineer staring at "commerce jobs, last 6 hours,
failed" during an outage has to be able to paste that screen into Slack. This reverses an earlier
decision that filters lived only in `localStorage` — shareability during an incident outranked a
tidier URL, and `docs/shared-views.md` records the reasoning and the view contract.

Motion is neither: it is not stored and not in the URL. The console follows the operating system's
`prefers-reduced-motion` query (`lib/motion.ts`), so there is no Motion control in the preferences
popover and no `?motion=` to adopt. A link that still carries one is ignored and the parameter is
dropped on the next route write.

### The filter dimensions

`scope`, `topics`, `states`, `rawStates`, `vendor`, `q`, `range`, `from`, `to`, `site`, `owner`,
`slaOnly`, `group`, `sort`, `order`, `pageSize`, `triage` — the whole `Filters` object. Serialising it
goes through one pair of functions (`filtersToQuery`/`filtersFromQuery` in `lib/urlState.ts`), so the
URL, the stored fallback and a saved view cannot describe different filter sets.

## Storage keys

Shared across every console on the origin:

| Key | Value |
| --- | --- |
| `aem.jobmanager.filters` | `{ v: 1, value: <Filters> }` — the **fallback** for a bare URL |
| `aem.jobmanager.view` | `{ v: 1, value: "needs-triage" }` — the last preset, for a bare URL |
| `aem.jobmanager.refresh` | the auto-refresh interval in seconds — a bare number, `0`/`5`/`10`/`30`/`60` (default 30) |
| `aem.jobmanager.theme` | `light` \| `dark` — a bare string, read by the shell before the first render |

Per instance (`ajm.<instanceId>.<key>`, `unknown` when `meta` has not loaded):

| Key | Value |
| --- | --- |
| `ajm.<instanceId>.views` | **personal** views: id, name and the serialised filter object |
| `ajm.<instanceId>.columns` | visible column ids, order included |
| `ajm.<instanceId>.density` | `comfortable` \| `compact` |
| `ajm.<instanceId>.announce` | `on` \| `off` — the screen-reader announcer |

The envelope `{ v, value }` covers only the two settings that need schema migration — filters and the
triage view. The rest are a bare string, number or JSON array: a theme or an interval cannot be
half-read, so an envelope would only add a failure mode. A value from a different schema version is
ignored rather than half-read: starting from defaults is always safe, interpreting a stale shape is
not. `lib/storage.ts` is the only module that writes the shared `aem.jobmanager.*` keys; `lib/views.ts`,
`lib/columns.ts` and `lib/announce.ts` own their own `ajm.*` keys. An old `aem.jobmanager.motion` or
`ajm.<instanceId>.motion` key is simply never read again.

Team-wide views are **not** here: they live under `/conf/aem-job-manager/views` and every operator
sees them (`docs/shared-views.md`). Nothing new was added to `localStorage` for them.

## Behaviour

- **First visit is pristine.** No stored filters and no filter in the URL → `defaultFilters`: no state
  chips selected, `range=24h`, `sort=created desc`, and an empty query string. The console never
  pre-selects a preset before the operator asks for one.
- **A returning visit lands where it left off.** A bare URL (or one that only names a job) resolves the
  stored filters, so a bookmark to the console still opens the screen the operator was using.
- **A link wins over stored state, as one unit.** A URL that names any filter *is* the filter state: a
  dimension it omits is that dimension's default, not "whatever this browser last used". Merging the
  two would show rows neither the sender nor the recipient asked for.
- **Default dimensions are omitted.** `serializeRoute` writes only what differs from `defaultFilters`,
  so a pristine list keeps a clean address and a filtered one is exactly as long as it needs to be.
- **A filter change replaces the history entry.** The URL does change now, but typing in `q` must not
  create fifty Back steps; filters `replaceState`, and only the deliberate moves — opening a job,
  switching tab — push an entry. Back therefore leaves the view instead of stepping through every
  keystroke.
- **A link written under the old contract still works.** Its filters stay where they are (in the
  address bar) instead of being copied into storage and stripped, which is what makes it shareable
  from the first load. The `view` it names is also remembered for the next bare visit.
- **Corrupt or foreign values fall back per field.** `states: "FAILED"` (a string instead of a list)
  becomes `[]`; `range: "nonsense"` becomes the default; a valid `q` in the same object is kept. This
  is one validator — `parseFilters` — round-tripping the stored object through the same parameter bag
  the URL used.
- **Storage that refuses to work is not an error.** Private mode, a full disk and a disabled store all
  make `localStorage` throw; every read returns `null`, every write is swallowed, and the console runs
  from the URL and its defaults. Every module that owns a key follows that rule — `lib/storage.ts` for
  the shared `aem.jobmanager.*` keys, `lib/views.ts`, `lib/columns.ts` and `lib/announce.ts` for theirs.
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
| Filters ⇄ query string, the stored fallback, `hasFilterParams` | `ui.frontend/src/lib/urlState.ts` |
| Route (tab, filters, job, view) and the history writes | `ui.frontend/src/lib/route.ts` |
| Motion level (OS-driven, not stored) | `ui.frontend/src/lib/motion.ts` |
| Contract tests | `ui.frontend/src/test/consoleState.test.ts`, `route.test.ts` |

`writeFilters()` persists only; it never touches the address bar, so persisting cannot erase the link
the operator is looking at. The route writes the URL, and `route.ts` calls both on every commit, so
what is on screen, what is stored and what the address bar says cannot diverge.

## Compatibility note

Personal views (`ajm.<instanceId>.views`) still store filters as a serialised object, which is why
`filtersToQuery`/`filtersFromQuery` remain. That is an internal encoding, not the URL contract — a view
saved before this change still loads, because the encoding it uses is unchanged.

# Console state: storage, not the address bar

Where the console keeps what the operator has set, and what the URL is allowed to say.

## The contract

| In the URL | In `localStorage` |
| --- | --- |
| `?job=<job id>` — the open job | the 17 filter dimensions (below) |
| `#/audit`, `#/about`, `#/admin` — the page (a fragment, not a parameter) | the selected saved view (`view`) |
| `?mock` — a development flag | — |

The rule the console follows: **the address bar names what you are looking at; storage remembers how
you got there.** Opening a job is a linkable fact and survives a copy-paste. A filter set is a
working preference and should not.

Motion is neither: it is not stored and not in the URL. The console follows the operating system's
`prefers-reduced-motion` query (`lib/motion.ts`), so there is no Motion control in the preferences
popover and no `?motion=` to adopt. A link that still carries one is ignored and the parameter is
stripped on the next route write.

### Filter dimensions stored

`scope`, `topics`, `states`, `rawStates`, `vendor`, `q`, `range`, `from`, `to`, `site`, `owner`,
`slaOnly`, `group`, `sort`, `order`, `pageSize`, `triage` — the whole `Filters` object, written as one
value so a dimension cannot be half-saved.

## Storage keys

Shared across every console on the origin:

| Key | Value |
| --- | --- |
| `aem.jobmanager.filters` | `{ v: 1, value: <Filters> }` — all 17 filter dimensions |
| `aem.jobmanager.view` | `{ v: 1, value: "needs-triage" }` — the triage preset |
| `aem.jobmanager.refresh` | the auto-refresh interval in seconds — a bare number, `0`/`5`/`10`/`30`/`60` (default 30) |
| `aem.jobmanager.theme` | `light` \| `dark` — a bare string, read by the shell before the first render |

Per instance (`ajm.<instanceId>.<key>`, `unknown` when `meta` has not loaded):

| Key | Value |
| --- | --- |
| `ajm.<instanceId>.views` | saved views: name → the serialised filter query string |
| `ajm.<instanceId>.columns` | visible column ids, order included |
| `ajm.<instanceId>.density` | `comfortable` \| `compact` |
| `ajm.<instanceId>.announce` | `on` \| `off` — the screen-reader announcer |

The envelope `{ v, value }` covers only the two settings that need schema migration — filters and the
triage view. The rest are a bare string, number or JSON array: a theme or an interval
cannot be half-read, so an envelope would only add a failure mode. A value from a different schema
version is ignored rather than half-read: starting from defaults is always safe, interpreting a
stale shape is not. `lib/storage.ts` is the only module that writes the shared `aem.jobmanager.*`
keys; `lib/views.ts`, `lib/columns.ts` and `lib/announce.ts` own their own `ajm.*` keys.
An old `aem.jobmanager.motion` or `ajm.<instanceId>.motion` key is simply never read again.

## Behaviour

- **First visit is pristine.** No stored filters → `defaultFilters`: no state chips selected,
  `range=24h`, `sort=created desc`. Persistence changes a *returning* visit, never the first one.
- **A returning visit lands where it left off** — filters and the triage view included.
- **A filter change does not add a history entry.** Because filters live in storage, the URL after a
  filter change is the URL before it; pushing one would create a Back step that appears to do
  nothing. Filter changes therefore `replaceState`, and only the moves that change the address bar —
  opening a job, switching tab — push an entry, so Back leaves the view instead of stepping through
  filters that no longer exist in the URL.
- **A legacy link wins once.** A URL that still carries `?state=…&range=…&view=…` is adopted
  into storage on load and then stripped from the address bar, so the old link works and the new
  contract holds immediately afterwards. A `?motion=` from the old preference model is ignored and
  stripped with it — motion is the OS's call now.
- **Corrupt or foreign values fall back per field.** `states: "FAILED"` (a string instead of a list)
  becomes `[]`; `range: "nonsense"` becomes the default; a valid `q` in the same object is kept. This
  is one validator — `parseFilters` — round-tripping the stored object through the same parameter bag
  the URL used.
- **Storage that refuses to work is not an error.** Private mode, a full disk and a disabled store all
  make `localStorage` throw; every read returns `null`, every write is swallowed, and the console runs
  from defaults. Every module that owns a key follows that rule — `lib/storage.ts` for the shared
  `aem.jobmanager.*` keys, `lib/views.ts`, `lib/columns.ts` and `lib/announce.ts` for theirs.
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
| Filtration ⇄ storage, legacy adoption, URL stripping | `ui.frontend/src/lib/urlState.ts` |
| Route (tab, job, view) and the history writes | `ui.frontend/src/lib/route.ts` |
| Motion level (OS-driven, not stored) | `ui.frontend/src/lib/motion.ts` |
| Contract tests | `ui.frontend/src/test/consoleState.test.ts`, `route.test.ts` |

`writeFilters()` persists and strips; `route.ts` calls it on every commit, so what is on screen and
what is stored cannot diverge.

## Compatibility note

Saved views (`ajm.<instanceId>.views`) still store filters by serialising the query string, which is
why `filtersToQuery`/`filtersFromQuery` remain. That is an internal encoding, not the URL contract —
a view saved before this change still loads, because the encoding it uses is unchanged.

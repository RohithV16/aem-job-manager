# Shared views and job links

**What this answers**: how a team saves a triage view that another engineer can use, where those views
live, what a link carries, and what happens when the server is unavailable.

## The incident this fixes

An L2 engineer staring at "commerce jobs, last 6 hours, failed" during an outage needs the L1 engineer
on the other side of the call to see the same rows. Two things make that work, and neither of them is a
URL full of filter parameters:

1. **The screen is a view.** `POST /api/views.json` saves it under `/conf/aem-job-manager/views`, and
   every operator on the instance sees it in the view bar and the command palette — one click, the same
   filters, on any browser.
2. **The URL carries one thing: the job id.** `?job=<id>` is how one job is handed over. Anything an
   operator types into a filter box is their own working state and stays out of the address bar
   (`docs/console-state.md`), so a shared screen means the same rows for everybody, and a shared link
   means exactly one job.

## The link contract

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

## Views: three kinds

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

## The shared store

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

### Endpoint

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

## Degradation

If the views endpoint fails, the console keeps the personal list and shows a toast; it does not block
the jobs list and it does not silently pretend the shared views are empty. A shared view saved while
the endpoint is down is not queued for later — the operator is told it failed.

## Migration

The address-bar-filters release wrote filters (and `?view=`) into the URL. On load after this change,
`adoptStoredState` migrates them: legacy filter parameters are parsed and written into
`aem.jobmanager.filters` via `writeFilters`, and a legacy `#/tab` fragment is written into
`aem.jobmanager.tab` via `writeTab`. The parameters and fragment are then stripped from the address
bar, so an old bookmark opens with the filters and tab it named (plus the job it named). `view` and
`motion` have no stored home and are dropped; stored filters and saved views were always the durable
copy.

## Failure modes

| Symptom | Cause |
| --- | --- |
| A pasted link shows different rows | The recipient has a different `topicPrefixes` scope or role — filters are shared, permissions are not |
| Shared view missing for a colleague | They are looking at a different instance; `/conf/aem-job-manager/views` is per instance |
| `403` saving a view | The caller is a viewer, or replacing another operator's view by id |
| `400 VIEW_TOO_LARGE` | The serialised filter object exceeded 4096 characters — usually an enormous `q` |
| `503 VIEW_STORE_UNAVAILABLE` | The write service user cannot reach `/conf/aem-job-manager/views` (repoinit or the service mapping) |
| A toast saying shared views are unavailable | The `views.json` request failed; the bar falls back to this browser's list and the jobs table is unaffected |

## Testing it

- `ui.frontend/src/test/route.test.ts` — filters round-trip through the URL, a link beats stored
  filters, and a bare URL still uses them.
- `ui.frontend/src/test/views.test.ts` — slugging, name collision, sanitising an old saved view.
- `ui.frontend/src/test/viewBar.test.tsx` — the three kinds render in one bar, the shared payload is
  parsed, a personal duplicate is not shown twice, and a refused save keeps the form open.
- `SharedViewStoreImplTest` — create/list/reject a bad id, the size cap, ownership on update.
- `ViewsServletAemContextTest` — viewer `403` on save, operator `200`, cross-user delete `403`,
  admin delete `200`, plus the audit rows and the 503 path.

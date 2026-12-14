# Shared views and shareable links

**What this answers**: why the filters are in the address bar, how a team saves a view that another
engineer can use, where those views live, and what happens when the server is unavailable.

## The incident this fixes

An L2 engineer staring at "commerce jobs, last 6 hours, failed" during an outage needs to paste that
view into Slack. If the filters live only in `localStorage`, the link carries a job id and nothing
else, and the L1 engineer who opens it sees their own last filter. The same gap makes "save view"
per-browser: the team cannot share the triage view the on-call rota relies on.

Two changes, one concern:

1. **Filters are in the URL.** `?scope=&topic=&state=&q=&range=&sort=&order=` are part of the
   address bar, so copy-paste is a real share.
2. **Views can be saved for the instance.** `POST /api/views.json` writes them under
   `/conf/aem-job-manager/views`, and every operator sees them.

## The URL contract

| Parameter | Meaning |
| --- | --- |
| `scope`, `topic`, `state`, `q`, `range`, `sort`, `order`, `from`, `to`, `site`, `owner`, `slaOnly`, `group`, `triage` | The filter state (`FILTER_KEYS` in `ui.frontend/src/lib/urlState.ts`) |
| `job` | The open job (percent-encoded with `encodeURIComponent`, so `+` inside an id survives) |
| `view` | The view id, so a link says which preset produced the filters |
| `#/audit`, `#/about`, `#/admin` | The tab |

Precedence on load: **a link wins over stored state, as one unit.** A search string that names any
filter *is* the filter state — a dimension it omits is that dimension's default — and a URL that
carries no filter parameter falls back to the stored filters, which keeps a legacy link and a plain
bookmark working.

`serializeRoute` rewrites only the parameters the console owns, so `?mock=1` and other debugging
parameters survive a filter change. Filter changes use `replaceState` (typing must not create fifty
history entries); opening a job uses `pushState`.

## Views: three kinds

| Kind | Stored | Who sees it | Editable |
| --- | --- | --- | --- |
| Built-in (`needs-triage`, `running-now`, `todays-failures`) | Code (`ui.frontend/src/lib/views.ts`) | Everyone | No |
| Shared | `/conf/aem-job-manager/views/<id>` | Everyone on the instance | Operator+ (own), admin (any) |
| Personal | `localStorage` under `ajm.<instanceId>.views` | That browser | The operator (delete; **Save view** now writes a shared view) |

The bar says which is which ("shared" / "this browser"), because "where did my view go" is a
different question on another machine. A personal view whose name is taken by a shared one is not
shown twice: the shared record is the one the team sees.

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
| `POST …/api/views.json` with `{id,name,filters}` | Upsert; requires the **operator role** (not an action flag — `canStop` is false whenever `allowStop` is off, and saving a view has nothing to do with stopping jobs); `400 VIEW_TOO_LARGE` above 4096 chars; audited `VIEW_SAVE` |
| `DELETE …/api/views.json?id=<id>` | The creator or an admin; audited `VIEW_DELETE` |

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

The old behaviour stored filters in `localStorage` and stripped them from the URL. On first load after
this change, `adoptStoredState` no longer moves filters out of the address bar: a legacy link keeps its
filters and becomes shareable from that point on. Stored filters remain the fallback for a bare URL.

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

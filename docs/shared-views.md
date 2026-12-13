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
2. **Views can be saved for the instance.** `POST /api/views` writes them under
   `/conf/aem-job-manager/views`, and every operator sees them.

## The URL contract

| Parameter | Meaning |
| --- | --- |
| `scope`, `topic`, `state`, `q`, `range`, `sort`, `order`, `from`, `to`, `site`, `owner`, `slaOnly`, `group`, `triage` | The filter state (`FILTER_KEYS` in `ui.frontend/src/lib/urlState.ts`) |
| `job` | The open job (percent-encoded with `encodeURIComponent`, so `+` inside an id survives) |
| `view` | The view id, so a link says which preset produced the filters |
| `#/audit`, `#/about`, `#/admin` | The tab |

Precedence on load: **a link wins over stored state**. A URL that carries no filter parameter falls
back to the stored filters, which keeps a legacy link working.

`serializeRoute` rewrites only the parameters the console owns, so `?mock=1` and other debugging
parameters survive a filter change. Filter changes use `replaceState` (typing must not create fifty
history entries); opening a job uses `pushState`.

## Views: three kinds

| Kind | Stored | Who sees it | Editable |
| --- | --- | --- | --- |
| Built-in (`needs-triage`, `running-now`, `todays-failures`) | Code (`ui.frontend/src/lib/views.ts`) | Everyone | No |
| Shared | `/conf/aem-job-manager/views/<id>` | Everyone on the instance | Operator+ (own), admin (any) |
| Personal | `localStorage` under `ajm.<instanceId>.views` | That browser | The operator |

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

| Method | Behaviour |
| --- | --- |
| `GET …/api/views` | `{"views":[…]}` — any role ≥ viewer |
| `POST …/api/views` with `{id,name,filters}` | Upsert; requires operator; `400 VIEW_TOO_LARGE` above 4096 chars; audited `VIEW_SAVE` |
| `DELETE …/api/views?id=<id>` | The creator or an admin; audited `VIEW_DELETE` |

A viewer may therefore *use* a shared view but not create one — the same line the console draws for
every other write.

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
| `403` saving a view | The caller is a viewer, or saving another user's view by id |
| `400 VIEW_TOO_LARGE` | The serialised filter object exceeded 4096 characters — usually an enormous `q` |

## Testing it

- `ui.frontend/src/test/route.test.ts` — filters round-trip through the URL, and a link beats stored
  filters.
- `ui.frontend/src/test/views.test.ts` — slugging, name collision, sanitising an old saved view.
- `SharedViewStoreImplTest` — create/list/reject a bad id.
- `ViewsServletAemContextTest` — viewer `403` on save, operator `200`, cross-user delete `403`,
  admin delete `200`.

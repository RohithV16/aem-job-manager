# HTTP API

Base path: `/bin/aem-job-manager`. Every endpoint requires an authenticated AEM session and a
caller who resolves to at least the viewer role. All responses are JSON unless stated otherwise.
Errors use:

```json
{ "error": { "code": "FORBIDDEN", "message": "The audit trail requires the administrator role." } }
```

## `GET /meta`

Returns everything the shell needs before its first query:

```json
{
  "title": "Jobs",
  "version": "1.0.0",
  "instanceId": "fb85589d-...",
  "generatedAt": "2026-12-10T01:12:46Z",
  "csrfTokenUrl": "/libs/granite/csrf/token.json",
  "user": { "id": "jdoe", "role": "operator" },
  "capabilities": { "role": "operator", "canStop": true, "...": "..." },
  "topics": [{ "topic": "com/mandg/import", "label": "Import", "vendorId": "oag" }],
  "vendors": [],
  "defaults": { "scope": "custom", "limit": 100 },
  "limits": { "maxLimit": 500, "maxBulkActions": 25, "maxExportRows": 5000 },
  "features": { "stop": true, "retry": true, "remove": false, "audit": false, "metrics": true },
  "readOnlyMode": false,
  "runModes": "author,dev"
}
```

## `GET /health`

`200` when the Sling `JobManager` service is available, `503` otherwise.

```json
{ "status": "UP", "version": "1.0.0", "instanceId": "fb85589d-...", "jobManagerAvailable": true, "uptimeMs": 2587141 }
```

## `GET /apps/aem-job-manager/content/dashboard/jcr:content/api/list.model.json`

This is a Sling Models Jackson exporter, not a path-bound servlet. The page resource
`jcr:content/api/list` has resource type `aem-job-manager/components/api/list`; the model
`JobApiExportModel` delegates to `JobQueryService`.

| Parameter | Meaning |
| --- | --- |
| `scope` | `custom` (default), `ootb`, `all`, `vendor:<id>` |
| `topic` | Exact topic; repeatable |
| `state` | `ACTIVE`, `QUEUED`, `SUCCEEDED`, `FAILED`, `STOPPED`; repeatable |
| `vendor` | Vendor id filter |
| `queue` | Queue name filter |
| `q` | Case-insensitive substring over id, topic, queue, result and properties |
| `from`, `to` | ISO-8601 instants |
| `limit` | Page size, capped by `maxLimit` |
| `cursor` | Offset cursor from a previous response |
| `sort` | `created` (default), `started`, `finished`, `duration`, `state` |
| `order` | `desc` (default), `asc` |
| `includeDetails` | `true` to include phases/log/properties on every row |

Response:

```json
{
  "jobs": [ { "id": "...", "topic": "com/mandg/import", "state": "FAILED", "progressPercent": 25, "...": "..." } ],
  "summary": { "total": 12, "active": 2, "queued": 1, "succeeded": 5, "failed": 3, "stopped": 1 },
  "topicGroups": { "custom": { "com/mandg/import": "Import" }, "ootb": {} },
  "topics": [],
  "vendors": [],
  "topicStatistics": [],
  "pagination": { "returned": 10, "available": 12, "hasMore": false, "cursor": 0, "truncated": false, "generatedAt": "..." },
  "warnings": [],
  "partial": false,
  "validStates": ["ACTIVE", "QUEUED", "SUCCEEDED", "FAILED", "STOPPED"],
  "capabilities": { "...": "..." },
  "generatedAt": "..."
}
```

The response carries a weak `ETag`. Send it back as `If-None-Match` to get `304 Not Modified` when
nothing changed. `Cache-Control: private, max-age=<queryCacheSeconds>` is set.

## `GET /apps/aem-job-manager/content/dashboard/jcr:content/api/detail.model.json?id=<jobId>`

Sling Models exporter for one job. Returns `phases`, `progressLog`, `properties`, `duration`,
`retryCount`, state flags and `topicLabel`. A missing or hidden job returns `404` JSON. Opening a
detail records a `VIEW` audit event when `auditDetailReads` is enabled.

## `GET /stats`

Returns `overall` counters, `topics`, `history` snapshots and a small `health` block. Used by the KPI
band and the 24-hour trend strip. Cached for `statsCacheSeconds`.

## `GET /vendors`

Returns the enabled vendor definitions. Credentials are represented only by
`credentialsConfigured`. `health` is not included; health is a separate lazy call from the UI. If
vendor health is disabled, the response still lists definitions.

## `GET /audit`

Administrator only.

| Parameter | Meaning |
| --- | --- |
| `from`, `to` | `yyyy-MM-dd`; defaults to the last 7 days |
| `action` | `LIST`, `VIEW`, `EXPORT`, `STOP`, `RETRY`, `REMOVE`, `REQUEUE`, `PURGE` |
| `actor` | Case-insensitive substring of the actor id |
| `jobId` | Exact job id |
| `outcome` | `OK`, `INTENT`, `STOPPED`, `STOP_REQUESTED`, `RETRIED`, `REMOVED`, `REQUEUED`, `CONFLICT`, `FORBIDDEN`, `ERROR`, `NOT_FOUND` |
| `limit` | 1–5000, default 500 |
| `format` | `json` (default) or `csv` |

The range is clamped to 90 days and records are read from newest to oldest.

## `POST /audit`

Administrator only. Purges audit day buckets older than `days` (default `auditRetentionDays`).

```json
{ "days": 90 }
```

Requires `Content-Type: application/json` and `CSRF-Token`.

## `POST /action`

Requires `Content-Type: application/json`, `CSRF-Token`, same-origin (when `Origin` is present) and a
body under 16 KB.

```json
{
  "action": "STOP",
  "jobIds": ["2026/10/27/15/18/fb85589d-..._1"],
  "reason": "Vendor endpoint is returning 503"
}
```

`action` is one of `STOP`, `RETRY`, `REMOVE`, `REQUEUE`. `reason` is required when
`requireReason=true` and must meet `minReasonLength`.
`jobIds` is limited by `maxBulkActions`.

Response:

```json
{
  "results": [
    {
      "jobId": "...",
      "action": "STOP",
      "outcome": "STOP_REQUESTED",
      "message": "A stop request was sent to the job.",
      "verified": true,
      "auditRecorded": true
    }
  ],
  "success": true,
  "message": "1 job updated."
}
```

Outcomes are per job. A batch is `success: true` only when every result is in
`STOPPED`, `STOP_REQUESTED`, `RETRIED`, `REMOVED` or `REQUEUED`.

## CSRF

The React client calls `GET /libs/granite/csrf/token.json` and sends the token as `CSRF-Token` on
every write. Granite's CSRF filter is the primary defence; `RequestGuard` adds content-type, origin
and body-size constraints so a misconfigured servlet exclusion is not a cross-site write path.

## Caching and concurrency

- List queries are cached for `queryCacheSeconds`; ETags make refreshes cheap.
- Auto-refresh is adaptive in the UI: 5 seconds while active/queued jobs exist, 20 seconds
  otherwise, paused while the document is hidden.
- Actions re-read the job before acting. A stale row returns `CONFLICT` or `NOT_FOUND`, never a
  silent success.

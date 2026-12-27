---
title: "HTTP API"
description: "Every endpoint: parameters, status codes, error codes, paging cursors and the allowedActions contract."
category: "Reference"
order: 1
---
# HTTP API

Base path:

```text
/apps/aem-job-manager/content/dashboard/jcr:content/api
```

Every endpoint is a resource under that tree. Most JSON reads are **Sling Models exporters** (append
`.model.json`); write endpoints, CSV exports and attestation/quarantine/views/trigger are
resource-type-bound servlets, so some of them serve JSON reads too. The bundle registers no
`sling.servlet.paths` endpoints, so nothing is reachable under `/bin/`.

Code layout by class type:

| Package | Contains |
| --- | --- |
| `…jobmanager.api` | `ApiResources` (shared endpoint resource-type constants) and `PhaseLog` — the **published** classes other bundles compile against |
| `…jobmanager.api.model` | every Sling Models exporter — reads |
| `…jobmanager.api.servlet` | every servlet — write endpoints, CSV/attestation exports and the attestation/quarantine/views/trigger JSON reads |
| `…jobmanager.api.support` | `ApiServlet`, `ApiSupport`, `ApiException`, `ApiParams`, `RequestGuard`, `RequestCorrelation`, `RequestCorrelationFilter`, `AuditRequest`, `Csv`, `ChatOpsRelay`, `JobActionPolicy` |
| `…jobmanager.api.service` | `ConsoleContext` interface |
| `…jobmanager.api.service.impl` | `ConsoleContextImpl` implementation |
| `…jobmanager.service` | service interfaces and shared value types |
| `…jobmanager.service.impl` | service `*Impl` implementations and `ServiceResolvers` |

The `api` package plus `model`, `audit`, `config`, `security` and `service` are what the bundle
exports (`core/pom.xml`); `api` is the only package documented as supported API for other bundles —
see [library-consumers.md](./library-consumers.md).

Each endpoint's resource-type registration selects its servlet or exporter; there is no
filter-based routing. A request-scoped filter only handles cross-cutting correlation, rate limiting
and access logging for this tree (see [Request id](#request-id-x-ajm-request-id) and
[Caching and concurrency](#caching-and-concurrency)).

| Endpoint | Kind | Role | Mutating |
| --- | --- | --- | --- |
| [`GET …/api/meta.model.json`](#get-apimetamodeljson) | exporter (`MetaModel`) | Any console role | No |
| [`GET …/api/health.model.json`](#get-apihealthmodeljson) | exporter (`HealthModel`) | Viewer+ | No |
| [`GET …/api/stats.model.json`](#get-apistatsmodeljson) | exporter (`StatsModel`) | Viewer+ | No |
| [`GET …/api/list.model.json`](#get-apilistmodeljson) | exporter (`JobApiExportModel`) | Viewer+ | No |
| [`GET …/api/list.csv`](#get-apilistcsv) | servlet extension `csv` | Viewer+ | No |
| [`GET …/api/detail.model.json?id=…`](#get-apidetailmodeljsonidjobid) | exporter (`JobApiExportModel`) | Viewer+ | No |
| [`GET …/api/audit.model.json`](#get-apiauditmodeljson) | exporter (`AuditModel`) | Administrator | No |
| [`GET …/api/audit.csv`](#get-apiauditcsv) | servlet extension `csv` | Administrator | No |
| [`GET …/api/explain.model.json`](#get-apiexplainmodeljson) | exporter (`ExplainModel`) | Viewer+ (Administrator for `?user=`) | No |
| [`GET …/api/attestation.model.json` / `.csv`](#get-apiattestationmodeljson-and-csv) | resource-type servlet | Administrator | No |
| [`POST …/api/action`](#post-apiaction) | servlet | Operator+ (Administrator for remove) | Yes — CSRF, reason |
| [`POST`/`DELETE …/api/elevation`](#post-apielevation-and-delete-apielevation) | resource-type servlet | POST Administrator; DELETE own grant any role, another user Administrator | Yes — CSRF |
| [`GET`/`POST …/api/quarantine`](#get-apiquarantine-and-post-apiquarantine) | resource-type servlet | GET Administrator; POST Operator+ redrive / Administrator redact | POST — CSRF |
| [`…/api/views.json`](#apiviewsjson) | resource-type servlet (`GET`/`POST`/`DELETE`) | GET any console role; POST/DELETE Administrator | POST/DELETE — CSRF |
| [`…/api/trigger.json`](#apitriggerjson) | resource-type servlet (`GET`/`POST`) | GET any console role; POST Operator+ | POST — CSRF |
| [`GET …/api/queue.model.json` / `.csv`](#get-apiqueuemodeljson-and-apiqueuecsv) | exporter + CSV servlet | Viewer+ | No |
| [`GET …/api/diagnostics.model.json`](#get-apidiagnosticsmodeljson) | exporter (`DiagnosticsModel`) | Administrator | No |

Cross-cutting conventions: [Request id](#request-id-x-ajm-request-id) ·
[CSRF](#csrf) · [Caching and concurrency](#caching-and-concurrency).

The page declares 15 child resources under `jcr:content/api` (including `views` and `trigger`).

Every endpoint requires an authenticated AEM session. Most require at least the viewer role; the
audit, attestation, diagnostics and quarantine-read surfaces require the administrator role
(each section states its gate). All responses are JSON unless stated otherwise.
Errors use:

```json
{ "error": { "code": "FORBIDDEN", "message": "The audit trail requires the administrator role." } }
```

A caller who cannot read the page resources gets a container-level `403`/`404` before any model or
servlet runs; an anonymous request gets `401` from the Sling authenticator. Per-user rate limits (in-memory per JVM/pod via `WeakHashMap`, not distributed across cluster nodes
and not a substitute for edge/WAF throttling) are 60 requests/minute for all console API reads
(`GET`/`HEAD`/`OPTIONS`) and 30/minute each for exports and writes; exceeding one answers
`429 TOO_MANY_REQUESTS` with a `Retry-After` header giving the remaining window seconds (1–60, 60 as
fallback).

## `GET …/api/meta.model.json`

Returns everything the shell needs before its first query:

```json
{
  "title": "Jobs",
  "version": "1.1.6-SNAPSHOT",
  "instanceId": "fb85589d-...",
  "generatedAt": "2026-12-10T01:12:46Z",
  "csrfTokenUrl": "/libs/granite/csrf/token.json",
  "user": { "id": "jdoe", "displayName": "Jane Doe", "email": "jdoe@example.com",
            "role": "operator", "groups": ["acme-jobs-operators"] },
  "capabilities": { "role": "operator", "canStop": true, "...": "...",
                    "topicPrefixes": ["com/acme"] },
  "topics": [{ "topic": "com/acme/import", "label": "Import" }],
  "defaults": { "scope": "custom", "limit": 100 },
  "limits": { "maxLimit": 500, "maxExportRows": 5000,
              "minReasonLength": 3, "auditRetentionDays": 90 },
  "features": { "stop": true, "retry": true, "remove": false, "requeue": true,
                "rerun": false, "quarantine": false, "requireReason": true,
                "audit": false },
  "elevation": { "active": false, "...": "..." },
  "impersonation": { "impersonating": false, "...": "..." },
  "readOnlyMode": false,
  "runModes": "author,dev",
  "environment": {
    "label": "Prod EU",
    "configured": true, "unresolved": false, "detail": "environment Prod EU"
  },
  "topology": {
    "profile": "sdk", "tier": "author", "mutableApps": true, "selfServiceConfig": true,
    "installPermitted": true, "packageManager": true, "cloud": false, "sdk": true,
    "author": true, "publish": false, "probeFailed": false,
    "detail": "run modes author,dev,sdk",
    "links": {
      "osgiConsole": { "enabled": true, "href": "/system/console" },
      "configMgr": { "enabled": true, "href": "/system/console/configMgr" },
      "crxDe": { "enabled": true, "href": "/crx/de" },
      "packageManager": { "enabled": true, "href": "/crx/packmgr" }
    }
  },
  "relay": { "enabled": false, "slack": false, "teams": false, "email": false,
             "emailDefault": true, "notifyFailures": true, "notifyOperations": true,
             "notifySuccesses": false, "successCron": "", "successCronValid": true }
}
```

`version` is the bundle version returned by `FrameworkUtil`. The example is abridged where marked
with `"..."`.

`environment` is the label stamp used in the header, every audit row and the audit/job CSV
`environment` column; the audit CSV file name also carries a sanitized stamp. `unresolved: true`
means a `$[env:...]` placeholder survived substitution: it is a configuration error, the console
shows a banner and readiness reports a FAIL. The console display, audit rows/CSV and download file
names map the placeholder to `unresolved`; `/meta` and `/health` still carry the literal configured
label string, which should be treated as misconfiguration.

`topology` is the deployment descriptor. `profile` is `aemaacs`, `sdk`, `ams` or `unknown`,
upgraded only on positive evidence (an unreadable probe degrades to `unknown`); `tier` is `author`
or `publish`. `links` is the only source the SPA may render instance-admin links from:
`enabled: false` carries a `reason` and hides the link. Flags are computed for the **caller** on
every request (only instance facts are cached), so a viewer sees `enabled: false` with
`needs console admin` while an administrator on the same SDK instance sees them enabled. An
`aemaacs` profile hides the OSGi console, config manager, CRX/DE and package manager for everyone,
with the platform named as the reason.

`limits.minReasonLength` is the rule the confirm and elevation dialogs enforce, and
`limits.auditRetentionDays` is the nightly retention window shown on the Audit and Admin views, so
neither number is hardcoded in the UI.

The action flags in `features` (`stop`, `retry`, `remove`, `requeue`) come from
`JobActionPolicy.gate(...)` — the same matrix behind every job's `allowedActions` and every write.
A viewer therefore receives `"stop": false` even when read-only mode is off. Do not recompute them
from `capabilities` and the configuration.

`relay` reports which outbound transports are configured: `slack`, `teams` and `email`,
plus `emailDefault: true` naming the channel an operator should configure first. It also reports
the event-class switches `notifyFailures`, `notifyOperations` and `notifySuccesses`, and the
validated `successCron`/`successCronValid`. For the Admin Notifications card it also carries
this-instance counters since start — `posted`, `refused`, `failed`, `sentSlack`, `sentTeams`,
`sentEmail`, `queued`, `cap`, `remaining`, `failureRemaining` — and the last delivery facts
`lastOutcome`, `lastErrorAt` and `lastError` (they reset on restart and are not cluster totals;
optional when not reported). It never returns a webhook URL, a recipient address or a credential — a webhook path
carries the token. `enabled` is the master switch; a transport is
enabled only by its own configuration (recipients or a valid webhook URL) — there are no channel
checkboxes. Failure notifications are immediate with redacted `.txt` logs attached for all email
recipients and a fixed 10-line chat excerpt, write operations are immediate with user id and
job details, and successes are batched on the configured cron digest. Delivery is asynchronous and
one-way: the response to a write never waits for it, and no inbound chat endpoint exists. See
[notifications.md](../operations/notifications.md).

`Cache-Control: no-store, private`.

## `GET …/api/health.model.json`

`200` when the console is serviceable, `503` when it is not. Top-level `status` is `UP` only for a
console `PASS`; a console `WARN` or `UNKNOWN` (no check could decide) yields `200` with
`status: "DEGRADED"`, and a console `FAIL` yields `503` with `status: "DEGRADED"`. A missing
`JobManager` is always `503 DEGRADED`. Monitor `status` (or the HTTP code); `monitor` repeats
`{key, degradedValues, reason}`, with `reason` naming the console verdict.

```json
{
  "status": "UP", "version": "1.1.6-SNAPSHOT", "instanceId": "fb85589d-...",
  "jobManagerAvailable": true, "uptimeMs": 2587141,
  "environment": { "label": "Prod EU",
                   "configured": true, "unresolved": false, "detail": "..." },
  "topology": { "profile": "sdk", "tier": "author", "...": "..." },
  "tier": "author",
  "readiness": {
    "status": "WARN", "fail": 0, "warn": 1, "generatedAt": "2026-12-11T08:00:00Z",
    "checks": [
      { "id": "groups", "label": "Console groups", "status": "PASS",
        "detail": "2 configured group(s) resolve on this instance (bring your own groups: the add-on creates none)", "fix": null },
      { "id": "prefixes", "label": "Topic prefixes", "status": "WARN",
        "detail": "These prefixes match no known topic: com/acme/ (known topics: 4).",
        "fix": "Remove the prefix or fix its spelling; a stale prefix is how a whole application's jobs go missing from scope=custom." }
    ]
  }
}
```

`readiness` is the readiness doctor: one row per thing that can break the console —
`groups` (FAIL when `viewerGroups`, `operatorGroups` and `adminGroups` are all empty on author,
naming all three keys, or when a configured group does not exist or malformed `topicOperatorGroups` entries exist; an empty single role list is a
WARN; empty lists are SKIPped on the read-only publish tier), `serviceUser` (the ServiceUserMapper mapping), `audit` (the service user can write
`/var/aem-job-manager/audit`), `prefixes` (a configured prefix matches no known topic; empty `topicPrefixes` still passes when `topicMappings` populate the custom scope), `topicMappings` (malformed `topicMappings` entries with an extra `|` or a blank topic part are ignored at runtime with a WARN and reported here as a WARN naming each raw entry and the `topic|Label` fix hint; an empty list is SKIP, valid entries are PASS), `ownership`
(two rules claim the topic; unsupported wildcard patterns WARN), `environment` (an unresolved placeholder), `ticketPattern` (an invalid
elevation ticket regex), `relayLinks` (a blank `environmentAuthorDomain` while notifications are enabled),
`relaySuccessCron` (the success digest is enabled with a blank or invalid cron), `auditSinks` (FAIL when the configured sinks could accept no record, WARN for unregistered ids or a sink-only setup with no durable store), `retention` (FAIL when `auditRetentionCron` is invalid, the schedule is suspended or no scheduled retention job exists; WARN when the schedule cannot be read, its cron differs or the last run failed or has been RUNNING >24h; SKIP when the JobManager is unavailable; PASS when scheduled and healthy) and `topology` (the
probe could not prove the platform). Each row is `PASS`, `WARN`, `FAIL` or `SKIP`; `fix` is null for
`PASS` and `SKIP` rows and named for failures/warnings. The same rows are exposed by `/api/health.model.json`.

The response also carries `console`: the console health report (`status`, `fail`, `warn`, `unknown`,
`generatedAt`, `rows[]` with `scope: console|platform`). There are no Sling `HealthCheck` services or
health tags; `console` rows describe this bundle and its audit sinks, while `platform` rows describe
readiness and queue wait SLO facts (PASS, WARN or UNKNOWN, not only WARN).

`edge` is **not reported**. Anonymous reachability is verified from outside AEM — a CI job or a
synthetic check curls the Dispatcher URL without a session — because an Author JVM behind IMS, a VPN
or egress rules cannot prove anything about the edge. The About panel explains the check; see
[operations.md](../operations/operations.md#dispatcher-protection).

## `GET …/api/list.model.json`

The page resource `jcr:content/api/list` has resource type `aem-job-manager/components/api/list`;
`JobApiExportModel` delegates to `JobQueryService`.

Reads are topic-scoped when `topicOperatorGroups` is configured: the list, statistics, topic
filter, `topicGroups` (`custom`, `ootb`, `all_system`), empty custom response `topics[]`, detail
lookup, CSV/JSON exports and `meta.model.json` topic list only include jobs/topics that match the
caller's `Capabilities.topicPrefixes` (administrators are unrestricted; a scoped caller sees an
empty scope as an empty result, never as "everything"). Out-of-scope detail lookups answer HTTP
`404 NOT_FOUND`; dry-run/apply report `NOT_FOUND` in `items[].reason`/`results[].reason` with HTTP
`200`, and `explain` returns HTTP `200` with `verdict.allowed: false` and
`verdict.reason: "NOT_FOUND"`. See
[topic-scoped-permissions.md — Topic-scoped permissions](../security/topic-scoped-permissions.md).

| Parameter | Meaning |
| --- | --- |
| `scope` | `custom` (default), `ootb`, `all`, `site:<id>`. `custom` means this console's configured topics only; with no `topicPrefixes` or `topicMappings` it is **empty on purpose** and says so in `notice` — it never falls through to scanning every topic. `site:<id>` scans all topics and keeps jobs whose ownership rule declares that site (even when `topicPrefixes`/`topicMappings` populate a smaller custom catalog). `all` is the explicit everything scope and does scan. The `topics[]` array in the response follows the scope: under `all` it lists every topic the job manager reports (plus anything configured), so a platform row can always be selected in the filter; under `custom` it lists only the topics that scope scans. Selecting a `topic=` filter narrows `jobs[]` but never shrinks `topics[]`, so the picker keeps every choice in scope. |
| `topic` | Exact topic; repeatable |
| `state` | Normalized bucket: `ACTIVE`, `QUEUED`, `SUCCEEDED`, `FAILED`, `STOPPED`; repeatable. `GIVEN_UP` and `DROPPED` are accepted as **raw-state** filters that narrow the `FAILED` bucket. `states` is accepted as an alias. Any other value is a `400` listing the valid values — it is never silently dropped. |
| `queue` | Queue name filter |
| `q` | Case-insensitive substring over id, topic, label, queue, the redacted result message, and property names plus redacted property values |
| `from`, `to` | ISO-8601 instants |
| `limit` | Page size, capped by `maxLimit` |
| `cursor` | Opaque keyset cursor (`nextCursorToken`) from a previous page. Integer offsets are refused with `400`. |
| `sort` | `created` (default), `started`, `finished`, `duration`, `state`, `topic`. With `order=asc`, `state` puts ACTIVE first, then QUEUED, then every terminal state as one group, newest created first inside each group; with `order=desc` the group order and chronology reverse (terminal → QUEUED → ACTIVE, oldest first). The console requests `sort=state&order=asc`. |
| `order` | `desc` (default), `asc` |
| `includeDetails` | `true` to include phases/log/properties on every row |
| `group` | `fingerprint` clusters identical failures. `jobs` then holds one sample per issue and `issues` carries the groups. |
| `fingerprint` | With `group=fingerprint`, returns the member jobs of that one issue. |

Response:

```json
{
  "jobs": [ { "id": "...", "topic": "com/acme/import", "state": "FAILED", "slingState": "GIVEN_UP", "progressPercent": 25, "...": "..." } ],
  "summary": { "total": 12, "active": 2, "queued": 1, "succeeded": 5, "failed": 3, "stopped": 1 },
  "stateCounts": { "total": 34, "active": 4, "queued": 2, "succeeded": 19, "failed": 6, "stopped": 3 },
  "topicGroups": { "custom": { "com/acme/import": "Import" }, "ootb": {}, "all_system": {} },
  "topics": [],
  "topicStatistics": [],
  "pagination": {
    "returned": 10, "available": 12, "hasMore": true,
    "nextCursorToken": "eyJ2IjoyLCJzIjoiY3JlYXRlZCIs...", "cursorExpired": false,
    "windowSize": 137, "truncated": false, "generatedAt": "..."
  },
  "issues": [], "group": null,
  "notice": null,
  "warnings": [],
  "partial": false,
  "validStates": ["ACTIVE", "QUEUED", "FAILED", "STOPPED", "SUCCEEDED", "GIVEN_UP", "DROPPED"],
  "capabilities": { "...": "..." },
  "generatedAt": "..."
}
```

`summary` counts the jobs matching every filter in the scan window, including `state` — it is not
just the current page. `stateCounts` is the opposite: per-state totals for the same window with the
`state` filter removed, so the status chips can show `12 failed` next to `19 succeeded` instead of
zeroing every other bucket. When no `state` filter is applied the two are equal. The extra pass that
fills `stateCounts` runs only when a state filter is present.

`from` and `to` are inclusive; an inverted range (`to` before `from`) is a `400`
"to must not be before from." — the same answer comes from the CSV export. The audit endpoints are
the deliberate exception: they swap an inverted range instead of refusing it
(`GET …/api/audit.model.json?from=…&to=…` with `from > to` returns the range reversed).

### `notice`: a served-but-empty answer

`notice` is null unless the answer is empty (or otherwise limited) **because of configuration**
rather than because there is nothing to show. It is an object `{code, message}`; the request
succeeded, so it is never an error and the HTTP status stays `200`. The message is repeated in
`warnings` so a client that predates the field still explains itself.

| `code` | Meaning | What the SPA does |
| --- | --- | --- |
| `NO_TOPICS_CONFIGURED` | `scope=custom` with an empty catalog: no `topicPrefixes` and no `topicMappings`. `jobs` is empty and no topic was scanned. | Shows a callout above the table with a link to All topics. |

`scope=all` never carries this notice: it is the explicit "scan everything" scope.

### Keyset paging

`pagination.nextCursorToken` is an opaque base64url cursor carrying the last row's sort key, job id
and the time it was minted, not an offset. The next page **seeks** past that key, so a job that is
created or removed between requests cannot shift the page and make it repeat or skip a row.

- The token also carries a hash of the filters and sort. A token from another query is **not**
  applied; the response sets `pagination.cursorExpired: true` and starts at the top instead of
  returning a subtly shifted page. The resolved time window is not part of that hash: a relative
  window advances on every request, and the keyset seek stays correct as rows enter or leave it.
- A token older than one hour is treated as expired.
- Integer offsets are rejected with `400` and a readable message - never reinterpreted.
- `pagination.available` is the number of rows that matched the filters; `windowSize` is how many
  jobs were pulled from Sling before in-memory filtering. They are reported separately.
- `pagination.truncated` is true only when the Sling scan window itself was truncated, never merely
  because a next page exists (`hasMore` / `nextCursorToken` express that), including under
  `group=fingerprint`.

### Failure clustering

`group=fingerprint` folds jobs in the `FAILED` bucket into one row per fingerprint (topic +
exception class + normalized result message + queue). The message is normalized first: ids,
timestamps, `/content/...` paths and numbers are replaced, so "Asset 12345 not found" and
"Asset 67890 not found" are the same issue. Exception classes are read from the message because the
Sling Job API does not expose the thrown class.

```json
{
  "group": "fingerprint",
  "issues": [
    { "fingerprint": "e0db0a1ea60d", "topic": "com/acme/import", "count": 20, "retained": 20,
      "truncated": false, "firstSeen": "...", "lastSeen": "...", "sampleJobId": "...",
      "sampleMessage": "Asset 12345 not found", "topicLabel": "Import",
      "sampleQueue": "default" }
  ],
  "jobs": [ { "id": "... (the sample of each issue)" } ],
  "summary": { "total": 34, "...": "..." },
  "pagination": { "available": 3, "returned": 3, "...": "..." }
}
```

The summary still counts **jobs**, not issues, so the footer total does not change when grouping is
switched on. `group=fingerprint&fingerprint=<id>` returns the members as normal `jobs` rows.

### State filters are pushed down to Sling query types

A `state` filter is not applied after a generic scan: it selects the Sling
`JobManager.QueryType`s that can contain those states, so the per-query limit is spent on jobs the
caller asked for.

| Requested | Query types scanned |
|---|---|
| no state filter | `ALL` + `HISTORY` |
| `ACTIVE` / `QUEUED` | that queue only |
| `SUCCEEDED` / `STOPPED` | that finished state only |
| `FAILED` | `ERROR` + `GIVEN_UP` + `DROPPED` |
| `FAILED` + a raw state | the raw state only (`GIVEN_UP` replaces the three) |
| an unrecognized state | none — the request is rejected with `400` (only the documented buckets and raw `GIVEN_UP`/`DROPPED` are accepted) |

When a scan hits the per-query limit, the response names the query type and the topic it cut
(`"The given_up window for Replication reached the 250 job limit; …"`), so a filtered result is never
silently incomplete.

### `state` is a bucket, `slingState` is the truth

`state` is the normalized bucket the summary, status counts and the original filters use. `FAILED` covers
every terminal failure Sling reports — `ERROR`, `GIVEN_UP` and `DROPPED` — so a consumer exception,
an exhausted retry budget and a queue drop are indistinguishable in `state` alone.

Every job also carries `slingState`, the raw `Job.JobState` (`ACTIVE`, `QUEUED`, `SUCCEEDED`,
`STOPPED`, `ERROR`, `GIVEN_UP`, `DROPPED`), or `UNKNOWN` when `getJobState()` returns null. Filtering
`state=GIVEN_UP` (or `state=DROPPED`) narrows the `FAILED` bucket to that one raw state; `state=FAILED`
still returns all three. An `UNKNOWN` job maps to the `FAILED` bucket in `state`, has `terminal:false`,
and its `allowedActions` list is empty so no action is offered on a job whose state it could not read.
`GET …/api/detail.model.json` returns the same `slingState` field.

Responses are never cached by the browser: every endpoint sends `Cache-Control: no-store, private`, and the
client keeps no response cache of its own. Identical list queries are memoized server-side for
`queryCacheSeconds` inside the bundle only.

### `allowedActions` and `blockedReasons`: one policy for the button and the endpoint

Every job carries the verdict of the server's action policy, for all four write actions, so the
console never has to guess and never offers a call the endpoint will refuse:

```json
{
  "id": "2026/12/10/20/9/fb85589d-..._1220",
  "state": "ACTIVE",
  "slingState": "ACTIVE",
  "allowedActions": ["STOP"],
  "blockedReasons": {
    "RETRY": "STATE_NOT_STOPPABLE",
    "REQUEUE": "TERMINAL",
    "REMOVE": "TERMINAL"
  }
}
```

- `allowedActions` — the actions the endpoint will accept **for this user, right now**. Render
  buttons from this array only.
- `blockedReasons` — only the blocked actions, each with a stable reason code that supplies the
  tooltip explanation.

Reason codes (stable, do not translate them client-side — map them to text):

| Code | Meaning |
| --- | --- |
| `OK` | Allowed. Appears as the `reason` in a dry-run plan, explain verdict or applied result; never in `blockedReasons`. |
| `READ_ONLY` | The console is frozen (`readOnlyMode=true`). Evaluated **before** the role, so a frozen console never reports a permission problem. |
| `TIER_READ_ONLY` | Not a `blockedReasons` code: it is the HTTP `403` `error.code` returned by every write endpoint on the publish tier before it resolves a job, regardless of `readOnlyMode`. On publish, capabilities clamp `writable=false`, so per-job `blockedReasons` use `READ_ONLY` instead. |
| `ROLE_TOO_LOW` | The role is below the level the action needs: `operator` for stop/retry/requeue, `admin` for remove. |
| `ACTION_DISABLED` | The fixed per-action switch (`allowStop` / `allowRetry` / `allowRemove` / `allowRequeue`) is off. In this build those switches are fixed `true` and are not exposed as OSGi configuration, so the code remains unreachable unless the implementation is changed. |
| `OOTB_PROTECTED` | Non-custom (platform) topic, such as `com/day/cq/*`, while `allowOotbOperations=false`. |
| `UNKNOWN_STATE` | `getJobState()` returned null; nothing can be decided from an unreadable state. |
| `STATE_NOT_STOPPABLE` | Stop needs `ACTIVE`/`QUEUED`; retry needs the `FAILED` or `STOPPED` bucket. |
| `TERMINAL` | Remove/Requeue need a finished job; this one is still active or queued. |
| `RETRIES_EXHAUSTED` | `retryCount >= numberOfRetries`, or Sling reported `GIVEN_UP`. |
| `TOPIC_NOT_PERMITTED` | The job's topic is outside the caller's `topicOperatorGroups` scope. Decided per job after the request-level gate and the `UNKNOWN_STATE` check, before the action's own state rules; administrators are never scoped. |

The same codes are returned by `POST …/api/action`: a request-level refusal is a `403` whose `error.code`
is `TIER_READ_ONLY`, `READ_ONLY`, `ROLE_TOO_LOW` or `ACTION_DISABLED`, and a per-job refusal carries
the code in `results[].reason`. An out-of-scope job is reported as `NOT_FOUND` (with no `previousState`) by
apply, dry-run plans and `GET …/api/explain`, the same answer as a missing job, so those endpoints
cannot be used to probe another team's jobs. `TOPIC_NOT_PERMITTED` is not returned by those
endpoints; it is the `403` from the trigger topic guard (quarantine redrive checks topic scope
first and returns `404 NOT_FOUND` for out-of-scope records, and `TOPIC_NOT_PERMITTED` can remain an
internal policy affordance code).

### Requeue lineage

A clone created by `REQUEUE` carries `ajm:requeuedFrom`, `ajm:requeuedBy`, `ajm:requeuedAt` and
`ajm:rootJobId` (the original job in the chain); platform bookkeeping (`event.job.*`,
`slingevent:`, `sling:`, `jcr:`, `rep:`) is never copied to it. The job DTO exposes them as `requeuedFrom`,
`requeuedBy`, `requeuedAt`, `rootJobId`, and the detail path adds `requeuedAs` - the clone this job
produced, resolved with a bounded lookup so the list does not pay for it.

Requeue is idempotent: a second `REQUEUE` of the same source returns
`outcome: "ALREADY_REQUEUED"` with the existing clone's id instead of creating another one. The fresh
guard scans up to 200 candidates per Sling query type; if the scan cap is reached without a match it
fails closed with `outcome: "ERROR"` and creates no clone rather than risk a duplicate.
Requeueing a job that already `SUCCEEDED` is refused with `RERUN_NOT_ALLOWED` unless
`allowRerun=true` in the configuration - re-running repeats side effects, so it is its own switch.

### Why a job is not running

Every job carries `createdInstance`, `targetInstance` and (when the platform can read it) a
`queueState` block:

```json
{
  "queueState": {
    "name": "default", "suspended": false, "topics": ["com/acme/*"], "pending": 12, "active": 0,
    "noHandler": false, "maxParallel": 5, "maxRetries": 3, "retryDelayMs": 0,
    "explanation": "Not processing now: 12 jobs ahead of it in the queue “default”."
  }
}
```

`suspended` is `queue.isSuspended()`; `pending` and `active` come from the queue's statistics; and
`noHandler` is true only when handler discovery is enabled and no registered
`JobConsumer`/`JobExecutor` claims the topic. The wording is deliberately "not processing now" plus
a cause - the console never calls a job broken. The detail page shows that banner **only for a job
that is still live**: a `SUCCEEDED`/`FAILED`/`STOPPED` job has left the queue, and the API's
explanation would describe a queue it is no longer in. `REQUEUE` into a suspended queue is refused with
`QUEUE_SUSPENDED`.

### Ownership annotations

Every job also carries `site`, `owner` and `slaBreached`. They are annotations resolved from
`/conf/aem-job-manager/ownership`; they never gate an action. `owner` is `Platform` for an
out-of-the-box Sling topic that no rule claims, and null for an application topic nobody owns.
`slaBreached` is true only when the owner published `slaMinutes` and the elapsed time from `created` to `finished` (or now while active/queued, so queue wait counts) exceeds that. Nested ownership prefixes are a valid hierarchy (the longest prefix wins);
only equal-specificity claims are reported as a conflict.

## `GET …/api/list.csv`

The current view as CSV, bound to the list resource type with the `csv` extension. It accepts the
same filters as `list.model.json` except `cursor` and `includeDetails`, and is capped by
`maxExportRows`. `X-Jobs-Returned` and
`X-Jobs-Available` report the export counts, and `X-Jobs-Truncated` is always present: `true` when the
Sling scan window was capped (`pagination.truncated`) or the export hit the row cap
(`available > returned`), `false` for a complete export. An export always records an `EXPORT` audit event (`auditExports` is fixed on in this build). The CSV carries no job properties, so redaction does not change it.
Columns:

```text
id,topic,topicLabel,state,slingState,created,finished,durationMs,queue,retryCount,
site,owner,slaBreached,environment
```

## `GET …/api/detail.model.json?id=<jobId>`

Exporter for one job. Returns `phases` (cards from the progress log, plus synthesized `Step N of M`
cards from the job's step counter, capped at 40), `progressLog`, `properties`, `duration`,
`retryCount`, state flags and `topicLabel`, plus the same `allowedActions` / `blockedReasons`
verdict as the list endpoint — evaluated for the requesting user, so the detail header and the
endpoint agree on which buttons exist. A missing or hidden job returns `404` JSON. Opening a detail
records a `VIEW` audit event when `auditReadOperations` is enabled (off by default).

The line format those phase markers use, and how a job writes one, is documented in
[phase-log-format.md](../architecture/phase-log-format.md).

A detail's `properties` map is redacted at the mapper: a top-level property whose name matches
`redactPropertyPatterns` (or the built-in credential rule) keeps its name and its value becomes the
literal `[REDACTED]`. Nested map keys are matched recursively against the same patterns and
collection/array values are scrubbed before being formatted. The JSON detail and console read the
same redacted DTO; no CSV export includes a job-properties column. See
[configuration.md](../getting-started/configuration.md) and
[property-redaction.md](../security/property-redaction.md) for the rules.

## `GET …/api/stats.model.json`

Returns `overall` counters, `topics`, a small `health` block, `capabilities` and `generatedAt`.
Available to external callers; the console itself does not call this endpoint for its status chips,
which use the list response's pre-filter `stateCounts` facet block instead.

For an unrestricted caller (no topic-scope rules configured, or an administrator), `overall` is
`JobManager`'s instance-wide statistics — it carries `{"scope": "instance", …, "note": "…"}` because
scope and topic filters **do not** apply to it. For a topic-scoped caller (`topicPrefixes`
non-null), `overall` is `{"scope": "filtered", "note": "…"}` plus only the counters derivable from
the caller's visible topics (`finished`, `failed`, `cancelled`, `processed`, `averageWaitingTime`,
`averageProcessingTime`, `lastActivated`, `lastFinished`); `active`, `queued`, `jobs` and `startTime`
are omitted because Sling's instance-wide snapshot cannot be split by topic. The list response's
`summary`/`stateCounts` are the filtered view. `topics[]` is filtered by `scope`, including
`scope=site:<id>` which keeps only topics whose ownership rule assigns that site.

## `GET …/api/audit.model.json`

Administrator only.

| Parameter | Meaning |
| --- | --- |
| `from`, `to` | `yyyy-MM-dd` UTC calendar days matching the audit day buckets; defaults to the last 7 days |
| `action` | Case-insensitive exact match; current values include `LIST`, `VIEW`, `EXPORT`, `STOP`, `RETRY`, `REMOVE`, `REQUEUE`, `PURGE`, `RETENTION`, `REDACT`, `REDACTED`, `REDRIVE`, `ELEVATION`, `JOB_TRIGGER`, `VIEW_SAVE`, `VIEW_DELETE`, `ATTESTATION_EXPORT`, `RELAY` |
| `user` | Case-insensitive substring of the full user column (for impersonation that is `<impersonator> as <effectiveUser>`) |
| `jobId` | Exact job id |
| `outcome` | Case-insensitive exact match; examples include `OK`, `INTENT`, `PARTIAL`, `BLOCKED`, `STOPPED`, `STOP_REQUESTED`, `RETRIED`, `REMOVED`, `REQUEUED`, `ALREADY_REQUEUED`, `ALREADY_APPLIED`, `CONFLICT`, `FORBIDDEN`, `ERROR`, `NOT_FOUND`, `REFUSED`, `RELAY_SENT`, `RELAY_FAILED` |
| `requestId` | Exact match on the correlation id carried in `metadata.requestId` |
| `limit` | 1–5000, default 500; `0` or negative normalizes to 500. A non-integer is a `400`, not a silently ignored parameter. |

The range is clamped to 90 days from `to`; records are read from newest to oldest.

Every record also carries the identity fields:

| Field | Meaning |
| --- | --- |
| `authenticatedAs` | The principal the credential belongs to. |
| `effectiveUser` | The repository user the request ran as. Equal to `authenticatedAs` unless a named impersonator claim identifies another principal. |

The response body:

```json
{
  "records": [], "total": 0, "truncated": false,
  "generatedAt": "…"
}
```

## `GET …/api/audit.csv`

Administrator only. Same filters as the JSON read; `limit` is ignored and the export runs up to `maxExportRows` (including configured values above 5,000, while the JSON read's own `limit` stays capped at 5,000). The response is `text/csv` with a `Content-Disposition`
attachment filename plus `X-Audit-Truncated`, `X-Audit-Total-Records` and `X-Audit-Returned-Records`
so a partial file can be detected. Columns are
`created,action,user,role,jobId,topic,outcome,message,remoteIp,durationMs,environment,authenticatedAs,effectiveUser`
— the two identity fields are appended after the existing columns so ordinary and impersonated
exports stay attributable without parsing `user`. Exports neutralize spreadsheet formulas and line
breaks (including both identity columns), and always record an `EXPORT` audit event (`auditExports` is fixed on in this build).

If the audit store cannot be read, `audit.model.json` and `audit.csv` answer
`503 AUDIT_UNAVAILABLE` rather than an empty page.

Successful reads are **not** audited by default. Opening a job detail writes a `VIEW` event and
listing jobs writes a `LIST` event only when `auditReadOperations` is `true`; with the shipped
default (`false`) no JCR row is written, because with many operators the read rows bury the writes.
Successful writes that pass the gateway and reach an endpoint's audit stage, their post-intent
outcomes, job-action gate/policy refusals, elevation, nightly retention purge, redrive, job
triggers and shared-view changes are recorded. Quarantine list and record reads are
administrator-only and are not audited. Request-level refusals rejected
before that audit stage (role, tier, CSRF, read-only and impersonation gateway guards on views,
elevation, trigger and quarantine) do not write an audit row. `AUDIT_UNAVAILABLE` fails closed
where the audit step is a pre-write INTENT; post-mutation outcome rows are
best-effort (a job action reports `auditRecorded: false` after the mutation).

Audit purging is **scheduled-only**: `AuditRetentionJobExecutor` is the sole caller of
`AuditService.purge(int)`, and there is no `POST …/api/audit` endpoint, manual purge control or relay
path. The nightly run writes a `PURGE` `INTENT` row, deletes day buckets older than
`auditRetentionDays` (default `90`, minimum `7`), records `OK`/`PARTIAL`/`ERROR`, independently sweeps
request idempotency records older than `requestRetentionHours` with a separate `RETENTION` row, and
audits one `ELEVATION` / `EXPIRED` row per lapsed holder before clearing each lapsed record. See
[operations.md](../operations/operations.md#scheduled-components).

## `GET …/api/explain.model.json`

Answers "why was this refused" from the **real** gate: the verdict is produced by
`JobControlService.plan`, the same method `dryRun:true` runs, so it cannot drift from the policy.

| Parameter | Meaning |
| --- | --- |
| `action` | `STOP`, `RETRY`, `REMOVE`, `REQUEUE` |
| `jobId` | The job to judge. `id` is accepted as an alias, so a job id copied out of a URL works. |
| `user` | Optional. Explain another principal; requires the administrator role |

```json
{
  "subject": { "user": "admin", "role": "admin", "grantedBy": "the built-in admin user (not a group membership)",
               "paths": [], "capabilities": { }, "note": "…" },
  "context": { "tier": "author", "readOnlyMode": true, "writable": false,
               "elevationActive": false,
               "impersonating": false, "effectiveUser": "admin", "authenticatedAs": "admin" },
  "verdict": { "allowed": false, "reason": "READ_ONLY",
               "failingCheck": "readOnlyMode (and no live elevation)",
               "message": "The console is in read-only mode. …",
               "previousState": "FAILED",
               "source": "JobControlService.plan (the same gate POST /api/action applies)" },
  "generatedAt": "…"
}
```

With no `action`/`jobId` the response carries the facts and `verdict.factsOnly: true` — it never
guesses. When the gate cannot run (`INVALID_REQUEST`, `GATE_UNAVAILABLE`), the verdict still has
`factsOnly: true`, with `allowed`/`reason` `null`, that `failingCheck` and an explanatory message.
`paths` lists the configured group and membership path for each role; `grantedBy` names the
effective one, or `none`.

## `GET …/api/attestation.model.json` and `….csv`

Administrator only. A point-in-time access attestation: every user and nested group that inherits a
console role, the IMS email (falling back to `rep:principalName` when no profile email exists), the membership path, and last activity from
the audit trail (bounded to 30 day buckets). The payload carries `generatedAt`, `snapshot:true`, the
note that it is **not signed**, and a `configHash` over the effective non-secret settings (including
topic prefixes, topic mappings, hidden topics, dynamic discovery, role/topic groups and action
switches) so two exports can be compared for drift.

```json
{ "generatedAt": "…", "snapshot": true, "configHash": "5f431b8df5b4c522…",
  "groups": ["acme-console-admins", "acme-console-operators"], "count": 1,
  "users": [ { "principalType": "group", "user": "acme-console-operators",
               "role": "admin", "path": "acme-console-admins" } ] }
```

The CSV form is the same data with `#` comment lines carrying `generatedAt`, `configHash` and the
snapshot note, so a reviewer can keep the file and re-derive the hash.

## `POST …/api/action`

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
`requireReason=true` and must meet `minReasonLength`. `jobIds` must contain exactly one job id;
zero or more than one id, or a blank id, is refused with `400 BULK_NOT_SUPPORTED`.

Response:

```json
{
  "results": [
    {
      "jobId": "...",
      "action": "STOP",
      "outcome": "STOP_REQUESTED",
      "message": "The stop request was accepted; the job is still ACTIVE and the consumer has not acknowledged it yet.",
      "verified": false,
      "pending": true,
      "auditRecorded": true
    }
  ],
  "success": true,
  "message": "1 job updated. 1 stop request still pending."
}
```

The response carries one result. It is `success: true` only when the result is in `STOPPED`,
`STOP_REQUESTED`, `CANCELLED_OTHER`, `RETRIED`, `REMOVED`, `REQUEUED`,
`ALREADY_REQUEUED` or `ALREADY_APPLIED`. `CANCELLED_OTHER` is a success: the job finished another
way and is no longer running.

Each result also carries `reason`, the policy code behind the outcome (`OK` when the action ran,
otherwise the same codes the job's `blockedReasons` uses). A per-job policy refusal is `FORBIDDEN`
for `OOTB_PROTECTED`, `READ_ONLY`, `ROLE_TOO_LOW` and `ACTION_DISABLED`, and `CONFLICT` for
`STATE_NOT_STOPPABLE`, `TERMINAL`, `RETRIES_EXHAUSTED`, `UNKNOWN_STATE`, `RERUN_NOT_ALLOWED` and
`QUEUE_SUSPENDED`. A request-level refusal
(write mode, role, per-action switch) is an HTTP `403` whose `error.code` is the reason code, and it
is audited as `FORBIDDEN` before anything is written.

### Dry run and idempotent submit

Two optional fields turn the endpoint into a plan/apply pair:

```json
{ "action": "STOP", "jobIds": ["..."], "reason": "...", "dryRun": true }
```

`dryRun: true` answers `200` with what *would* happen and writes nothing — no mutation, no audit
record:

```json
{
  "action": "STOP", "dryRun": true,
  "items": [{"jobId": "...", "action": "STOP", "allowed": true, "reason": "OK",
             "previousState": "ACTIVE", "slingState": "ACTIVE"}],
  "allowed": 1, "blocked": 0
}
```

`requestId` is a UUID that makes the call idempotent. The applied result is stored under
`/var/aem-job-manager/requests/<requestId>` (written by the service user, never readable by the
caller); a repeat POST with the same UUID returns the stored result with `"replayed": true` and
executes nothing.

| Situation | Answer |
|---|---|
| Same UUID, same action and job, already applied | `200` with the stored result, `replayed: true` |
| Same UUID, different action or job | `409` `REQUEST_ID_REUSED` |
| Same UUID, still being applied | `409` `REQUEST_IN_PROGRESS` |
| Store not writable or unavailable | `503` `REQUEST_STORE_UNAVAILABLE` (nothing executed) |
| Applied-marker read fails after claiming | `503` `REQUEST_STORE_UNAVAILABLE` (nothing executed): a fresh claim is released so the retry proceeds, a reclaimed claim is marked incomplete and fails closed |
| The action ran but the result could not be stored | `503` `REQUEST_STORE_UNAVAILABLE`; the claim is kept, and a retry re-runs nothing — the job already applied comes back as `ALREADY_APPLIED` |
| The action ran but its applied marker could not be recorded | `503` `REQUEST_STORE_UNAVAILABLE`; a retry with the same UUID is `409` `REQUEST_APPLIED_UNRECORDED` and executes nothing |
| `requestId` is not a UUID | `400` |
| The pod died mid-request | after 120 s the claim is reclaimable; the retry **skips** the job already marked applied and reports it as `ALREADY_APPLIED` |

A stop that is still *pending* — not yet observed to take effect — answers **`202`** and the
client should keep polling. Every other answer is `200`, with `results[]` and
`summary {applied, skipped, failed}`.

Stop outcomes are observations, not intentions:

| Outcome | Meaning |
|---|---|
| `STOPPED` | the job was re-read and is `STOPPED` |
| `CANCELLED_OTHER` | it finished another way (succeeded, failed, given up); `observedState` says how |
| `STOP_REQUESTED` | still active/queued after the observation window — `pending: true` |
| `ALREADY_APPLIED` | an interrupted earlier attempt of this request already applied it; nothing was executed again |
| `VANISHED` | the job disappeared before the stop could be observed; never reported as success |

Results carry `previousState` and, where known, `observedState` (a missing or out-of-scope job has
`previousState: null`); audit rows also record both.

## `POST …/api/elevation` and `DELETE …/api/elevation`

Break-glass: an administrator turns writes on for a bounded window; `DELETE` ends the caller's own window (another user's window requires an administrator).

```json
{ "reason": "Release window for CHG-1234", "ticket": "CHG-1234", "minutes": 30 }
```

`minutes` is clamped to 5–120 (`maxElevationMinutes` is fixed at 120 in this build and is not an
OSGi setting; the code's absolute bounds are 5–240). The response carries the new state and the
recomputed capabilities, because enabling writes changes `capabilities.writable` and with it every
job's `allowedActions`; the console refetches meta and the jobs/job-detail/stats/quarantine queries
immediately on grant or revoke so those action flags do not stay stale until the next poll:

```json
{ "changed": true,
  "elevation": { "active": true, "id": "1765423999000", "userId": "admin", "reason": "...",
                 "ticket": "CHG-1234", "grantedAt": "2026-12-11T02:46:39Z",
                 "expiresAt": "2026-12-11T03:16:39Z" },
  "capabilities": { "role": "admin", "canStop": true, "writable": true, "readOnlyMode": true } }
```

Re-granting over a record whose previous window already lapsed first audits `ELEVATION` / `EXPIRED`
for that older grant; if that audit cannot be stored the request is `503 AUDIT_UNAVAILABLE` and the
new grant is not written (the lapsed record stays for the nightly sweep).

With `elevationTicketPattern` configured, a ticket that does not match is refused with
`400 TICKET_INVALID` and writes stay off.

`DELETE` answers `{"changed": true|false, "elevation": null, "capabilities": {…}}` and revokes the
**caller's** grant; a store outage during revoke is `503 ELEVATION_UNAVAILABLE`, never `changed: false`; a grant holder of any role may cancel their own grant, and an administrator
revokes a colleague's window with `DELETE …?user=<id>`. `POST` requires the administrator role; all
elevation changes are audited as `ELEVATION` with `INTENT` and `OK` records. There is no global
elevation switch: eligibility follows the administrator role (`admin` or a configured administrator
group).

The grant belongs to the caller: while it is live **that user** may write, and no other session
becomes writable. Every write made in the window carries the grant's `id` as `elevation` and the
holder as `elevationUser` in its audit metadata, so a break-glass write is attributable without
correlating timestamps.

## `GET …/api/quarantine` and `POST …/api/quarantine`

A terminal failure (`ERROR`, `GIVEN_UP` or `DROPPED` - not a manually `STOPPED` job and not an
unreadable state) on a console-owned, non-hidden topic is snapshotted into
`/var/aem-job-manager/quarantine/<fingerprint>/<sanitized-jobId>` (characters outside
`[A-Za-z0-9_.-]` in the job id become `_`; callers should use the returned `id` rather than build
one) by a resource-change listener on Sling's
JCR job persistence (with one reconciliation sweep at bundle activation that is capped at 1000 jobs
per failure state), and by the platform's own retention only after the snapshot exists. The
snapshot is bounded at capture time: result message 1 KB, allowlisted properties 32 KB
(`propertiesOmitted` when cut), stack 16 KB, log tail 8 KB. TTL defaults to 14 days
(`quarantineRetentionDays`), evicted oldest-first, with a total-size ceiling (default 64 MB via
`quarantineMaxMegabytes`); eviction runs after sweeps and throttled capture batches for prompt
cleanup, and the nightly `AuditRetentionJobExecutor` also calls `QuarantineService.evict()` so
expired records are reclaimed even on quiet instances (a failure is isolated and logged at WARN
without skipping the other retention sweeps).

- `GET ?id=<fingerprint>/<sanitized-jobId>` returns one record. **Administrator only**; the read is
  not audited.
- `GET` with no `id` lists records (newest first), optionally `?fingerprint=`; also administrator
  only; the list is not audited. The list carries `canRedrive`: true
  only when the caller's role may requeue **and** the console is writable (read-only mode off, or a
  live elevation). It is the same pair of checks the `POST` applies, so a client must render the
  Redrive control from this field rather than infer it. `limit` defaults to 100 and is capped at
  200; `total` and `truncated` report when more records exist, and the console requests 200 and shows
  an explicit `Showing N of total` notice when the list is capped.
- `POST {"id":"...","reason":"..."}` redrives: a **new** job from the stored properties with
  `ajm:requeuedFrom` lineage, audited `REDRIVE` as `INTENT` then `REDRIVEN` on success (`ERROR` if
  creation fails; a refused record is audited only as `REFUSED` with no `INTENT` row). `reason` is required when
  `requireReason` is true, and the call is refused in read-only mode, for a
  viewer, for a topic outside the caller's `topicOperatorGroups` scope (enforced first inside
  `impl.read(id, capabilities)`, returning `404 NOT_FOUND` so it does not act as an existence
  oracle), for an out-of-the-box topic when `allowOotbOperations=false`, and when the action policy
  does
  not permit requeue (its `allowRequeue` switch is fixed `true` in this build). A record stored with
  redacted or omitted properties answers `200` with `outcome: "REFUSED"` and never creates a job; a
  failed create answers `200` with `outcome: "ERROR"`. If the write-ahead INTENT row cannot be
  recorded the call fails with `503 AUDIT_UNAVAILABLE` and nothing is redriven.
  If the idempotency request store fails while claiming a supplied `requestId`, the call answers
  `503 REQUEST_STORE_UNAVAILABLE` rather than a `200` `REFUSED` outcome. If recovering a stale
  in-progress claim cannot rule out an earlier redrive because a bounded scan reached its cap or
  failed, the call answers `503 REQUEST_RECOVERY_INCOMPLETE` and creates nothing.
  The answer is `{quarantineId, jobId, topic, outcome, message}`. Supplying `requestId` makes the
  call idempotent: replaying it for the same record returns the stored outcome, reusing it for
  another record is refused, and a retry after a failed completion write recovers the created job
  from its `ajm:redriveRequestId` / `ajm:redriveQuarantineId` lineage instead of creating a second
  job.
- `POST {"id":"...","action":"redact","reason":"..."}` blanks the free text of one record:
  `resultMessage`, `stack`, `logTail` and the allowlisted `properties` map. Administrator only, and
  requires writable mode (in read-only mode without elevation it answers `403 READ_ONLY`); reason
  required; the pre-change row is action `REDACT` with outcome `INTENT`, and the completion row is
  action `REDACTED` with outcome `OK`. Redaction
  resolves the record by id even when its topic is now hidden, so stored evidence can still be blanked. The answer
  is the before/after counts plus the **irreversibility caveat**:

  ```json
  { "redaction": { "clearedFields": ["resultMessage","stack","logTail","properties"],
                   "alreadyRedacted": false, "versioned": false,
                   "versioningDetail": "not versionable: no mix:versionable or jcr:versionHistory …",
                   "irreversibilityCaveat": "…a repository backup … still contains the original value…" },
    "before": { "messageLength": 83, "stackPresent": true, "logTailPresent": true, "properties": 3 },
    "after":  { "messagePresent": false, "stackPresent": false, "logTailPresent": false,
                "properties": 0 },
    "irreversibilityCaveat": "…" }
  ```

  If the post-commit re-read fails (for example the store is transiently unavailable after the
  redaction committed), the redaction still succeeds and `after` is instead
  `{ "clearedFields": ["resultMessage","stack","logTail","properties"], "readFailed": true }`.
  Overwriting the property removes the value from the live repository; it does **not** reach a
  repository backup, and it would not reach a JCR version if the node were versionable (the response
  says which applies). `propertiesOmitted` is set so the empty map is not mistaken for "there were
  none".

The quarantine store is the dedicated `/var/aem-job-manager/quarantine` tree created and granted to
the write service user by the shipped repoinit; the read service user has no access to it. The write
service user can therefore read and write the tree, while the API still restricts reads and redaction
to administrators.

## `…/api/views.json`

Team-wide saved filter views, bound to the `aem-job-manager/components/api/views` resource type with
the `json` extension (so the path carries `.json`; the bare resource path is not served).

| Method | Behavior |
| --- | --- |
| `GET …/api/views.json` | `{"views":[…]}` — any console role (every member can see and apply team views) |
| `POST …/api/views.json` | Upsert `{id,name,filters}` — **administrator only** (`ROLE_TOO_LOW` for operators/viewers); audited `VIEW_SAVE` |
| `DELETE …/api/views.json?id=<id>` | Remove — **administrator only**; audited `VIEW_DELETE` |

Changing the team's views is admin-only in both the console and this servlet; operators and
viewers read and apply them. **Breaking change for API clients:** operators could previously save
and remove their own views. An administrator may replace any view and the original `createdBy`
is preserved on the stored record. In read-only mode an administrator receives `403 READ_ONLY`.
`filters` is the serialized filter object as a JSON string (max 4096 chars) and must parse to a JSON
object; malformed JSON, arrays, primitives and `null` are refused with `400 VIEW_FILTERS_INVALID`
before the view record is written, while a missing or blank `id`/`name`/`filters` field is `400 BAD_REQUEST`.
Shared-view names must be unique across stored views ignoring case and
collapsed whitespace: saving a new id or renaming into another view's normalized name returns
`409 VIEW_NAME_CONFLICT` without writing the record (same-id updates keeping their own normalized
name and existing legacy duplicates remain readable/updatable). Other view validation codes:
`400 VIEW_ID_INVALID` (id fails the slug rule), `400 VIEW_NAME_INVALID` (over 40 chars after
whitespace normalization; blank names are `400 BAD_REQUEST`),
`400 VIEW_TOO_LARGE` (filters over 4096 chars) and `503 VIEW_STORE_UNAVAILABLE` (store not writable).
Views live under
`/conf/aem-job-manager/views/<id>`. See [frontend.md — Shared views and job links](../architecture/frontend.md#shared-views-and-job-links) for the store model,
validation codes and failure modes.

## `…/api/trigger.json`

The Trigger dashboard's endpoint, bound to `aem-job-manager/components/api/trigger` with the
`json` extension. Jobs are created immediately; nothing here schedules work.

| Method | Behavior |
| --- | --- |
| `GET …/api/trigger.json?jobId=<id>` | Display form of one job's payload for template prefill — any console role, topic scope enforced; `404 JOB_NOT_FOUND` when absent |
| `GET …/api/trigger.json?topic=<topic>` | Display form of the last `SUCCEEDED` job on that topic (created newest first); `404 NO_SUCCESSFUL_JOB` when the retained history has none; `403 TOPIC_NOT_PERMITTED` out of scope |
| `POST …/api/trigger.json` | Create one job now — operator+ role, writable, topic in the catalog and in scope, reason per console config; audited `JOB_TRIGGER` INTENT-first then `OK` (or `ERROR` with `errorCode` when the service refuses) |

Read one of `jobId`/`topic`, never both (both or neither is `400 BAD_REQUEST`). The request body:

```json
{
  "topic": "com/acme/import",
  "params": { "path": "/content/demo", "delayMs": 5000, "enabled": true },
  "removeKeys": ["dropMe"],
  "templateJobId": "2026/12/11/…",
  "reason": "after deploy",
  "requestId": "uuid"
}
```

`templateJobId` (optional) resolves the template's **raw** server-side payload with
`templateJobId`'s topic required to equal `topic` (`400 TEMPLATE_TOPIC_MISMATCH`); `removeKeys`
drop template keys; `params` (strings, finite numbers, booleans only) override. Template keys the
operator left untouched are absent from `params` and keep their raw server values — the display
form's redaction sentinel never reaches the created job (a param whose string value equals
`[REDACTED]`, case-insensitive, is refused `400 BAD_REQUEST`). A supplied `requestId` is recorded
as `metadata.idempotencyKey` on the `JOB_TRIGGER` INTENT and outcome rows. Platform keys (`event.job.*`,
`slingevent:`, `sling:`, `jcr:`, `rep:`, `ajm:requeued*`, `ajm:rootJobId`) are refused; parameter
keys are audit/relay metadata; **parameter values are never written to the audit trail or the
relay**. `503 JOB_CREATE_FAILED` / `503 AUDIT_UNAVAILABLE` leave nothing created; a repeated `requestId`
with the same payload replays the created job instead of creating a second one (`requestId`
reused with a different payload is `409 REQUEST_ID_REUSED`; an identical in-flight request is
`409 REQUEST_IN_PROGRESS`; request-store failures are `503 REQUEST_STORE_UNAVAILABLE`). If a
stale-claim recovery scan cannot rule out an earlier trigger because a bounded scan reached its cap
or failed, the request answers `503 REQUEST_RECOVERY_INCOMPLETE` and creates nothing. If the
completion write fails after the applied marker is stored, a retry recovers the created job from
that marker. If the applied marker itself cannot be stored, the request is marked `INCOMPLETE` and
a retry gets `409 REQUEST_APPLIED_UNRECORDED`; recovery from the `ajm:triggerRequestId` /
`ajm:triggerFingerprint` lineage only happens after a stale `IN_PROGRESS` claim is reclaimed (120 s).
Replays do not notify the relay again. Unknown/out-of-catalog topics are `400 UNKNOWN_TOPIC`. The response is
`{"jobId","topic","replayed","message"}`.

## `GET …/api/queue.model.json` and `…/api/queue.csv`

The queue health board, viewer role, topic-scoped when topic rules are configured and sorted
worst-first (stalled, then longest drain ETA). Rows on hidden or out-of-scope topics are removed
first, and the top-level `sloState` is recomputed from the remaining scoped rows so a hidden queue's
`BREACH` never leaks into the caller's board.

```json
{
  "sloState": "BREACH", "sloMs": 300000, "sampleLimitPerTopic": 50, "truncated": false,
  "queues": [{
    "name": "default", "depth": 3, "active": 2, "topics": ["com/acme/import"],
    "suspended": false, "arrivalPerMin": 12.0, "completionPerMin": 0.0,
    "waitP50Ms": 372000, "waitP95Ms": null, "oldestWaitMs": 641000,
    "serviceAvgMs": 1900, "drainEtaSeconds": 2592000, "drainEtaCapped": true, "stalled": true,
    "stallDetail": "3 job(s) waiting and no completion since the previous sample (60 s ago).",
    "slo": { "targetMs": 300000, "state": "BREACH", "samples": 3, "breaches": 3,
             "burnRate5m": null, "burnRate60m": null, "samples5m": 3, "samples60m": 3 }
  }],
  "stale": false, "ageMs": 4200, "staleAfterMs": 180000, "sampleDurationMs": 12
}
```

`what` states the definition in the payload itself: **wait is `created → processingStarted`** for
the jobs waiting now (exact for queued jobs, the served wait for active ones). Service time is the
queue's average, never a fabricated percentile. `slo.state` is `NO_DATA` when nothing is waiting;
that is a fact, not a pass, and it is never rendered green. `queue.csv` has one row per queue and
always sets `X-Queue-Slo-State`, `X-Queue-Board-Stale`, `X-Queue-Board-Age-Ms` and
`X-Queue-Board-Truncated` (`true` when the board was capped at 64 queues); when the board carries
notes, `X-Queue-Board-Notes` exposes them joined with `; `, with control characters and newlines
collapsed to spaces and bounded to 512 characters. A successful `queue.csv` export records an
`EXPORT` audit event (`auditExports` is fixed on in this build); refused or failed requests record none and the
CSV bytes/error envelopes are unchanged.

The board reuses its cached sample while younger than `staleAfterMs` (`queueBoardStaleAfterSeconds`,
default `180` s, clamped to 30 s–1 day) and takes one fresh bounded synchronous sample when the cache is missing or older than
that bound. `stale: true` means the sample could not be refreshed (JSON reports `ageMs: null` when
no age is known; CSV reports `-1`), and console health rows report that queue board as UNKNOWN. `waitP95Ms` is `null` below 20 observations, and
`burnRate5m`/`burnRate60m` are `null` below 20 samples in their window — they are breach *shares*,
not error-budget burn rates. `drainEtaCapped: true` means the ETA hit the 30-day clamp; render it as
"> 30 d".

Rates need two samples, so the first sample of a queue reports `arrivalPerMin`/`completionPerMin`
as `null` and `drainEtaSeconds` as `null` rather than inventing a zero. A queue is `stalled` when
it has waiting work and produced no completion since the previous sample.

## `GET …/api/diagnostics.model.json`

Administrator only (`403 FORBIDDEN` for every other role). Returns `generatedAt`, `instanceId`,
`version`, the full `checks[]` rows (`PASS` / `WARN` / `FAIL` / `UNKNOWN`, each with a `fix`), plus:

- `user` — resolved role, the group membership rows and the derivation path that produced them.
- `serviceUser` — `allResolved`, `split[]` (per subservice: `role`, `subservice`, `expectation`,
  `resolved`, and `user` or `error`) and `probes[]` (per role/path/action: `expected`, `actual`,
  `ok`, or `error`/`ok:false` when a resolver failed to open), proving all four service resolvers
  open and hold or are denied the expected JCR permissions. The `serviceUser` check is `PASS` only
  when all four subservices resolve **and** every `serviceUser.probes[]` permission check has
  `ok: true`.
- `csrf` — the token URL and what enforces it. The GET never requests a token; the `csrf` row in
  `checks[]` is `SKIP` because a read-only report exercises neither the Granite filter nor
  `RequestGuard`.
- `jobManager.bounds` — the effective query/action ceilings, including `queueWaitSloMs`.
- `topics` — catalog size and whether dynamic handler discovery completed.
- `health` and `queue` — the console health report and a queue summary.
- `retention` — `cron`/`cronValid` for `auditRetentionCron`, `topic`, `schedulePresent` (null with
  `scheduleError` when the JobManager is unavailable or the read failed) and, when this instance ran
  retention since it started, `lastOutcome`/`lastStartedAt`/`lastFinishedAt`/`lastMessage`. A matching
  `retention` row in `checks[]` carries the PASS/WARN/FAIL/SKIP verdict.
- `audit.probe` — a permission probe identical to the readiness doctor's: `ADD_NODE` on a child
  under `/var/aem-job-manager/audit` plus `SET_PROPERTY` on the root via `session.hasPermission`.
  It writes nothing, so it reports `residue: null` (and `sandboxed: false`) instead of claiming a
  transient commit proved writability. `method` names the check. The About diagnostics panel
  renders a null residue as `read-only probe, nothing written` rather than printing `null`.
- `audit.writeHealth` — the bounded in-memory outcome of the durable audit write path:
  `outcome` (`UNKNOWN` before the first attempt since start, then `PASS`/`FAIL`), with `detail` for
  the UNKNOWN explanation. After an attempt it also carries `at` (epoch milliseconds) and
  `consecutiveFailures`, and a FAIL carries a redacted `lastError`. A matching `auditWrite` row in
  `checks[]` carries the verdict; console health has the same row.
- `quarantine` — `retentionDays` and `maxMegabytes` (effective clamped values), the derived
  `maxBytes`, the current `sizeBytes` and `percentUsed`. `sizeBytes` is the sum of stored payload
  byte lengths, the same measure the ceiling is enforced against, and `percentUsed` can exceed 100
  between the ceiling being crossed and the next eviction. A store or resolver failure degrades only
  this block: `sizeBytes`/`percentUsed` are `null` and `error` names the exception; the rest of the
  report still renders.
- `sinks[]` — per-sink health and last error (no secrets).
- `settings` and `settingsKeys` — only an explicit allowlist of non-secret effective settings. Slack
  and Teams webhook URLs and notification recipient addresses are never emitted; the health rows
  report presence only. `maxQueryLimit`, `maxExportRows`, `quarantineRetentionDays`,
  `quarantineMaxMegabytes`, `queueWaitSloMs`, `queueBoardStaleAfterSeconds` and `auditRetentionCron`
  are OSGi-configurable; values such as `defaultLimit`, `maxLimit`,
  `queryCacheSeconds`, `maxElevationMinutes` and `requireReason` are fixed build defaults (see
  [configuration.md](../getting-started/configuration.md#tuning-and-storage-limits)). `queryHints`
  repeats that distinction inline.
- `redaction` — user/group/service-user identifiers and check detail/fix strings go through the
  same `JobMapper.redactText` the job detail uses. OSGi configuration is not dumped.

## Request id `X-AJM-Request-Id`

A request id is resolved for every request under the API tree and stamped into the audit record's
`metadata.requestId` — every action row (`STOP`, `RETRY`, `REMOVE`, `REQUEUE`), the
`FORBIDDEN` refusal and the SIEM logger line — so one grep connects the console row to the audit
trail. The value is either the client's `X-AJM-Request-Id` when it matches
`^[A-Za-z0-9][A-Za-z0-9._:-]{0,63}$`, or a fresh UUID; anything else is discarded and replaced. The
client's idempotency key is recorded alongside it as `metadata.idempotencyKey`.

A Sling `REQUEST` filter (`RequestCorrelationFilter`, `api.support`) owns the lifecycle for the
console API tree (`aem-job-manager/components/api` resource types and the dashboard's `jcr:content/api`
path), selected inside the filter by resource type rather than a fixed `@SlingServletFilter` path
pattern so the console API still works when the dashboard is mounted at a custom path: it calls `RequestCorrelation.begin(request, response)` before dispatch and
`RequestCorrelation.complete(...)` in `finally`, so every servlet and Sling Model exporter response —
including `400`/`401`/`403`/`500` — carries the id in `X-AJM-Request-Id`. The id is also written to
the request MDC (`ajmRequestId`, `ajmOperation`, with user/outcome/duration/tier/instance stamped at
completion), to audit metadata, and to one JSON access-log line (`msg=api.request`, logged at
DEBUG) on `io.github.rohithv16.aem.jobmanager.access` with `requestId`, `user`, `operation`, `outcome`,
`status`, `durationMs`, `tier`, `instanceId` and `path`. The `operation` label is a fixed allowlist
(`meta`, `health`, `stats`, `audit`, `list`, `detail`, `explain`, `action`, `elevation`, `quarantine`,
`queue`, `diagnostics`, `attestation`, `views`, `trigger`, `export`, `other`); an unrecognized path
segment maps to `other` rather than echoing arbitrary input. The filter clears the MDC in `finally`.
`ApiServlet.service` and `ApiSupport.requireView` keep idempotent
`begin` calls as fallbacks for direct (non-filter) dispatches, so no request gets a second header or
line. A caller that sends an unsafe `X-AJM-Request-Id` gets a fresh UUID instead.

## CSRF

The React client calls `GET /libs/granite/csrf/token.json` and sends the token as `CSRF-Token` on
every write. Granite's CSRF filter is the primary defense; `RequestGuard` requires the header and
adds content-type, same-origin and body-size constraints so a misconfigured filter exclusion is not
a cross-site write path.

## Caching and concurrency

- List queries are memoized server-side for `queryCacheSeconds`; every response is `no-store`.
- Auto-refresh is chosen in the header (off / 5 / 10 / 30 / 60 s, default 30 s). While active or
  queued jobs exist the list interval is shortened to at most 5 s; an open non-terminal job detail
  polls at 5–10 s scaled by the preference, and pinned jobs poll at max(20 s, the preference).
  Polling pauses while the tab is hidden, and `off` stops list, open-detail and pinned-job polling.
  The queue board is read once per static About visit and has no background polling hook.
- Actions re-read the job before acting. A stale row returns `CONFLICT` or `NOT_FOUND`, never a
  silent success.

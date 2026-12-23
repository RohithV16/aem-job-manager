---
title: "Audit trail"
description: "The append-only store, NDJSON SIEM sink, retention schedule, querying and failure semantics."
category: "Architecture and security"
order: 8
landing:
  - group: prove
    order: 1
    title: "Write-ahead audit trail"
    blurb: "INTENT is recorded before any Sling mutation; if the audit store cannot be written, the action is refused."
---
# Audit trail


![Audit trail and retention](../diagrams/05-audit-retention.png)

*Editable source: [diagrams/05-audit-retention.drawio](../diagrams/05-audit-retention.drawio) — the
PNG and SVG beside it are exports of that file.*

```mermaid
flowchart LR
    Write["Write endpoint"] -->|"INTENT before mutation<br/>(fail-closed)"| Audit["AuditService"]
    Write --> Mutation["Sling job mutation"]
    Mutation -->|"outcome row"| Audit
    Audit --> Store[("JCR append-only store<br/>/var/aem-job-manager/audit/yyyy/MM/dd")]
    Audit --> Sink["LoggerAuditSink<br/>(NDJSON logger)"]
    Sink --> SIEM["Platform log forwarder<br/>Splunk · Sentinel · CloudWatch"]
    Store --> Read["Audit exporter / CSV<br/>(administrator)"]
    Store --> Retention["AuditRetentionJobExecutor<br/>nightly audit, request, elevation<br/>and quarantine retention"]
```

## What is recorded

A write that proceeds records an `INTENT` row before it mutates anything and an outcome row after;
if the write fails after its `INTENT` (a service refusal or an unexpected error), the servlet closes
the row with an `ERROR` outcome carrying `metadata.errorCode` instead of leaving a dangling `INTENT`;
a job-level or redrive refusal can record only its outcome row. List and detail reads are recorded
only when `auditReadOperations` is on (default off); quarantine reads (`QUARANTINE_READ`) are
always audited, and job/audit/queue CSV exports (`EXPORT`) are gated by `auditExports` (default on). An
`AuditEvent` carries:

| Field | Notes |
| --- | --- |
| `action` | The core action: `STOP`, `RETRY`, `REQUEUE`, `REMOVE`, `ELEVATION`, `PURGE`, `RELAY`, `VIEW_SAVE`, `VIEW_DELETE` … |
| `actor`, `role` | Request identity from the caller's resolver (`actor` becomes `<impersonator> as <effectiveUser>` when impersonating); background rows use `retention-task` or `system` |
| `authenticatedAs`, `effectiveUser` | Credential identity and resolver identity; equal for an ordinary request, different when impersonating |
| `jobId`, `topic` | Null for non-job actions |
| `outcome`, `message` | Outcome code and human-readable text: `INTENT`, `OK`, `FORBIDDEN`, `ERROR`, `REFUSED`, `PARTIAL`, `EXPIRED`, or an action result such as `STOPPED` / `REQUEUED`. Job-action policy refusals also carry the reason in `metadata.policyReason` |
| `remoteIp`, `userAgent` | Truncated; useful for correlating with the access log |
| `durationMs` | Time the action took |
| `metadata` | Request id, elevation grant id, impersonation identities, ticket, reason, policy reason, environment/tier and per-transport facts |
| `created` | Epoch millis; the day bucket is derived from it |

`AuditServiceImpl` stamps `environment` (from `environmentLabel`) on rows when configured (or
`unresolved` for a surviving placeholder). Rows created through `ApiSupport.recordAudit` also carry
`tier`; the CSV export adds an `environment` column and appends `authenticatedAs` / `effectiveUser`
columns after the existing columns, falling back to the current environment stamp, so a row is
self-describing when exported (and an impersonated CSV row stays attributable to both principals).
Both identity columns use the shared CSV cell escaping so formula prefixes and line breaks are
neutralised.

## Where audit records are stored

Append-only, one child node per record:

```
/var/aem-job-manager/audit/2026/12/13/1765670400000-<uuid>
```

- Written by the **audit** service user, which has `jcr:addChildNodes` / `jcr:modifyProperties` /
  `jcr:nodeTypeManagement` but explicitly **not** `jcr:removeNode` / `jcr:removeChildNodes`.
- Deletion is a different principal (**retention**), so no code path that writes a record can also
  delete one.
- The record is written in **one commit**. There is no chain head to advance, so two cluster nodes
  appending in the same millisecond cannot conflict. If two writers create the first record of a
  day concurrently, the losing commit refreshes and retries the record once against the winner's
  day bucket instead of dropping the event.

## Forwarding to a SIEM

`LoggerAuditSink` writes one NDJSON line per record to the
`io.github.rohithv16.aem.jobmanager.audit.sink` logger. The platform's log forwarder ships those
lines to Splunk, Datadog, Sentinel or CloudWatch; this bundle makes no outbound call for auditing.
Enable the sink by adding `logger` to `auditSinks` (default `["jcr"]`):

```json
"auditSinks": ["jcr", "logger"]
```

Reusing the platform log pipeline avoids a second outbound HTTP pipeline with its own credentials,
retries and queue.

## Retention

`AuditRetentionJobExecutor` is the **only** caller of `AuditService.purge(int)`. It runs nightly through a
Sling JobManager scheduled job (`AuditRetentionScheduler`, cron `auditRetentionCron`, default `0 30 3 * * ?`) and:

- Writes a fail-closed `PURGE` `INTENT` row before touching any bucket; if that row cannot be
  written it skips the audit purge (request cleanup still runs).
- Deletes every day bucket older than the cutoff, oldest first.
- Day buckets are **UTC** (`AuditDates.zone()`), independent of the pod's local timezone.
- Uses the **retention** subservice, because the audit writer cannot remove.
- Receives `PurgeOutcome(buckets, records, failed)`; a bucket that could not be deleted is counted,
  not thrown, so one bad node does not stop the sweep.
- Records the outcome as `PURGE` with `OK`, `PARTIAL` or `ERROR`; `auditRetentionDays` (default
  `90`, minimum `7` — lower values clamp to `7`) is customer configuration.
- Also deletes console idempotency request records older than `requestRetentionHours` (fixed `24`)
  and calls `ElevationService.lapsed()` in the same run. Request cleanup is recorded separately as
  `RETENTION` (`OK` when records are removed, `ERROR` when the settings cannot be read or the
  store sweep fails); each lapsed holder gets one `ELEVATION` / `EXPIRED` row, and only an audited record is
  then cleared with `clearLapsed(state)` so a failed audit leaves it for the next run (active
  elevations are untouched, revoked records are cleared by `clearRevoked()` without an `EXPIRED`
  row). The sweeps are isolated: a failure in audit, request cleanup, elevation expiry or quarantine
  eviction never skips the others.
- Calls `QuarantineService.evict()` in an isolated sweep so `quarantineRetentionDays` (default `14`)
  and `quarantineMaxMegabytes` (default `64`) are enforced on quiet instances as well; a quarantine
  eviction failure logs WARN and leaves the rest of the nightly retention run intact. Capture-time
  eviction after sweeps and throttled capture batches remains for prompt cleanup.

There is no HTTP or console purge path, no `POST …/api/audit` endpoint, and no GET preview: the
console's audit and admin views only display the configured retention window, and the CSV export is
the way to take a copy before a purge. Pre-existing `/var/aem-job-manager/metrics` and
`/var/aem-job-manager/instances` nodes from older releases are no longer created or granted by
repoinit; remove them manually if desired (see [operations.md](../operations/operations.md#upgrading-and-manual-cleanup)).


## Querying

- `GET …/api/audit.model.json?from=&to=&action=&actor=&jobId=&outcome=&requestId=&limit=` (defaults
  to the last 7 days; the range is capped at 90 days)
- `GET …/api/audit.csv` for the CSV export (bounded by `maxExportRows`; header includes
  `authenticatedAs` and `effectiveUser` after the original columns)
- `GET …/api/attestation.model.json` (or `.csv`) for the point-in-time access attestation export:
  users and nested groups, role/membership paths, and last activity over the last 30 day buckets

`lastActivity(userIds, maxDays)` clamps `maxDays` to 1–90 and reads at most that many day buckets,
newest first, answering "when did this user last touch the console" without scanning the whole
tree. A row counts for its `actor` (including the impersonator prefix), `authenticatedAs` and
`effectiveUser`, so both principals of an impersonated row are attributed.

## Failure semantics

Write-ahead `INTENT` rows are **fail-closed**: if the durable audit store cannot record the INTENT,
nothing is mutated. Most write endpoints refuse with `503 AUDIT_UNAVAILABLE`; job actions return a
per-item `ERROR` outcome (HTTP 200, `auditRecorded: false`) saying the audit store was unavailable.
Once the mutation has run, a failure to record the outcome row is logged at WARN and is not
surfaced through runtime health — there is no dedicated audit-write-failure health row in
`/api/health.model.json` or `/api/diagnostics.model.json` — and the mutation is not rolled back.
Alert on the log message and use diagnostics/readiness until durable audit-write health is added.
Audit reads (`audit.model.json`,
`audit.csv`) answer `503 AUDIT_UNAVAILABLE` when the store cannot be read, instead of returning an
empty page that looks like "no records".

## Property redaction

Job property values are redacted before they reach the API or quarantine store. The rules, scope and
limits live in [Property redaction](./property-redaction.md).

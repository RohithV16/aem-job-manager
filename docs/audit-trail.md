# Audit trail

**What this answers**: what the console records, where it lives, how it reaches a SIEM, what the
nightly retention job deletes, and what was deliberately removed.

![Audit trail and retention](diagrams/05-audit-retention.png)

*Editable source: [diagrams/05-audit-retention.drawio](diagrams/05-audit-retention.drawio) — the PNG and SVG beside it are exports of that file.*

## What is recorded

Every write records an `INTENT` row before it acts and an outcome row after. Reads are recorded only
when `auditReadOperations` is on. An `AuditEvent` carries:

| Field | Notes |
| --- | --- |
| `action` | The core action: `STOP`, `RETRY`, `REQUEUE`, `REMOVE`, `SCHEDULE`, `ELEVATION`, `PURGE`, `BULK_START`, `RELAY`, `VIEW_SAVE`, `VIEW_DELETE` … |
| `actor`, `role` | From the request's own resolver, never from a header |
| `jobId`, `topic` | Null for non-job actions |
| `outcome`, `code`, `message` | `OK` / `DENIED` / `ERROR` plus the policy reason code |
| `remoteIp`, `userAgent` | Truncated; useful for correlating with the access log |
| `durationMs` | Time the action took |
| `metadata` | Request id, elevation id, impersonation identities, ticket, per-transport facts |
| `created` | Epoch millis; the day bucket is derived from it |

The environment stamp (`environmentId`, `regionId`, tier) is merged in by the service, so a row is
self-describing when it is exported.

## The store

Append-only, one child node per record:

```
/var/aem-job-manager/audit/2026/12/13/1765670400000-<uuid>
```

- Written by the **audit** service user, which has `jcr:addChildNodes` / `jcr:modifyProperties` /
  `jcr:nodeTypeManagement` but explicitly **not** `jcr:removeNode` / `jcr:removeChildNodes`.
- Deletion is a different principal (**retention**), so no code path that writes a record can also
  delete one.
- The record is written in **one commit**. There is no chain head to advance, so two cluster nodes
  appending in the same millisecond cannot conflict.
- `schemaVersion` is 3 for rows written after this build. Rows written earlier keep whatever
  properties they had, including `prevHash`/`recordHash`; readers ignore those.

## Forwarding to a SIEM

`LoggerAuditSink` writes one NDJSON line per record on its own logger. The platform's log forwarder
is what ships those lines to Splunk, Datadog, Sentinel or CloudWatch — this bundle makes no outbound
call for auditing.

Enable it by adding `logger` to `auditSinks` (default `["jcr"]`):

```json
"auditSinks": ["jcr", "logger"]
```

This is the enterprise path, and it is why the signed webhook sink was removed: a second async HTTP
pipeline with its own secret, retries and queue duplicated what the log pipeline already does, and the
SDK's egress rules made it the first thing to break.

## Retention

`AuditRetentionTask` runs nightly and calls `purge(auditRetentionDays, actor)`:

- Deletes every day bucket older than the cutoff, oldest first.
- Day buckets are **UTC** (`AuditDates.zone()`), independent of the pod's local timezone. Buckets
  written under an older local-zone configuration remain readable by their existing paths; no
  migration rewrites them.
- Uses the **retention** subservice, because the audit writer cannot remove.
- Returns `PurgeOutcome(buckets, records, failed)`; a bucket that could not be deleted is counted, not
  thrown, so one bad node does not stop the sweep.
- The purge itself is audited (`PURGE`), and `auditRetentionDays` (default `90`) is customer
  configuration.

There is no `GET` purge preview: the console's audit tab shows the range and the retention setting, and
the CSV export is the way to take a copy before a purge.

## What was removed, and why

| Removed | Why it did not earn its keep |
| --- | --- |
| `AuditChain` — `prevHash`/`recordHash` per row, `_chain` head, conflict retries | JCR is not a WORM store. Anyone with CRX/DE or admin access can rewrite the tree, so an in-repo hash chain cannot prove tamper-evidence to an auditor. It did add a cluster-conflict write path that could refuse a legitimate write |
| Day-bucket **seals** (`HMAC` over count and head) | Same reason: a seal computed and stored by the same system it is meant to protect |
| `AuditVerifyServlet` and `GET /api/auditverify` | Verified a property nobody could rely on |
| **Legal holds** (`LegalHoldService`, `/api/hold`) | Retention is a window, not a litigation hold. A hold that lives in the same repository as the data it protects is a promise the platform cannot keep; litigation holds belong to the records-management system |
| **Purge receipts** (`/var/aem-job-manager/receipts`) | Receipts of a purge, stored in the store being purged, with no external witness |

Consequence to state plainly: **the console no longer claims tamper-evidence.** It claims
append-only-by-ACL plus an external log stream — which is what an auditor can actually check.

## Querying

- `GET …/api/audit.model.json?from=&to=&actor=&action=&outcome=&cursor=&limit=`
- `GET …/api/audit.csv` for the CSV export (bounded by `maxExportRows`)
- `GET …/api/attestation` for the access attestation export (who had which role, last activity)

`lastActivity(userIds, maxDays)` reads at most `maxDays` buckets, newest first, and answers "when did
this user last touch the console" without scanning the whole tree.

## Failure semantics

Write-ahead `INTENT` rows are **fail-closed**: if the durable audit store cannot record the INTENT,
the write is refused with `503 AUDIT_UNAVAILABLE` and nothing is mutated. Once the mutation has run,
a failure to record the outcome row is logged and surfaced through health rather than pretending the
write did not happen. Audit reads (`audit.model.json`, `audit.csv`) answer `503 AUDIT_UNAVAILABLE`
when the store cannot be read, instead of returning an empty page that looks like "no records".

## Testing it

`AuditStoreBehaviourTest` covers append, query, range and purge; `AuditQueryTest` the query filters;
`AuditServiceImplErrorPathsTest` the failure paths (missing resolver, unreadable bucket). The regression
test added with this change asserts a fresh record carries **no** chain properties, so a future change
cannot quietly reintroduce them.

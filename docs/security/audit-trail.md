---
title: "Audit trail"
description: "The append-only store, NDJSON SIEM sink, retention schedule and property redaction limits."
category: "Security"
order: 2
landing:
  - group: prove
    order: 1
    title: "Write-ahead audit trail"
    blurb: "INTENT is recorded before any Sling mutation; if the audit store cannot be written, the action is refused."
---
# Audit trail

What the console records, where it lives, how it reaches a SIEM, what the nightly retention job
deletes, and how job properties are redacted.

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
    Store --> Retention["AuditRetentionTask<br/>nightly purge as retention user"]
    Store --> Purge["Manual purge<br/>(administrator)"]
```

## What is recorded

A write that proceeds records an `INTENT` row before it mutates anything and an outcome row after;
a job-level or redrive refusal can record only its outcome row. List and detail reads are recorded
only when `auditReadOperations` is on (default off); quarantine reads (`QUARANTINE_READ`) are
always audited, and job/audit CSV exports (`EXPORT`) are gated by `auditExports` (default on). An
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
`tier`; the CSV export adds an `environment` column, falling back to the current stamp, so a row is
self-describing when exported.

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
- Rows written by this build carry `schemaVersion` 3. Earlier rows keep their existing properties,
  including `prevHash`/`recordHash`, which readers ignore.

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

`AuditRetentionTask` runs nightly and calls `purge(auditRetentionDays, actor)`:

- Deletes every day bucket older than the cutoff, oldest first.
- Day buckets are **UTC** (`AuditDates.zone()`), independent of the pod's local timezone. Buckets
  written under an older local-zone configuration remain readable by their existing paths; no
  migration rewrites them.
- Uses the **retention** subservice, because the audit writer cannot remove.
- Returns `PurgeOutcome(buckets, records, failed)`; a bucket that could not be deleted is counted, not
  thrown, so one bad node does not stop the sweep.
- The purge itself is audited (`PURGE`), and `auditRetentionDays` (default `90`, minimum `7` —
  lower values clamp to `7`) is customer configuration.

There is no `GET` purge preview: the console's audit tab shows the range and the retention setting, and
the CSV export is the way to take a copy before a purge.

## What was removed, and why

The old in-repo hash chain (`AuditChain`), day-bucket HMAC seals, `AuditVerifyServlet`, legal holds
and purge receipts were removed for one reason: JCR is not WORM, and a promise stored in the same
repository as the data it protects proves nothing to an auditor. The console therefore does not
claim tamper-evidence; it provides append-only-by-ACL storage plus an external log stream, which
is what an auditor can check.

## Querying

- `GET …/api/audit.model.json?from=&to=&action=&actor=&jobId=&outcome=&requestId=&limit=` (defaults
  to the last 7 days; the range is capped at 90 days)
- `GET …/api/audit.csv` for the CSV export (bounded by `maxExportRows`)
- `GET …/api/attestation.model.json` (or `.csv`) for the point-in-time access attestation export:
  users and nested groups, role/membership paths, and last activity over the last 30 day buckets

`lastActivity(userIds, maxDays)` clamps `maxDays` to 1–90 and reads at most that many day buckets,
newest first, answering "when did this user last touch the console" without scanning the whole
tree.

## Failure semantics

Write-ahead `INTENT` rows are **fail-closed**: if the durable audit store cannot record the INTENT,
nothing is mutated. Most write endpoints refuse with `503 AUDIT_UNAVAILABLE`; job actions return a
per-item `ERROR` outcome (HTTP 200, `auditRecorded: false`) saying the audit store was unavailable.
Once the mutation has run, a failure to record the outcome row is logged and surfaced through
health rather than pretending the write did not happen. Audit reads (`audit.model.json`,
`audit.csv`) answer `503 AUDIT_UNAVAILABLE` when the store cannot be read, instead of returning an
empty page that looks like "no records".

## Property redaction

Sling job properties regularly carry tokens, customer data or whole payloads. The console replaces
the **values** of property names that match a sensitive-name rule with `[REDACTED]` and keeps the
**names**, so support can see which keys a job carried without seeing what they held.

### Two rules apply together

| Rule | Source | Does an empty list switch it off? |
| --- | --- | --- |
| Configured globs | `redactPropertyPatterns` (OSGi) | Yes — the configured list replaces the component default wholesale |
| Built-in credential floor | `JobMapper.isSensitive` | **No** — always applied, even when the list is empty |

`JobMapper.redactName` checks the built-in floor first, then the configured globs. Configured
patterns only add to the floor, which cannot be switched off: a typo in the list must not start
printing tokens. The built-in rule matches names containing password/passwd/pwd, secret, token,
apiKey/api_key/api-key, credential, authorization, cookie, session, privateKey/private_key, dsn,
connectionstring, passphrase/passcode; names starting with `auth` (but not `author`); names ending
with `pass`, `_key` or `-key`, equal to `key`, or starting with `key_`; and names ending `Key` or
`Passphrase` (camel-case suffixes such as `signingKey`).

### Configuration

The default list is `["*token*","*secret*","*password*","*passwd*","*auth*token*","*authorization*","*credential*","*apikey*","*api_key*","*private*"]`
(`JobManagerConfig.redactPropertyPatterns`); see
[configuration.md](../getting-started/configuration.md#audit-retention-and-credential-handling).

- **Case-insensitive glob**, matched against the property **name**.
- `*` is the only wildcard. Every other character is matched literally (`Pattern.quote` per
  segment), so a pattern such as `customer+id` matches that exact name instead of acting as a regex.
- Matching is on the whole name: `*token*` matches `apiToken`, `token` and `my_token_value`.
- Setting the key **replaces** the default list rather than extending it; the built-in floor still
  applies. The default `*auth*token*` avoids a broader `*auth*`, which would redact `author` and
  `authorEmail`.

### What happens to a match

The key survives; the value does not:

```json
{ "apiToken": "[REDACTED]", "topic": "com/acme/x", "attempt": 2 }
```

Keeping the key is intentional: "the job carried no credentials" and "the job carried a credential
we will not show you" are different diagnoses. Name-matched values become `[REDACTED]`; inline
scrubbing of `key=value` fragments and `Bearer` tokens in free text uses lowercase `[redacted]`.

### Where it is applied

| Path | Applied in |
| --- | --- |
| Job detail (`includeDetails=true`) and JSON detail export | `JobMapper.properties(...)` before the DTO is built |
| List JSON (`includeDetails=true`) | Same DTO — nothing to do separately |
| Job list CSV export | Fixed columns only; no job property map is exported |
| Quarantine capture | `QuarantineServiceImpl.snapshot(...)` calls `JobMapper.sanitizeTyped(...)` before the payload is written to `/var/aem-job-manager/quarantine` |

The mapper is the only producer of the job property map, so a new JSON or UI surface that reads the
DTO inherits redaction; re-reading `job.getPropertyNames()` directly would bypass it.

### Nested values

`JobMapper.scrubValue` walks maps, collections and arrays. A nested map key is checked against the
**built-in floor only** (`redactName(key, null)`) — configured globs apply to top-level property
names, not to nested keys — and every string value is passed through `JobMapper.redactText`, which
scrubs `key=value` fragments and `Bearer <token>` pairs in place.

### What is not redacted

- **Job structural fields** (`topic`, `queue`, retry counts, timestamps) — not customer data.
  Free-text fields such as the result message and progress log are not name-redacted either, but
  `JobMapper.redactText` scrubs inline credentials from them.
- **Audit metadata** — the audit trail is deliberately not name-redacted: it contains action facts,
  and a redacted audit row would defeat its purpose. Do not put payloads in audit metadata.

### Limits worth stating

- `data` or `payload` is not matched by default; add `*payload*`/`*data*` if your application hides
  secrets there, accepting that a generic name also hides debug content.
- Configured globs do not reach nested map keys; only the built-in floor does.
- Quarantine **redrive** does not replay a redacted payload: if the stored record has
  `propertiesOmitted` or any property value containing `[REDACTED]`, the endpoint refuses with
  outcome `REFUSED` (HTTP `200`) rather than running the handler against placeholder values.
  Redaction is a display guarantee, not a reversible mask.
- This is display/export hygiene, not access control: CRX/DE can still read the job's properties.

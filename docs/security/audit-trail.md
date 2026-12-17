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

Every write records an `INTENT` row before it acts and an outcome row after. Reads are recorded only
when `auditReadOperations` is on. An `AuditEvent` carries:

| Field | Notes |
| --- | --- |
| `action` | The core action: `STOP`, `RETRY`, `REQUEUE`, `REMOVE`, `SCHEDULE`, `ELEVATION`, `PURGE`, `RELAY`, `VIEW_SAVE`, `VIEW_DELETE` … |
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
call for auditing. Enable it by adding `logger` to `auditSinks` (default `["jcr"]`):

```json
"auditSinks": ["jcr", "logger"]
```

This is the enterprise path: a second async HTTP pipeline with its own secret, retries and queue
would duplicate what the log pipeline already does.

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

The old in-repo hash chain (`AuditChain`), day-bucket HMAC seals, `AuditVerifyServlet`, legal holds
and purge receipts were removed for one reason: JCR is not WORM and a promise stored in the same
repository as the data it protects proves nothing to an auditor. Consequence to state plainly:
**the console does not claim tamper-evidence.** It claims append-only-by-ACL plus an external log
stream — which is what an auditor can actually check.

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

## Property redaction

Sling job properties regularly carry tokens, customer data or whole payloads. The console replaces
the **values** of property names that match a sensitive-name rule with `[REDACTED]` and keeps the
**names**, so support can see which keys a job carried without seeing what they held.

### Two rules apply together

| Rule | Source | Switched off by an empty list? |
| --- | --- | --- |
| Configured globs | `redactPropertyPatterns` (OSGi) | Yes — the configured list replaces the component default wholesale |
| Built-in credential floor | `JobMapper.isSensitive` | **No** — always applied, even when the list is empty |

`JobMapper.redactName` checks the built-in floor first and then the configured globs, so an operator
who configures patterns adds to the floor and cannot switch it off: a typo in the list must not
start printing tokens. The built-in rule covers password/passwd/pwd, secret, token, apiKey,
credential, authorization, auth* (but not author*), cookie, session, privateKey, dsn,
connectionstring, passphrase/passcode, `*pass`, `*_key`/`-key`/`key_*`, camel-case `*Key` and
`*Passphrase`.

### Configuration

The default list is `["*token*","*secret*","*password*","*passwd*","*auth*token*","*authorization*","*credential*","*apikey*","*api_key*","*private*"]`
(`JobManagerConfig.redactPropertyPatterns`); see
[configuration.md](../getting-started/configuration.md#audit-retention-and-credential-handling).

- **Case-insensitive glob**, matched against the property **name**.
- `*` is the only wildcard. Every other character is matched literally (`Pattern.quote` per
  segment), so a pattern such as `customer+id` matches that exact name instead of acting as a regex.
- Matching is on the whole name: `*token*` matches `apiToken`, `token` and `my_token_value`.
- Setting the key **replaces** the default list rather than extending it; the built-in floor still
  applies. `*auth*token*` deliberately replaces an earlier `*auth*`, which redacted `author` and
  `authorEmail`.

### What happens to a match

The key survives; the value does not:

```json
{ "apiToken": "[REDACTED]", "topic": "com/acme/x", "attempt": 2 }
```

Keeping the key is intentional: "the job carried no credentials" and "the job carried a credential
we will not show you" are different diagnoses.

### Where it is applied

| Path | Applied in |
| --- | --- |
| Job detail (`includeDetails=true`) | `JobMapper.properties(...)` before the DTO is built |
| Job JSON export | Same DTO — nothing to do separately |
| CSV export | Same DTO |
| Quarantine capture | `QuarantineServiceImpl` before the payload is written to `/var/aem-job-manager/quarantine` |

Because the mapper is the only producer of the property map, a new export endpoint cannot bypass it
without re-reading `job.getPropertyNames()`, which the architecture test would catch.

### Nested values

`JobMapper.scrubValue` walks maps, collections and arrays. A nested map key is checked against the
**built-in floor only** (`redactName(key, null)`) — configured globs apply to top-level property
names, not to nested keys — and every string value is passed through `JobMapper.redactText`, which
scrubs `key=value` fragments and `Bearer <token>` pairs in place.

### What is not redacted

- **The job's own metadata** (`topic`, `queue`, retry counts, timestamps) — not customer data.
- **Audit metadata** — the audit trail is deliberately not name-redacted: it contains action facts,
  and a redacted audit row would defeat its purpose. Do not put payloads in audit metadata.

### Limits worth stating

- `data` or `payload` is not matched by default; add `*payload*`/`*data*` if your application hides
  secrets there, accepting that a generic name also hides debug content.
- Configured globs do not reach nested map keys; only the built-in floor does.
- A quarantine **redrive** sends a redacted value as the literal `[REDACTED]` — redaction is a
  display guarantee, not a reversible mask.
- This is display/export hygiene, not access control: CRX/DE can still read the job's properties.

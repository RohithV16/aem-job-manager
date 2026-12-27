---
title: "Property redaction"
description: "How job property names and values are redacted, what the built-in credential floor covers, and the limits."
category: "Architecture and security"
order: 9
---
# Property redaction

Sling job properties regularly carry tokens, customer data or whole payloads. The console replaces
the **values** of property names that match a sensitive-name rule with `[REDACTED]` and keeps the
**names**, so support can see which keys a job carried without seeing what they held.

## Two rules apply together

| Rule | Source | Does an empty list switch it off? |
| --- | --- | --- |
| Configured globs | `redactPropertyPatterns` (OSGi) | Yes — the configured list replaces the component default wholesale |
| Built-in credential floor | `JobMapper.isSensitive` | **No** — always applied, even when the list is empty |

`JobMapper.redactName` checks the built-in floor first, then the configured globs. Configured
patterns only add to the floor, which cannot be switched off: a typo in the list must not start
printing tokens. The built-in rule matches names containing password/passwd/pwd, secret, token,
apiKey/api_key/api-key, credential, authorization, cookie, session, privateKey/private_key, dsn,
connectionstring, passphrase/passcode; names starting with `auth` except names starting with
`author`; names ending with `pass`, `_key` or `-key`, equal to `key`, or starting with `key_`; and
names ending with `Key` or `Passphrase` (camel-case suffixes such as `signingKey`).

## Configuration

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

## What happens to a match

The key survives; the value does not:

```json
{ "apiToken": "[REDACTED]", "path": "/content/acme", "attempt": "2" }
```

Keeping the key is intentional: "the job carried no credentials" and "the job carried a credential
we will not show you" are different diagnoses. Name-matched values become `[REDACTED]`; inline
scrubbing in free text (`JobMapper.redactText`) replaces credential-shaped values in quoted JSON
pairs (`"password": "…"`), `Authorization`/`Proxy-Authorization` headers (including `Bearer`/
`Basic`), standalone `Bearer <token>` strings, and `key=value` / `key: value` / `key value`
fragments with lowercase `[redacted]` (preserving surrounding quotes when present).

## Where it is applied

| Path | Applied in |
| --- | --- |
| Job detail (`detail.model.json`, always detailed) and JSON detail export | `JobMapper.properties(...)` before the DTO is built |
| List JSON (`list.model.json?includeDetails=true`) and JSON list export | Same DTO — nothing to do separately |
| Trigger template (`GET …/api/trigger.json`) | `JobTriggerServiceImpl.buildTemplate(...)` calls `JobMapper.sanitize(...)` with the configured patterns |
| Job list CSV export | Fixed columns only; no job property map is exported |
| Quarantine capture | `QuarantineServiceImpl.snapshot(...)` calls `JobMapper.sanitizeTyped(...)` before the payload is written to `/var/aem-job-manager/quarantine` |
| List search (`q`) | `JobQueryServiceImpl.matchesSearch(...)` redacts raw property values (including nested keys) before building the searchable text |
| Progress log & phases | `JobMapper.toDtoWithDetails` runs `redactAll(rawLog)` before parsing `phases` |
| Outbound notifications (`ChatOpsRelayImpl`) | Runs `JobMapper.redactText` on emitted strings and `JobMapper.isSensitiveName` on `details` and failure-log `properties` entries |

The mapper is the only producer of the DTO's property map, so a new JSON or UI surface that reads the
DTO inherits redaction. Any surface that reads `job.getPropertyNames()` directly (trigger template,
search, quarantine snapshot) must call one of the `JobMapper` redaction/sanitize helpers; otherwise it
bypasses redaction. Platform bookkeeping (`event.job.*`, `slingevent:`, `sling:`, `jcr:`, `rep:`) is
dropped from the detail property map entirely.

## Nested values

`JobMapper.scrubValue` walks maps, collections and arrays recursively. Every nested map key is
rendered and scrubbed through `JobMapper.redactText`, then checked against both the built-in floor
and the configured `redactPropertyPatterns` globs (`redactName(key, patterns)`). Every string value
is passed through `JobMapper.redactText`, which scrubs `key=value` fragments and `Bearer <token>`
pairs in place. Non-String `CharSequence` or custom-object leaf values are likewise rendered and
passed through `redactText`, while numbers, booleans, dates and calendars keep their typed values.
Free text longer than 8,192 UTF-16 characters is truncated to that bound with `…[truncated]` before
redaction, so a multi-megabyte message cannot make regex scanning unbounded.

## What is not redacted

- **Job structural fields** (`topic`, `queue`, retry counts, timestamps) — not customer data.
  Free-text fields such as the result message and progress log are not name-redacted either, but
  `JobMapper.redactText` scrubs inline credentials from them.
- **Audit metadata** — the audit trail is deliberately not name-redacted by key: it contains action
  facts, and a redacted audit row would defeat its purpose. Do not put payloads in audit metadata.
  Inline credentials typed into the audit `message` or non-structured metadata values are still
  scrubbed centrally by `AuditServiceImpl.redactFreeText` before the JCR row, NDJSON line and CSV
  export are produced, so the three surfaces cannot diverge.

## Limits worth stating

- `data` or `payload` is not matched by default; add `*payload*`/`*data*` if your application hides
  secrets there, accepting that a generic name also hides debug content and matches names such as
  `metadata` or `database`.
- The quarantine snapshot caps properties at 200 entries and a 32,768-byte budget, measured as
  the serialized JSON entry size (escaped property name and colon, quotes/escaping around the
  scrubbed value, and a brace/comma reserve). Top-level strings and direct string elements inside
  arrays
  are capped at 4,000 characters (`…` appended); direct array elements are capped before sizing,
  while collection (`List`) and `Map` values are not length-capped individually. Exceeding the
  entry count, budget, or 4,000-character cap sets `propertiesOmitted`. Nested arrays, collections
  and maps are also bounded to `MAX_CONTAINER_ITEMS = 1024` elements before boxing/serialization.
- Separately, an administrator can clear a stored quarantine record in place via
  `POST …/api/quarantine` with `{"action":"redact"}` (which sets `propertiesOmitted: true`).
- Configured globs match whole keys only and support `*` as the sole wildcard; nested map keys and
  collection/array values are scrubbed recursively with the same patterns.
- Quarantine **redrive** does not replay a redacted payload: if the stored record has
  `propertiesOmitted` (redaction, truncation or caps) or any property value recursively contains the
  redaction placeholder (case-insensitive: `[REDACTED]` or `[redacted]`), the endpoint refuses with
  outcome `REFUSED` (HTTP `200`) rather than running the handler against placeholder values.
  Redaction is a one-way guarantee: redacted values cannot be replayed or restored.
- This is display/export hygiene, not access control: the raw job properties remain in Sling's job
  store and are still readable by anyone with repository/service-user access (for example CRX/DE on
  local SDK or AMS where available).

See [Audit trail](./audit-trail.md) for the audit record itself and [Access control](./access-control.md) for the overall security model.

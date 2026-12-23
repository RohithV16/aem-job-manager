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
connectionstring, passphrase/passcode; names starting with `auth` (but not `author`); names ending
with `pass`, `_key` or `-key`, equal to `key`, or starting with `key_`; and names ending with `Key` or
`Passphrase` (camel-case suffixes such as `signingKey`).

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
{ "apiToken": "[REDACTED]", "topic": "com/acme/x", "attempt": 2 }
```

Keeping the key is intentional: "the job carried no credentials" and "the job carried a credential
we will not show you" are different diagnoses. Name-matched values become `[REDACTED]`; inline
scrubbing of `key=value` fragments and `Bearer` tokens in free text uses lowercase `[redacted]`.

## Where it is applied

| Path | Applied in |
| --- | --- |
| Job detail (`includeDetails=true`) and JSON detail export | `JobMapper.properties(...)` before the DTO is built |
| List JSON (`includeDetails=true`) | Same DTO — nothing to do separately |
| Job list CSV export | Fixed columns only; no job property map is exported |
| Quarantine capture | `QuarantineServiceImpl.snapshot(...)` calls `JobMapper.sanitizeTyped(...)` before the payload is written to `/var/aem-job-manager/quarantine` |
| List search (`q`) | `JobQueryServiceImpl.matchesSearch(...)` redacts raw property values (including nested keys) before building the searchable text |

The mapper is the only producer of the job property map, so a new JSON or UI surface that reads the
DTO inherits redaction; re-reading `job.getPropertyNames()` directly would bypass it. Platform
bookkeeping (`event.job.*`, `slingevent:`, `sling:`, `jcr:`, `rep:`) is dropped from the detail
property map entirely.

## Nested values

`JobMapper.scrubValue` walks maps, collections and arrays recursively. Every nested map key is
checked against both the built-in floor and the configured `redactPropertyPatterns` globs
(`redactName(key, patterns)`), and every string value is passed through `JobMapper.redactText`,
which scrubs `key=value` fragments and `Bearer <token>` pairs in place.

## What is not redacted

- **Job structural fields** (`topic`, `queue`, retry counts, timestamps) — not customer data.
  Free-text fields such as the result message and progress log are not name-redacted either, but
  `JobMapper.redactText` scrubs inline credentials from them.
- **Audit metadata** — the audit trail is deliberately not name-redacted: it contains action facts,
  and a redacted audit row would defeat its purpose. Do not put payloads in audit metadata.

## Limits worth stating

- `data` or `payload` is not matched by default; add `*payload*`/`*data*` if your application hides
  secrets there, accepting that a generic name also hides debug content. The quarantine snapshot's
  32 KiB property budget accounts for the full serialized size of nested maps, collections and
  arrays, not the display-truncated text.
- Configured globs match whole keys only and support `*` as the sole wildcard; nested map keys and
  collection/array values are scrubbed recursively with the same patterns.
- Quarantine **redrive** does not replay a redacted payload: if the stored record has
  `propertiesOmitted` or any property value containing `[REDACTED]`, the endpoint refuses with
  outcome `REFUSED` (HTTP `200`) rather than running the handler against placeholder values.
  Redaction is a display guarantee, not a reversible mask.
- This is display/export hygiene, not access control: CRX/DE can still read the job's properties.

See [Audit trail](./audit-trail.md) for the audit record itself and [Access control](./access-control.md) for the overall security model.

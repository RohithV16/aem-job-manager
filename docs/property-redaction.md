# Property redaction

**What this answers**: what stops a customer's API token appearing in the job detail view or in a CSV
export, which names are covered by default, and where to add your own.

## Why it is server-side

A job's properties are whatever the application put there. In real AEM code that routinely includes
customer email addresses, access tokens, signed URLs and whole payloads. The console shows properties
in the detail dialog and exports them as CSV/JSON, and both paths are trivially shareable — a CSV is
the format people paste into a ticket.

Redacting in the browser would be a suggestion, not a control: the API would still ship the token.
Redaction therefore runs **before the DTO exists**, so every consumer (detail, JSON, CSV, quarantine)
sees `[REDACTED]`.

## Configuration

```json
"redactPropertyPatterns": [
  "*token*", "*secret*", "*password*", "*passwd*", "*auth*token*",
  "*authorization*", "*credential*", "*apikey*", "*api_key*", "*private*"
]
```

- **Case-insensitive glob**, matched against the property **name**.
- `*` is the only wildcard. Every other character is matched literally (`Pattern.quote` per
  segment), so a pattern such as `customer+id` matches that exact name instead of acting as a regex.
- Matching is on the whole name: `*token*` matches `apiToken`, `token` and `my_token_value`.
- `*auth*token*` deliberately replaces an earlier `*auth*`: that one redacted `author` and
  `authorEmail`, hiding ordinary attribution while a token named `accessToken` would have been caught
  by `*token*` anyway.
- The shipped list is the default when the property is absent; an empty list disables redaction
  entirely (a deliberate, auditable choice — it is not the default).

## What happens to a match

The key survives; the value does not:

```json
{ "apiToken": "[REDACTED]", "topic": "com/acme/x", "attempt": 2 }
```

Keeping the key is intentional. An operator debugging a failed job needs to know that a token was
present — "the job carried no credentials" and "the job carried a credential we will not show you" are
different diagnoses.

## Where it is applied

| Path | Applied in |
| --- | --- |
| Job detail (`includeDetails=true`) | `JobMapper.properties(...)` before the DTO is built |
| Job JSON export | Same DTO — nothing to do separately |
| CSV export | Same DTO |
| Quarantine capture | `QuarantineServiceImpl` before the payload is written to `/var/aem-job-manager/quarantine` |

Because the mapper is the only producer of the property map, a new export endpoint cannot bypass it
without re-reading `job.getPropertyNames()`, which the architecture test would catch.

## What is not redacted

- **Values inside `resultMessage` and the progress log** — those are redacted by the existing text
  redactor (`JobMapper.redactText`), not by name patterns. It removes `key=value` fragments and
  `Bearer <token>` pairs (the token after the scheme word, which the generic rule alone would leave
  behind); the redacted copy is also what the phase rows are parsed from.
- **The job's own metadata** (`topic`, `queue`, retry counts, timestamps) — not customer data.
- **Audit metadata** — the audit trail is deliberately not name-redacted: it contains action facts, and
  a redacted audit row would defeat its purpose. Do not put payloads in audit metadata.

## Adding a pattern

1. Add the glob to `redactPropertyPatterns` in the OSGi config.
2. Save; the mapper reads the parsed pattern list from `JobManagerSettings` on the next activation.
3. Open a job that carries the property. If the value still renders, check the **name** — redaction
   matches names, not values. Use `*` on both sides when unsure.

## Limits worth stating

- A property named `data` or `payload` is not matched by default. If your application puts secrets in
  a generic container, add `*payload*` or `*data*` — but understand that a generic name also hides
  legitimate debug content.
- Nested maps are not traversed: the pattern matches the top-level property name, and a matching
  top-level entry is replaced entirely. That is the safe direction (a nested token inside a
  non-matching container is the one case this does not catch).
- This is display/export hygiene, not an access control. Anyone with the content package and CRX/DE
  access can still read the job's properties. The control that matters there is who may open the
  console at all.

## Testing it

`JobMapperRedactionTest` asserts that a `*token*` property is `[REDACTED]` while `topic` survives, and
that a custom pattern (`*payload*`) is honoured. The test builds the DTO through the same
`JobMapper.toDto(...)` call the API uses, so it fails if a future change reorders redaction after the
DTO.

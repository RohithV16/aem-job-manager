# Topic-scoped permissions

**What this answers**: how to stop Team A from stopping Team B's jobs on a shared AEM instance,
without giving every team its own console.

![Write authorization](diagrams/03-authorization.png)

*Editable source: [diagrams/03-authorization.drawio](diagrams/03-authorization.drawio) — the PNG and SVG beside it are exports of that file.*

## The default is global

`viewerGroups` / `operatorGroups` / `adminGroups` grant a role **across the whole instance**. On a
platform where Sites, Assets, Commerce and Forms share one author tier, that means any operator in
`operatorGroups` may stop, retry or requeue any custom-topic job — including a 40-minute asset
ingest that another team is mid-way through.

`topicOperatorGroups` scopes the **operator** role by topic prefix.

## Configuration

One entry per prefix:

```json
"topicOperatorGroups": [
  "com/acme/sites|acme-sites-operators",
  "com/acme/assets|acme-dam-operators,acme-dam-leads",
  "com/acme/commerce|acme-commerce-operators"
]
```

Rules:

- `prefix|group1,group2` — the pipe separates the topic prefix from a comma-separated group list.
  A malformed entry (no pipe, empty prefix, empty group list) is ignored, and the rest still apply.
- **When at least one entry parses, operators are scoped.** An operator whose groups match no rule
  gets an empty prefix list, which denies every topic. That is the fail-closed direction: a typo in
  the configuration restricts work rather than silently widening it.
- **Administrators are unrestricted.** Removing history and purging audit are instance-wide powers
  already; pretending they are topic-scoped would be theatre.
- **Reads are scoped too.** When at least one rule parses, the list, statistics, topic filter,
  detail lookup, CSV/JSON exports and `explain`/`attestation` paths only return jobs whose topic
  matches the caller's `topicPrefixes`. A user with only `viewerGroups` (no matching prefix group)
  resolves to an empty prefix list and therefore sees no jobs — add them to the prefix group (or an
  admin group) or leave `topicOperatorGroups` empty for global reads. Administrators remain
  unrestricted. An existing deployment that used `topicOperatorGroups` only for write scoping will
  start hiding out-of-scope rows from non-admin viewers after upgrade.

## Matching

Prefix matching on the Sling topic, with an explicit boundary:

| Prefix | Topic | Allowed |
| --- | --- | --- |
| `com/acme` | `com/acme` | yes |
| `com/acme` | `com/acme/import` | yes |
| `com/acme` | `com/acmex/import` | **no** |
| `com/acme/` | `com/acme/import` | yes (trailing slash normalised) |

`com/acme` never matches `com/acmex` — the boundary is asserted in `TopicPolicyTest`, because a plain
`startsWith` would.

## Where it is enforced

Inside the existing decision, not beside it. `JobActionPolicy.decide(...)` checks topic scope after
the job's state is known to be readable and before the out-of-the-box check:

```
gate (writable → role → action switch)
  → UNKNOWN_STATE
  → TOPIC_NOT_PERMITTED      ← this phase
  → OOTB_PROTECTED
  → the job's own state (ACTIVE/QUEUED, FAILED/STOPPED, terminal…)
```

That single placement is the whole design: `JobMapper` renders the buttons, `JobControlServiceImpl`
refuses the write, the console shows the reason, and the explainer derives the same verdict — because
all four ask the same function.

Reads use the same `TopicPolicy.allows(prefixes, topic)` predicate in `JobQueryServiceImpl` (list,
statistics, detail, topic catalog, CSV export) and in the quarantine/scheduled write guards, so a
scoped operator cannot redrive or cancel another team's job through a path that bypasses
`JobActionPolicy`.

`Capabilities.topicPrefixes` carries the answer to the client:

| Value | Meaning |
| --- | --- |
| `null` | No rules configured, or the caller is an administrator — **unrestricted** |
| `[]` | Scoped to nothing — denies every topic |
| `["com/acme/sites"]` | Scoped to those prefixes |

## The refusal

```json
{ "jobId": "…", "reason": "TOPIC_NOT_PERMITTED",
  "message": "Your team is not scoped to the topic of this job, so stop is not available." }
```

Stable code, translated by the console, never inferred from the message text.

On the write path, an out-of-scope job is reported as `NOT_FOUND` (with no `previousState`), exactly
like a job that does not exist, so a scoped caller cannot use `POST …/api/action` as an existence or
state oracle. `TOPIC_NOT_PERMITTED` stays the per-job affordability reason in `blockedReasons` and
the plan/explainer derivation.

## Worked example

`alice` is in `acme-sites-operators` only. On a Sites job (`com/acme/sites/publish`) she is an
operator: stop, retry and requeue are offered. On an asset ingest (`com/acme/assets/ingest`) the same
job is not listed for her, and a direct `POST …/api/action` by id reports `NOT_FOUND` rather than
leaking its state. `admin` sees both as actionable.

## Interaction with other switches

| Switch | Effect on scope |
| --- | --- |
| `readOnlyMode` | Still the ceiling: scope cannot make a frozen console writable |
| Per-user elevation ([elevation.md](elevation.md)) | Lifts the read-only switch **for that user**; it does not change their prefixes |
| `allowOotbOperations` | Applies after scope — a platform topic is refused as `OOTB_PROTECTED` whether or not it matches a prefix |
| `hiddenTopics` | Neither listed nor operable, independent of scope |

## Failure modes

| Symptom | Cause |
| --- | --- |
| Every operator is denied after a config change | The rules parsed but none of the groups match — check spelling against `/home/groups` ids, not display names |
| An operator still acts on another team's topic | They are in a group listed for that prefix, or they are an admin |
| `topicPrefixes` is `null` for an operator | No rule parsed at all: check the pipe and the group list in the OSGi config |
| A non-admin viewer sees no jobs | Scope rules are configured and the user matches no prefix group; add them to the relevant operator/prefix group or clear `topicOperatorGroups` for global reads |

## Testing it

`TopicPolicyTest` (null allows, empty denies, boundary cases), `JobManagerSettingsTest` (entry
parsing, malformed entries), `JobActionPolicyTest` (the deny code and message, admin unrestricted).

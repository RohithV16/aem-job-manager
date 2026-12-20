---
title: "Topic-scoped permissions"
description: "Restrict the operator role and reads to topic prefixes through topicOperatorGroups."
category: "Architecture and security"
order: 6
landing:
  - group: safety
    order: 3
    title: "Scoped operators"
    blurb: "Restrict operators, and reads, to topic prefixes through topicOperatorGroups."
---
# Topic-scoped permissions

`viewerGroups` / `operatorGroups` / `adminGroups` grant a role **across the whole instance**. On a
platform where Sites, Assets, Commerce and Forms share one author tier, any operator may stop,
retry or requeue any custom-topic job. `topicOperatorGroups` scopes the **operator** role (and
reads) by topic prefix.

![Write authorization](../diagrams/03-authorization.png)

*Editable source: [diagrams/03-authorization.drawio](../diagrams/03-authorization.drawio) — the PNG
and SVG beside it are exports of that file.*

## Configuration

```json
"topicOperatorGroups": [
  "com/acme/sites|acme-sites-operators",
  "com/acme/assets|acme-dam-operators,acme-dam-leads",
  "com/acme/commerce|acme-commerce-operators"
]
```

- `prefix|group1,group2` — pipe separates topic prefix from a comma-separated group list. A
  malformed entry (no pipe, empty prefix, empty group list) is ignored; the rest still apply.
- **When at least one entry parses, operators are scoped.** An operator whose groups match no rule
  gets an empty prefix list, which denies every topic; a typo restricts work rather than widening
  it. **Administrators are unrestricted.**
- **Reads are scoped too.** When at least one rule parses, list, statistics, topic filter, detail
  lookup, CSV/JSON exports and `explain` are limited to the caller's prefixes; out-of-scope
  detail/explain lookups report the job as not found. A user with only `viewerGroups` (no matching
  prefix group) sees no jobs — add them to the prefix group (or an admin group) or leave
  `topicOperatorGroups` empty for global reads.

Prefix matching uses an explicit boundary:

| Prefix | Topic | Allowed |
| --- | --- | --- |
| `com/acme` | `com/acme` | yes |
| `com/acme` | `com/acme/import` | yes |
| `com/acme` | `com/acmex/import` | **no** |
| `com/acme/` | `com/acme/import` | yes (trailing slash normalized) |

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

`JobMapper` renders buttons, `JobControlServiceImpl` refuses the write, and the console shows the
reason; the explainer derives the same verdict through `JobControlService.plan`. All of them call
the same policy. Reads use the same `TopicPolicy.allows(prefixes, topic)` predicate in
`JobQueryServiceImpl`; redrive and trigger write guards use it through `ApiSupport.requireTopic`.

`Capabilities.topicPrefixes` carries the answer to the client: `null` means unrestricted (no rules
or administrator), `[]` means scoped to nothing, and `["com/acme/sites"]` means those prefixes.
On the write path, an out-of-scope job is reported as `NOT_FOUND` (no `previousState`), exactly
like a missing job, so a scoped caller cannot use the action endpoint as an existence or state
oracle. `TOPIC_NOT_PERMITTED` stays the per-job reason in `blockedReasons` and the explainer.

| Switch | Effect on scope |
| --- | --- |
| `readOnlyMode` | Still the ceiling unless the caller holds a live elevation: scope cannot make a frozen console writable |
| Per-user elevation | Lifts read-only for that user; does not change their prefixes |
| `allowOotbOperations` | Applies after scope — a platform topic is `OOTB_PROTECTED` whether or not it matches |
| `hiddenTopics` | Neither listed nor operable, independent of scope |

Failure modes:

| Symptom | Cause |
| --- | --- |
| Every operator is denied after a config change | The rules parsed but none of the groups match — check spelling against `/home/groups` ids, not display names |
| An operator still acts on another team's topic | They are in a group listed for that prefix, or they are an admin |
| `topicPrefixes` is `null` for an operator | No rule parsed: check the pipe and group list in the OSGi config |
| A non-admin viewer sees no jobs | Rules are configured and the user matches no prefix group; add them or clear `topicOperatorGroups` for global reads |

See [Access control](./access-control.md) for roles and the service-user split.

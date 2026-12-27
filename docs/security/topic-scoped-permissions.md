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
retry or requeue any custom-topic job. `topicOperatorGroups` scopes all **non-admin roles** (operators and viewers) for both reads and
writes by topic prefix.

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

- `prefix|group1,group2` — pipe separates topic prefix from a comma-separated group list. Whitespace
  is trimmed, group IDs are matched case-sensitively, duplicate prefixes merge their group lists, and
  a malformed entry (no pipe, empty prefix, empty group list) is ignored; the rest still apply.
  (Note: `entry.indexOf('|')` is used, so an extra pipe in the group portion is not rejected as
  malformed.)
- **When at least one non-blank entry is configured, non-admin callers are scoped.** An entry that
  parses grants only matching prefixes, and a configured-but-all-malformed list fails closed to an
  empty prefix list, which denies every topic. An operator whose groups match no rule gets an empty
  prefix list too; a typo restricts work rather than widening it. **Administrators are
  unrestricted.**
- **Reads are scoped too.** When scope is active (any non-blank entry configured), list, statistics,
  topic filter, detail lookup, CSV/JSON exports and `explain` are limited to the caller's prefixes;
  out-of-scope detail/explain lookups report the job as not found. A user with only `viewerGroups`
  (no matching prefix group) sees no jobs — add them to the prefix group (or an admin group) or leave
  `topicOperatorGroups` empty for global reads. Audit logs and quarantine reads are
  administrator-only, so topic scoping does not apply to them.

Prefix matching uses an explicit boundary:

| Prefix | Topic | Allowed |
| --- | --- | --- |
| `com/acme` | `com/acme` | yes |
| `com/acme` | `com/acme/import` | yes |
| `com/acme` | `com/acmex/import` | **no** |
| `com/acme/` | `com/acme/import` | yes (trailing slash normalized) |

## Where it is enforced

`JobActionPolicy.decide(...)` owns the internal `TOPIC_NOT_PERMITTED` verdict: it checks topic scope
after the job's state is known to be readable and before the out-of-the-box check:

```
gate (writable → role → action switch)
  → UNKNOWN_STATE
  → TOPIC_NOT_PERMITTED      ← topic scope check
  → OOTB_PROTECTED
  → the job's own state (ACTIVE/QUEUED, FAILED/STOPPED, terminal…)
```

`JobControlServiceImpl.plan` and `prepare` mask out-of-scope jobs as `NOT_FOUND` (no `previousState`)
before calling the policy. `plan` and `explain` return only the `NOT_FOUND` reason code with no
state fields. On apply (`prepare`), the message currently differs between a missing job
(`"The job is no longer available."`) and a hidden or out-of-scope job
(`"The job is not available in this console."`). `JobMapper` derives `allowedActions`/`blockedReasons` for the
client, and the console shows the result. Reads use the same `TopicPolicy.allows(prefixes, topic)`
predicate in `JobQueryServiceImpl`; trigger uses it through
`ApiSupport.requireTopic` / `JobTriggerServiceImpl.requireScope` and returns `403 TOPIC_NOT_PERMITTED`
(trigger-by-job-id returns `404 JOB_NOT_FOUND`), while quarantine redrive enforces topic scope
first inside `impl.read(id, capabilities)` and returns `404 NOT_FOUND` (anti-enumeration).

`Capabilities.topicPrefixes` carries the answer to the client: `null` means unrestricted (no
non-blank entries configured, or administrator), `[]` means scoped to nothing, and
`["com/acme/sites"]` means those prefixes. (Distinct from the `topicPrefixes` OSGi setting, which
classifies application topics for `scope=custom` and `allowOotbOperations`.) On the write path, an out-of-scope job is reported as
`NOT_FOUND` (no `previousState`), matching the missing-job reason code. Dry-run plans and the
explainer also return `NOT_FOUND` (with no `previousState`) for an out-of-scope job;
`TOPIC_NOT_PERMITTED` is returned as `403` by the trigger topic guard (quarantine redrive returns
`404 NOT_FOUND` for out-of-scope records, and `TOPIC_NOT_PERMITTED` can remain an internal policy
affordance code).

| Switch | Effect on scope |
| --- | --- |
| `readOnlyMode` | Still the ceiling unless the caller holds a live elevation: scope cannot make a frozen console writable |
| Administrator elevation | Lifts read-only for that administrator; does not change their prefixes |
| `allowOotbOperations` | Checked after scope in `JobActionPolicy`: an in-scope platform topic is `OOTB_PROTECTED` when false; out-of-scope topics fail scope first (`NOT_FOUND` on action/plan/explain and quarantine redrive, `403 TOPIC_NOT_PERMITTED` on trigger) |
| `hiddenTopics` | Neither listed nor operable, independent of scope |

Failure modes:

| Symptom | Cause |
| --- | --- |
| Every operator is denied after a config change | The rules parsed but none of the groups match, or all entries are malformed — check spelling against `/home/groups` ids, not display names, and readiness |
| An operator still acts on another team's topic | They are in a group listed for that prefix, or they are an admin |
| `topicPrefixes` is `[]` for an operator, or the operator is unexpectedly denied on a topic their groups are supposed to cover | `topicOperatorGroups` has configured entries that are malformed or match none of the caller's groups — check the pipe/group spelling and readiness for malformed entries; malformed entries are ignored at runtime and reported as a readiness FAIL whenever any are present (while any malformed entry exists, readiness fails on syntax before checking whether valid entries' groups exist) |
| `topicPrefixes` is `null` for an operator | No non-blank `topicOperatorGroups` entries are configured, so the operator is unrestricted (or the caller is an administrator) |
| A non-admin viewer sees no jobs | `topicOperatorGroups` has configured entries (valid or malformed) and the user matches no prefix group; add them or clear `topicOperatorGroups` for global reads |

See [Access control](./access-control.md) for roles and the service-user split.

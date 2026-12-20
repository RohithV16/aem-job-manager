---
title: "Access control"
description: "Roles, configured group lists, service-user split, repoinit ACLs, read-only mode, topic scope and break-glass elevation."
category: "Security"
order: 1
landing:
  - group: safety
    order: 2
    title: "Break-glass elevation"
    blurb: "Time-boxed, per-user write windows with a reason and optional ticket pattern."
  - group: safety
    order: 3
    title: "Scoped operators"
    blurb: "Restrict operators, and reads, to topic prefixes through topicOperatorGroups."
---
# Access control

Roles come from AEM group membership on the **request** resource resolver; there is no
service-resolver shortcut for user-facing reads or writes. Audit rows record both identities:
`authenticatedAs` (the credential), `effectiveUser` (the resolver identity) and, when the
`x-ims-impersonator` header names a different principal, an `actor` of
`<impersonator> as <effectiveUser>`. A session carrying the `sling.sudo` cookie, or that header
claim, is always read-only: writes answer `403 IMPERSONATED_WRITE_BLOCKED` with no OSGi override.

| Capability | Viewer | Operator | Administrator |
| --- | --- | --- | --- |
| Open console, read `/meta`, list/detail exporters, `/stats` | yes | yes | yes |
| Stop / retry / requeue a job | no | yes | yes |
| Remove a history entry | no | no | yes |
| Read / export / purge the audit trail | no | no | yes |
| Open or close a break-glass write window (`/elevation`) | no | no | yes |

`/meta` returns `readOnlyMode` and a `capabilities` object carrying `canStop`, `canRetry`,
`canRemove`, `canRequeue`, `canViewAudit`, `canPurgeAudit`, `readOnlyMode` and `writable`.
`writable` is the effective write mode: true when read-only is off **or** a live elevation is
active for that user, and every write path consults it rather than `readOnlyMode` alone. `/meta`
also returns an `elevation` block for the caller's **own** state (plus `allowElevation`,
`maxMinutes` and `ticketPattern`). The UI hides controls from the capability set; the servlet
re-checks each one before acting.

```mermaid
flowchart TD
    Req["API request"] --> Auth{"Authenticated user?"}
    Auth -- no --> E401["401 UNAUTHENTICATED"]
    Auth -- yes --> Role["RoleResolver<br/>viewerGroups · operatorGroups · adminGroups<br/>(topicOperatorGroups scopes operators)"]
    Role --> Has{"Role resolved?"}
    Has -- no --> E403["403 FORBIDDEN"]
    Has -- yes --> Cap["Capabilities for role"]
    Cap --> Kind{"Read or write?"}
    Kind -- read --> Scope{"TopicPolicy scope?"}
    Scope -- out of scope --> Hidden["Filtered out / NOT_FOUND"]
    Scope -- in scope --> ReadOk["200 response"]
    Kind -- write --> Gates{"CSRF · RequestGuard · tier<br/>action allowed for role · writable"}
    Gates -- denied --> Refuse["403 / 409 refusal"]
    Gates -- allowed --> Policy["JobActionPolicy.decide<br/>scope · OOTB · hidden · state"]
    Policy -- denied --> Refuse
    Policy -- allowed --> Act["Execute job operation<br/>+ write-ahead audit"]
```

Topic scope is checked after the role and before the job-state rule, so UI buttons, the write
endpoint and the explainer reach the same verdict.

## Groups come from your configuration

The add-on ships **no console groups or user-facing principals**. There is no
`aem-job-manager-*` group to add anyone to, repoinit creates none, and the package grants no group
any ACE. Permissions come only from these keys (full reference:
[configuration.md](../getting-started/configuration.md#groups-start-here)):

| Key | Role it grants | What the role can do |
| --- | --- | --- |
| `viewerGroups` | Viewer | Open the console, list jobs, read details |
| `operatorGroups` | Operator | Viewer plus stop, retry and requeue |
| `adminGroups` | Administrator | Operator plus remove history, read/purge audit, manage shared views, elevation |
| `topicOperatorGroups` | Scoped Operator | Restricts the operator role (and reads) by topic prefix |

The `admin` AEM user is always an administrator, with no configuration. Membership of the platform
`administrators` group does **not** grant a console role. Nested membership is resolved recursively.

### What empty lists mean

- With `viewerGroups` empty, the only readers are the AEM `admin` user and members of configured
  `operatorGroups` or `adminGroups`; only the `admin` user can read when all three lists are empty.
- Every other principal gets `403 FORBIDDEN` naming `viewerGroups`, `operatorGroups` and
  `adminGroups`.
- The readiness doctor on **About** (and the `AEM Job Manager readiness` health check) **FAILs**
  while `viewerGroups` is empty on author, even when higher-role groups are configured; on publish
  an empty list is SKIPped.
- A configured group that does not exist is a FAIL naming the group and its role (`viewer`,
  `operator` or `admin`); the fix names the three keys.

### The shell is readable by everyone; the data is not

The console page and clientlib are `jcr:read` for `everyone`, so the SPA can load and tell the user
which keys to configure instead of showing a bare AEM 403. The security boundary is the API: every
read resolves the caller's role from configured groups on the request resolver and refuses with
`403` before touching the job manager; every write additionally checks role, CSRF token, effective
write mode, tier and action policy. The stores under `/var/aem-job-manager` remain service-user
only.

## Repoinit

`ui.config` ships one shared repoinit script (`osgiconfig/config`, so it runs on author **and**
publish) that:

- creates four service users under `/home/users/system/aem-job-manager/<name>`;
- creates the stores under `/var/aem-job-manager` (`/audit`, `/metrics`, `/requests`, `/elevation`,
  `/quarantine`, `/instances`, `/notify`), plus `/conf/aem-job-manager` with `views` and
  `ownership`;
- sets `deny jcr:read` for `everyone` on `/apps/aem-job-manager`, then `allow jcr:read` on
  `clientlibs`, `components` and `content/dashboard`;
- grants per-principal ACEs for the four service users (no broad single-user fallback; a blank
  subservice name fails closed);
- creates **no groups** — the shell's `everyone` allows are the only non-service ACL.

The script is idempotent and does not grant `jcr:read` on the repository root or `/apps/cq`.
`RoleResolver` first tries the request resolver and, only when it cannot name a role, reads
membership through the `aem-job-manager-read` service user (`jcr:read` on `/home/groups`). That
lookup only names the role; the caller gains no content permission, and the user id always comes
from the request resolver.

### Upgrading from a release that shipped groups

Earlier releases created `aem-job-manager-viewers`, `-operators` and `-admins` and granted them
read on `/apps/aem-job-manager`. Those groups are gone. Repoinit only adds, so existing instances
keep the old group nodes and redundant ACEs until removed; they grant nothing because the role
resolver reads only your configured names. Either list those names in the configured arrays, or
strip the ACEs (`remove allow jcr:read on /apps/aem-job-manager`) and delete the group nodes by
hand.

## Service users

Four mappings ship in `ServiceUserMapperImpl.amended~aem-job-manager`:

| Subservice | Used by | Can | Cannot |
| --- | --- | --- | --- |
| `aem-job-manager-read` | ownership, deployment profiles, readiness, instance view, group-membership fallback | read `/conf/aem-job-manager/ownership`, `/home/groups`, `/home/users`, `/var/aem-job-manager/instances`, `/libs/settings/cloudconfigs` | read audit, requests, elevation, metrics, quarantine, notify or views; write anything |
| `aem-job-manager-write` | quarantine, request store, elevation record, metrics, instance registration, shared views, notification digest cursor | read/write `requests`, `elevation`, `quarantine`, `metrics`, `instances`, `notify`, `/conf/aem-job-manager/views` with `jcr:nodeTypeManagement` | read or write the audit tree |
| `aem-job-manager-audit` | appending an audit record | read, add child nodes, manage node types and modify properties on `/var/aem-job-manager/audit` | delete a node (`jcr:removeNode`/`jcr:removeChildNodes` denied), or reach other paths |
| `aem-job-manager-retention` | nightly retention task and manual purge | `jcr:read`, `jcr:removeNode` and `jcr:removeChildNodes` on the audit tree | append or modify an audit record |

The fourth user exists because ACLs cannot express "append a record but delete a whole expired
day": the append-only user must not hold `jcr:removeNode`, and retention must. `GET
…/api/diagnostics.model.json` opens each resolver and runs `Session.hasPermission` probes for
paths that must be allowed and must be denied (`serviceUser.probes[]`); the diagnostics check fails
if any of the four does not resolve.

The old `aem-job-manager-service` user no longer exists: repoinit does not create it, the mapping
does not list it, and the resolver layer fails closed rather than falling back.

## Triage and scheduling endpoints

- `GET …/api/quarantine` and `GET …/api/quarantine?id=…` require `canViewAudit` (administrator).
  Both the list fetch and a stored-payload read are disclosures and are audited as
  `QUARANTINE_READ`.
- `POST …/api/quarantine` redrives a stored failure (`REDRIVE`); it requires operator role,
  `canRequeue`, effective write mode and a reason when `requireReason` is enabled. A successful
  redrive is audited as `INTENT` then `REDRIVEN` (`ERROR` if creation fails), and a record with
  redacted or omitted properties is audited only as `REFUSED`.
- `POST …/api/trigger.json` creates a job immediately from a template: it requires operator role
  or higher, effective write mode, a topic in the catalog and caller's topic scope, and a reason.
  It is audited as `JOB_TRIGGER` (`INTENT` then `OK`/`ERROR`). `GET …/api/trigger.json` is open to
  any console role, enforces topic scope, and redacts template properties like the detail view.

## What the audit trail proves

The `audit` service user has no remove permission on the `/var/aem-job-manager/audit` store, and
only `retention` deletes whole expired day buckets. **JCR is not WORM**: a principal with write or
CRX/DE access can edit a row in place. Tamper evidence comes from outside the repository: enable
the NDJSON `logger` audit sink and forward it to the platform log store. Full detail:
[audit-trail.md](./audit-trail.md).

An administrator can clear free-text fields and properties in the stored quarantine payload with
`POST …/api/quarantine {"action":"redact"}`; the change is written in place. It is irreversible
**for the live repository only**: a repository backup taken before the redaction can still hold
the original, and the response reports `versioned` and `versioningDetail` (both describe whether
an earlier JCR version can still hold the original). Property redaction is covered in
[audit-trail.md — Property redaction](./audit-trail.md#property-redaction).

## Impersonation

A present `sling.sudo` cookie marks the session as impersonating; a fixed `x-ims-impersonator`
header naming a different principal also marks the session as impersonating and names the
impersonator for attribution. In both cases the session may read but cannot perform write actions
(`403 IMPERSONATED_WRITE_BLOCKED`). The header is only sound if the edge strips client-supplied
copies; a request reaching AEM directly can set it.

## Read-only mode and out-of-the-box topics

**`readOnlyMode` defaults to `true`**: a fresh install cannot stop, retry, remove or requeue
anything. While on, every write capability is `false` regardless of role unless the caller holds a
live break-glass elevation; `JobControlService` refuses crafted requests, and the refusal names
read-only mode. Audit reads remain available to administrators, and the refusal is recorded when
possible. Turn it back on for any change freeze.

`allowOotbOperations` defaults to `false`, so stop/retry/remove/requeue are restricted to custom
topics (matched by `topicMappings` or `topicPrefixes`). Setting it to `true` treats platform topics
such as `com/day/cq/replication/job/*` as operable once writes are enabled.

## Adding users

1. **Tools → Security → Users** (or Groups) in AEM.
2. Add the user to the appropriate configured group.
3. Ask them to reload the console. Role resolution is per request; no restart is needed.

On AEM as a Cloud Service, use the Cloud Manager config pipeline or a repoinit script in your own
project for membership. Do not ship user membership in this package.

## Ownership profiles

Rules under `/conf/aem-job-manager/ownership/<site>` carry `topicPatterns`, `owner`,
`supportContact`, `businessUnit`, `costCenter` and `slaMinutes` (missing text defaults to blank and
`owner` to the site name). Jobs are annotated with `site`, `owner` and `slaBreached`; the registry
never grants or denies an action. Precedence is the longest literal prefix, then fewest wildcards,
then pattern string; the doctor reports a tie as a conflict. See
[operations.md](../operations/operations.md#ownership-profiles).

## Threat model notes

- A viewer can read job payloads through the detail exporter. Do not put secrets in job properties;
  see [audit-trail.md](./audit-trail.md#property-redaction).
- The audit trail records `actor`, `role`, `remoteIp` and `userAgent`; it is not a substitute for
  SIEM retention. CSV exports neutralise spreadsheet formulas and line breaks; they are evidence
  files, not a signed ledger.
- Purging is floored at `auditRetentionDays` (minimum 7 days); an administrator cannot erase the
  recent window.
- Rows from an impersonated session name both principals in `actor` and record `authenticatedAs` /
  `effectiveUser`.
- `CSRF-Token` is required for every POST, including audit purge. Granite's CSRF filter is the
  enforcing control; `RequestGuard` adds content-type, origin and body-size checks. Do not exclude
  `/apps/aem-job-manager/content/dashboard` from the CSRF filter.

---

## Topic-scoped permissions

`viewerGroups` / `operatorGroups` / `adminGroups` grant a role **across the whole instance**. On a
platform where Sites, Assets, Commerce and Forms share one author tier, any operator may stop,
retry or requeue any custom-topic job. `topicOperatorGroups` scopes the **operator** role (and
reads) by topic prefix.

![Write authorization](../diagrams/03-authorization.png)

*Editable source: [diagrams/03-authorization.drawio](../diagrams/03-authorization.drawio) — the PNG
and SVG beside it are exports of that file.*

### Configuration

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
| `com/acme/` | `com/acme/import` | yes (trailing slash normalised) |

### Where it is enforced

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

---

## Break-glass elevation

![Per-user elevation lifecycle](../diagrams/04-elevation.png)

*Editable source: [diagrams/04-elevation.drawio](../diagrams/04-elevation.drawio) — the PNG and SVG
beside it are exports of that file.*

### Why elevation is per user

`readOnlyMode` ships as `true` and is meant to be changed deliberately. A config change is not
attributable, time-boxed or tied to a change window, so elevation makes the highest-risk transition
(writes becoming possible) an auditable, expiring act instead. Grants are keyed by user id:
enabling writes for an incident never enables writes for every operator.

| Action | Endpoint | Who |
| --- | --- | --- |
| Enable writes for yourself | `POST …/api/elevation` with `{reason, ticket, minutes}` (`ticket` optional; `minutes` defaults to `30`) | Administrator |
| Disable your own grant early | `DELETE …/api/elevation` | Administrator |
| Disable another user's grant | `DELETE …/api/elevation?user=<id>` | Administrator |

Both `POST` and `DELETE` require the administrator role; `DELETE` defaults to the caller's own
grant and accepts `?user=<id>` to end another user's. Elevation is the one write path allowed
**while read-only mode is on**, so these endpoints are gated by role, CSRF, the write tier and
`allowElevation`, not by `writable`. `allowElevation=false` is a hard ceiling: the endpoints answer
`403 ELEVATION_DISABLED` and `capabilities.writable` stays false.

### The record

One node per user:

```
/var/aem-job-manager/elevation/<first 40 hex chars of sha256(userId)>
    userId     alice               (the real id; the node name is hashed)
    id         1765670400000       (epoch millis of the grant)
    reason     INC-1234 draining…
    ticket     INC-1234
    grantedAt  2026-12-13T18:00:00Z
    expiresAt  2026-12-13T18:30:00Z
    minutes    30
```

The node name is hashed because a user id may contain `/`, `@` or spaces. `readState` compares the
stored `userId` with the requested one, so a collision cannot hand one user another's grant. The
node is **never deleted**: the write service user has no `jcr:removeChildNodes` on
`/var/aem-job-manager` (that would allow deleting the audit tree too). Expiry clears the record's
properties; revoke marks `revokedAt`, and the next expiry sweep clears them. A record with no
`expiresAt` or a different `userId` is no grant. `ElevationService` caches each user's snapshot for
2 seconds (grant and revoke update the cache).

### Bounds and the ticket pattern

- `MIN_MINUTES` is 5 and `MAX_MINUTES` 240; this build's ceiling is `maxElevationMinutes` = 120
  minutes in `JobManagerSettings` (not an OSGi setting). Requests are clamped to 5–120 minutes, not
  rejected.
- `elevationTicketPattern` (optional regex, for example `^(INC|CHG)-[0-9]+$`); empty disables the
  check. A non-matching ticket is `400 TICKET_INVALID` before the elevation record is written. An
  invalid regex fails closed (matches nothing). `/meta` reports the effective pattern as
  `elevation.ticketPattern`; the server remains authoritative.
- `requireReason` / `minReasonLength` apply to a grant request, as to other operator writes.

### What it does not do

| Expectation | Reality |
| --- | --- |
| "Elevation makes me an operator" | No. It only lifts the read-only switch; a viewer remains a viewer |
| "Elevation lets me act outside my topic scope" | No. `TopicPolicy` still applies |
| "Elevation survives a restart as a flag" | The record is in the repository, so it survives pod restarts and all pods agree |
| "Elevation is permanent until revoked" | It expires on its own; `ElevationExpiryTask` sweeps lapsed records every 5 minutes |

### Expiry, revocation and auditing

`expireIfDue()` iterates the elevation folder, clears every record past `expiresAt` or carrying
`revokedAt`, and returns the lapsed (not revoked) states so the single-instance scheduled task
audits each expiry once. Revoking early writes `revokedAt` (the revoking principal is named in the
audit row), clears the cache, and the next sweep removes the properties.

| Code | When |
| --- | --- |
| `ELEVATION` / `INTENT` | Before a grant or early revoke; a grant carries requested `minutes` and, when supplied, `ticket` in metadata |
| `ELEVATION` / `OK` | After the grant record is written (naming expiry) or after an early revoke (naming target user) |
| `ELEVATION` / `EXPIRED` | The scheduled sweep cleared a lapsed record |

There is no separate `ELEVATION_REVOKE` audit action: the revoke row is `ELEVATION` with outcome
`OK`. `ELEVATION_REVOKE` is only the notification-relay event name. The grant id is stamped as
`metadata.elevation` (with `metadata.elevationActor`) on every write made while it was live.

| Symptom | Cause |
| --- | --- |
| `403 ELEVATION_DISABLED` | `allowElevation=false` |
| `403` "Enabling writes requires the administrator role" | Caller lacks the administrator role (`admin` or a configured admin group) |
| `503 ELEVATION_UNAVAILABLE` | The record could not be written — writes stay disabled (fail closed) |
| Writes still refused after a grant | The action needs a higher role, is disabled in config, or is outside topic scope — check `blockedReasons` |
| Another operator is not elevated | The grant belongs to the user who requested it; grants are not shared |

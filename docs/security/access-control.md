# Access control

Roles come from AEM group membership on the **request** resource resolver. There is no
service-resolver shortcut for user-facing reads or writes. Impersonation is recorded explicitly:
when the IMS impersonator header is present, every audit row carries `authenticatedAs` (the
credential), `effectiveUser` (the resolver identity) and an `actor` of
`<impersonator> as <effectiveUser>`. `blockWritesWhileImpersonating` (annotation default `false`,
but shipped `config.author` sets `true`) makes an impersonated session read-only.

| Capability | Viewer | Operator | Administrator |
| --- | --- | --- | --- |
| Open console, read `/meta`, list/detail exporters, `/stats` | yes | yes | yes |
| Stop / retry / requeue a job | no | yes | yes |
| Remove a history entry | no | no | yes |
| Read / export / purge the audit trail | no | no | yes |
| Open or close a break-glass write window (`/elevation`) | no | no | yes |

`/meta` returns `canStop`, `canRetry`, `canRemove`, `canRequeue`, `canViewAudit`, `canPurgeAudit`,
`readOnlyMode` and `writable`. `writable` is the effective write mode: true when read-only is off
**or** a live elevation is active, and every write path consults it rather than `readOnlyMode`
alone. `/meta` also returns the caller's **own** elevation object. The UI hides controls from the
capability set; the servlet re-checks each one before acting.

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

The add-on ships **no principals**. There is no `aem-job-manager-*` group to add anyone to, the
repoinit creates none, and the package grants no group any ACE. Permissions come only from these
keys (full reference: [configuration.md](../getting-started/configuration.md#groups-start-here)):

| Key | Role it grants | What the role can do |
| --- | --- | --- |
| `viewerGroups` | Viewer | Open the console, list jobs, read details |
| `operatorGroups` | Operator | Viewer plus stop, retry and requeue |
| `adminGroups` | Administrator | Operator plus remove history, read/purge audit, manage shared views, elevation |
| `topicOperatorGroups` | Scoped Operator | Restricts the operator role (and reads) by topic prefix |

The `admin` AEM user is always an administrator, with no configuration. Membership of the platform
`administrators` group does **not** grant a console role. Nested membership is resolved recursively.

### What empty lists mean

- Only the AEM `admin` user, and members of a configured admin group, can read console data.
- Every other principal gets `403 FORBIDDEN` naming `viewerGroups`, `operatorGroups` and
  `adminGroups`.
- The readiness doctor on **About** (and the `AEM Job Manager readiness` health check) **FAILs**
  while `viewerGroups` is empty on author; on publish an empty list is SKIPped.
- A configured group that does not exist is a FAIL naming the group and the key it came from.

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
  `/quarantine`, `/instances`), plus `/conf/aem-job-manager/views` and
  `/conf/aem-job-manager/ownership`;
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
read on `/apps/aem-job-manager`. That is gone. repoinit only adds, so existing instances keep the
old group nodes and redundant ACEs until removed; they grant nothing because the role resolver
reads your configured names. Either list those names in the configured arrays, or strip their ACEs
(`remove allow jcr:read on /apps/aem-job-manager`) and delete the group nodes by hand.

## Service users

Four mappings ship in `ServiceUserMapperImpl.amended~aem-job-manager`:

| Subservice | Used by | Can | Cannot |
| --- | --- | --- | --- |
| `aem-job-manager-read` | ownership, deployment profiles, readiness, instance view, group-membership fallback | read `/conf/aem-job-manager`, `/home/groups`, `/home/users`, `/var/aem-job-manager/instances` | read audit, requests, elevation or metrics; write anything |
| `aem-job-manager-write` | quarantine, request store, elevation record, metrics, instance registration, shared views | read/write `requests`, `elevation`, `quarantine`, `metrics`, `instances`, `/conf/aem-job-manager/views` with `jcr:nodeTypeManagement` | read or write the audit tree |
| `aem-job-manager-audit` | appending an audit record | read, add child, node-type management, modify properties on `/var/aem-job-manager/audit` | delete a node (`jcr:removeNode`/`jcr:removeChildNodes` denied), or reach other paths |
| `aem-job-manager-retention` | nightly retention task and manual purge | `jcr:write` on the audit tree | append an audit record on the normal path |

The fourth user exists because ACLs cannot express "append a record but delete a whole expired
day": the append-only user must not hold `jcr:removeNode`, and retention must. `GET
…/api/diagnostics.model.json` opens each resolver and runs `Session.hasPermission` probes for
paths that must be allowed and must be denied (`serviceUser.probes[]`); the diagnostics check fails
if any of the four does not resolve.

The old `aem-job-manager-service` user no longer exists: repoinit does not create it, the mapping
does not list it, and the resolver layer fails closed rather than falling back.

## Triage and scheduling endpoints

- `GET …/api/quarantine` and `GET …/api/quarantine?id=…` require `canViewAudit` (administrator).
  Reading a stored payload is a disclosure and is audited as `QUARANTINE_READ`.
- `POST …/api/quarantine` redrives a stored failure (`REDRIVE`); it requires operator role,
  `canRequeue`, effective write mode and a reason.
- `GET …/api/scheduled.model.json` is readable by every console role; `POST …/api/scheduled`
  cancels a schedule and requires operator role plus effective write mode.

## What the audit trail proves

The JCR store under `/var/aem-job-manager/audit` is append-only for every principal that writes it
and is deleted only in whole expired day buckets by the retention user. **JCR is not WORM**: a
principal with write access can edit a row in place. Tamper evidence comes from outside the
repository: enable the NDJSON `logger` audit sink and forward it to the platform log store. Full
detail: [audit-trail.md](./audit-trail.md).

`POST …/api/quarantine {"action":"redact"}` overwrites the stored payload in place. It is
irreversible **for the live repository only**: backup still holds the original, and the endpoint
reports `versioned:false` with the reason it checked. Property redaction is covered in
[audit-trail.md — Property redaction](./audit-trail.md#property-redaction).

## IMS binding and impersonation

`allowedImsOrg` (plus optional `allowedEmailDomains`) is fail-closed: with an org configured, a
mismatched claim is `403 IMS_ORG_DENIED` and a missing claim is `403 IMS_CLAIM_MISSING`.
`allowImsBypass` is fixed `false` in this build (not an OSGi setting), so there is no bypass switch.
Empty `allowedImsOrg` is the shipped default and means not enforced.

**Trust boundary:** claims come from fixed request headers (`x-ims-org`, `x-ims-email`,
`x-ims-impersonator`). That is only sound if the edge strips client-supplied copies; a request
reaching AEM directly can set them. Run behind the dispatcher with those headers cleaned, or leave
the binding off.

## Read-only mode and out-of-the-box topics

**`readOnlyMode` defaults to `true`**: a fresh install cannot stop, retry, remove or requeue
anything. While on, every write capability is `false` regardless of role, `JobControlService`
refuses crafted requests, and the refusal says so. Audit reads remain available to administrators,
and the refusal is still recorded when possible. Turn it back on for any change freeze.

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

Rules under `/conf/aem-job-manager/ownership/<site>` annotate jobs with `site`, `owner`,
`supportContact`, `businessUnit`, `costCenter` and `slaMinutes`. They are annotation only: the
registry never grants or denies an action. Precedence is the longest literal prefix, then fewer
wildcards, then pattern string; a tie is reported as a conflict by the doctor. See
[operations.md](../operations/operations.md#ownership-profiles).

## Threat model notes

- A viewer can read job payloads through the detail exporter. Do not put secrets in job properties;
  see [audit-trail.md](./audit-trail.md#property-redaction).
- The audit trail records `actor`, `role`, `remoteIp` and `userAgent`; it is not a substitute for
  SIEM retention. CSV exports neutralise spreadsheet formulas and line breaks; they are evidence
  files, not a signed ledger.
- Purging is floored at `auditRetentionDays`; an administrator cannot erase the recent window.
- An impersonated write names both principals in `actor` and records `authenticatedAs` /
  `effectiveUser`.
- `CSRF-Token` is required for every POST, including audit purge. Granite's CSRF filter is the
  enforcing control; `RequestGuard` adds content-type, origin and body-size constraints. Do not
  exclude `/apps/aem-job-manager/content/dashboard` from the CSRF filter.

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
  lookup, CSV/JSON exports and `explain`/`attestation` only return jobs whose topic matches the
  caller's prefixes. A user with only `viewerGroups` (no matching prefix group) sees no jobs — add
  them to the prefix group (or an admin group) or leave `topicOperatorGroups` empty for global
  reads.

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

`JobMapper` renders buttons, `JobControlServiceImpl` refuses the write, the console shows the
reason and the explainer derives the same verdict because all four ask the same function. Reads use
the same `TopicPolicy.allows(prefixes, topic)` predicate in `JobQueryServiceImpl` and in the
quarantine/scheduled write guards.

`Capabilities.topicPrefixes` carries the answer to the client: `null` means unrestricted (no rules
or administrator), `[]` means scoped to nothing, and `["com/acme/sites"]` means those prefixes.
On the write path, an out-of-scope job is reported as `NOT_FOUND` (no `previousState`), exactly
like a missing job, so a scoped caller cannot use the action endpoint as an existence or state
oracle. `TOPIC_NOT_PERMITTED` stays the per-job reason in `blockedReasons` and the explainer.

| Switch | Effect on scope |
| --- | --- |
| `readOnlyMode` | Still the ceiling: scope cannot make a frozen console writable |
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
attributable, not time-boxed and not tied to a change window, so the highest-risk transition the
product has (writes becoming possible) is an auditable, expiring act instead. The grant is keyed by
the acting user id; one administrator enabling writes for an incident never enables writes for
every operator.

| Action | Endpoint | Who |
| --- | --- | --- |
| Enable writes for yourself | `POST …/api/elevation` with `{reason, ticket, minutes}` | Administrator |
| Disable early | `DELETE …/api/elevation` | The grant holder |
| Disable another user's grant | `DELETE …/api/elevation?user=<id>` | Administrator |

The endpoint is the one write that must work **while read-only mode is on**, so it is gated by
role, CSRF and the write tier, not by `writable`. `allowElevation=false` is a hard ceiling: the
endpoint answers `403 ELEVATION_DISABLED` and `capabilities.writable` stays false.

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
`/var/aem-job-manager` (that would allow deleting the audit tree too), so expiry and revoke clear
the properties. A record with no `expiresAt` is no grant. `ElevationService` caches each user's
snapshot for 2 seconds.

### Bounds and the ticket pattern

- `MIN_MINUTES = 5`, `MAX_MINUTES = 240`, ceiling fixed at 120 minutes (`maxElevationMinutes` in
  `JobManagerSettings`, not an OSGi setting). A request above the ceiling is clamped, not rejected.
- `elevationTicketPattern` (optional regex, e.g. `^(INC|CHG)-[0-9]+$`); empty disables the check. A
  non-matching ticket is `400 TICKET_INVALID` before anything is written. `/api/meta` reports it as
  `elevation.ticketPattern`; the server remains authoritative.
- `requireReason` / `minReasonLength` apply to elevation exactly as to every other write.

### What it does not do

| Expectation | Reality |
| --- | --- |
| "Elevation makes me an operator" | No. It only lifts the read-only switch; a viewer remains a viewer |
| "Elevation lets me act outside my topic scope" | No. `TopicPolicy` still applies |
| "Elevation survives a restart as a flag" | The record is in the repository, so it survives pod restarts and all pods agree |
| "Elevation is permanent until revoked" | It expires on its own; `ElevationExpiryTask` sweeps lapsed records |

### Expiry, revocation and auditing

`expireIfDue()` iterates the elevation folder, clears every record past `expiresAt` or carrying
`revokedAt`, and returns the cleared states so the single-instance scheduled task audits each one
once. Revoking early writes `revokedAt` (the revoking principal is named in the audit row), clears
the cache, and the next sweep removes the properties.

| Code | When |
| --- | --- |
| `ELEVATION` / `INTENT` | Before a grant or early revoke; a grant carries requested minutes and ticket in metadata |
| `ELEVATION` / `OK` | After the grant record is written (naming expiry) or after an early revoke (naming target user) |
| `ELEVATION` / `EXPIRED` | The scheduled sweep cleared a lapsed record |

There is no separate `ELEVATION_REVOKE` audit action: the revoke row is `ELEVATION` with outcome
`OK`. `ELEVATION_REVOKE` is only the notification-relay event name. The grant id is stamped into the
audit metadata of every write made while it was live.

| Symptom | Cause |
| --- | --- |
| `403 ELEVATION_DISABLED` | `allowElevation=false` |
| `403` "Enabling writes requires the administrator role" | The caller is not in `adminGroups` |
| `503 ELEVATION_UNAVAILABLE` | The record could not be written — writes stay disabled (fail closed) |
| Writes still refused after a grant | The action needs a higher role, is disabled in config, or is outside topic scope — check `blockedReasons` |
| Another operator is not elevated | By design: the grant is theirs, not yours |

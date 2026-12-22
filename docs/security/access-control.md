---
title: "Access control"
description: "Roles, configured group lists, service-user split, repoinit ACLs, read-only mode and impersonation."
category: "Architecture and security"
order: 5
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
| Read / export the audit trail | no | no | yes |
| Open or close a break-glass write window (`/elevation`) | no | no | yes |

`/meta` returns `readOnlyMode` and a `capabilities` object carrying `canStop`, `canRetry`,
`canRemove`, `canRequeue`, `canViewAudit`, `readOnlyMode` and `writable`.
`writable` is the effective write mode: true when read-only is off **or** a live elevation is
active for that user, and every write path consults it rather than `readOnlyMode` alone. `/meta`
also returns an `elevation` block for the caller's **own** state (plus `maxMinutes` and
`ticketPattern`). The UI hides controls from the capability set; the servlet re-checks each one
before acting.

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
endpoint and the explainer reach the same verdict. See
[Topic-scoped permissions](./topic-scoped-permissions.md) and
[Break-glass elevation](./break-glass-elevation.md) for those two mechanisms.

## Groups come from your configuration

The add-on ships **no console groups or user-facing principals**. There is no
`aem-job-manager-*` group to add anyone to, repoinit creates none, and the package grants no group
any ACE. Permissions come only from these keys (full reference:
[configuration.md](../getting-started/configuration.md#groups-start-here)):

| Key | Role it grants | What the role can do |
| --- | --- | --- |
| `viewerGroups` | Viewer | Open the console, list jobs, read details |
| `operatorGroups` | Operator | Viewer plus stop, retry and requeue |
| `adminGroups` | Administrator | Operator plus remove history, read/export audit, manage shared views, elevation |
| `topicOperatorGroups` | Scoped Operator | Restricts the operator role (and reads) by topic prefix |

The `admin` AEM user is always an administrator, with no configuration. Membership of the platform
`administrators` group does **not** grant a console role. Nested membership is resolved recursively.

### What empty lists mean

- With `viewerGroups` empty, the only readers are the AEM `admin` user and members of configured
  `operatorGroups` or `adminGroups`; only the `admin` user can read when all three lists are empty.
- Every other principal gets `403 FORBIDDEN` naming `viewerGroups`, `operatorGroups` and
  `adminGroups`.
- The readiness doctor on **About** (and `/api/health.model.json`) **FAILs** only when
  `viewerGroups`, `operatorGroups` and `adminGroups` are all empty; an empty single role
  list is a warning. On publish empty lists are SKIPped.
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
- creates the stores under `/var/aem-job-manager` (`/audit`, `/requests`, `/redrive-requests`,
  `/elevation`, `/quarantine`, `/notify`), plus `/conf/aem-job-manager` with `views` and
  `ownership`;
- sets `deny jcr:read` for `everyone` on `/apps/aem-job-manager`, then `allow jcr:read` on
  `clientlibs`, `components` and `content/dashboard`;
- grants per-principal ACEs for the four service users (no broad single-user fallback; a blank
  subservice name fails closed);
- creates **no groups** — the shell's `everyone` allows are the only non-service ACL.

Earlier releases also created `/var/aem-job-manager/metrics` and
`/var/aem-job-manager/instances` for the removed metrics sampler and instance registry. Repoinit
does not create or grant either path in this build; existing repository nodes are left untouched on
upgrade and can be removed manually if you no longer need them. See
[operations.md — Upgrading and manual cleanup](../operations/operations.md#upgrading-and-manual-cleanup).

The script is idempotent and does not grant `jcr:read` on the repository root or `/apps/cq`.
`RoleResolver` tries the request resolver first. For every non-admin caller whose direct role is
not already `admin`, it also reads membership through the `aem-job-manager-read` service user
(`jcr:read` on `/home/groups`), because a member's request session may be unable to read a
configured group node; the higher of the two resolved roles wins, and `groupsOf`/`groupPaths` merge
the results from both resolvers. That lookup only names the role; the caller gains no content
permission, and the user id always comes from the request resolver.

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
| `aem-job-manager-read` | ownership, deployment profiles, readiness, group-membership fallback | read `/conf/aem-job-manager/ownership`, `/home/groups`, `/home/users`, `/libs/settings/cloudconfigs` | read audit, requests, redrive-requests, elevation, quarantine, notify or views; write anything |
| `aem-job-manager-write` | quarantine, request store (including redrive requests), elevation record, shared views, notification digest cursor | read/write `requests`, `redrive-requests`, `elevation`, `quarantine`, `notify`, `/conf/aem-job-manager/views` with `jcr:nodeTypeManagement` | read or write the audit tree |
| `aem-job-manager-audit` | appending an audit record | read, add child nodes, manage node types and modify properties on `/var/aem-job-manager/audit` | delete a node (`jcr:removeNode`/`jcr:removeChildNodes` denied), or reach other paths |
| `aem-job-manager-retention` | nightly `AuditRetentionJobExecutor` | `jcr:read`, `jcr:removeNode` and `jcr:removeChildNodes` on the audit tree | append or modify an audit record |

The fourth user exists because ACLs cannot express "append a record but delete a whole expired
day": the append-only user must not hold `jcr:removeNode`, and retention must. `GET
…/api/diagnostics.model.json` opens each resolver and runs `Session.hasPermission` probes for
paths that must be allowed and must be denied (`serviceUser.probes[]`): read probes
`/conf/aem-job-manager/ownership` (the allowed path), never the `/conf/aem-job-manager` root that
`everyone` denies; the diagnostics check fails if any of the four does not resolve or any probe
returns `ok: false`.

The old `aem-job-manager-service` user no longer exists: repoinit does not create it, the mapping
does not list it, and the resolver layer fails closed rather than falling back.

## Triage and scheduling endpoints

- `GET …/api/quarantine` and `GET …/api/quarantine?id=…` are administrator-only (`ApiSupport.isAdmin`; `canViewAudit` is the audit-read capability, not the admin predicate).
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

## What the audit record proves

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
[property-redaction.md](./property-redaction.md).

## Impersonation

A present `sling.sudo` cookie marks the session as impersonating; a fixed `x-ims-impersonator`
header naming a different principal also marks the session as impersonating and names the
impersonator for attribution. In both cases the session may read but cannot perform write actions
(`403 IMPERSONATED_WRITE_BLOCKED`); `/meta` capabilities, job `allowedActions` and `/explain`
verdicts are narrowed to the same read-only shape (`writable: false`, action flags false) so the UI
never advertises an action the session cannot perform. The header is only sound if the edge strips client-supplied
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
  see [property-redaction.md](./property-redaction.md).
- The audit trail records `actor`, `role`, `remoteIp` and `userAgent`; it is not a substitute for
  SIEM retention. CSV exports neutralize spreadsheet formulas and line breaks; they are evidence
  files, not a signed ledger.
- Audit retention runs only in the nightly scheduled `AuditRetentionJobExecutor` and deletes buckets older
  than `auditRetentionDays` (minimum 7 days). No HTTP or console path can purge on demand.
- Rows from an impersonated session name both principals in `actor` and record `authenticatedAs` /
  `effectiveUser`.
- `CSRF-Token` is required for every POST. Granite's CSRF filter is the enforcing control;
  `RequestGuard` adds content-type, origin and body-size checks. Do not exclude
  `/apps/aem-job-manager/content/dashboard` from the CSRF filter.

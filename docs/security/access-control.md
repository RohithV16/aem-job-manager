# Access control

## Model

Roles are derived from AEM group membership on the **request** resource resolver. There is no
service-resolver shortcut for user-facing reads or writes. Impersonation is supported and recorded
explicitly: when the IMS impersonator header is present, every audit row carries both
`authenticatedAs` (the credential) and `effectiveUser` (the resolver identity) plus an `actor` of
`<impersonator> as <effectiveUser>`; `blockWritesWhileImpersonating` (OSGi; annotation default
`false`, but the shipped `config.author` configuration sets it to `true`) makes an impersonated session
read-only.

| Capability | Viewer | Operator | Administrator |
| --- | --- | --- | --- |
| Open console, read `/meta`, the list/detail exporters, `/stats` | yes | yes | yes |
| See job detail and phases | yes | yes | yes |
| Stop a job | no | yes | yes |
| Retry a failed job | no | yes | yes |
| Requeue a job (clone) | no | yes | yes |
| Remove a history entry | no | no | yes |
| Read the audit trail | no | no | yes |
| Export audit CSV | no | no | yes |
| Purge audit buckets | no | no | yes |
| Open or close a break-glass write window (`/elevation`) | no | no | yes |

`/meta` returns `canStop`, `canRetry`, `canRemove`, `canRequeue`, `canViewAudit`, `canPurgeAudit`,
`readOnlyMode` and `writable`. `writable` is the effective write mode: it is true when read-only is
off **or** a live elevation is active, and every write path consults it rather than `readOnlyMode`
alone. `/meta` also returns the caller's **own** `elevation` object with `allowElevation`,
`maxMinutes`, `active`, `userId`, `reason`, `ticket` and `expiresAt` — another user's grant is never
described here. The UI uses the capability set to hide controls; the
servlet re-checks each one before acting.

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

`writable` is the read-only ceiling lifted only by `readOnlyMode=false` or a live per-user elevation
grant. Topic scope is checked after the role and before the job-state rule, so every surface (UI
buttons, write endpoint, explainer) reaches the same verdict.

## Groups come from your configuration, not from us

The add-on ships **no principals**. There is no `aem-job-manager-*` group to add anyone to, the
repoinit creates none, and the package grants no group any ACE. Permissions come only from three
configuration keys, and the names in them are whatever your organization already uses:

| Key | Role it grants | What the role can do |
| --- | --- | --- |
| `viewerGroups` | Viewer | Open the console, list jobs, read details |
| `operatorGroups` | Operator | Everything a viewer can do, plus stop, retry and requeue |
| `adminGroups` | Administrator | Everything an operator can do, plus remove history, read the audit trail and purge it |
| `admin` (local bootstrap user) | Administrator | Always, with no configuration at all |

```json
{
  "viewerGroups":   ["acme-jobs-viewers"],
  "operatorGroups": ["acme-jobs-operators"],
  "adminGroups":    ["acme-jobs-admins"],
  "managedGroups":  false
}
```

This is the same model as aem-groovy-console: the product does not own your identity model.
`managedGroups` defaults to `false` and is kept only so an existing PID still deserializes; it no
longer changes what is created, because nothing is created.

Membership of the platform `administrators` group does **not** grant a console role: that group is
assigned for unrelated platform reasons, and console ADMIN includes removing history and purging
the audit trail. Nested membership is resolved recursively, so a user in a team group that is a
member of a configured operator group gets the operator role.

### What empty lists mean

The shipped configuration leaves all three lists empty, and that is the honest product state:

- Only the AEM `admin` user, and members of a configured admin group, can read console data.
- Every other principal gets `403 FORBIDDEN` with a message that names `viewerGroups`,
  `operatorGroups` and `adminGroups` — not a group name the console used to ship.
- The readiness doctor on **About** (and the `AEM Job Manager readiness` health check) **FAILs**
  (not WARNs) while `viewerGroups` is empty on author, and its detail names all three keys.
  On the read-only publish tier an empty list is SKIPped, because there is nothing to operate.
- A configured group that does not exist is a FAIL naming the group and the key it came from.

### The shell is readable by everyone; the data is not

The console *page* and its clientlib are `jcr:read` for `everyone`, so the SPA can load and tell
the user which keys to configure instead of showing a bare AEM 403 before any JavaScript runs. That
is safe because the shell is static application code: it contains no job data, no configuration
values and no secrets. The security boundary is the API. Every read endpoint resolves the caller's
role from the configured groups on the *request* resolver and refuses with `403` before it touches
the job manager; every write endpoint additionally checks the role, the CSRF token, the effective
write mode, the tier and the action policy. The stores under `/var/aem-job-manager` remain
service-user only, so nothing readable by `everyone` can reach audit records, quarantine payloads,
request state or elevation.

Concretely the repoinit does:

```text
set ACL for everyone
  deny jcr:read on /apps/aem-job-manager
end
set ACL for everyone
  allow jcr:read on /apps/aem-job-manager/clientlibs
  allow jcr:read on /apps/aem-job-manager/components
  allow jcr:read on /apps/aem-job-manager/content/dashboard
end
```

The deny on the parent keeps the API resources and the rest of the application tree unreadable;
the child allows are exactly the shell. No per-group ACE is needed for a customer group, so adding
`viewerGroups: ["acme-jobs-viewers"]` requires no repository work at all.

Role resolution honours that: a member's own session is often **not** allowed to read the group
node it belongs to (AEM's default `/home/groups` ACEs are per group, and this add-on grants none),
so `RoleResolver` first tries the request resolver and, only when it cannot name a role, reads
membership through the `aem-job-manager-read` service user (which the repoinit does grant
`jcr:read` on `/home/groups`). That lookup only *names* the caller's role — the caller gains no
content permission from it, the user id always comes from the request resolver, and every read and
write is still authorized by the API from that role. Without it, every customer group would need a
repoinit ACE on `/home/groups`, which is the coupling this console refuses.

### Upgrading from a release that shipped groups

Earlier releases created `aem-job-manager-viewers`, `-operators` and `-admins` and granted them
read on `/apps/aem-job-manager`. That is gone. repoinit only adds, so on an existing instance the
old group nodes and their (now unnecessary) ACEs remain until you remove them. They grant nothing
the console honours — the role resolver reads your configured names — but a group nobody configured
should not linger:

```text
set ACL for aem-job-manager-viewers
  remove allow jcr:read on /apps/aem-job-manager
end
```

Repeat for `-operators` and `-admins`, then delete the group nodes by hand (repoinit does not
remove principals) once no user depends on them. If you want to keep using those names, simply list
them in `viewerGroups`/`operatorGroups`/`adminGroups` — they are ordinary groups now.

## Repoinit

`ui.config` ships one shared repoinit script (in `osgiconfig/config`, so it runs on author **and**
publish) that creates:

- four service users: `aem-job-manager-read`, `-write`, `-audit` and `-retention`, under
  `/home/users/system/aem-job-manager/<name>`
- the stores under `/var/aem-job-manager`: `/audit`, `/metrics`, `/requests`, `/elevation`,
  `/quarantine`, `/instances`, plus the shared-view store `/conf/aem-job-manager/views`.
  `/quarantine` holds the captured failure evidence; `/requests` holds only the action idempotency
  records; `/conf/aem-job-manager/views` holds
  team-wide saved views
- the ownership root `/conf/aem-job-manager/ownership`
- `deny jcr:read` for `everyone` on `/apps/aem-job-manager`, then `allow jcr:read` for `everyone`
  on `clientlibs`, `components` and `content/dashboard`. The platform grants `jcr:read` on `/apps`
  to `everyone`, so without the deny any logged-in user could read the API resources; the child
  allows are what make the console shell loadable by a customer's own groups and on publish. Every
  read and write is authorized by the API, not by the asset ACL.
- per-principal ACEs, summarised below. The read user can read `/conf/aem-job-manager`,
  `/home/groups`, `/home/users` and `/var/aem-job-manager/instances`, and is denied the audit,
  requests, elevation and metrics trees. The write user gets
  `jcr:read,jcr:write,jcr:nodeTypeManagement` on `requests`, `elevation`, `quarantine`, `metrics`
  and `instances`, and is denied the audit tree. The audit user is
  append-only on `/audit` (add child, node-type management and modify properties; `removeNode` and
  `removeChildNodes` denied). The retention user can write `/audit` and is
  not used by the record-writing path. There is no broad single-user fallback: a blank subservice
  name is a configuration fault and fails closed (`ServiceResolvers` returns no resolver) instead of
  quietly opening a user that can read and write every store.
- **No groups at all.** Neither the shared nor the publish repoinit creates a principal or grants
  a group an ACE. The shell's `everyone` allows (above) are the only non-service ACL, and the
  roles come from `viewerGroups`/`operatorGroups`/`adminGroups`.

Quarantine (F2.5) is stored under
`/var/aem-job-manager/quarantine/<fingerprint>/<jobId>`. The dedicated subtree is created by repoinit
and granted to `aem-job-manager-write` only; the read user has no access to it.

The script is idempotent. It does **not** grant `jcr:read` on the repository root or on `/apps/cq`.
The console opens without a per-group ACE on `/apps/aem-job-manager`: the shell is readable because
the repoinit denies `jcr:read` on `/apps/aem-job-manager` for `everyone` and then allows it back on
`clientlibs`, `components` and `content/dashboard` (an allow on a descendant beats the deny on the
parent). Every read and write is then authorized by the API from the caller's group role, so a
customer group needs no repository ACE for the console itself.

### Triage and scheduling endpoints

The Phase 2 surface ships with the rest of the console and is covered by the servlet harness and
unit tests:

- `GET …/api/quarantine` and `GET …/api/quarantine?id=…` require `canViewAudit` (administrator).
  Reading a stored payload is a disclosure and is audited as `QUARANTINE_READ`.
- `POST …/api/quarantine` redrives a stored failure as a new job under `REDRIVE`; it requires
  operator role, `canRequeue`, effective write mode, and a reason.
- `GET …/api/scheduled.model.json` is readable by every console role; `POST …/api/scheduled` cancels
  a schedule and requires operator role plus effective write mode.

## Service users (F7.1: split, not one all-powerful principal)

The write path holds the smallest privilege it can. Four mappings ship, all in
`ServiceUserMapperImpl.amended~aem-job-manager`; each resolver is used by exactly one kind of code
path, and the shipped repoinit gives each the minimum paths it needs:

| Subservice | Used by | Can | Cannot |
| --- | --- | --- | --- |
| `aem-job-manager-read` | ownership and deployment profiles; readiness; the instance view | read `/conf/aem-job-manager`, `/home/groups`, `/home/users`, `/var/aem-job-manager/instances` | read the audit, requests, elevation or metrics trees; write anything |
| `aem-job-manager-write` | quarantine, request store, elevation record, metrics, instance registration, shared views | read/write `requests`, `elevation`, `quarantine`, `metrics`, `instances` and `/conf/aem-job-manager/views` (`jcr:write` + `jcr:nodeTypeManagement`, which Oak needs to create a node under a `sling:Folder`) | read or write the audit tree |
| `aem-job-manager-audit` | appending an audit record | read, add child, node-type management and modify-properties on `/var/aem-job-manager/audit` | delete a node anywhere in the audit tree (`jcr:removeNode`/`jcr:removeChildNodes` denied), and reach any other path |
| `aem-job-manager-retention` | the nightly retention task and the manual purge | `jcr:write` on the audit tree | append an audit record on the normal path (it is not used by `AuditServiceImpl.record`) |

The plan asked for three (read/write/audit). A fourth, `retention`, exists because ACLs cannot
express "append a record but delete a whole expired day": the append-only user must not hold
`jcr:removeNode`, and retention must. Keeping the delete capability in a user that no record-writing
code path can reach is the honest way to have both. this document is the place that says so,
rather than implying the audit user is both.

**Proof, not config.** `GET …/api/diagnostics.model.json` opens each resolver and asks its own
`Session.hasPermission` for the paths that must be allowed and the paths that must be denied
(`serviceUser.probes[]`). On this build all of them pass: the read user is denied the audit and
quarantine trees and can read `/conf`; the write user is denied the audit tree and can add under
`quarantine`; the audit user can add and modify but is denied `remove`; retention can remove an
expired bucket. The diagnostics `serviceUser` check fails if any of the four does not
resolve — a mapping that silently falls back to the system user cannot pass.

The pre-F7.1 `aem-job-manager-service` user is gone: the repoinit no longer creates it, the
service-user mapping no longer lists it, and the resolver layer fails closed rather than falling back
to it. An instance that ran an earlier 1.0.0 snapshot keeps the old principal until it is removed by
hand (`delete service user aem-job-manager-service` in a repoinit of your own); nothing maps to it,
so it can no longer be opened.

## What the audit trail proves, and what it does not

The JCR store under `/var/aem-job-manager/audit` is append-only for every principal that writes it
(`removeNode`/`removeChildNodes` denied for the audit user) and is deleted only in whole expired day
buckets by the retention user. That makes accidental or quiet edits hard, but **JCR is not WORM**: a
principal with write access to the tree can edit a row in place, and nothing in the repository can
prove otherwise. An in-repo SHA-256 chain cannot fix that — whoever can write a row can recompute
every hash around it.

Tamper evidence therefore comes from outside the repository: enable the NDJSON `logger` audit sink
and forward it to the platform log store (Splunk, Sentinel, CloudWatch). That copy is the record an
auditor checks, and it is the reason the chain, its seals and the purge receipts were removed.

## Redaction (F7.3)

`POST …/api/quarantine {"action":"redact"}` overwrites the stored payload in place. It is irreversible
**for the live repository only**: a repository backup taken before the redaction still holds the
original value, and a JCR version would too. The quarantine tree is not versionable by default, and
the endpoint reports `versioned:false` with the reason it checked (`mix:versionable` /
`jcr:versionHistory`). Treat redaction as "removed from the API", not "destroyed evidence".

## IMS binding and impersonation (F7.5)

`allowedImsOrg` (plus optional `allowedEmailDomains`) is fail-closed: with an org configured, a
mismatched claim is `403 IMS_ORG_DENIED` and a request with no claim is `403 IMS_CLAIM_MISSING`.
`allowImsBypass` is a fixed `false` in this build (it is not an OSGi setting), so there is no
bypass switch. Empty `allowedImsOrg` is the shipped default and means "not enforced", exactly the
pre-F7.5 behaviour.

**Trust boundary:** the console reads the claim from fixed request headers (`x-ims-org`,
`x-ims-email`, `x-ims-impersonator`; the header names are constants, not configuration). That is only
sound if the edge strips client-supplied copies; a request that reaches AEM directly can set them.
Run the console behind the dispatcher with those headers cleaned, or leave the binding off.

Impersonation records **both** identities: `authenticatedAs` (the credential), `effectiveUser` (the
resolver the request ran as), and an `actor` of the form `<impersonator> as <effectiveUser>`, so no
row can be read as the impersonated user's own act. `blockWritesWhileImpersonating` makes an
impersonated session read-only in the shipped configuration (the OSGi annotation default is `false`,
but the shipped `config.author` configuration sets it to `true`); reads, including the banner and the
audit trail, still work.


## Read-only mode

**Read-only mode defaults to `true`**: a freshly installed console cannot stop, retry, remove or
requeue anything until an operator turns it off. While it is on, every write capability is
`false` regardless of role, `JobControlService` refuses the action even if a caller crafts the
HTTP request, and the refusal says so explicitly ("The console is in read-only mode"). Audit
reads remain available to administrators, and the record for a rejected action is still written
when possible.

Turn it back on for any change freeze.

## Out-of-the-box topic protection

`allowOotbOperations` defaults to `false`, and the shipped `config.author` keeps it `false`, so
stop/retry/remove/requeue are restricted to custom topics (matched by `topicMappings`,
`topicPrefixes` or a vendor pattern). An install that explicitly sets it to `true` treats platform
topics such as `com/day/cq/replication/job/*` as operable once writes are enabled. Set it to `false`
unless support explicitly owns those platform jobs.

## Adding users

In AEM:

1. **Tools → Security → Users** (or Groups).
2. Add the user to the appropriate group.
3. Ask them to reload the console. Role resolution is per request, so no restart is required.

On AEM as a Cloud Service, use the Cloud Manager config pipeline or a repoinit script in your own
project to create the membership. Do not ship user membership in this package.

## Ownership profiles (F5.6)

Ownership rules under `/conf/aem-job-manager/ownership/<site>` annotate jobs with `site`, `owner`,
`supportContact`, `businessUnit`, `costCenter` and `slaMinutes`. They are annotation only: the
registry never grants or denies an action, and `JobActionPolicy` remains the single write gate.
Precedence is the longest literal prefix, then the pattern with fewer wildcards, then the pattern
string, so two operators always get the same owner; a tie is reported as a conflict by the doctor.

## Threat model notes

- A viewer can read job payloads through the detail exporter. Do not put secrets in job properties.
- The audit trail records `actor`, `role`, `remoteIp` and `userAgent`; it is not a substitute for
  SIEM retention. Export it to your log pipeline if you need long-term evidence.
- Audit CSV exports neutralise spreadsheet formulas and line breaks; they are still evidence files,
  not a signed ledger.
- Purging audit records is floored at `auditRetentionDays`; an administrator cannot erase the recent
  window through the console.
- The audit row is tamper-*evident* only outside the repository: a principal with write access to
  `/var/aem-job-manager/audit` can edit a row in place. An external copy (the NDJSON sink forwarded to
  your SIEM, or object-locked storage) is what makes tampering detectable.
- Redaction overwrites the live copy only. A repository backup (or, if the node were versionable, a
  JCR version) taken before it still contains the original value; the API says so instead of implying
  destruction.
- The IMS claim is read from headers. That is only sound when the edge strips client-supplied copies;
  without that, a caller can claim any allowed org. Leave `allowedImsOrg` empty where you cannot
  guarantee the edge behaviour.
- An impersonated write names both principals in `actor` and records `authenticatedAs` /
  `effectiveUser`; a row naming only the effective user would be a false attribution.
- `CSRF-Token` is required for every POST, including audit purge. Granite's CSRF filter is the
  enforcing control; `RequestGuard` rejects requests that omit the header and adds content-type,
  origin and body-size constraints. Do not exclude `/apps/aem-job-manager/content/dashboard` from the
  CSRF filter; the write endpoints are resources under that page, not `/bin` paths.


---

## Topic-scoped permissions

**What this answers**: how to stop Team A from stopping Team B's jobs on a shared AEM instance,
without giving every team its own console.

![Write authorization](../diagrams/03-authorization.png)

*Editable source: [diagrams/03-authorization.drawio](../diagrams/03-authorization.drawio) — the PNG and SVG beside it are exports of that file.*

### The default is global

`viewerGroups` / `operatorGroups` / `adminGroups` grant a role **across the whole instance**. On a
platform where Sites, Assets, Commerce and Forms share one author tier, that means any operator in
`operatorGroups` may stop, retry or requeue any custom-topic job — including a 40-minute asset
ingest that another team is mid-way through.

`topicOperatorGroups` scopes the **operator** role by topic prefix.

### Configuration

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

### Matching

Prefix matching on the Sling topic, with an explicit boundary:

| Prefix | Topic | Allowed |
| --- | --- | --- |
| `com/acme` | `com/acme` | yes |
| `com/acme` | `com/acme/import` | yes |
| `com/acme` | `com/acmex/import` | **no** |
| `com/acme/` | `com/acme/import` | yes (trailing slash normalised) |

`com/acme` never matches `com/acmex` — the boundary is asserted in `TopicPolicyTest`, because a plain
`startsWith` would.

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

### The refusal

```json
{ "jobId": "…", "reason": "TOPIC_NOT_PERMITTED",
  "message": "Your team is not scoped to the topic of this job, so stop is not available." }
```

Stable code, translated by the console, never inferred from the message text.

On the write path, an out-of-scope job is reported as `NOT_FOUND` (with no `previousState`), exactly
like a job that does not exist, so a scoped caller cannot use `POST …/api/action` as an existence or
state oracle. `TOPIC_NOT_PERMITTED` stays the per-job affordability reason in `blockedReasons` and
the plan/explainer derivation.

### Worked example

`alice` is in `acme-sites-operators` only. On a Sites job (`com/acme/sites/publish`) she is an
operator: stop, retry and requeue are offered. On an asset ingest (`com/acme/assets/ingest`) the same
job is not listed for her, and a direct `POST …/api/action` by id reports `NOT_FOUND` rather than
leaking its state. `admin` sees both as actionable.

### Interaction with other switches

| Switch | Effect on scope |
| --- | --- |
| `readOnlyMode` | Still the ceiling: scope cannot make a frozen console writable |
| Per-user elevation ([Break-glass elevation](#break-glass-elevation)) | Lifts the read-only switch **for that user**; it does not change their prefixes |
| `allowOotbOperations` | Applies after scope — a platform topic is refused as `OOTB_PROTECTED` whether or not it matches a prefix |
| `hiddenTopics` | Neither listed nor operable, independent of scope |

### Failure modes

| Symptom | Cause |
| --- | --- |
| Every operator is denied after a config change | The rules parsed but none of the groups match — check spelling against `/home/groups` ids, not display names |
| An operator still acts on another team's topic | They are in a group listed for that prefix, or they are an admin |
| `topicPrefixes` is `null` for an operator | No rule parsed at all: check the pipe and the group list in the OSGi config |
| A non-admin viewer sees no jobs | Scope rules are configured and the user matches no prefix group; add them to the relevant operator/prefix group or clear `topicOperatorGroups` for global reads |

### Testing it

`TopicPolicyTest` (null allows, empty denies, boundary cases), `JobManagerSettingsTest` (entry
parsing, malformed entries), `JobActionPolicyTest` (the deny code and message, admin unrestricted).


---

## Break-glass elevation

**What this answers**: how an administrator turns writes on for a short window, why that grant
belongs to one person, what the record looks like in the repository, and what it does *not* do.

![Per-user elevation lifecycle](../diagrams/04-elevation.png)

*Editable source: [diagrams/04-elevation.drawio](../diagrams/04-elevation.drawio) — the PNG and SVG beside it are exports of that file.*

### Why elevation exists

`readOnlyMode` ships as `true` and is meant to be changed deliberately. A config change is not
attributable, not time-boxed and not tied to a change window — so the highest-risk transition the
product has (writes becoming possible) is modelled as an auditable, expiring act instead.

### Why it is per user

The first implementation stored one record at `/var/aem-job-manager/elevation`. One administrator
enabling writes for an incident silently enabled writes **for every operator on the instance**: an
act with an owner and a reason turned into a global, unattributed window. That is the defect this
design removes. A grant is keyed by the acting user id, and `active(userId)` answers for that user
only.

### Who may do what

| Action | Endpoint | Who |
| --- | --- | --- |
| Enable writes for yourself | `POST …/api/elevation` with `{reason, ticket, minutes}` | Administrator |
| Disable early | `DELETE …/api/elevation` | The grant holder |
| Disable another user's grant | `DELETE …/api/elevation?user=<id>` | Administrator |

The endpoint is the one write that must work **while read-only mode is on** — turning writes on is
exactly what it replaces — so it is gated by role, CSRF (`RequestGuard.requirePost` /
`requireWrite`) and the write tier, not by `writable`.

`allowElevation=false` is a hard ceiling: the endpoint answers `403 ELEVATION_DISABLED` and
`capabilities.writable` stays false no matter what a record says.

### The record

One node per user under the elevation folder:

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

The node name is a hash because a user id may contain `/`, `@` or spaces, none of which are legal in
a JCR child name. `readState` compares the stored `userId` with the requested one, so a hash
collision cannot hand one user another's grant.

The node is **never deleted**. The write service user deliberately has no `jcr:removeChildNodes` on
`/var/aem-job-manager` (that would be the right to delete the audit tree too), so expiry and revoke
clear the properties instead. A record with no `expiresAt` is "no grant".

Caching: a `ConcurrentHashMap<String, Snapshot>` keyed by user id, 2 seconds. The console reads
capabilities on every request; a repository read per request is wasteful, and a grant cannot be
missed for two seconds in a way that matters.

### Bounds and the ticket pattern

- `MIN_MINUTES = 5`, `MAX_MINUTES = 240`, and the build fixes the ceiling at 120 minutes
  (`maxElevationMinutes` is a constant in `JobManagerSettings`, not an OSGi setting). A request
  above the ceiling is clamped, not rejected, so an operator asking for 90 minutes during a declared
  incident still gets the capped maximum rather than an error.
- `elevationTicketPattern` (optional) is a regular expression the ticket must match, for example
  `^(INC|CHG)-[0-9]+$`. Empty means "not enforced". A non-matching ticket is
  `400 TICKET_INVALID` before anything is written. `/api/meta` reports the pattern as
  `elevation.ticketPattern`, so the dialog can state the rule and refuse an obviously invalid ticket
  before the round trip — the server still validates and is the authority.
- `requireReason` / `minReasonLength` apply to elevation exactly as they do to every other write.

### What it does not do

| Expectation | Reality |
| --- | --- |
| "Elevation makes me an operator" | No. It only lifts the read-only switch for your own capabilities. A viewer remains a viewer |
| "Elevation lets me act outside my topic scope" | No. `TopicPolicy` still applies (see [Topic-scoped permissions](#topic-scoped-permissions)) |
| "Elevation survives a restart as a flag" | The record is in the repository, so it survives a pod restart and every pod agrees on it. That is why it is stored there and not in a field |
| "Elevation is permanent until revoked" | It expires on its own. `ElevationExpiryTask` runs the scheduled sweep |

### Expiry and revocation

`expireIfDue()` iterates the elevation folder, clears every record whose `expiresAt` has passed or
which carries `revokedAt`, and returns the states it cleared so the scheduled task can audit each
one. The task is scheduled `onSingleInstanceOnly`, so one pod performs the sweep and a lapse is
audited once rather than once per pod. Revoking early writes only `revokedAt` (no `revokedBy`
property — the revoking principal is named in the audit row), clears the cache, and the next sweep
removes the properties.

Both paths write an audit row: elevation is a write-mode change, and "who could write at 03:14" is
exactly the question an audit trail has to answer.

### Auditing

| Code | When |
| --- | --- |
| `ELEVATION` / `INTENT` | Before a grant or an early revoke is attempted; a grant carries the requested minutes and ticket in metadata |
| `ELEVATION` / `OK` | After the grant record is written (naming the expiry) or after an early revoke (naming the target user) |
| `ELEVATION` / `EXPIRED` | The scheduled sweep cleared a lapsed record |

There is no separate `ELEVATION_REVOKE` audit action: the revoke row is `ELEVATION` with outcome `OK`
(and actor the caller). `ELEVATION_REVOKE` is only the notification-relay event name for the same
operation.

The grant id is stamped into the audit metadata of every write made while it was live, so a write
can be attributed to the break-glass request that permitted it.

### Failure modes

| Symptom | Cause |
| --- | --- |
| `403 ELEVATION_DISABLED` | `allowElevation=false` |
| `403` "Enabling writes requires the administrator role" | The caller is not in `adminGroups` |
| `503 ELEVATION_UNAVAILABLE` | The record could not be written — writes stay disabled (fail closed) |
| Writes still refused after a grant | The caller is elevated but the action needs a higher role, is disabled in config, or is outside their topic scope — check `blockedReasons` on the job |
| Another operator is not elevated | By design: the grant is theirs, not yours |

### Testing it

`ElevationServiceImplTest` pins the three cases that matter: a grant for one user does not elevate
another, a user id with illegal node characters is stored safely and reads back, and a ticket that
does not match the pattern is refused. `RoleResolverTest` asserts `capabilitiesFor` reports
`writable=true` only for the holder.

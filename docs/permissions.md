# Permissions and roles

## Model

Roles are derived from AEM group membership on the **request** resource resolver. There is no
impersonation and no service-resolver shortcut for user-facing reads or writes.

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
  `/quarantine`, `/instances`, `/receipts`, `/holds`. `/quarantine` holds the captured failure
  evidence; `/requests` holds only the action idempotency records
- the ownership root `/conf/aem-job-manager/ownership`
- `deny jcr:read` for `everyone` on `/apps/aem-job-manager`, then `allow jcr:read` for `everyone`
  on `clientlibs`, `components` and `content/dashboard`. The platform grants `jcr:read` on `/apps`
  to `everyone`, so without the deny any logged-in user could read the API resources; the child
  allows are what make the console shell loadable by a customer's own groups and on publish. Every
  read and write is authorized by the API, not by the asset ACL.
- per-principal ACEs, summarised below. The read user can read `/conf/aem-job-manager`,
  `/home/groups`, `/home/users` and `/var/aem-job-manager/instances`, and is denied the audit,
  requests, elevation, metrics, receipts and holds trees. The write user gets
  `jcr:read,jcr:write,jcr:nodeTypeManagement` on `requests`, `elevation`, `quarantine`, `metrics`
  and `instances`, and is denied the audit, receipts and holds trees. The audit user is
  append-only on `/audit` (add child, node-type management and modify properties; `removeNode` and
  `removeChildNodes` denied). The retention user can write `/audit`, `/receipts` and `/holds` and is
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
| `aem-job-manager-read` | ownership and deployment profiles; readiness; the instance view | read `/conf/aem-job-manager`, `/home/groups`, `/home/users`, `/var/aem-job-manager/instances` | read the audit, requests, elevation, metrics, receipts or holds trees; write anything |
| `aem-job-manager-write` | quarantine, request store, elevation record, metrics, instance registration | read/write those five subtrees (`jcr:write` + `jcr:nodeTypeManagement`, which Oak needs to create a node under a `sling:Folder`) | read or write the audit tree, receipts or holds |
| `aem-job-manager-audit` | appending an audit record | read, add child, node-type management and modify-properties on `/var/aem-job-manager/audit` | delete a node anywhere in the audit tree (`jcr:removeNode`/`jcr:removeChildNodes` denied), and reach any other path |
| `aem-job-manager-retention` | the nightly retention/seal task, legal holds, purge receipts | `jcr:write` on the audit tree, `/receipts` and `/holds` | append an audit record on the normal path (it is not used by `AuditServiceImpl.record`) |

The plan asked for three (read/write/audit). A fourth, `retention`, exists because ACLs cannot
express "append a record but delete a whole expired day": the append-only user must not hold
`jcr:removeNode`, and retention must. Keeping the delete capability in a user that no record-writing
code path can reach is the honest way to have both. `docs/permissions.md` is the place that says so,
rather than implying the audit user is both.

**Proof, not config.** `GET …/api/diagnostics.model.json` opens each resolver and asks its own
`Session.hasPermission` for the paths that must be allowed and the paths that must be denied
(`serviceUser.probes[]`, 15 checks). On this build all 15 pass: the read user is denied the audit and
quarantine trees and can read `/conf`; the write user is denied the audit tree and can add under
`quarantine`; the audit user can add and modify but is denied `remove`; retention can remove a
bucket and add a receipt. The diagnostics `serviceUser` check fails if any of the four does not
resolve — a mapping that silently falls back to the system user cannot pass.

The pre-F7.1 `aem-job-manager-service` user is gone: the repoinit no longer creates it, the
service-user mapping no longer lists it, and the resolver layer fails closed rather than falling back
to it. An instance that ran an earlier 1.0.0 snapshot keeps the old principal until it is removed by
hand (`delete service user aem-job-manager-service` in a repoinit of your own); nothing maps to it,
so it can no longer be opened.

## What the audit chain proves, and what it does not

F7.2 chains every record inside its day bucket (`prevHash`/`recordHash`, SHA-256 over a canonical
field set) and can HMAC-seal a closed bucket. **The chain is unkeyed: it detects casual edits,
accidental corruption and partial tampering, and it enables external anchoring, but a principal with
write access to `/var/aem-job-manager/audit` can recompute every hash and produce a self-consistent
forgery — it is not a signature.** The seal narrows that gap only if `JM_AUDIT_KEY` is a real secret
the JCR writer does not hold; on a local SDK the console derives a development key, marks it
`production:false`, logs that once, and every verification result says which key was used. Rows
written before the chain existed are reported as `UNCHAINED` with a count, never as a break.

## Legal holds (F7.3)

A hold is a fact about a time range, not a flag on a record: `scope: environment` blocks every purge,
`scope: day` blocks the buckets in `from..to`. Every purge path asks the same `blockFor(day)` — the
nightly retention task, the admin purge endpoint and quarantine eviction — and a refusal is audited
as `HOLD_BLOCKED` with the hold id. The hold node is never deleted; a release writes
`releasedAt`/`releasedBy` so the hold having existed stays visible, and both directions are audited
(`HOLD_CREATED`, `HOLD_RELEASED`).

A hold can therefore make the quarantine exceed its size ceiling. That is deliberate: the hold wins,
and the eviction logs how many records it held back. An environment hold on the audit tree stops
retention indefinitely; it is the strongest tool in this section and needs the administrator role.

## Redaction (F7.3)

`POST …/api/quarantine {"action":"redact"}` overwrites the stored payload in place. It is irreversible
**for the live repository only**: a repository backup taken before the redaction still holds the
original value, and a JCR version would too. The quarantine tree is not versionable by default, and
the endpoint reports `versioned:false` with the reason it checked (`mix:versionable` /
`jcr:versionHistory`). Treat redaction as "removed from the API", not "destroyed evidence".

## IMS binding and impersonation (F7.5)

`allowedImsOrg` (plus optional `allowedEmailDomains`) is fail-closed: with an org configured, a
mismatched claim is `403 IMS_ORG_DENIED`, a request with no claim is `403 IMS_CLAIM_MISSING`, and only
`allowImsBypass` (logged at WARN on every use) lets a claim-less request through. Empty
`allowedImsOrg` is the shipped default and means "not enforced", exactly the pre-F7.5 behaviour.

**Trust boundary:** the console reads the claim from request headers (`x-ims-org`, `x-ims-email`,
`x-ims-impersonator`, all configurable). That is only sound if the edge strips client-supplied
copies; a request that reaches AEM directly can set them. Run the console behind the dispatcher with
those headers cleaned, or leave the binding off.

Impersonation records **both** identities: `authenticatedAs` (the credential), `effectiveUser` (the
resolver the request ran as), and an `actor` of the form `<impersonator> as <effectiveUser>`, so no
row can be read as the impersonated user's own act. `blockWritesWhileImpersonating` makes an
impersonated session read-only (reads, including the banner and the audit trail, still work).


### Break-glass elevation

`readOnlyMode` is the ceiling, not the only switch. An administrator can lift it for a bounded
window without editing configuration:

- `POST …/api/elevation` with `{"reason": "...", "ticket": "CHG-1234", "minutes": 30}` grants writes
  until `now + minutes`. The duration is clamped to at least 5 minutes and to
  `min(240, maxElevationMinutes)`; `maxElevationMinutes` defaults to 120.
- `elevationTicketPattern` (OSGi, empty by default) is an optional regular expression the ticket
  must match, for example `^(INC|CHG)-[0-9]+$`. A non-matching ticket is `400 TICKET_INVALID`; an
  invalid expression is logged and disables the check rather than breaking the settings component.
- `DELETE …/api/elevation` ends **your** window early; an administrator may end someone else's with
  `DELETE …?user=<id>`.
- The grant is one record per user under `/var/aem-job-manager/elevation/<sha256(userId)[0..40]>`
  (`userId`, `reason`, `ticket`, `grantedAt`, `expiresAt`, `revokedAt`), written by the service user,
  so every author pod agrees on the current write mode. The child name is a hash because a user id
  may contain `/`, `@` or a space; the `userId` property is compared on every read, so a record can
  only ever answer for its holder. `id` is the grant's `grantedAt` in epoch millis and is copied into
  the audit metadata of every write made while it is live.
- Both grant and revoke are audited (`ELEVATION` INTENT/OK) and the grant is visible in the header
  as "Writes on until 14:35 · admin" with a Disable action.
- The grant lapses on its own; `ElevationExpiryTask` runs every five minutes, clears the record's
  properties (the node stays — deleting it would need a permission the service users must not hold)
  and audits `EXPIRED`. A lapsed record is also refused on read, so a late task cannot extend it.
- `allowElevation: false` in the configuration makes the read-only switch a hard lock that nothing in
  the console can lift — use it where change control forbids in-console elevation.
- Role: administrators only. The effective write mode is exposed as `capabilities.writable`; every
  write path (policy matrix, action executor, audit purge) consults that, never `readOnlyMode` alone.
- Elevation is **per user**: a grant makes exactly one session writable. `capabilitiesFor(user)` is
  evaluated against that user's own record, so a colleague's live grant leaves everyone else in
  read-only mode. Each write records the elevation id in its audit metadata.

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
- The audit chain is tamper-*evident*, not tamper-*proof*: a principal with write access to
  `/var/aem-job-manager/audit` can recompute the hashes. It detects casual edits and enables external
  anchoring; only a seal key the JCR writer does not hold makes the forgery expensive, and only an
  external copy (SIEM, object lock) makes it impossible.
- Legal holds beat every purge path and are auditable in both directions. They can therefore stop
  retention and grow the quarantine; an environment hold is the strongest and most dangerous switch
  in this section.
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

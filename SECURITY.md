# Security policy

AEM Job Manager is an operations console that runs inside AEM as a Cloud Service and can stop,
retry, requeue and remove Sling jobs. A defect here is not a cosmetic defect: treat anything that
lets a caller reach a write endpoint without a role, or read the audit trail without one, as a
security issue.

## Supported versions

| Version | Supported |
| --- | --- |
| `1.1.x` (current Maven Central release line) | yes |
| `1.0.x` and older | no |

Only the `1.1.x` line is supported; fixes are released as a patch on the current minor. `1.0.x`
and earlier lines are not maintained. `CHANGELOG.md` records what each release changed, and
[release.md](docs/contributing/release.md) explains how releases are cut.

## Reporting a vulnerability

Use GitHub private security advisories on
[RohithV16/aem-job-manager](https://github.com/RohithV16/aem-job-manager):

1. Open the repository's **Security** tab and choose **Report a vulnerability**.
2. Include the affected version, the endpoint or class involved, the request you sent and what you
   got back. A reproduction against a local SDK is worth more than a description.
3. Do not open a public issue, pull request or discussion for a suspected vulnerability. A public
   issue tells everyone who runs the console how to reach the endpoint before a fix exists.

Expected first response: an acknowledgement within **3 business days**, and an assessment with a
fix plan or a reasoned "not a vulnerability" within **10 business days**. If the report is accepted,
the advisory stays private until a patched release is published; the fix note in `CHANGELOG.md` and
the advisory credit the reporter unless they ask otherwise.

## The security model

`docs/security/access-control.md` is the reference (see [`access-control.md`](docs/security/access-control.md)); this is the summary you need before deciding whether
something is a vulnerability.

- **Roles come from your groups, never from the package.** Three configuration arrays decide who can
  do what: `viewerGroups` (open the console, list and read jobs), `operatorGroups` (adds stop, retry,
  requeue) and `adminGroups` (adds remove history, shared views management, quarantine
  triage/redrive/redact, break-glass elevation and reading the audit trail; purging runs only via
  the nightly `AuditRetentionJobExecutor`; quarantine reads are not audited). All three ship
  empty and the package creates no principals, so a freshly installed console has no group-based
  reader or writer — only the built-in AEM `admin` user (which always holds `ADMIN`) can open the
  console.
- **Writes are off until you turn them on.** `readOnlyMode` defaults to `true` and every write path
  consults the effective write mode, not the role alone. The shipped state cannot stop, retry,
  remove or requeue anything (shared views are also blocked; `POST …/api/elevation` is intentionally
  allowed for administrators so they can open a time-boxed window).
- **Four service users, split by capability.** `aem-job-manager-read` reads ownership, profiles and
  readiness (and group membership for role resolution); `aem-job-manager-write` has read/write
  (`jcr:write`) on `requests`, `redrive-requests`, `quarantine` and `/conf/aem-job-manager/views`,
  and read/add/modify (no delete) on `elevation` and `notify`; `aem-job-manager-audit` is append-only
  on `/var/aem-job-manager/audit` and is denied `jcr:removeNode` and `jcr:removeChildNodes`;
  `aem-job-manager-retention` owns the deletion paths the nightly retention task needs (expired
  buckets) and is not reachable from any record-writing code path. A blank or unknown subservice
  fails closed rather than falling back. The write user can neither read nor write the audit tree,
  and the read user is denied every write.
- **Impersonation is recorded, not hidden.** AEM's IMS handler may forward an impersonator claim
  (`x-ims-impersonator`); every audit row then records `authenticatedAs`, `effectiveUser` and an
  `user` of `<impersonator> as <effectiveUser>`. A present `sling.sudo` cookie (or the
  impersonator header) always makes the session read-only — there is no OSGi override.
- **Elevation is time-boxed and attributed.** An administrator can lift `readOnlyMode` with
  `POST …/api/elevation` for a bounded window (minimum 5 minutes, ceiling fixed at 120 minutes in
  this build — `maxElevationMinutes` is not an OSGi setting). The request requires a reason and an
  optional ticket; grant, revoke and expiry are audited, and the grant id is copied into the audit
  metadata of every write made while it is live. Early revoke writes `revokedAt` (the audit row
  names the revoking user) and audits `ELEVATION` INTENT/OK. There is no global elevation switch;
  a hard freeze removes administrator eligibility and revokes live grants.
- **Every write is guarded twice.** AEM's Granite CSRF filter is the enforcing control; each write
  endpoint additionally calls `RequestGuard`, which rejects a request without a `CSRF-Token` header,
  enforces same-origin, requires `application/json` on POST and caps the body at 16 KB. Roles are
  re-checked in the servlet — the UI hiding a button is not the control.
- **The audit trail is append-only, not tamper-proof.** Successful writes that pass the write gates
  and reach an endpoint's audit stage append rows under `/var/aem-job-manager/audit`; job-action
  gate/policy refusals and post-intent outcomes are recorded. Request-level refusals rejected
  before an endpoint's audit stage (role, tier, CSRF, read-only and impersonation gateway guards) do
  not write an audit row, and only the retention user can delete a whole expired day
  bucket. JCR is not WORM: a principal with write access to that tree can edit a row in place, and no
  in-repo hash chain changes that. Tamper evidence comes from the NDJSON `logger` audit sink
  forwarded to your log platform — only an external copy (SIEM, object lock) makes an edit
  detectable. The trail also proves nothing about jobs changed outside the console: a job stopped
  from the Felix console, a replication agent paused, or a bundle that dequeues work directly leaves
  no audit row here.

## Known exposure you must handle when you deploy

These are deployment responsibilities, not defects. The console cannot fix them from inside the
bundle.

**Keep the console subtree denied on any Dispatcher-fronted tier.** The console is installed under
`/apps/aem-job-manager/content/dashboard`, and its API is ordinary `.model.json` under that page. A
standard Cloud Manager install is author-only (`cloudManagerTarget=author`, and Author is not
fronted by the publish Dispatcher), but a non-standard Dispatcher-fronted install or a project
`filters.any` with broad `.model.json` or `/apps/*` allows can expose job data, topic names, KPI
counters and the audit trail through the CDN. For those deployments, copy [`docs/dispatcher/ajm_filters.any`](docs/dispatcher/ajm_filters.any) into
your dispatcher configuration and include it **last** in `filters.any`, after `default_filters.any`
and all project allow rules (Dispatcher uses last-match-wins); the fragment denies `/apps/aem-job-manager*`, the `/apps/*/jcr:content/api*` and
`/apps/*/_jcr_content/api*` JSON-export shapes, and the `/conf/aem-job-manager*` and
`/var/aem-job-manager*` roots. It is not part of the AEM content package and is not a Maven module:
customers copy the fragment into their own dispatcher configuration. See
[docs/dispatcher/README.md](docs/dispatcher/README.md).

Verify anonymity from outside AEM — a CI job or a synthetic check against the URL where the console
is actually served, not this bundle probing its own public URL. For a Dispatcher-fronted install,
request `/apps/aem-job-manager/content/dashboard/jcr:content/api/list.model.json` unauthenticated
and expect a login redirect, `401`, `403`, `404` or another non-JSON response; a `2xx` JSON response
means the API is being served anonymously. An author URL behind IMS, a VPN or egress rules cannot
prove anything about a CDN edge, which is why the console has no probe of its own.

**Impersonator header trust.** The impersonator claim is read from the fixed request header
`x-ims-impersonator` (the header name is a constant, not configuration); that is only sound when
your edge strips client-supplied copies of `x-ims-*` headers. A request that reaches AEM directly
can set it. Impersonation mode is also triggered by the `sling.sudo` cookie. Do not treat either
as authentication — AEM's own authentication is the control.

**A viewer can read job payloads.** The detail view and exporters expose job properties to anyone
with the viewer role. Do not put credentials or personal data in Sling job properties, or extend
`redactPropertyPatterns` for properties that legitimately carry sensitive values.

## What is in scope

- Authorization bypass: any read or write reachable without the configured role, or a write that
  executes while `readOnlyMode` is on and no elevation is live.
- CSRF or cross-site write, mass assignment of a job property, or a request-body limit that can be
  exceeded.
- Storage escape: a service user reaching a tree its ACEs deny, or a caller reaching
  `/var/aem-job-manager` directly.
- Audit integrity: a way to delete or modify an audit record through a console endpoint, or purge
  inside the `auditRetentionDays` floor.
- Disclosure through an export (CSV, JSON, audit CSV), including spreadsheet-formula injection that
  survives the export neutralisation.
- Elevation abuse: a non-administrator granting, extending or reviving an expired window.

## What is not

- The default empty configuration. "No groups configured, so only `admin` can read" is the intended
  shipped state, reported as a readiness FAIL on the About tab, not a vulnerability.
- A console that is reachable anonymously because the dispatcher was not configured — that is the
  deployment issue above.
- Header spoofing of `x-ims-impersonator` when you run AEM without an edge that strips the header.
- Anything requiring write access to the JCR repository: a principal who can write
  `/var/aem-job-manager/audit` directly can edit an audit row, and `docs/security/access-control.md` says so.
- Findings from a scanner that has no AEM session and no console role.

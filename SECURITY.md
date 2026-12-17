# Security policy

AEM Job Manager is an operations console that runs inside AEM as a Cloud Service and can stop,
retry, requeue and remove Sling jobs. A defect here is not a cosmetic defect: treat anything that
lets a caller reach a write endpoint without a role, or read the audit trail without one, as a
security issue.

## Supported versions

| Version | Supported |
| --- | --- |
| `1.0.x` | yes |
| anything older | no |

Only `1.0.x` is supported. Fixes are released as a patch on the latest minor (`1.0.x`); earlier
lines are not maintained. The current version is declared in `pom.xml` (`1.0.0-SNAPSHOT` while
`1.0.0` is unreleased) and `CHANGELOG.md` records what each patch changed.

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

`docs/security/access-control.md` is the reference; this is the summary you need before deciding whether
something is a vulnerability.

- **Roles come from your groups, never from the package.** Three configuration arrays decide who can
  do what: `viewerGroups` (open the console, list and read jobs), `operatorGroups` (adds stop, retry,
  requeue) and `adminGroups` (adds remove history, read and purge the audit trail). All three ship
  empty and the package creates no principals, so a freshly installed console has no group-based
  reader — only the AEM `admin` user can read — and no group-based writer.
- **Writes are off until you turn them on.** `readOnlyMode` defaults to `true` and every write path
  consults the effective write mode, not the role alone. The shipped state cannot stop, retry,
  remove or requeue anything.
- **Four service users, split by capability.** `aem-job-manager-read` reads ownership, profiles and
  the instance registry; `aem-job-manager-write` reads and writes `requests`, `bulk`, `elevation`,
  `quarantine`, `metrics`, `instances` and `/conf/aem-job-manager/views`; `aem-job-manager-audit` is
  append-only on `/var/aem-job-manager/audit` and is denied `jcr:removeNode` and
  `jcr:removeChildNodes`; `aem-job-manager-retention` owns the deletion paths the nightly retention
  task needs (expired buckets) and is not reachable from any record-writing code path. There is no
  legacy `-service` mapping: a blank or unknown subservice fails closed rather than falling back.
  The write user can neither read nor write the audit tree, and the read user is denied every write.
- **Impersonation is recorded, not hidden.** AEM's IMS handler may forward an impersonator claim
  (`x-ims-impersonator`); every audit row then records `authenticatedAs`, `effectiveUser` and an
  `actor` of `<impersonator> as <effectiveUser>`. `blockWritesWhileImpersonating` (OSGi; annotation
  default `false`, but the shipped `config.author` configuration sets it to `true`) makes an
  impersonated session read-only.
- **Elevation is time-boxed and attributed.** An administrator can lift `readOnlyMode` with
  `POST …/api/elevation` for a bounded window (minimum 5 minutes, hard maximum 240 minutes; the
  build fixes the ceiling at 120 minutes — `maxElevationMinutes` is not an OSGi setting). The
  request requires a reason and an optional ticket; grant, revoke and expiry are audited, and the
  grant id is copied into the audit metadata of every write made while it is live. Early revoke
  writes `revokedAt` (the audit row names the revoking user) and audits `ELEVATION` INTENT/OK.
  `allowElevation: false` makes read-only a hard lock.
- **Every write is guarded twice.** AEM's Granite CSRF filter is the enforcing control; each write
  endpoint additionally calls `RequestGuard`, which rejects a request without a `CSRF-Token` header,
  enforces same-origin, requires `application/json` on POST and caps the body at 16 KB. Roles are
  re-checked in the servlet — the UI hiding a button is not the control.
- **The audit trail is append-only, not tamper-proof.** Every write, refusal and purge appends one
  row under `/var/aem-job-manager/audit`, and only the retention user can delete a whole expired day
  bucket. JCR is not WORM: a principal with write access to that tree can edit a row in place, and no
  in-repo hash chain changes that. Tamper evidence comes from the NDJSON `logger` audit sink
  forwarded to your log platform — only an external copy (SIEM, object lock) makes an edit
  detectable. The trail also proves nothing about jobs changed outside the console: a job stopped
  from the Felix console, a replication agent paused, or a bundle that dequeues work directly leaves
  no audit row here.

## Known exposure you must handle when you deploy

These are deployment responsibilities, not defects. The console cannot fix them from inside the
bundle.

**The dispatcher must deny the console subtree.** The console is installed under
`/apps/aem-job-manager/content/dashboard`, and its API is ordinary `.model.json` under that page;
the stock AEMaaCS filter set allows exactly that shape
(`/0101 { /type "allow" /extension "json" /selectors "model" /path "/content/*" }`). A dispatcher
that is not told otherwise will serve job data, topic names, KPI counters and the audit trail
through the CDN. Copy `docs/dispatcher/ajm_filters.any` into your dispatcher
configuration and include it **before** `default_filters.any`; the fragment denies
`/apps/aem-job-manager/**`, the `/apps/**/jcr:content/api/**` JSON-export shape and the legacy
`/content` paths. It is not part of the AEM content package and is not a Maven module: customers
copy the fragment into their own dispatcher configuration. See
[docs/dispatcher/README.md](docs/dispatcher/README.md).

Verify anonymity from outside AEM — a CI job or a synthetic check curling the Dispatcher URL, not
this bundle probing its own public URL:

```bash
curl -sS -o /dev/null -w '%{http_code}\n' \
  "https://www.example.com/apps/aem-job-manager/content/dashboard/jcr:content/api/list.model.json"
```

Expect a login redirect or a 401/403 for an unauthenticated request; a `2xx` means the API is being
served anonymously. An Author JVM behind IMS, a VPN or egress rules cannot prove anything about the
edge, which is why the console has no probe of its own.

**IMS header trust is opt-in and off by default.** `allowedImsOrg` (with optional
`allowedEmailDomains`) binds the console to an IMS organisation claim when set: a mismatched claim is
`403 IMS_ORG_DENIED` and a missing claim is `403 IMS_CLAIM_MISSING`. `allowImsBypass` is a fixed
`false` in this build (it is not an OSGi setting), so there is no bypass switch. `allowedImsOrg` is
empty by default, which means the binding is **not enforced**. The claim is read from the fixed
request headers (`x-ims-org`, `x-ims-email`, `x-ims-impersonator` — the header names are constants,
not configuration); that is only sound when your edge strips client-supplied copies of those
headers. A request that reaches AEM directly can set them. Leave the binding off where you cannot
guarantee the edge behaviour, and do not treat it as authentication — AEM's own authentication is
the control.

**A viewer can read job payloads.** The detail view and exporters expose job properties to anyone
with the viewer role. Do not put credentials or personal data in Sling job properties.

## What is in scope

- Authorization bypass: any read or write reachable without the configured role, or a write that
  executes while `readOnlyMode` is on and no elevation is live.
- CSRF or cross-site write, mass assignment of a job property, or a request-body limit that can be
  exceeded.
- Storage escape: a service user reaching a tree its ACEs deny (audit, receipts, holds from the write
  or read user), or a caller reaching `/var/aem-job-manager` directly.
- Audit integrity: a way to delete or modify an audit record through a console endpoint, forge a
  chain entry, or purge inside the `auditRetentionDays` floor.
- Disclosure through an export (CSV, JSON, audit CSV), including spreadsheet-formula injection that
  survives the export neutralisation.
- Elevation abuse: a non-administrator granting, extending or reviving an expired window.

## What is not

- The default empty configuration. "No groups configured, so only `admin` can read" is the intended
  shipped state, reported as a readiness FAIL on the About tab, not a vulnerability.
- A console that is reachable anonymously because the dispatcher was not configured — that is the
  deployment issue above.
- Header spoofing when `allowedImsOrg` is empty (the binding is off) or when you run AEM without an
  edge that strips the headers.
- Anything requiring write access to the JCR repository: a principal who can write
  `/var/aem-job-manager/audit` directly can forge the chain, and `docs/security/access-control.md` says so.
- Findings from a scanner that has no AEM session and no console role.

# Phase 5 — Enterprise adoptability

**Goal:** another enterprise installs this without editing Java, without renaming its groups, and without pretending publish and AMS behave like AEMaaCS.
**Depends on:** Phase 1 (policy + tier awareness), Phase 2 (queue inspection feeds the readiness doctor).
**Exit criteria:** the five retained features DONE; publish profile packaged and inspected; README install story rewritten. F5.5 (tenant profiles) was removed by owner decision; F5.6 (ownership) remains.

| # | Feature | Idea | Effort | Status |
|---|---|---|---|---|
| F5.1 | Bring-your-own groups + readiness doctor | #16 | M | DONE |
| F5.2 | Topology probe | #13 | S | DONE |
| F5.3 | Environment identity | #14 | S | DONE |
| F5.4 | Publish tier + capability descriptor | #12 | M | DONE |
| F5.5 | Tenant/site profiles via CA-Config | #11 | M | REMOVED (owner decision: filtering is already covered by `scope`; tenancy was never isolation) |
| F5.6 | Ownership registry | #15 | M | DONE (owner/site in JSON + CSV + scope; UI columns/KPI pending) |

---

## F5.1 — BYO groups and readiness doctor
**Steps:** `managedGroups` (default `false` for new installs, `true` documented as backward compatible); when off, repoinit creates no groups and only the mapping PIDs matter; readiness check as an `org.apache.sling.hc.api` HealthCheck + a JSON block in About: groups resolve, service-user mapping resolves, `/var/.../audit` writable, every topic prefix matches a known topic, no topic matches two owners, author/publish versions agree.
**Acceptance:** renaming the admin group to `group.aem.ops.jobs-admin` in config grants ADMIN with no repoinit change; a deliberately broken group name produces a readable FAIL row, not a 403 mystery.
**Constraint:** repoinit is additive — a rename needs a cleanup stanza; document it.

## F5.2 — Topology probe
**Steps:** `DeploymentProfileService` from run modes, `/libs/settings/cloudconfigs` presence, Package Manager presence *and* install-permitted, `Sling-InstallerType`; `meta` returns `{topology, mutableApps, selfServiceConfig, links}`; SPA hides "open OSGi console"/"CRX/DE" when unsupported; cache 60 s, recompute on `@Modified`, fall back to conservative.
**Acceptance:** on the local SDK the profile reports `sdk` and shows the console links; forcing `aemaacs` hides them; a probe exception degrades to `unknown` without failing the request.

## F5.3 — Environment identity
**Steps:** `environmentId`/`regionId`/`environmentLabel` in config with `$[env:...]` placeholders documented; emitted in `meta`, audit records, CSV headers, About; startup WARN + banner when a placeholder is still literal.
**Acceptance:** two local runs with different env vars are distinguishable in the UI and in an exported CSV; an unresolved placeholder is visible, not silent.

## F5.4 — Publish tier and capability descriptor
**Steps:** `config.publish` tree (`readOnlyMode=true`, all writes off, no admin group, longer interval); shared repoinit in `config`, author-only ACLs stay in `config.author`; `TierCapabilities` in `meta`; SPA renders from the descriptor; action servlet rejects on tier before touching a job; carve the clientlib path out of the `/apps` deny.
**Acceptance:** the package installs on a publish run mode without repoinit failures; `meta` reports `writesEnabled:false`; every write returns `TIER_READ_ONLY`; `.model.json` still resolves for viewers.
**Note:** no publish instance is available locally — prove it by inspecting the built package's `config.publish` paths and by a unit test of the descriptor logic.

## F5.5 — Tenant profiles via CA-Config (removed)
**Status:** removed before release. `TenantRegistry`, `ConfigurationResolver`, `/conf/aem-job-manager/tenants`, `?tenant=`, the DTO fields and the readiness row are gone. `scope` plus the configured topic sets cover the filtering need; ownership (F5.6) remains.

## F5.6 — Ownership registry
**Steps:** `/conf/aem-job-manager/ownership/<site>` nodes (`topicPatterns`, `owner`, `supportContact`, `businessUnit`, `costCenter`, `slaMinutes`), precedence longest-prefix then most-specific wildcard, conflicts logged and surfaced in readiness; `site`/`owner`/`slaBreached` as columns, KPI segments, CSV columns, and `scope=site:<id>`.
**Acceptance:** overlapping patterns resolve deterministically and the conflict is visible; the OOTB topic maps to a "Platform" owner; export includes owner and site.

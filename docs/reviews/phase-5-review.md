# Phase 5 (adoptability) — code review

**Scope:** the Phase 5 delivery as it stood at `Fri Dec 11 14:10 IST 2026` — the adoptability
services (`DeploymentProfileService`, `EnvironmentIdentity`, `TenantRegistry`,
`ConfigurationResolver`, `OwnershipRegistry`, `ReadinessService`, `ReadinessHealthCheck`,
`InstanceRegistration`, `ServiceResolvers`), the read/export path (`ListCsvServlet`, `MetaModel`,
`HealthModel`, `ConsoleContext`, `AuditCsvServlet`, `AuditRequest`), the write servlets' tier gate,
`ui.config` (repoinit, `config.author`, `config.publish`), `ui.apps` content, and
`ui.frontend/src/{lib/topology.ts, components/AboutView.tsx, components/Header.tsx}`.

**Method:** static review of the working tree plus the *built* `ui.config` package
(`ui.config/target/aem-job-manager.ui.config-1.0.0-SNAPSHOT.zip`, built 13:57, inspected with
`unzip -l`). No Maven/npm run, no instance, no edit outside this file.

**Snapshot.** Another agent is editing `core/` and `ui.frontend/src/` for Phase 6 during this read:
`ReadinessService.java` changed at 14:00 and `DeploymentProfileService.java` at 13:28, and
`MetricsPromServlet.java` / `ApiRequestFilter.java` appeared in `api/` after the first listing.
Everything below was re-checked against the files as they are now (`md5`: `ReadinessService`
`6aea572d…`, `DeploymentProfileService` `e5a17da8…`, `AuditCsvServlet` `4ae4bbc8…`). Two entries are
marked **unstable at read time**; the rest were verified symbol-by-symbol after the churn.

**Counts:** 2 Critical, 4 High, 7 Medium, 5 Low.

## Severity table

| # | Sev | `file:symbol` | Operator-visible consequence | Minimal fix |
| --- | --- | --- | --- | --- |
| C1 | Critical | `DeploymentProfileService:topology()`/`link()`/`probe()` | Viewers on SDK/AMS get instance-admin links that 403; the 60 s cache hands one caller's permission-derived profile to everyone | Compute `link.enabled` per caller from `hasPermission`; cache only resolver-independent facts |
| C2 | Critical | `ReadinessService:groups()` + `config.publish` | Every publish instance reports FAIL/CRITICAL on a correct config; no non-admin can read the publish console | Tier-aware group check; ship/require a publish reader group |
| H1 | High | `OwnershipRegistry:conflicts()` | A documented nested hierarchy (`site/*` + `site/payroll/*`) is reported as a doctor FAIL | Report a conflict only at equal specificity |
| H2 | High | `ReadinessService:groups()`/`report()` | PASS for a check that could not run; viewer and admin see different doctors for the same instance | Service resolver only; `SKIP` when unverifiable |
| H3 | High | `config.author` defaults (`topicPrefixes`, `allowOotbOperations`, `readOnlyMode`) | Upgrade lists every platform job and makes it operable; writes silently stop | Release-note as breaking; empty prefixes must not mean "everything is custom" |
| H4 | High | `AuditRequest:writeCsv`, `AuditCsvServlet:doGet`, `JobControlServiceImpl:intent/finish` | `$[env:…]` printed in the export file name; `environment` blank on the `OK` row of every action | One `environmentStamp()` applied centrally in `AuditServiceImpl.record()` |
| M1 | Medium | `ConfigurationResolver:limit()` | A tenant's `defaultLimit` never applies to a query | Pass `0` when the caller omitted `limit` |
| M2 | Medium | `TenantRegistry:visible()/mayRead()` | Tenant gate is inert on a readable `/conf`, or the whole feature 403s on a locked one; no doctor row either way | Document the ACE; add a doctor row |
| M3 | Medium | `TenantRegistry:forTopic()/best()` (no caller) | `tenant`/`tenantLabel` mean "requested tenant", not longest-prefix as documented | Call `best()` in `annotations()`, or fix docs |
| M4 | Medium | `ElevationRevokeServlet:doDelete()` | One write endpoint mutates the repo on a read-only tier | Call `requireWriteTier()` |
| M5 | Medium | `MetaModel:initialize()` features / `JobActionPolicy:gate` | `/meta` can advertise writes the tier refuses | Capabilities consult `writesAllowedByTier()` |
| M6 | Medium | `TopicLabels:matches()` / `OwnershipRegistry:specificity()` | `com/acme/*/job` silently matches nothing | WARN on non-trailing `*`, or implement globs |
| M7 | Medium | `TenantRegistry:Tenant.matches()` | A label-only tenant shows an empty console | Document it, or inherit the global topic set |
| L1 | Low | `AboutView.tsx` `selfServiceConfig` branch | A failed probe is described as "managed outside the console" | Distinct copy for `unknown` |
| L2 | Low | `Topology.links.href`, `topology.ts:isMutable()` | Three descriptor fields with no consumer | Consume or drop |
| L3 | Low | `ListCsvServlet:doGet` environment cell | Empty `environment` for a label-only install | Use the display value |
| L4 | Low | `operations.md:378`, `README.md` roadmap, `permissions.md:104` | Docs contradict the delivery (publish "does not need the console", adoptability "not available") | Update the four passages |
| L5 | Low | `ReadinessHealthCheck:execute()` | "All N checks passed" while rows are SKIP | Report the skipped count |

## Critical

### C1. The topology links are a property of the platform, not of the caller — and the probe result is cached across users

`core/…/service/DeploymentProfileService.java:topology()` (L113–124), `probe()` (L148–206),
`link()` (L208), `mutable` (L191).

`links.*.enabled` is derived only from `mutable`, which is derived only from `profile`
(`!managed && !probeFailed && (sdk|ams)`). `installPermitted` — the one per-caller fact the probe
does collect — is *not* passed to `link()`. So on an SDK or AMS author, **every** console user,
viewer included, gets `osgiConsole`, `configMgr`, `crxDe` and `packageManager` enabled; a viewer
clicking them gets the 403 the phase exists to remove. `deprecated`/`mutableApps` is exactly the
"instance-admin links are hidden where they would 403" claim (README.md:48), and it does not hold
for any caller who is not an instance administrator.

The cache makes this worse in both directions. `cached` is one field on a singleton
(`L52`, `L121–122`) keyed on `(now, settings.revision())` — not on the resolver.
`installPermitted` is computed with `resolver.adaptTo(Session.class).hasPermission("/etc/packages",
ADD_NODE)` (`L162`) from the *request* resolver, so:

- the first caller's permission profile decides what every caller sees for 60 s;
- on an AMS 6.5 instance (which ships `/libs/settings/cloudconfigs`), a viewer who lacks add-node on
  `/etc/packages` classifies as `aemaacs` (`L96`), so `/meta` and the readiness doctor report the
  wrong platform for that user, and the working links disappear;
- an admin who warms the cache first hands viewers `installPermitted:true`, `profile:ams` — the
  descriptor then advertises links that 403, the precise lie F5.2 was written to prevent.

*Operator-visible:* two people looking at the same instance disagree about the platform; the
console offers links that 403 (SDK/AMS viewers) or hides links that work (AMS viewers after a
viewer warmed the cache).

*Minimal fix:* split the probe into a resolver-independent part (run modes, package-manager
registration) that may be cached on `revision`, and a cheap per-call part
(`hasPermission` on `/etc/packages` and on `/system/console`); compute `link.enabled` as
`mutable && callerMayOpen(console)` and never cache it. If you keep one cache, key it on
`Resolver.getUserID()` and say so in the field name.

### C2. Publish is CRITICAL out of the box, and no non-admin can read the publish console

`core/…/service/ReadinessService.java:groups()` (L119–178, esp. L129 and L134–142);
`ui.config/…/config.publish/…JobManagerConfig.cfg.json` (`"adminGroups": []`);
`ui.config/…/config/…RepositoryInitializer~aem-job-manager.cfg.json` (no `create group`);
`JobManagerConfig.java:viewerGroups()` (L120, default `aem-job-manager-viewers`).

Three facts combine:

1. `config.publish` sets `adminGroups: []` deliberately ("no admin group", README.md:139).
   `groups()` treats an empty role set as `missing.add("no admin group is configured")` → **FAIL**.
2. `config.publish` does not set `viewerGroups`/`operatorGroups`, so the `@AttributeDefinition`
   defaults (`aem-job-manager-viewers`, `-operators`) apply.
3. The repoinit creates no groups and `managedGroups` is `false`, so those defaults do not exist on
   a fresh install → `userManager.getAuthorizable(...)` returns null → **FAIL** for both.

Net: every publish instance reports `status: FAIL` from the doctor and `CRITICAL` from the
`AEM Job Manager readiness` health check, on a deployment that is configured exactly as shipped.
A monitoring probe on `hc.tags=aem-job-manager` pages on a healthy publish. And because
`RoleResolver` returns `NONE` for anyone outside `viewerGroups`, **every non-admin read on publish
is a 403** — so "reads still resolve for a viewer on publish" is false as shipped: the only identity
that can open the publish console is the local `admin` user.

*Minimal fix:* (a) make the group check tier-aware — on `tier == publish`, an empty `adminGroups` is
expected, not a failure, and SKIP the operator/admin rows; (b) ship `viewerGroups`/`operatorGroups`
explicitly in `config.publish` (they are already the documented names, but stating them makes the
publish contract readable) and state in README/operations that a BYO install must set them for
publish too; (c) treat "an empty role set" as a configuration *choice* (WARN naming the consequence)
rather than FAIL, since `adminGroups: []` is a documented, intentional value.

---

## High

### H1. A correct ownership hierarchy is reported as a doctor FAIL

`core/…/service/OwnershipRegistry.java:conflicts()` (L149–170), `overlapping()` (L172–182);
`ReadinessService.java:ownership()` (L241–250).

`conflicts()` flags **any** pair of patterns from different sites where one is a prefix of the other,
with no specificity comparison. So the configuration the docs recommend — site A owns
`com/acme/*`, site B owns `com/acme/payroll/*` — is reported as
`FAIL Topic ownership: More than one owner claims these topics: com/acme/* (A) vs
com/acme/payroll/* (B)`, with the fix text "narrow the topicPatterns … so each topic has one
owner". That is wrong twice: resolution is deterministic (`best()`/`specificity()` L116–146 pick
the longer prefix), and `docs/operations.md:169–171` promises a conflict only "at the same
specificity". A customer who follows the docs gets a permanent red row and is told to flatten a
correct hierarchy.

*Minimal fix:* only report a conflict when `specificity(left) == specificity(right)` **and** the
patterns overlap; leave nested prefixes to precedence (they are the documented case).

### H2. The readiness doctor reports PASS for a check it could not run, and its rows differ per caller

`core/…/service/ReadinessService.java:groups()` (L134–136, L174–177); `report()` (L96–105);
`api/HealthModel.java` (L100).

- `userManager == null` → `continue`, so nothing is verified, and the method falls through to
  `Check.pass("groups", …, configured + " configured group(s) resolve")`. A check that cannot run
  reports PASS, not SKIP. The same shape exists in the `managedGroups` branch, where
  `userManager == null` is folded into "the default groups do not exist".
- `report()` is called with the *caller's* resolver from `HealthModel` but with the *service*
  resolver from `ReadinessHealthCheck`. `UserManager.getAuthorizable()` is itself ACL-checked, so a
  viewer without read on `/home/groups/...` gets `FAIL group 'x' … could not be resolved:
  RepositoryException` where the administrator sees `PASS`. The About panel and the health check can
  therefore disagree about the same instance at the same moment — the opposite of "one row per
  broken thing".

*Minimal fix:* pass only the service resolver to every check (the caller's resolver buys nothing —
the doctor reads configuration and ACLs, not user data), and return `Check.skip(...)` when
`userManager == null` instead of counting `configured` and inventing a count.

### H3. Upgrading silently moves platform jobs into the operable set, and turns writes off

`ui.config/…/config.author/…JobManagerConfig.cfg.json` (diff vs HEAD), with
`TopicCatalog.java:addDiscovered()` (L211–214), `isCustom()` (L94–108),
`JobQuery.java:siteScope()` and `defaultScope=custom`.

Three shipped-default changes land on every existing install with the next package:

| Property | before | after | effect on upgrade |
| --- | --- | --- | --- |
| `topicPrefixes` | `[com/mandg/, com/prudential/]` | `[]` | with an empty prefix set `addDiscovered()` admits *every* discovered handler topic, so `isCustom()` is true for platform topics and `defaultScope=custom` now lists `com/day/cq/replication/job/*` and friends |
| `allowOotbOperations` | `false` | `true` | those platform jobs become stop/retry/remove/requeue-able once writes are on |
| `readOnlyMode` | `false` | `true` | writes stop on upgrade until someone flips it back |

Individually each is documented (README.md:47, :133–135; permissions.md:170–176); the *combination*
is not: a console that previously showed only the customer's own jobs, and refused operations on
platform jobs, now shows and can act on every Sling job. The CHANGELOG frames the first as a feature
("The shipped configuration no longer contains a customer topic namespace") and does not mention
either of the other two. The deleted `VendorOagConfig~*.cfg.json` files are absent from the built
package, so an existing OAG install also loses its vendor configuration on the same install.

*Minimal fix:* release-note all four as breaking defaults, and — the actual code fix — treat
"`topicPrefixes` is empty" as *no* custom topics rather than "everything is custom" for
`defaultScope=custom`, or keep the platform-topic exclusion by deriving it from
`TopicCatalog.handlerTopics()` instead of from a customer namespace.

### H4. An unresolved `$[env:…]` is printed as an environment name in the audit export's file name, and most audit rows carry no environment at all

`api/AuditRequest.java:writeCsv(…, String environmentId)` (L51–59), `api/AuditCsvServlet.java:doGet()`
(L52), `service/JobControlServiceImpl.java:intent()` (L691–700) and `finish()` (L748–767),
`api/ApiSupport.java:withElevation()` (L97–118).

- `AuditCsvServlet` passes `context.environment().id()` — the **raw** value. `$[env:AJM_ENVIRONMENT_ID]`
  is therefore sanitised into the download name as
  `aem-job-manager-audit-__env_AJM_ENVIRONMENT_ID_-2026-12-11.csv`. Every other surface guards with `unresolved ? "unresolved" : configured ? id :
  "unconfigured"` (`ListCsvServlet:71–72`, `ApiSupport:103`); this one does not, so the placeholder
  is printed as an environment name in an artefact that leaves the instance.
- The `environment` **column** is read from row metadata (`AuditRequest:73`), and only
  `ApiSupport.record()` injects it. `JobControlServiceImpl` builds its own audit events
  (`L697`, `L765`) with `withElevation()` (`L851`), which adds `elevation`/`elevationActor` and
  **not** `environment`, and `ElevationExpiryTask` builds its `EXPIRED` event with no metadata at
  all. So for every real job action the `INTENT` row (servlet) has an environment and the `OK` row
  (service) does not. "Stamped on every audit row" (README.md:49, operations.md:115) is false, and
  the exported column is blank exactly where an auditor needs it.

*Minimal fix:* one helper — `environmentStamp()` returning `unresolved|unconfigured|id` — used by
`AuditCsvServlet`, both CSV writers and `AuditEvent` construction; inject the stamp centrally in
`AuditServiceImpl.record()` so no producer can forget it.

---

## Medium

### M1. A tenant's `defaultLimit` is never applied on any query path

`service/ConfigurationResolver.java:limit()` (L56–63); `api/JobApiExportModel.java:query()` (L166–167);
`api/ListCsvServlet.java:query()` (L110–112); `api/MetaModel.java` (L94–96);
`service/JobQueryServiceImpl.java:normalize()` (L806–810).

Every query path passes the caller's limit as `requested` (the exporter defaults it to
`settings.defaultLimit()`, so `requested > 0` always), which selects the first branch of
`limit()` — `tenantMax` is only ever used as a ceiling. `Tenant.defaultLimit` therefore affects
`/meta`'s `defaults.limit` and nothing else, and the SPA never reads `meta.defaults`
(no `defaults` reference in `ui.frontend/src`). "Tenant profiles … set a label, topic prefixes and
page limits" (README.md:50, permissions.md:192–193) is one third wrong.

*Minimal fix:* drop `defaultLimit` from the tenant record, or pass `0` as `requested` when the
caller did not send `limit` so the tenant default is actually used.

### M2. Tenant readability depends on an ACE nobody ships — the gate is either inert or the feature is unusable (**unstable at read time** — `TenantRegistry` untouched, but `ReadinessService` churn is adjacent)

`service/TenantRegistry.java:visible()` (L81–86), `load()` (L145–172), `mayRead()` (L174–181);
`api/MetaModel.java` (L88, L154); repoinit ACL block
(`…RepositoryInitializer~aem-job-manager.cfg.json` L14).

Only `aem-job-manager-service` is granted `jcr:read on /conf/aem-job-manager`. No ACE is shipped for
any console group, and neither `README` nor `permissions.md` tells an operator to add one. Which
failure occurs depends on the platform's default ACL on `/conf`, which this review cannot observe:

- if `/conf` (or `/conf/aem-job-manager`) is readable by `everyone` on the target, `mayRead()` is
  always true and the "honoured only when readable" gate can never refuse anyone — a customer who
  adds a `deny` gets a 403 instead, with no doctor row explaining it;
- if it is not readable, `getResource(ROOT)` returns null, `/meta` reports `tenants: []`, and every
  `?tenant=` is `403 TENANT_FORBIDDEN` — the feature is dead on arrival, and the doctor says nothing.

Either way the docs are incomplete: permissions.md:189–202 should state the exact ACE a tenant needs
(`allow jcr:read on /conf/aem-job-manager/tenants for <viewer group>`), and the doctor should carry a
row for "tenant root not readable by this caller" rather than leaving a 403 to be discovered.

### M3. Longest-prefix tenant tagging exists only in unit tests

`service/TenantRegistry.java:forTopic()` (L105) / `best()` (L109); `JobQueryServiceImpl:annotations()`
(L589–598); `model/JobDtos.java` (`tenant` comment) and `docs/api.md:364–369`.

`TenantRegistry.forTopic`/`best` have **no production call site** (grep: only `TenantRegistryTest`).
`annotations()` assigns `tenant = tenantFor(query)` — the tenant the caller *requested* — so the
`tenant`/`tenantLabel` columns mean "the tenant this export was scoped to", not "the tenant whose
prefix is the longest match for this topic" as the domain comment, the CHANGELOG and `docs/api.md`
all state. On a global (`?tenant=` absent) export the column is always empty even when every row's
topic belongs to a tenant.

*Minimal fix:* either call `best(topic, visibleTenants)` in `annotations()` (one line, and the
existing tests then describe real behaviour), or correct the comment and the docs to "the requested
tenant".

### M4. One write endpoint has no tier gate

`api/ElevationRevokeServlet.java:doDelete()` (L36–70).

It calls `requireView`, `canViewAudit`, `RequestGuard.requireWrite`, then `elevation.revoke(actor)`
and two audit writes — but never `context.requireWriteTier()`, alone among the write servlets
(`JobActionServlet:56`, `AuditPurgeServlet:41`, `QuarantineServlet:96`, `ScheduledServlet:51`,
`ElevationServlet:42`). On a publish tier (or with `topologyOverride=publish`) the repository is
still mutated and audited. "Every write endpoint refuses with `403 TIER_READ_ONLY` before it
resolves a job" (README.md:49, operations.md:130–131) is false. The action is benign in direction
(it ends a write window), but the invariant is the invariant.

*Minimal fix:* call `context.requireWriteTier()` after `requireView`, before `RequestGuard` — or
document the exception as deliberate in the same sentence that makes the claim.

### M5. The capability matrix does not know about the tier, so `/meta` can advertise writes that 403

`api/MetaModel.java:initialize()` (L119–123); `api/JobActionPolicy.java:gate(action, capabilities,
settings)`; `api/ConsoleContext.java:requireWriteTier()` (L64–69).

`features.*` (and each job's `allowedActions`) come from `capabilities`/`settings` only. On a publish
instance whose config was copied from author (`readOnlyMode=false`, `allowStop=true`), `/meta`
reports `stop: true` and every job row carries `STOP` in `allowedActions`, while the write returns
`403 TIER_READ_ONLY`. The shipped `config.publish` is conservative, so this is latent — but the
defence is config, not code, and the same shape is what C1 punishes in the link descriptor.

*Minimal fix:* `ConsoleContext.capabilities()` should return `JobDtos.Capabilities.none()`-with-role
when `!deployment.writesAllowedByTier()`, so the matrix, the buttons and the endpoint agree.

### M6. Ownership patterns with an interior `*` silently never match

`util/TopicLabels.java:matches()` (L32–44); `OwnershipRegistry.specificity()` (L139–146).

`matches()` supports an exact topic or a trailing `*` only; `specificity()` nevertheless scores on
"the first `*`", implying interior wildcards are supported. `com/acme/*/job` is compared as a literal,
matches nothing, and produces no doctor row (the pattern is not a "prefix that matches no known
topic" because that check reads `settings.topicPrefixes()`, not ownership patterns). An operator gets
silently unowned jobs.

*Minimal fix:* reject (WARN) any ownership pattern with a `*` that is not the last character, or
implement glob matching; either way stop scoring patterns the matcher cannot evaluate.

### M7. A tenant with no `topicPrefixes` blanks the console for anyone who selects it

`service/TenantRegistry.java:Tenant.matches()` (L53–63); `JobQueryServiceImpl.accept()` (L556–559);
`TenantRegistryTest.emptyPrefixListMatchesNothing()`.

`matches()` returns false for every topic when the list is empty, so `?tenant=<label-only>` returns
zero rows rather than the global view. This is asserted as intended in a unit test but appears in no
document, and it is the natural first thing a customer does with a tenant (create one for the label).
Combined with M1 (`defaultLimit` inert) the "label" half of a tenant profile is the only part that
works and the only part that can make the console look empty.

*Minimal fix:* either document "a tenant with no prefix matches no jobs", or treat an empty prefix
list as "inherit the global topic set".

---

## Low

### L1. A failed probe is rendered as "managed" in the About copy
`ui.frontend/src/components/AboutView.tsx` (L156–164). `selfServiceConfig` is false for
`unknown`/probe failure, and the `else` branch says "This instance's configuration and code are
managed outside the console". A probe exception is not a managed platform; the descriptor's `profile`
says `unknown` right next to that sentence.

### L2. Descriptor fields the SPA never reads
`api/DeploymentProfileService.java:Topology.links` exposes `href`, but `AboutView` hardcodes
`/system/console`, `/crx/de/index.jsp`, etc.; `links.packageManager` is never rendered at all; and
`ui.frontend/src/lib/topology.ts:isMutable()` has no caller outside its test. Three contract fields
with no consumer — either consume them or drop them, so the descriptor stays the single source.

### L3. The job CSV's `environment` column is empty for a label-only environment
`api/ListCsvServlet.java` (L71–72). The cell is `identity.id()`, while the header/`/meta` show
`label` (which falls back from id). An install configured with `environmentLabel` only exports
`environment=""` on every row while the UI shows a name.

### L4. Stale documentation that contradicts the delivery
- `docs/operations.md:378` — "The `ui.config` package is author-only (`config.author`); publish does
  not need the console." Directly contradicted by the shipped `config.publish` (confirmed inside the
  built package).
- `README.md:54–66`, "On the roadmap (not available)" table, row *Adoptability*: "Tenant/site
  profiles, publish tier, topology probe, ownership registry, bring-your-own groups" — all shipped
  and listed in the *shipped* table 20 lines above.
- `README.md:24` — "**Phase 1 is complete (8/8)**" as the only status sentence, on a tree that
  carries Phases 2–5.
- `docs/permissions.md:104–106` — "the dashboard page is under `/apps/aem-job-manager`, which the
  three groups may read." No such ACE is shipped; the page is readable because of the
  `allow jcr:read on /apps/aem-job-manager/content/dashboard` carve-out for `everyone`, under an
  `everyone` deny on the parent.

### L5. The health check reports PASS while rows are SKIP
`service/ReadinessHealthCheck.java` (L48–50). "All N readiness checks passed" is emitted whenever
there are no FAIL/WARN rows, including a report that is entirely SKIP (no service resolver, no
instances registered, no environment configured). Say "N checks, M skipped".

---

## Claims that do not hold

Every assertion about Phase 5 in README/docs/CHANGELOG that the code does not support. Each row is
the claim as written, then what the code actually does.

| # | Claim (where) | Reality (symbol) |
| --- | --- | --- |
| 1 | "instance-admin links are hidden where they would 403" (README.md:48, CHANGELOG) | `DeploymentProfileService.link()` — links depend on `mutable`/profile only; every viewer on SDK/AMS gets enabled links that 403 (C1) |
| 2 | "the probe … only reports AEMaaCS on positive evidence" (CHANGELOG) | `classify()` is fed `installPermitted` from the caller's resolver and cached for all callers, so a permission-less caller on AMS with `/libs/settings/cloudconfigs` is reported as `aemaacs` (C1) |
| 3 | "a readiness doctor … reports one row per broken thing" (CHANGELOG, README.md:47) | `ReadinessService.groups()` returns PASS when `UserManager` is unavailable, and its rows are ACL-dependent per caller (H2) |
| 4 | "a topic claimed by two owners" is a doctor FAIL; "at the same specificity" (CHANGELOG, operations.md:169–171) | `OwnershipRegistry.conflicts()` ignores specificity and FAILs on correctly nested prefixes (H1) |
| 5 | "`environmentId` … stamped on the header, `/meta`, every audit row and both CSV headers" (README.md:49, CHANGELOG, operations.md:115) | `JobControlServiceImpl` audit events carry no `environment`; only servlet-layer rows do; the audit CSV column is blank for the `OK` rows (H4) |
| 6 | "A literal `$[env:…]` … never printed as an environment name" (CHANGELOG, operations.md:114) | `AuditRequest.writeCsv` stamps the raw `id()` into the download file name (H4) |
| 7 | "Every write endpoint answers `403 TIER_READ_ONLY` before it resolves a job" (README.md:49, operations.md:130, `docs/api.md:316`) | `ElevationRevokeServlet.doDelete` never calls `requireWriteTier()` (M4) |
| 8 | "`config.publish`: read-only … every action switch off" and "reads still resolve for a viewer on publish" (README.md:49, phase-5 plan §F5.4 acceptance) | every non-admin read on publish is a 403 until the operator creates `aem-job-manager-viewers` or overrides `viewerGroups`; the doctor reports FAIL/CRITICAL by design (C2) |
| 9 | "Tenant … page limits" / "`defaultLimit`/`maxLimit`" (README.md:50, permissions.md:192–193) | only `maxLimit` is applied; `defaultLimit` reaches `/meta` and is dropped (M1) |
| 10 | "jobs tagged by longest-prefix topic match" / "the tenant whose prefix is the longest match" (CHANGELOG, `JobDtos.Job` comment, `docs/api.md:365`) | `TenantRegistry.best()` has no production caller; the annotation is the requested tenant (M3) |
| 11 | "`?tenant=` is honoured only when readable" (README.md:50, permissions.md:194–196) | true but untestable in practice: no ACE is shipped for console groups, so the gate is inert or the feature 404s/403s silently depending on the platform's `/conf` default (M2) |
| 12 | "The id is stamped on … both CSV exports … (file name and `environment` column)" (operations.md:116) | `list.csv` has a fixed file name; `audit.csv` stamps the raw id (H4) |
| 13 | "The `ui.config` package is author-only (`config.author`); publish does not need the console" (operations.md:378) | `config.publish` ships in the built package (verified in the 13:57 zip) (L4) |
| 14 | "Adoptability … [not available]" (README.md roadmap table) | all five features are shipped and listed in the shipped table (L4) |
| 15 | "the dashboard page is under `/apps/aem-job-manager`, which the three groups may read" (permissions.md:104–106) | no such ACE; readability comes from the `everyone` carve-outs under an `everyone` deny (L4) |
| 16 | "`managedGroups=true` … makes the doctor expect them" (CHANGELOG, permissions.md:53–56) | true — but `false` (the default) makes the doctor FAIL on the shipped default names that no longer exist, on both tiers, with no tier exception (C2) |

---

## Checked and found holding

- `classify()` upstream direction: `cloud` run mode or cloud configs-without-install-permission is
  required for `aemaacs`; `sdk` requires the actual `sdk` run mode; no evidence falls to `unknown`,
  never to `cloud`. The four-way unit test in `DeploymentProfileServiceTest` matches the code.
- Probe exception path: `probeFailed` forces `profile=unknown`, clears `installPermitted`,
  `packageManager` and `cloudConfigs`, and adds the exception class to `detail`. The request is not
  failed. Cache invalidation on `@Activate @Modified` plus `settings.revision()` works.
- `tier()` is publish-first, and `writesAllowedByTier()` refuses on the publish run mode *and* on the
  diagnostic override, before any job is resolved.
- `requireWriteTier()` is genuinely first in `JobActionServlet`, `QuarantineServlet`,
  `ScheduledServlet`, `AuditPurgeServlet` and `ElevationServlet` — reads are not gated, so no
  previously-public read turned 403.
- `EnvironmentIdentity.of()` detects a literal placeholder in id, region *and* label, reports
  `unresolved` before `configured`, and logs one WARN at activation
  (`JobManagerSettings.warnOnPlaceholders()`); `/meta`, `/health`, the header chip and the About
  banner all read the same flags.
- List CSV escaping: commas and quotes are quoted, CR/LF folded to spaces, and `= + - @` prefixed
  with `'` — a `consoleTitle`, label or topic containing `,`/`"`/newline cannot break the parse.
- Query cache key (`JobQueryServiceImpl.cacheKey()`) includes `settings.revision()`, `role`,
  `writable` and `tenant`, so a tenant-scoped or role-scoped answer is never served to another
  tenant or role from the list cache.
- Tenant resolution is per request and stateless (`ConfigurationResolver` holds no state); an
  unreadable tenant is a `403 TENANT_FORBIDDEN`, not a silent fallback to the global profile — in
  `/meta`, `list.model.json` and `list.csv` alike.
- `OwnershipRegistry` never gates an action: its only production call sites are `accept()` (an
  explicit `scope=site:<id>` filter) and `annotations()`; `JobActionPolicy` remains the sole write
  gate. `orPlatform()` returns `null` for an unowned custom topic and `Platform` only for OOTB.
- Published `config.publish` is present in the built package, and the repoinit/service-user mapping
  are in `config` (not `config.author`), so they apply to publish as claimed.
- The `/apps` deny is correctly carved out (`clientlibs`, `components`, `content/dashboard`), so the
  shell renders for a customer group and on publish — the ordering (deny on the parent, allow on
  descendants) evaluates in the descendants' favour.
- `RoleResolver.isMember()` walks `memberOf()` recursively with a visited set, so a customer group
  nested under a team group resolves and a membership cycle terminates. No repoinit edit is needed
  for a rename.
- The SPA *hides* disabled links rather than greying them (`AboutView` renders `null`), so a disabled
  link cannot navigate — the failure is in the enabled direction (C1), not this one.

---

## What I could not determine statically

1. **Whether the tenant feature works on a real instance.** It hinges on the platform's default ACL
   for `/conf` (`/conf/aem-job-manager/tenants`), which is not in this repo. `M2` states both
   outcomes; one `hasPermission` on a real SDK would settle it.
2. **Whether `/libs/settings/cloudconfigs` exists on the customer's AMS version.** `C1`'s
   wrong-`aemaacs` branch needs it plus a caller without add-node on `/etc/packages`. The SDK ships
   the folder but also the `sdk` run mode, so the SDK cannot reproduce it.
3. **No publish instance.** `tier()` and `writesAllowedByTier()` are unit-level pure functions and
   `config.publish` is in the built package, but nothing here exercises a real publish run mode, the
   publish Granite shell, or `hc.tags` aggregation. The F5.4 acceptance criterion ("installs on a
   publish run mode without repoinit failures") is untested by anything in the tree.
4. **The FileVault delete semantics on upgrade.** The built `ui.config` package no longer contains
   the old `config.author/…RepositoryInitializer~aem-job-manager.cfg.json` or the
   `VendorOagConfig~*.cfg.json` files, and the filter root (`/apps/aem-job-manager/osgiconfig`)
   covers both paths. If the import deletes them, `H3`'s vendor loss is real and the stale
   group-creating repoinit disappears; if it merges without deleting, **both** repoinit scripts run
   (one creating the three groups and granting per-group `jcr:read`, one denying `everyone`) and
   `managedGroups=false` is a lie on upgrade. Verify with a package install log on the SDK and grep
   for `deleted` — I could not run it without building.
5. **Whether AEMaaS health-check aggregation treats `hc.tags=aem-job-manager` as deploy-affecting.**
   If it does not, `C2` is "red console" rather than "blocked pipeline"; the FAIL rows are wrong
   either way.
6. **JSX/TS type-checking and the Java build.** I did not run Maven or npm (another agent is
   building), so nothing here proves the tree compiles; `C1` and `H2` are marked unstable only where
   the file content changed during the read.

---

## The two I would fix before another enterprise installs this

1. **C1 — make the link descriptor per-caller and stop caching a permission inside a shared 60 s
   snapshot.** It is the phase's headline promise ("never offer a link that 403s"), it is wrong for
   every non-admin on the only platform a customer can evaluate locally (the SDK), and the fix is
   contained in one class. Until it is fixed, the descriptor is an assertion about the platform
   dressed up as an assertion about the caller.
2. **C2 — make the readiness doctor tier-aware and ship publish's reader group.** As it stands, a
   correctly configured publish instance reports `CRITICAL` and cannot be read by anyone but
   `admin`; that combination will be read by the next customer as "broken product", and it will page
   whoever wires the health check to monitoring. The fix is two conditionals and one config line.

H1 (a valid ownership hierarchy reported as a conflict) is the next in line: it is the difference
between a doctor an operator trusts and one they learn to ignore.

# Verified defects (from the cull review, confirmed by hand)

Three claims from the five removal reviews were checked against the code rather than accepted. All
three hold. They are listed here so the fixes are unambiguous, and because each one is a defect that
existed **before** any cull decision: removing a feature does not fix a gate that bypasses it.

**Status when the reviews were consolidated:** defect 1 has since been fixed in the working tree
(`JobApiExportModel` and `ScheduledModel` now call `ApiSupport.requireView`); defect 2 is now fixed
(`ScheduledJobs.cancel` refuses a non-operable topic and `ScheduledJobsTest` covers it); defect 3 is
resolved by removing federation (F8.10), so the wrong path no longer ships. The five source reviews
were consolidated into [`cull-decision.md`](cull-decision.md); this file is retained as the
verification record.

## 1. The IMS org gate is bypassed on the two busiest reads — security

`ApiSupport.requireView()` is where `Identity.bind()` enforces `allowedImsOrg`:

```
core/.../api/ApiSupport.java   requireView(...)
    Identity identity = Identity.resolve(request, context.settings());
    Identity.Binding binding = Identity.bind(identity, context.settings());
    if (!binding.allowed()) throw new ApiException(403, binding.code(), binding.message());
```

Two models never call it and reach for the role resolver directly:

```
core/.../api/JobApiExportModel.java:86   JobDtos.Capabilities capabilities = roleResolver.capabilities(...)
core/.../api/ScheduledModel.java:63      roleResolver.capabilities(...)
```

**Consequence.** With `allowedImsOrg` configured, a caller from a denied org receives `403 IMS_ORG_DENIED`
from every endpoint that goes through `requireView`, and **`200` with the full job list** from
`/api/list.model.json` and `/api/scheduled.model.json`. An IMS-org binding that half the API ignores is
not a binding.

**Fix.** Both models resolve capabilities through `ApiSupport.requireView(request, context)` (the method
already returns `Capabilities`), so the binding check cannot be skipped by a new model. Add a test per
model: with an `allowedImsOrg` set and a mismatched header, expect `403 IMS_ORG_DENIED` — not a filtered
list, an empty list, or a 200.

## 2. Scheduled cancel ignores topic scope — privilege

`ScheduledJobs.cancel(String id, String topic)` carries no `catalog.isCustom(...)`/`isOperable(...)`
guard, while the list path filters exactly that way:

```
core/.../service/ScheduledJobs.java:74    if (catalog != null && !catalog.isOperable(info.getJobTopic())) { ... }
core/.../service/ScheduledJobs.java:110   public int cancel(String id, String topic) { ... }
```

**Consequence.** An operator can unschedule AEM's own housekeeping (`analytics/report/scheduler`,
`com/adobe/granite/workflow/payloadcache/job`) even though `allowOotbOperations=false` and those topics
are invisible in the UI. It is the only write path that escapes the console's scope, and the audit row
records the actor but not that the topic was out of scope.

**Fix (done).** `cancel` now resolves each candidate schedule's topic and skips anything not operable,
returning a per-item outcome like the job actions do. `ScheduledJobsTest.aPlatformTopicIsNeverUnscheduled`
covers the refusal; the operable path keeps its existing test.

## 3. Federation targets a path the package never installs — feature is inert

```
core/.../federation/FederationServiceImpl.java:54
    static final String LIST_PATH = "/content/aem-job-manager/dashboard/jcr:content/api/list.model.json";
```

The package mounts the console under `/apps`:

```
ui.apps/src/main/content/META-INF/vault/filter.xml   root="/apps/aem-job-manager/content"
```

**Consequence.** Every federated read asks a peer for a path that peer does not have; the feature has
never worked against a real instance, only against test doubles stubbed with the same wrong URL.

**Resolution.** Federation (F8.10) was removed with the owner's decision that only one instance will
run. If it is ever reintroduced, the peer path must be built from the console's own base
(`/apps/aem-job-manager/content/dashboard`), ideally from the same constant the SPA and the servlets
use, and a test must assert the URL a peer is asked for equals the path the package installs.

## What this means for the cull

Defects 1 and 2 were fixed whichever features survive. Defect 3 disappeared with `F8.10` when the
owner decided one instance needs no federation.

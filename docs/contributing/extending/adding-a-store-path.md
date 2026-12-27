---
title: "Add a store path"
description: "Add a repository path and ACE for a service user, then prove it with a diagnostics probe and readiness row."
category: "Contributing"
order: 5
---
# Add a store path

Update these areas in order: define the path constant in `AemRepositoryPaths`, add the repoinit
entry (and optional subservice mapping), add diagnostics probes, add a readiness row if required,
wire retention cleanup if records expire, and update tests and docs. The repoinit entry, diagnostics
probe, a documented retention/eviction contract (child-node bucketing, max record/byte cap, oldest-first
eviction, or explicit permanent-config rationale — per `roadmap.md` Rules 5 and 9), and tests are
required for every new store; the [subservice mapping](#the-subservice-mapping)
is only required when you introduce a new subservice name; the readiness row is required when the
store is required for the console to work.

Define new store path constants in
`core/src/main/java/io/github/rohithv16/aem/jobmanager/config/AemRepositoryPaths.java` (runtime
data lives under `/var/aem-job-manager/`; configuration stores such as `views` and `ownership` live
under `/conf/aem-job-manager/`).

## The repoinit path and ACE

`ui.config/src/main/content/jcr_root/apps/aem-job-manager/osgiconfig/config/org.apache.sling.jcr.repoinit.RepositoryInitializer~aem-job-manager.cfg.json`
applies to **every** instance. Add a path and a grant to the **one** subservice that needs it:

```json
"create path (sling:Folder) /var/aem-job-manager/<newstore>",
"set ACL for aem-job-manager-write\n  allow jcr:read,jcr:write,jcr:nodeTypeManagement on /var/aem-job-manager/<newstore>\nend"
```

- Other subservices get no grant on the new path. The shared `everyone` ACL already denies
  `jcr:read,jcr:write` on `/var/aem-job-manager`; follow the existing blocks' style where helpful
  (`aem-job-manager-read` explicitly denies read on every store — and write privileges explicitly on
  `audit`, `requests`, `redrive-requests` and `elevation` — while `aem-job-manager-write` explicitly
  denies the audit tree). For append/update-only stores like `elevation` and `notify`, spell out
  `jcr:addChildNodes,jcr:modifyProperties` instead of `jcr:write` so the user cannot delete records.
- `jcr:nodeTypeManagement` is required in addition to `jcr:write` because Oak needs it to create a
  node under a `sling:Folder`.
- Oak evaluates `add_node`/`remove` against the **parent**, so an append needs the grant on the
  folder, not the child.
- There is **no `config.publish`**: the console is an author tool (`cloudManagerTarget=author`).
  Every path and ACE lives in the shared `config` file once. The publish tier is a runtime fact only:
  `DeploymentProfileService` detects it and every write endpoint refuses with `403 TIER_READ_ONLY`.

## The subservice mapping

Only when introducing a **new** subservice name:

1. Create its service user and ACL block in the same repoinit file, matching the existing four
   (`create service user aem-job-manager-<new> with path /home/users/system/aem-job-manager/<new>`
   plus its `set ACL for aem-job-manager-<new>` block).
2. Add the mapping in
   `ui.config/src/main/content/jcr_root/apps/aem-job-manager/osgiconfig/config/org.apache.sling.serviceusermapping.impl.ServiceUserMapperImpl.amended~aem-job-manager.cfg.json`:

   ```json
   {
     "user.mapping": [
       "io.github.rohithv16.aem-job-manager.core:aem-job-manager-<new>=[aem-job-manager-<new>]"
     ]
   }
   ```

3. Add the matching field/accessor and resolver path in `JobManagerSettings` / the service that
   opens it.

The bundle symbolic name prefix is part of the key. A mapping under a different bundle name makes
`getServiceResourceResolver(...)` throw `LoginException`; `ServiceResolvers.open` and the direct
callers catch that and return `null`/degrade.

## A diagnostics probe

The repoinit states intent; `hasPermission` on the service user's own session states the effective
rights. Extend the private `DiagnosticsModel.probes(Map<String, OpenedResolver> opened)` helper
(the role keys are `read`, `write`, `audit` and `retention` from `serviceUser(...)`); this is
internal, not a new public API. Add entries to the existing `probes(...)` lists for the new store:

```java
// Add to the relevant role's list in DiagnosticsModel.probes(...):
new String[] { "/var/aem-job-manager/<newstore>/probe", "add_node", "allow" },
new String[] { "/var/aem-job-manager/<sibling>/probe", "read", "deny" }
```

Each entry is `{path, action, expected}` with `action` one of `read`, `add_node`, `set_property`,
`remove`, and `expected`/`actual` are `"allow"` or `"deny"`. Target a child path (`.../probe`) because
Oak evaluates `add_node` against the parent. Add both directions: an allow for the granted store and
a deny on a sibling the subservice must not reach. A resolver that fails to open reports
`{role, error, ok: false}` instead of a probe row. The model reports
`{"role","path","action","expected","actual","ok"}` per row.

## A readiness row

If the store is required for the console to work, add a check to
`io.github.rohithv16.aem.jobmanager.service.impl.ReadinessServiceImpl` so a broken ACL is a named
`FAIL` with a fix, not a silent empty list. Follow the service-interface / `impl` split in
[adding-an-osgi-service.md](./adding-an-osgi-service.md).

## Tests and docs

- `ui.frontend/src/test/configGuard.test.ts`: add the new path to its required paths list and the
  read-user deny assertions. Its mapping/user symmetry check requires every mapped user to be
  created by repoinit and every created user to be mapped.
- `core/src/test/java/io/github/rohithv16/aem/jobmanager/api/model/DiagnosticsModelAemContextTest.java`:
  update the mock ACL matrix for any new probe, otherwise the all-probes-pass test fails.
- Add/update `ReadinessServiceReportTest` coverage if you added a readiness row.
- Update the probe count in [operations.md](../../operations/operations.md) and the probe shape note
  in [api.md](../../reference/api.md), plus a `CHANGELOG.md` entry.

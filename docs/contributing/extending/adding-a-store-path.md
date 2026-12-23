---
title: "Add a store path"
description: "Add a repository path and ACE for a service user, then prove it with a diagnostics probe and readiness row."
category: "Contributing"
order: 5
---
# Add a store path

Update these four areas in order. The [subservice mapping](#the-subservice-mapping) is only required
when you introduce a new subservice name; the others are required for every new store.

## The repoinit path and ACE

`ui.config/src/main/content/jcr_root/apps/aem-job-manager/osgiconfig/config/org.apache.sling.jcr.repoinit.RepositoryInitializer~aem-job-manager.cfg.json`
applies to **every** instance. Add:

```json
"create path (sling:Folder) /var/aem-job-manager/<newstore>",
"set ACL for aem-job-manager-write\n  allow jcr:read,jcr:write,jcr:nodeTypeManagement on /var/aem-job-manager/<newstore>\nend"
```

- Grant to the **one** subservice that needs it, and add a matching `deny` to the other subservices'
  blocks.
- `jcr:nodeTypeManagement` is required in addition to `jcr:write` because Oak needs it to create a
  node under a `sling:Folder`.
- Oak evaluates `add_node`/`remove` against the **parent**, so an append needs the grant on the
  folder, not the child.
- There is **no `config.publish`**: the console is an author tool (`cloudManagerTarget=author`).
  Every path and ACE lives in the shared `config` file once. The publish tier is a runtime fact only:
  `DeploymentProfileService` detects it and every write endpoint refuses with `403 TIER_READ_ONLY`.

## The subservice mapping

Only when introducing a **new** subservice name: add it to
`…/osgiconfig/config/org.apache.sling.serviceusermapping.impl.ServiceUserMapperImpl.amended~aem-job-manager.cfg.json`:

```json
{
  "user.mapping": [
    "io.github.rohithv16.aem-job-manager.core:aem-job-manager-write=[aem-job-manager-write]"
  ]
}
```

The bundle symbolic name prefix is part of the key; a mapping under a different bundle name resolves
to nothing and every `getServiceResourceResolver` call returns `null`.

## A diagnostics probe

The repoinit states intent; `hasPermission` on the service user's own session states the effective
rights. Extend the private `DiagnosticsModel.probes(Map<String, OpenedResolver> opened)` helper
(the role keys are `read`, `write`, `audit` and `retention` from `serviceUser(...)`); this is
internal, not a new public API:

```java
probe(rows, "write", opened.get("write"), List.of(
        new String[] { ReadinessService.AUDIT_PATH, "read", "deny" },
        new String[] { "/var/aem-job-manager/quarantine/probe", "add_node", "allow" }));
```

Each entry is `{path, action, expected}` with `action` one of `read`, `add_node`, `set_property`,
`remove`. Add both directions: an allow on the new folder and a deny on a sibling the subservice must
not reach. The model reports `{"role","path","action","expected","actual","ok"}` per row.

## A readiness row

If the store is required for the console to work, add a check to
`io.github.rohithv16.aem.jobmanager.service.impl.ReadinessServiceImpl` so a broken ACL is a named
`FAIL` with a fix, not a silent empty list. Follow the service-interface / `impl` split in
[adding-an-osgi-service.md](./adding-an-osgi-service.md).


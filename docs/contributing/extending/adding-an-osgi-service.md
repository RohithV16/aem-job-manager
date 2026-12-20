---
title: "Add an OSGi service"
description: "Add an interface and *Impl service, choose a narrow service user, and cover its degradation paths."
category: "Contributing"
order: 4
---
# Add an OSGi service

A backend service is an interface plus an `*Impl` in the **same** package,
`io.github.rohithv16.aem.jobmanager.service`. The `api` layer depends on the interface; the
implementation is where a `ResourceResolver` for the console's own stores is opened. Add a store
path, configuration key or schedule in the linked recipe when the service needs one.

## Shape: interface and Impl, side by side

```java
public interface QuarantineService {
    boolean capture(Job job);
    JobDtos.QuarantinePage list(String fingerprint, int limit);
    JobDtos.QuarantineRecord read(String id);
}

@Component(service = QuarantineService.class, immediate = true)
public class QuarantineServiceImpl implements QuarantineService {
    @Reference private ResourceResolverFactory resolverFactory;
    @Reference private JobManagerSettings settings;

    /** Optional outbound relay: notification is best-effort. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL)
    private ChatOpsRelay relay;
}
```

- Interface and `*Impl` in the same package, `@Component(service = X.class, immediate = true)`.
  Service components set `immediate = true`; the whiteboard `Runnable` task (`RequestRetentionTask`)
  omits it, and the three `HealthCheck` registrations (`ConsoleHealthCheckImpl`,
  `PlatformHealthCheckImpl`, `ReadinessHealthCheckImpl`) register under `service` **and**
  `HealthCheck` with `hc.*` properties.
- Return `JobDtos.*` records or plain values (`boolean`, `int`, `List<…>`). Never return a `Resource`,
  `Node`, `Session`, `ValueMap` or `ResourceResolver`: a resolver escaping the service tier is closed
  underneath its caller, and `ArchitectureRulesTest` forbids `model`/`config`/`util` from touching
  one at all.
- A resolver parameter on an interface method is a request hint, not the store's session. Follow
  `ReadinessService.report(ResourceResolver ignored)` (ignores it so every role sees the same doctor)
  and `DeploymentProfileService.topology(ResourceResolver resolver)` (uses it only for the
  permission-derived links map and caches nothing permission-derived).
- State the failure contract in the javadoc: `null` means not found, `true` means a new record was
  written, an exception means the endpoint cannot answer.
- Declare references on the concrete component class; OSGi DS does not inject a `@Reference` on a
  non-component superclass. Optional references only for cross-feature dependencies whose absence
  is supported, and handle `null` on every use. No `new`, no static singletons, no service locator —
  tests construct the Impl directly and inject fields by reflection.

## Pick the narrowest service user

| Subservice | Use it for | Grant / deny |
| --- | --- | --- |
| `aem-job-manager-read` | ownership, deployment profile, readiness, instance view, role membership | read `/conf/aem-job-manager/ownership`, `/home/groups`, `/home/users`, `/var/aem-job-manager/instances`, `/libs/settings/cloudconfigs`; **deny** `quarantine`, `audit`, `requests`, `elevation`, `metrics`, `notify` |
| `aem-job-manager-write` | quarantine, request store, elevation record, metrics, instance registration, shared views, outbound notifications | read/write those subtrees with `jcr:nodeTypeManagement`; **deny** the audit tree |
| `aem-job-manager-audit` | appending and reading audit records | `jcr:read`, `jcr:addChildNodes`, `jcr:modifyProperties` and `jcr:nodeTypeManagement` on `/var/aem-job-manager/audit`; **deny** `jcr:removeNode`/`jcr:removeChildNodes` |
| `aem-job-manager-retention` | nightly retention and manual purge | `jcr:read`, `jcr:removeNode`, `jcr:removeChildNodes` on `audit` |

Open it through `ServiceResolvers`, never directly:

```java
static ResourceResolver open(ResourceResolverFactory factory, String subservice) {
    // No fallback: a blank name is a configuration fault, and answering it with the old broad
    // service user would undo the split. Callers degrade; the doctor reports the missing mapping.
    if (factory == null || subservice == null || subservice.isBlank()) {
        return null;
    }
    try {
        return factory.getServiceResourceResolver(
                Map.of(ResourceResolverFactory.SUBSERVICE, subservice.trim()));
    } catch (LoginException | RuntimeException exception) {
        return null;
    }
}
```

`open(...)` returns `null` for try-with-resources callers; `tryOpen(...)` returns an `Optional` for
callers that branch and report. The failure mode is fixed: **degrade, never fall back to the system
user.** There is no `getAdministrativeResourceResolver` anywhere in the bundle, and no code path
opens a store resolver as the request's user. Degradation: a sampler/sweep returns `0`/`false` and
logs WARN; an operator read throws `ApiException.unavailable(...)` → `503 UNAVAILABLE`; a role lookup
returns `Role.NONE` at DEBUG; a metrics snapshot returns `SnapshotOutcome.FAILED`; readiness and
diagnostics show a named `FAIL` row with the fix.

## Tests

Use the service test patterns in [Test harnesses](./reference.md#test-harnesses). Assert the
degradation paths explicitly: no resolver returns `false`/`0`, operator reads throw
`ApiException.unavailable`, and no partial write survives.

## Related recipes

- [Add a store path](./adding-a-store-path.md)
- [Add a configuration key](./adding-a-configuration-key.md)
- [Add scheduled work](./scheduled-work.md)

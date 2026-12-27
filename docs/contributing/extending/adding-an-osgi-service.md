---
title: "Add an OSGi service"
description: "Add an interface and *Impl service, choose a narrow service user, and cover its degradation paths."
category: "Contributing"
order: 4
---
# Add an OSGi service

A new service in the `service` tier uses an interface in
`io.github.rohithv16.aem.jobmanager.service` plus an `*Impl` in its `impl` subpackage,
`io.github.rohithv16.aem.jobmanager.service.impl`. The `api` layer depends on the interface; the
implementation is where a `ResourceResolver` for the console's own stores is opened. Other layers also split interfaces and implementations (for example `audit`/`audit.impl`,
`security.ElevationService` with `service.impl.ElevationServiceImpl`, and `api.support.ChatOpsRelay`
with `relay.ChatOpsRelayImpl`); the layer constraints are
described in [architecture.md](../../architecture/architecture.md). Add a store path, configuration
key or schedule in the linked recipe when the service needs one.

## Shape: interface in the service package, Impl in its impl subpackage

The abbreviated shape of an existing service (`QuarantineService`):

```java
package io.github.rohithv16.aem.jobmanager.service;

public interface QuarantineService {
    boolean capture(Job job);
    JobDtos.QuarantinePage list(String fingerprint, int limit);
    JobDtos.QuarantineRecord read(String id);
}
```

```java
package io.github.rohithv16.aem.jobmanager.service.impl;

import io.github.rohithv16.aem.jobmanager.service.QuarantineService;

@Component(service = QuarantineService.class, immediate = true)
public class QuarantineServiceImpl implements QuarantineService {
    @Reference private ResourceResolverFactory resolverFactory;
    @Reference private JobManagerSettings settings;

    /** Optional outbound relay: notification is best-effort. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL)
    private ChatOpsRelay relay;
}
```

- Interface in the parent package; `*Impl` in its `impl` subpackage with
  `@Component(service = X.class, immediate = true)`. Service components set `immediate = true` to
  match existing repo convention (required for schedulers/listeners; for new stateless on-demand
  services, lazy DS activation is safer to avoid unnecessary startup cost or ordering cycles).
  The bundle registers no Sling `HealthCheck` services.
- Return `JobDtos.*` records, service-owned records (such as `ReadinessService.Report`,
  `DeploymentProfileService.Topology` or `JobTriggerService.Template`) or plain values (`boolean`,
  `int`, `List<…>`). Never return a `Resource`, `Node`, `Session`, `ValueMap` or `ResourceResolver`:
  a resolver escaping the service tier is closed underneath its caller.
  `ArchitectureRulesTest.repository_access_stays_in_the_service_tier()` enforces that `config`,
  `model` and `util` never reference `ResourceResolver`; `api.model` classes may use the request
  resolver.
- A resolver parameter on an interface method is a request hint, not the store's session. Follow
  `ReadinessService.report(ResourceResolver ignored)` (ignores it so every role sees the same doctor)
  and `DeploymentProfileService.topology(ResourceResolver resolver)` (uses it only for the per-caller
  permission fields `selfServiceConfig`, `installPermitted` and `links`, and caches nothing
  permission-derived).
- State the failure contract per method in the javadoc: nullable lookups return `null` for not
  found; capture/claim methods say exactly what `true`/`false` mean (`capture` returns `true` when a
  new record was written); unavailable stores throw as documented. `QuarantineService.read()` throws
  `ApiException` for invalid, missing or hidden records, and store unavailability has dedicated
  exception types.
- Declare references on the concrete component class; OSGi DS does not inject a `@Reference` on a
  non-component superclass. Optional references only for cross-feature dependencies whose absence
  is supported, and handle `null` on every use. No `new` for collaborators/services, no static
  singletons, no service locator — tests construct the Impl directly and inject fields by reflection.

## Pick the narrowest service user

| Subservice | Use it for | Grant / deny |
| --- | --- | --- |
| `aem-job-manager-read` | ownership, deployment profile, readiness, role membership | read `/conf/aem-job-manager/ownership`, `/home/groups`, `/home/users`, `/libs/settings/cloudconfigs`; **deny** `quarantine`, `audit`, `requests`, `redrive-requests`, `elevation`, `notify`, `views` |
| `aem-job-manager-write` | quarantine, request store, elevation record, shared views, outbound notifications and digest cursor | `jcr:read`/`jcr:write`/`jcr:nodeTypeManagement` on `requests`, `redrive-requests`, `quarantine` and `views`; `jcr:read`,`jcr:addChildNodes`,`jcr:modifyProperties`,`jcr:nodeTypeManagement` (no remove) on `elevation` and `notify`; **deny** the audit tree |
| `aem-job-manager-audit` | appending and reading audit records | `jcr:read`, `jcr:addChildNodes`, `jcr:modifyProperties` and `jcr:nodeTypeManagement` on `/var/aem-job-manager/audit`; **deny** `jcr:removeNode`/`jcr:removeChildNodes` |
| `aem-job-manager-retention` | nightly retention task only | `jcr:read`, `jcr:removeNode`, `jcr:removeChildNodes` on `audit` |

New code opens it through `service.impl.ServiceResolvers`; the remaining direct calls are
`DiagnosticsModel`, `AttestationServlet`, `RoleResolver` and `AuditServiceImpl`. This is the
helper's contract:

```java
public static ResourceResolver open(ResourceResolverFactory factory, String subservice) {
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
opens a store resolver as the request's user. Degradation depends on the store:
`QuarantineService.sweep()`/`capture()` return `0`/`false` with a WARN; audit and request-store
reads throw store-specific unavailable exceptions (`AuditUnavailableException` → `503
AUDIT_UNAVAILABLE`, `ActionRequestStoreImpl.purgeOlderThan()` throws `IllegalStateException`);
`QuarantineServiceImpl.list()`/`read()` throw `ApiException.unavailable(...)` → `503 UNAVAILABLE`;
`RoleResolver` falls back to the request-resolver role (login failures log WARN; `Role.NONE` only
when neither lookup yields a role); readiness and diagnostics show a named `FAIL` row with the fix.

## Tests

Use the service test patterns in [Test harnesses](./reference.md#test-harnesses). Assert the
degradation paths explicitly for the service's contract (no resolver returns `false`/`0`, throws the
documented unavailable exception or `ApiException.unavailable`, and no partial write survives).

## Related recipes

- [Add a store path](./adding-a-store-path.md)
- [Add a configuration key](./adding-a-configuration-key.md)
- [Add scheduled work](./scheduled-work.md)

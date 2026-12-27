---
title: "Extending reference and guardrails"
description: "Shared authorization order, error envelope, test harnesses and architecture rules for extending the console."
category: "Contributing"
order: 8
---
# Extending reference and guardrails

Shared contracts used by every extension recipe: the [API endpoint](./adding-an-api-endpoint.md),
the [OSGi service](./adding-an-osgi-service.md), the [store path](./adding-a-store-path.md), the
[configuration key](./adding-a-configuration-key.md) and [scheduled work](./scheduled-work.md).

## The authorization order

The order is the same in `JobActionServlet.doPost` and `QuarantineServlet.doPost` (step 4's typed-body
alternative applies to actions). Do not reorder it: each step depends on the one before.

```java
JobDtos.Capabilities capabilities = requireView(request, context);
context.requireWriteTier();
RequestGuard.requirePost(request);
Map<String, Object> payload = ApiSupport.readPayload(request);
```

1. **View gate — `ApiSupport.requireView(request, context)`.** Correlation/rate-limit prechecks can
   throw `429 TOO_MANY_REQUESTS` (in-memory per-JVM fixed 60 s window; 60 req/min shared `"scan"`
   bucket for GETs, 30/min exports, 30/min writes). Then, in order: no user or `anonymous` →
   `401 AUTHENTICATION_REQUIRED`; `Identity.resolve` reads the `sling.sudo` cookie and the
   impersonator claim; `context.capabilities(resolver)` and `!capabilities.canView()` →
   `403` naming `viewerGroups`/`operatorGroups`/`adminGroups`; a non-GET/HEAD/OPTIONS while
   impersonating → `403 IMPERSONATED_WRITE_BLOCKED`. Keep the returned capability
   matrix in a local and pass it to `audit(...)`.
2. **Write tier — `context.requireWriteTier()`.** Throws `403 TIER_READ_ONLY` on a publish instance;
   it runs before CSRF on purpose, so a publish instance never answers "bad CSRF token" for a write
   it will never perform.
3. **POST/CSRF guard — `RequestGuard.requirePost(request)`** (`application/json`, then
   `requireWrite`): requires a non-blank `CSRF-Token` header and rejects a present `Origin` that is
   not same-origin (a missing `Origin` is allowed for non-browser clients). A body-less verb
   (`DELETE`) calls `RequestGuard.requireWrite(request)`. Granite's CSRF filter is the primary
   defense; this is the second.
4. **Payload.** `ApiSupport.readPayload(request)` returns `Map<String, Object>` and maps a blank body
   to an empty map. A typed body may use `Json.MAPPER.readValue(...)`, wrapping a parse failure into
   `ApiException.badRequest(...)`. `RequestGuard.readBody` caps the body at 16 KB.
5. **Role, topic, and state checks**, from the capability matrix and settings:
   `!capabilities.writable()` (effective write mode / elevation) → `403 JobActionPolicy.READ_ONLY`;
   `!ApiSupport.isAdmin(capabilities)` → `403` for administrator surfaces (`canViewAudit()` is the
   audit-read capability, not an admin predicate); `!roleAllowsRedrive(capabilities)` →
   `403 JobActionPolicy.ROLE_TOO_LOW`; `ApiSupport.requireTopic(capabilities, topic)` →
   `403 TOPIC_NOT_PERMITTED` (or `404 NOT_FOUND` on quarantine anti-enumeration lookups);
   `requireReason` / `minReasonLength` → `400`.
6. **Audit before the mutation where it must fail closed.** The audit helper returns `boolean`;
   `QuarantineServlet.redact` refuses to continue when the intent row could not be written:

   ```java
   boolean intent = audit(new ApiSupport.AuditParameters(request, context, capabilities,
           "REDACT", before.jobId(), before.topic(), "INTENT",
           "Redaction requested for quarantine record " + id + ".", started,
           Map.of("quarantineId", id, "reason", reason == null ? "" : reason)));
   if (!intent) {
       throw new ApiException(503, "AUDIT_UNAVAILABLE",
               "The audit trail is unavailable, so the redaction was not executed.");
   }
   ```

7. **Respond.** `noStore(response)` then `writeJson(response, status, body)`. Catch `ApiException` →
   `writeError(response, exception)`; catch `Exception` → `handle(response, exception)`, which logs
   and emits `500 INTERNAL_ERROR`.

Reads use the same gate minus steps 2, 3, 4 and audit. By default they do not write audit rows:
job list/detail reads write `LIST`/`VIEW` only when `auditReadOperations` is enabled, while
quarantine list/record reads are administrator-only and never audited.

## The error envelope and the cache header

Every failure is `{ "error": { "code": "FORBIDDEN", "message": "..." } }`. `ApiException(status,
code, message)` renders through `ApiSupport.writeError` → `ApiSupport.writeJson` for servlets and the
model's own `fail(...)` for exporters. Codes are stable strings:

| Factory | Status | Code |
| --- | --- | --- |
| `ApiException.badRequest(msg)` | 400 | `BAD_REQUEST` |
| `ApiException.unauthorized()` | 401 | `AUTHENTICATION_REQUIRED` |
| `ApiException.forbidden(msg)` | 403 | `FORBIDDEN` |
| `ApiException.notFound(msg)` | 404 | `NOT_FOUND` |
| `ApiException.conflict(msg)` | 409 | `CONFLICT` |
| `ApiException.tooManyRequests(msg)` | 429 | `TOO_MANY_REQUESTS` |
| `ApiException.unavailable(msg)` | 503 | `UNAVAILABLE` |
| `new ApiException(500, "INTERNAL_ERROR", msg)` | 500 | `INTERNAL_ERROR` |
| `new ApiException(403, JobActionPolicy.READ_ONLY, msg)` | 403 | `READ_ONLY` |
| `new ApiException(403, JobActionPolicy.ROLE_TOO_LOW, msg)` | 403 | `ROLE_TOO_LOW` |
| `new ApiException(403, JobActionPolicy.OOTB_PROTECTED, msg)` | 403 | `OOTB_PROTECTED` |

The cache directive has one source, `ApiSupport.noStore(SlingHttpServletResponse)`, setting
`Cache-Control: no-store, private` and `X-Content-Type-Options: nosniff`. Call it on success and
error paths; never set `Cache-Control` yourself.

## Resolver rules

**No endpoint uses path-bound servlets (`sling.servlet.paths` / `@SlingServletPaths`).** Job data reads
and actions run on the caller's request resolver; the `read` subservice is used for
ownership/deployment profiles, readiness, and membership lookups. The `write` subservice is opened
where a service stores console data, including its read methods — `QuarantineServiceImpl.list/read`,
`SharedViewStoreImpl.list`, `ElevationServiceImpl.active/read`, `ActionRequestStoreImpl.find` and
`SuccessDigestJobExecutor`. `DiagnosticsModel` opens all four only to prove their rights with
`hasPermission` and writes nothing. New code opens resolvers through `ServiceResolvers`; the
remaining direct `getServiceResourceResolver` calls are `DiagnosticsModel` (permission probes),
`AttestationServlet` and `RoleResolver` (membership lookups), and `AuditServiceImpl` (`audit`
append/read and `retention` bucket deletion).

## Test harnesses

### API read models

A read model is tested through a real request, not by calling getters, because everything happens in
`@PostConstruct`. `ReadModelsAemContextTest` is the template: register the services, add the models
with `context.addModelsForClasses(...)`, create a request resource carrying the resource type, adapt
the request, and assert status plus the envelope. Copy its `request(...)` helper (it wraps the
resolver so `getUserID()` returns `"admin"`).

A servlet is tested through `ServletHarness`, which resolves from the OSGi registry by resource type,
method and extension:

```java
Servlet servlet = ServletHarness.resolve(context, resource, "POST", "json");
ServletHarness.invoke(context, resource, "POST", "json");
```

`QueueCsvServletHarnessTest` is the template for `ServletHarness.invoke(...)`,
`QuarantineServletAemContextTest` shows `ServletHarness.resolve(...)` alongside direct servlet
tests, and `WriteServletsAemContextTest` uses a local `invoke(...)` helper (not `ServletHarness`).
Assert status, error code and one value that would be wrong if the endpoint mis-derived it.

### Services

`service/**` and `util/**` are covered by the aggregate JaCoCo `coverage-ratchet` floor (0.95
instruction, 0.84 branch, bound to `package`; see
[CONTRIBUTING.md](../../../CONTRIBUTING.md#coverage-rules)).

- A JUnit test with Mockito constructs `new <Name>Impl()` and injects private fields by reflection
  (add AemContext when the store needs a JCR session, as `QuarantineStoreTest` does) —
  `AuditJobsAndSinkTest` for scheduled retention, `QuarantineStoreTest` and
  `ActionRequestStoreImplTest` for services with a store.
- Assert the degradation paths explicitly: no resolver → `false`/`0`, `ApiException.unavailable`, no
  partial write. Those branches are what the branch floor measures.
- When a service can only be reached through an endpoint, cover it through the endpoint test too —
  the service class must still be exercised because the gate measures `service/**` and `util/**`
  aggregate instruction coverage.

## Guardrails the build enforces

| Rule | Enforced by |
| --- | --- |
| no path-bound servlet | `ArchitectureRulesTest.no_path_bound_servlets` |
| one array entry per HTTP method in `@SlingServletResourceTypes` | `ArchitectureRulesTest.servlet_methods_are_one_array_entry_per_verb` |
| every concrete servlet declares a resource type | `ArchitectureRulesTest.servlets_have_a_resource_type` |
| `JOB_TOPIC` constants use slash-separated OSGi EventAdmin topic syntax | `ArchitectureRulesTest.job_topics_are_legal_event_topics` |
| resource-type wiring is real | `ServletHarness` in servlet tests |
| model registered for its type | `assertNotNull` on `request.adaptTo(...)` in model tests |
| DTO ↔ fixture ↔ SPA agree | `DtoContractTest` + `dtoContract.test.ts` |
| frozen layer allowlist (no new layer dependency) | `ArchitectureRulesTest.no_new_layer_dependency` |
| `model`/`config`/`util` never touch a `ResourceResolver` | `ArchitectureRulesTest.repository_access_stays_in_the_service_tier` |
| repoinit paths, ACL denials, service-user mapping symmetry, `.cfg.json` JSON validity, and `docs/dispatcher/ajm_filters.any` deny-only rules | `ui.frontend/src/test/configGuard.test.ts` |
| coverage floor | JaCoCo `coverage-ratchet` in `core/pom.xml` |
| binary compatibility *(not currently enforced)* | `bnd-baseline-maven-plugin` in `core/pom.xml` (`<skip>true</skip>`, `failOnMissing=false`; version bumps are handled by `release.yml`) |

Not enforced, so verify by hand after a deploy: the docs; the `<api>` content node and constant
name; `ApiSupport.noStore(...)` on success paths (`writeError` already calls it on errors); any new
repoinit path/ACE not yet in `configGuard.test.ts`. Note also that `ArchitectureRulesTest` is a
source-level regex/import scan: `no_new_layer_dependency` inspects only `import` statements (inline
FQCNs, reflection, and constant indirection are invisible), and
`repository_access_stays_in_the_service_tier` checks `contains("ResourceResolver")`.
(prove it with the `diagnostics.model.json` probe row); the subservice mapping under
`io.github.rohithv16.aem-job-manager.core:<subservice>`; and whether a new configuration key is
deliberately overridden in deployment config or intentionally left to the annotation default.

## Layer rules and exported packages

The layer allowlist is frozen and fails in both directions — an added edge and a stale entry:

```java
private static final Set<String> ALLOWED_LAYER_DEPENDENCIES = Set.of(
        "api->audit", "api->config", "api->security", "api->service", "api->util",
        "audit->config", "audit->security", "audit->service", "audit->util",
        "security->config",
        "service->api", "service->audit", "service->config", "service->security", "service->util",
        "util->api", "util->config", "util->service");
```

Exported packages are `api`, `audit`, `config`, `model`, `security`, `service`. A new package under
`io.github.rohithv16.aem.jobmanager` is internal unless added to `Export-Package` in `core/pom.xml`.

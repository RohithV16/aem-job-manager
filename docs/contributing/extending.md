---
title: "Extending the console"
description: "Recipes for adding an API endpoint or OSGi service, and the guardrails the build enforces."
category: "Contributing"
order: 1
---
# Extending the console

Two recipes for adding to the Java side of the console: a new **API endpoint** (a JCR resource,
Sling Models exporter or resource-type servlet) and a new **OSGi service** (interface, impl,
configuration, store path and the service user's ACEs). Both finish with the guardrails the build
enforces.

## Adding an API endpoint

### 1. Declare the resource type

Append one constant to `api/ApiResources.java`:

```java
public static final String METRICS = BASE + "/metrics";
```

`BASE` (`aem-job-manager/components/api`) never changes. The last segment must be **exactly** the
name of the `<api>` child node you add in step 2, because the node name is the URL segment. The
constant is a resource type, not a path — never prefix it with `/apps/` or append `.model.json`. Add
the `/** ... */` line stating the verbs; the endpoint table in `docs/reference/api.md` mirrors this
list by hand.

### 2. Add the content node

Add one child under `<api>` in `content/dashboard/.content.xml`:

```xml
<api jcr:primaryType="nt:unstructured">
    <metrics jcr:primaryType="nt:unstructured"
             sling:resourceType="aem-job-manager/components/api/metrics"/>
</api>
```

A `cq:Component` under `components/api/` is not required for the resource type to resolve. Only five
types have one as a plain marker (`detail`, `elevation`, `list`, `quarantine`, `views`);
add one only if something in the SPA or policy layer references the component. No dialog or
`cq:editConfig`. A missing node makes the resource resolver answer `404`, and **no test fails**,
because endpoint tests create their own mock resource for the resource type.

### 3. Read endpoint: a Sling Models exporter

A read is a request-scoped Jackson exporter; the `jackson` exporter serves
`…/api/<name>.model.json`.

```java
@Model(adaptables = SlingHttpServletRequest.class, resourceType = ApiResources.METRICS)
@Exporter(name = "jackson", extensions = "json")
@JsonAutoDetect(
        fieldVisibility = JsonAutoDetect.Visibility.NONE,
        getterVisibility = JsonAutoDetect.Visibility.NONE,
        isGetterVisibility = JsonAutoDetect.Visibility.NONE)
public class MetricsModel {

    @Self private SlingHttpServletRequest request;
    @ScriptVariable private SlingHttpServletResponse response;
    @OSGiService private ConsoleContext context;
    private Map<String, Object> data = Map.of();

    @PostConstruct
    private void initialize() {
        ApiSupport.noStore(response);
        try {
            ApiSupport.requireView(request, context);
            Map<String, Object> body = new LinkedHashMap<>();
            ...
            response.setStatus(200);
            data = body;
        } catch (ApiException exception) {
            fail(exception.status(), exception.code(), exception.getMessage());
        } catch (Exception exception) {
            fail(500, "INTERNAL_ERROR", "The console metrics could not be read.");
        }
    }

    @JsonAnyGetter
    public Map<String, Object> getData() {
        return data;
    }
}
```

What each part is for:

- `@Model(adaptables = SlingHttpServletRequest.class, resourceType = ApiResources.X)` — the adaption
  target is the request because the model needs the request resolver's user. A wrong constant makes
  `adaptTo` return `null` and the model test fail with "the model must be registered for its resource
  type".
- `@Exporter(name = "jackson", extensions = "json")` — without it `.model.json` returns nothing.
  The exporter comes from the SDK's provided dependencies; no new artifact is needed.
- `@JsonAutoDetect(... NONE ...)` on all three visibilities plus a single `@JsonAnyGetter` on
  `getData()` — the response body is exactly the map the model built.
- `@PostConstruct private void initialize()` runs the model's whole body once per request.
- `ApiSupport.noStore(response)` is the **first** statement: it sets
  `Cache-Control: no-store, private` and `X-Content-Type-Options: nosniff` on every response,
  including errors.
- `ApiSupport.requireView(request, context)` — never call `context.capabilities(...)` or
  `RoleResolver` directly. `requireView` enforces the impersonation and role gate in one place.
- Set the HTTP status yourself and use a local `fail(...)` builder for errors: `ApiSupport.writeError`
  is package-private in `api.support`.
- All `@OSGiService` fields must exist as services. Mark one optional only when a missing service
  must still render a degraded answer (`HealthModel` does this for `JobManager`), and handle `null`.

Two resource types on one class is allowed (`JobApiExportModel` declares list and detail and branches
on `request.getResource().getResourceType()`). A non-JSON read (CSV, Prometheus, attestation) is a
servlet on the same resource type with an extension (`csv`, `prom`).

### 4. Write endpoint: a resource-type servlet

```java
@Component(service = Servlet.class, property = {
        "sling.servlet.resourceTypes=" + ApiResources.ACTION,
        "sling.servlet.methods=POST",
        "sling.servlet.description=AEM Job Manager - job actions"
})
public class JobActionServlet extends ApiServlet {
    @Reference private JobControlService controlService;
    @Reference private ConsoleContext context;
```

- `service = Servlet.class`, not the concrete class: Sling resolves by
  `sling.servlet.resourceTypes`, and `ServletHarness` queries the registry with that filter.
- One `sling.servlet.methods` entry per verb. The key must be **repeated** — `GET`, `POST`,
  `DELETE` as separate entries. A comma-joined value does not work: Sling reads the property as a
  `String[]` and never splits it, so the servlet registers for neither verb.
  `ArchitectureRulesTest.servlet_methods_are_one_property_per_verb` fails the build on the comma
  form.
- `sling.servlet.description` is the Felix console label; keep the `AEM Job Manager - ` prefix.
- Extend `ApiServlet`. Its `doGet`/`doPost` answer `405`, so a POST-only endpoint returns `405` for
  a GET instead of falling through.
- Never register `sling.servlet.paths`.
- `@Reference private ConsoleContext context;` is mandatory on every servlet. OSGi DS does not inject
  references declared on a non-component superclass, which is why `ApiServlet` declares none;
  `ConsoleContext` carries settings, capabilities, audit sink, tier gate and elevation.
- A CSV export adds an extension (`sling.servlet.extensions=csv`) instead of a second resource type,
  sets content type/encoding/`Content-Disposition` itself, and says in a header when the file is
  partial (`X-Audit-Truncated`, `X-Audit-Returned-Records`).

### 5. The authorisation order

The order is the same in `JobActionServlet.doPost` and `QuarantineServlet.doPost`. Do not reorder
it: each step depends on the one before.

```java
JobDtos.Capabilities capabilities = requireView(request, context);
context.requireWriteTier();
RequestGuard.requirePost(request);
Map<String, Object> payload = ApiSupport.readPayload(request);
```

1. **View gate — `ApiSupport.requireView(request, context)`.** In order: no user or `anonymous` →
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
   defence; this is the second.
4. **Payload.** `ApiSupport.readPayload(request)` returns `Map<String, Object>` and maps a blank body
   to an empty map. A typed body may use `Json.MAPPER.readValue(...)`, wrapping a parse failure into
   `ApiException.badRequest(...)`. `RequestGuard.readBody` caps the body at 16 KB.
5. **Role and state checks**, from the capability matrix and settings: `!capabilities.writable()` →
   `403 JobActionPolicy.READ_ONLY`; `!capabilities.canViewAudit()` → `403` for administrator
   surfaces; `roleAllowsRedrive(capabilities)` → `403 JobActionPolicy.ROLE_TOO_LOW`;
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

Reads use the same gate minus steps 2, 3 and 4. A read that returns another user's data is still an
audited disclosure: `QuarantineServlet.doGet` writes `QUARANTINE_READ` before answering.

### 6. The error envelope and the cache header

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
| `ApiException.unavailable(msg)` | 503 | `UNAVAILABLE` |
| `new ApiException(500, "INTERNAL_ERROR", msg)` | 500 | `INTERNAL_ERROR` |
| `new ApiException(403, JobActionPolicy.READ_ONLY, msg)` | 403 | `READ_ONLY` |
| `new ApiException(403, JobActionPolicy.ROLE_TOO_LOW, msg)` | 403 | `ROLE_TOO_LOW` |
| `new ApiException(403, JobActionPolicy.OOTB_PROTECTED, msg)` | 403 | `OOTB_PROTECTED` |

The cache directive has one source, `ApiSupport.noStore(SlingHttpServletResponse)`, setting
`Cache-Control: no-store, private` and `X-Content-Type-Options: nosniff`. Call it on success and
error paths; never set `Cache-Control` yourself.

Resolver rules: **no endpoint uses `sling.servlet.paths`**; **a read never opens the write resolver**
(repository reads use the `read` subservice; `write` is opened only where the endpoint mutates —
`QuarantineServiceImpl`, `MetricsServiceImpl`, `ElevationServiceImpl`, `ActionRequestStoreImpl`,
`InstanceRegistrationImpl`, `SharedViewStoreImpl`, `SuccessDigestJobConsumer`; `DiagnosticsModel`
opens all four only to prove their rights with `hasPermission` and writes nothing).

### 7. Adding a DTO

A new response shape is three file edits, checked by two existing tests. Public nested records
live in `model/JobDtos.java`:

1. `JobDtos.java` — the record.
2. `ui.frontend/src/api/types.ts` — the matching interface with the same field names.
3. `core/src/test/resources/contract/dto-contract.json` — an entry in `dtos` with the field list
   **in declaration order**, or in `excluded` with a `reason`.

`DtoContractTest` reflects the records and fails on a mismatch or an unclassified public record;
`dtoContract.test.ts` parses `types.ts` and compares members against the same fixture. Fields a
Sling model adds on top of the record go in `tsExtras`. Full loop:
[testing.md — The DTO contract loop](./testing.md#the-dto-contract-loop).

### 8. Tests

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

`QuarantineServletAemContextTest` and `WriteServletsAemContextTest` are the templates to copy;
`QueueCsvServletHarnessTest` covers the extension-bound CSV variant. Assert status, error code and
one value that would be wrong if the endpoint mis-derived it.

### 9. Documentation to update

- `docs/reference/api.md` — add the endpoint to the table under "Base path", then a section with the
  gate, parameters, response shape, failure codes and the closing `Cache-Control: no-store, private`
  line.
- `docs/getting-started/configuration.md` — if the endpoint reads a new configuration key.
- `CHANGELOG.md` — one `## Unreleased` entry.

| Rule | Enforced by |
| --- | --- |
| no path-bound servlet | `ArchitectureRulesTest.no_path_bound_servlets` |
| every concrete servlet declares a resource type | `ArchitectureRulesTest.servlets_have_a_resource_type` |
| resource-type wiring is real | `ServletHarness` in servlet tests |
| model registered for its type | `assertNotNull` on `request.adaptTo(...)` in model tests |
| DTO ↔ fixture ↔ SPA agree | `DtoContractTest` + `dtoContract.test.ts` |
| layer direction | `ArchitectureRulesTest.no_new_layer_dependency` |
| resolver access stays in the service tier | `ArchitectureRulesTest.repository_access_stays_in_the_service_tier` |

Not enforced, so do it by hand: the `<api>` content node, the constant's last segment matching the
node name, `ApiSupport.noStore(...)` first, and the docs.

---

## Adding a service

A backend service is an interface plus an `*Impl` in the **same** package,
`io.github.rohithv16.aem.jobmanager.service`. The `api` layer depends on the interface; the
implementation is where a `ResourceResolver` for the console's own stores is opened.

### 1. Shape: interface and Impl, side by side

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

### 2. Pick the narrowest service user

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

### 3. A new store path

Four edits, in order.

#### 3.1 The repoinit path and ACE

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

#### 3.2 The subservice mapping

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

#### 3.3 A diagnostics probe

The repoinit states intent; `hasPermission` on the service user's own session states the effective
rights. Add checks to `DiagnosticsModel.probes(JobManagerSettings, Map<String, OpenedResolver>)`:

```java
probe(rows, "write", opened.get("write"), List.of(
        new String[] { ReadinessService.AUDIT_PATH, "read", "deny" },
        new String[] { "/var/aem-job-manager/quarantine", "add_node", "allow" }));
```

Each entry is `{path, action, expected}` with `action` one of `read`, `add_node`, `set_property`,
`remove`. Add both directions: an allow on the new folder and a deny on a sibling the subservice must
not reach. The model reports `{"role","path","action","expected","actual","ok"}` per row.

#### 3.4 A readiness row (optional)

If the store is required for the console to work, add a check to `ReadinessServiceImpl` so a broken
ACL is a named `FAIL` with a fix, not a silent empty list.

### 4. A new configuration key

Four edits. The key name is the **interface method name**, exactly; the file name is the PID.

1. `config/JobManagerConfig.java` — the `@ObjectClassDefinition` member with a safe default:

   ```java
   @AttributeDefinition(name = "Quarantine retention (days)",
           description = "A captured failure older than this is evicted, oldest first.",
           type = AttributeType.INTEGER)
   int quarantineRetentionDays() default 14;
   ```

2. `config/JobManagerSettings.java` — a `volatile` field, the copy in `activate(...)` with the clamp,
   and the accessor:

   ```java
   private volatile int quarantineRetentionDays = 14;

   @Activate
   @Modified
   void activate(JobManagerConfig config, Map<String, Object> properties) {
       quarantineRetentionDays = Math.max(1, config.quarantineRetentionDays());
   }

   public int quarantineRetentionDays() { return quarantineRetentionDays; }
   ```

   Clamp in `activate(...)` (`Math.max`, `Math.min`, `trim`, `set(...)`), never in the accessor: the
   accessor runs on every request and must be a field read. `JobManagerSettings` is the only
   `@Designate` in the tree; tasks read configured values from it at run time.

3. `config.author/…JobManagerConfig.cfg.json` — no `JobManagerConfig` file ships in the repository;
   every key falls back to the annotation default unless a deployment supplies the PID (config
   pipeline or Web Console). If you add a shipped override, keep the file partial on purpose:
   absent keys come from the annotation default, keeping an existing PID valid after upgrade.
4. If absence must be distinguishable from the default, read the properties map the way
   `activate(...)` already does (`properties != null && !properties.containsKey("topicPrefixes")`).

A key that is not a method on `JobManagerConfig` has no accessor and is silently ignored, and the
metatype UI will not show it. Never read configuration with `@Reference` on another component or by
parsing the Felix console.

### 5. Scheduled work

Two scheduling mechanisms (programmatic and whiteboard), plus an event-driven listener when
repository state is the trigger.

**Programmatic, when the period comes from configuration** (`MetricsSamplerTaskImpl`,
`ElevationExpiryTaskImpl`):

```java
@Component(service = MetricsSamplerTask.class, immediate = true)
public class MetricsSamplerTaskImpl implements MetricsSamplerTask {
    @Reference private Scheduler scheduler;

    @Activate
    public void activate() {
        try {
            scheduler.schedule(this, scheduler.NOW(-1, PERIOD_SECONDS)
                    .name(JOB_NAME)
                    .canRunConcurrently(false));
        } catch (RuntimeException exception) {
            LOG.warn("Metrics sampler could not be scheduled", exception);
        }
    }
}
```

**Event-driven, when the trigger is repository state rather than a period**
(`QuarantineJobChangeListener`): implement `ResourceChangeListener` and declare the
`ResourceChangeListener.PATHS` (`resource.paths`) and `ResourceChangeListener.CHANGES`
(`resource.change.types`) properties, e.g. `resource.paths=/var/eventing/jobs/cancelled` and
`resource.change.types=ADDED`. Keep the observation callback to parsing and a bounded queue; do the
repository work on a daemon worker started in `@Activate` and stopped in `@Deactivate`. If the
listener can miss changes (bundle stopped, queue overflow, unresolved job, unexpected exception),
run a one-shot reconciliation sweep at activation and on the missed event instead of adding a timer.
Bound the sweep (the listener's is capped per failure state because `JobManager.findJobs` has no
offset query) and check the `@Deactivate` cancellation flag between queue items and before the
sweep/eviction.

**Whiteboard, when the schedule is a cron expression** (`AuditRetentionTask`):

```java
@Component(service = Runnable.class, property = {
        "scheduler.expression=0 30 3 * * ?",
        // MUST carry the :Boolean type hint: DS otherwise hands the whiteboard a String, which it
        // rejects and the task is silently never scheduled.
        "scheduler.concurrent:Boolean=false",
        "scheduler.runOn=SINGLE",
        "scheduler.description=AEM Job Manager audit retention"
})
public class AuditRetentionTask implements Runnable {
```

- `@Activate` must never throw and `@Deactivate` must unschedule. A scheduler problem may not take
  the bundle down: activation is wrapped in `try { … } catch (RuntimeException)` and logs.
- There is no leader election. The task fires on every pod; correctness comes from making the write
  idempotent in the **service**, not from a lock in the task. `MetricsServiceImpl.recordIfDue` uses
  the interval bucket as both the in-JVM compare-and-set key and the repository node name;
  `QuarantineService.capture()` names the record after the job id, so concurrent pods write one
  record (and a duplicate create is treated as already captured).
- The task interface carries the schedule constants and lifecycle so a test can assert both. A task
  reads settings from `JobManagerSettings` at run time; it does **not** get its own
  `@ObjectClassDefinition`. The `-Impl` split exists so the logic is constructible in a unit test
  without OSGi.

### 6. Tests

Every `service/` class is inside the coverage gate, so an untested service fails the build (JaCoCo
`coverage-ratchet`: 0.95 instruction, 0.84 branch, bound to `package`; see
[CONTRIBUTING.md](../../CONTRIBUTING.md#coverage-rules)).

- A JUnit test with Mockito constructs `new <Name>Impl()` and injects private fields by reflection
  (add AemContext when the store needs a JCR session, as `QuarantineStoreTest` does) —
  `PeriodicTasksTest` for a task, `MetricsServiceImplTest`, `QuarantineStoreTest` and
  `ActionRequestStoreImplTest` for services with a store.
- Assert the degradation paths explicitly: no resolver → `false`/`0`, `ApiException.unavailable`, no
  partial write. Those branches are what the branch floor measures.
- When a service can only be reached through an endpoint, cover it through the endpoint test too —
  the service class must still be exercised because the gate measures `service/**` instruction
  coverage.

| Rule | Enforced by |
| --- | --- |
| layer direction | `ArchitectureRulesTest.no_new_layer_dependency` |
| no resolver outside the service tier | `ArchitectureRulesTest.repository_access_stays_in_the_service_tier` |
| coverage floor | JaCoCo `coverage-ratchet` in `core/pom.xml` |
| binary compatibility | `bnd-baseline-maven-plugin` in `core/pom.xml` (currently `<skip>true</skip>`, `failOnMissing=false`; version bumps are handled by `release.yml`) |
| exported packages | bnd `Export-Package` in `core/pom.xml` |

The layer allowlist is frozen and fails in both directions — an added edge and a stale entry:

```java
private static final Set<String> ALLOWED_LAYER_DEPENDENCIES = Set.of(
        "api->audit", "api->config", "api->security", "api->service", "api->util",
        "audit->config", "audit->service", "audit->util",
        "security->config",
        "service->api", "service->audit", "service->config", "service->security", "service->util",
        "util->api", "util->config", "util->service");
```

Exported packages are `api`, `audit`, `config`, `model`, `security`, `service`. A new package under
`io.github.rohithv16.aem.jobmanager` is internal unless added to `Export-Package` in `core/pom.xml`.

Not enforced, so verify by hand after a deploy: the repoinit path and ACE (prove it with the
`diagnostics.model.json` probe row); the subservice mapping under the right bundle symbolic name; and
whether a new configuration key is deliberately overridden in deployment config or intentionally
left to the annotation default.

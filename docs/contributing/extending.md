# Extending the console

Two recipes for adding to the Java side of the console: a new **API endpoint** (a JCR resource,
Sling Models exporter or resource-type servlet) and a new **OSGi service** (interface, impl,
configuration, store path and the service user's ACEs). Both finish with the guardrails the build
enforces — those are listed at the end of each recipe.

```mermaid
flowchart TD
    Change["New matter for the console"] --> Route{"Needs its own HTTP endpoint?"}
    Route -- yes --> Endpoint["API endpoint<br/>resource-type constant -> content node<br/>exporter (read) or servlet (write)<br/>authorisation order -> error envelope<br/>DTO contract -> tests -> docs"]
    Route -- no --> Service["OSGi service<br/>interface + impl<br/>narrowest service user<br/>repoinit path + ACEs<br/>configuration key -> scheduled work<br/>tests -> guardrails"]
    Endpoint --> Guards["Build guardrails<br/>ArchitectureRulesTest<br/>DtoContractTest<br/>configGuard.test.ts"]
    Service --> Guards
```

## Adding an API endpoint

### 1. Declare the resource type

One constant, one line, appended to the existing list:

```java
public final class ApiResources {

    private static final String BASE = "aem-job-manager/components/api";

    public static final String METRICS = BASE + "/metrics";
    /** F2.5: the Parked tab. GET lists/reads, POST redrives. */
    public static final String QUARANTINE = BASE + "/quarantine";
    /** F7.4: why an action was refused. GET only. */
    public static final String EXPLAIN = BASE + "/explain";

    private ApiResources() {
    }
}
```

Rules that nothing in the build checks:

- `BASE` never changes. The last segment must be **exactly** the name of the `<api>` child node you
  add in step 2, because the node name is the URL segment and the constant is only the resource
  type. Nothing in Java derives one from the other.
- The constant is a resource type, not a path. Do not prefix it with `/apps/` and do not append
  `.model.json`.
- Add the `/** ... */` line stating the verbs, as the newer entries do. The endpoint table in
  `docs/reference/api.md` mirrors this list and is edited by hand.

### 2. Add the content node

`content/dashboard/.content.xml` holds one child per endpoint. The `<api>` node has 16 children;
this is the whole read pattern and the whole write pattern, verbatim:

```xml
<api jcr:primaryType="nt:unstructured">
    <metrics jcr:primaryType="nt:unstructured"
             sling:resourceType="aem-job-manager/components/api/metrics"/>
    <action jcr:primaryType="nt:unstructured"
            sling:resourceType="aem-job-manager/components/api/action"/>
</api>
```

Add one line in the same shape:

```xml
<myendpoint jcr:primaryType="nt:unstructured"
            sling:resourceType="aem-job-manager/components/api/myendpoint"/>
```

A `cq:Component` node under `components/api/` is **not** required for the resource type to resolve.
Only six of the sixteen resource types have one (`detail`, `elevation`, `list`, `quarantine`,
`scheduled`, `views`), and those are plain markers:

```xml
<jcr:root xmlns:jcr="http://www.jcp.org/jcr/1.0"
          jcr:primaryType="cq:Component"
          jcr:title="Job Manager Quarantine"
          componentGroup=".hidden"/>
```

Add the component node only if something in the SPA or the policy layer needs to reference the
component itself. Do not add a dialog, a `cq:editConfig` or a policy.

The resource-type path is not installed by any code path: the content package installs it. A
missing node makes the Sling resource resolver answer `404` for the endpoint path, and **no test
fails**, because the endpoint tests create their own mock resource for the resource type.

### 3. Read endpoint: a Sling Models exporter

A read is a request-scoped Jackson exporter. Nothing is registered with the servlet registry; the
`jackson` exporter registered for the `.json` extension by Sling Models is what serves
`…/api/<name>.model.json`. This is `MetricsModel` in full shape (comments trimmed):

```java
@Model(adaptables = SlingHttpServletRequest.class, resourceType = ApiResources.METRICS)
@Exporter(name = "jackson", extensions = "json")
@JsonAutoDetect(
        fieldVisibility = JsonAutoDetect.Visibility.NONE,
        getterVisibility = JsonAutoDetect.Visibility.NONE,
        isGetterVisibility = JsonAutoDetect.Visibility.NONE
)
public class MetricsModel {

    @Self
    private SlingHttpServletRequest request;

    @ScriptVariable
    private SlingHttpServletResponse response;

    @OSGiService
    private ConsoleContext context;

    @OSGiService
    private ConsoleMetrics metrics;

    private Map<String, Object> data = Map.of();

    @PostConstruct
    private void initialize() {
        ApiSupport.noStore(response);
        try {
            ApiSupport.requireView(request, context);
            List<Map<String, Object>> series = metrics.snapshot();
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("generatedAt", java.time.Instant.now().toString());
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

    private void fail(int status, String code, String message) {
        response.setStatus(status);
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", code);
        error.put("message", message == null ? "The request failed." : message);
        data = Map.of("error", error);
    }
}
```

What each part is for, and what breaks without it:

- `@Model(adaptables = SlingHttpServletRequest.class, resourceType = ApiResources.X)` — the adaption
  target is the request, because the model needs the request resolver's user. `addModelsForClasses`
  in the test registers the class by that resource type; a wrong constant makes `adaptTo` return
  `null` and the model test fail with "the model must be registered for its resource type".
- `@Exporter(name = "jackson", extensions = "json")` — without it the class is a model with no
  rendering and `.model.json` returns nothing. The exporter comes from the SDK's provided
  dependencies; `core/pom.xml` needs no new `artifactId`.
- `@JsonAutoDetect(... NONE ...)` on all three visibilities, plus a single `@JsonAnyGetter` on
  `getData()` — the response body is exactly the map the model built. Without the `NONE` settings
  the injected `request`/`response`/service fields become part of the JSON.
- `@PostConstruct private void initialize()` — the model's whole body runs here, once per request.
  Put the work in the constructor or in a public getter and it runs on a different schedule than
  you tested.
- `ApiSupport.noStore(response)` is the **first** statement. It sets `Cache-Control: no-store,
  private` and `X-Content-Type-Options: nosniff` on every response, including error responses.
- `ApiSupport.requireView(request, context)` — never call `context.capabilities(...)` or
  `RoleResolver` directly. `JobApiExportModel` documents why:

  ```java
  // requireView, not capabilities(): it enforces the IMS org binding and the role gate in
  // one place. Calling the role resolver directly here silently skipped the IMS binding,
  // so a denied IMS org still received the full job list from this endpoint.
  ```

- Set the HTTP status yourself (`response.setStatus(200)`), and on failure use the `fail(...)`
  builder above — `ApiSupport.writeError` is package-private in `api.support` and unreachable from
  `api.model`, which is why exporters build the same `{"error": {...}}` map locally.
- All `@OSGiService` fields must exist as services. Mark one
  `@OSGiService(injectionStrategy = InjectionStrategy.OPTIONAL)` only when a missing service must
  still render a degraded answer (`HealthModel` does this for `JobManager`), and then handle `null`
  in `initialize()`.

Two resource types on one class is allowed and used: `JobApiExportModel` declares
`resourceType = { RESOURCE_TYPE_LIST, RESOURCE_TYPE_DETAIL }` and branches on
`request.getResource().getResourceType()`.

A non-JSON read (CSV, Prometheus, attestation) is **not** an exporter — the Jackson exporter only
emits JSON. It is a servlet bound to the same resource type, with an extension when the format is an
alternative to the JSON read (`csv`, `prom`), so `.model.json` stays on the model.

### 4. Write endpoint: a resource-type servlet

```java
@Component(service = Servlet.class, property = {
        "sling.servlet.resourceTypes=" + ApiResources.ACTION,
        "sling.servlet.methods=POST",
        "sling.servlet.description=AEM Job Manager - job actions"
})
public class JobActionServlet extends ApiServlet {

    @Reference
    private JobControlService controlService;

    @Reference
    private ConsoleContext context;
```

- `service = Servlet.class`, not the concrete class: Sling resolves the servlet service by the
  `sling.servlet.resourceTypes` service property, and `ServletHarness` (the test resolver) queries
  the registry with exactly that filter.
- One `sling.servlet.methods` entry per verb. The key must be **repeated** — `GET`, then `POST`,
  then `DELETE` as separate entries, as `QuarantineServlet`, `ElevationServlet` and `ViewsServlet`
  do. A single comma-joined value (`"sling.servlet.methods=POST,DELETE"`) does not work: Sling reads
  the property as a `String[]` and never splits a value, so `POST,DELETE` is one verb by that name
  and the servlet is registered for neither — every request falls through to Sling's default
  servlet, which answers "Content modified" and writes nodes under `/apps` instead of running the
  endpoint. `ArchitectureRulesTest.servlet_methods_are_one_property_per_verb` fails the build on the
  comma form, and `ServletHarness` matches a single string exactly rather than splitting it.
- `sling.servlet.description` is the label the Felix console shows. Keep the `AEM Job Manager - `
  prefix.
- Extend `ApiServlet`. Its `doGet`/`doPost` answer `405`, so a POST-only endpoint that inherits
  `doGet` returns `405` for a GET on its resource type instead of falling through to the exporter
  or to a Sling error page.
- Never register `sling.servlet.paths`. `ArchitectureRulesTest.no_path_bound_servlets` fails the
  build on the annotation (`SlingServletPaths`) or on a `sling.servlet.paths` property binding in
  any source file.
- `@Reference private ConsoleContext context;` is mandatory on every servlet. It is the seam that
  carries the settings, capabilities, audit sink, tier gate and elevation — OSGi DS does not inject
  references declared on a non-component superclass, which is why `ApiServlet` itself declares none.

A CSV or other non-JSON export on the same resource type adds the extension instead of a second
resource type:

```java
@Component(service = Servlet.class, property = {
        "sling.servlet.resourceTypes=" + ApiResources.AUDIT,
        "sling.servlet.methods=GET",
        "sling.servlet.extensions=csv",
        "sling.servlet.description=AEM Job Manager - audit CSV export"
})
public class AuditCsvServlet extends ApiServlet {
```

Set the content type, the encoding and a `Content-Disposition` filename yourself, and say in a
header when the file is partial (`X-Audit-Truncated`, `X-Audit-Returned-Records`).

### 5. The authorisation order

This is the order, quoted from `JobActionServlet.doPost` and `QuarantineServlet.doPost`. Do not
reorder it: each step is documented in the code as depending on the one before.

```java
JobDtos.Capabilities capabilities = requireView(request, context);
// F5.4: the tier gate is a property of the instance, not of the request. It runs
// before CSRF and before any job is resolved, so a publish instance always answers
// TIER_READ_ONLY and never looks like a CSRF or permission problem.
context.requireWriteTier();
RequestGuard.requirePost(request);
Map<String, Object> payload = ApiSupport.readPayload(request);
```

1. **View gate — `ApiSupport.requireView(request, context)`.** In order: no user or `anonymous`
   → `401 AUTHENTICATION_REQUIRED`; `Identity.resolve` + `Identity.bind` against
   `allowedImsOrg` → `403` with the binding's own code; `context.capabilities(resolver)` and
   `!capabilities.canView()` → `403` with `NOT_MEMBER_MESSAGE`, which names
   `viewerGroups`/`operatorGroups`/`adminGroups`; a non-GET while impersonating with
   `blockWritesWhileImpersonating()` → `403 IMPERSONATED_WRITE_BLOCKED`. It returns the
   capability matrix — keep it in a local and pass it to `record(...)`.
2. **Write tier — `context.requireWriteTier()`.** Throws `403 TIER_READ_ONLY` when
   `DeploymentProfileService.writesAllowedByTier()` is false. It runs before CSRF on purpose: a
   publish instance must not answer "bad CSRF token" for a write it will never perform.
3. **POST/CSRF guard — `RequestGuard.requirePost(request)`** (`application/json` content type,
   then `requireWrite`), which enforces a non-blank `CSRF-Token` header and a same-origin
   `Origin`. A body-less verb (a `DELETE`, a revoke) calls `RequestGuard.requireWrite(request)`
   instead. The Granite CSRF filter is the primary defence; this is the second.
4. **Payload.** `ApiSupport.readPayload(request)` returns `Map<String, Object>` and maps a blank
   body to an empty map. A typed body may be parsed directly:
   `Json.MAPPER.readValue(body, JobDtos.ActionRequest.class)`, wrapped so a parse failure becomes
   `ApiException.badRequest("The action payload is not valid JSON.")`. `RequestGuard.readBody`
   caps the body at 16 KB.
5. **Role and state checks**, from the capability matrix and settings, each with its own code:
   `!capabilities.writable()` → `403 JobActionPolicy.READ_ONLY`; `!capabilities.canViewAudit()` →
   `403` for the administrator-only surfaces; `roleAllowsRedrive(capabilities)` →
   `403 JobActionPolicy.ROLE_TOO_LOW`; `settings.requireReason()` and
   `settings.minReasonLength()` → `400`.
6. **Audit before the mutation where it must fail closed.** `record(...)` returns `boolean`;
   `QuarantineServlet.redact` refuses to continue when the intent row could not be written:

   ```java
   boolean intent = record(request, context, capabilities, "REDACT", before.jobId(),
           before.topic(), "INTENT", "Redaction requested for quarantine record " + id + ".",
           started, Map.of("quarantineId", id, "reason", reason == null ? "" : reason));
   if (!intent) {
       throw new ApiException(503, "AUDIT_UNAVAILABLE",
               "The audit trail is unavailable, so the redaction was not executed.");
   }
   ```

7. **Respond.** `noStore(response)` then `writeJson(response, status, body)`. Catch `ApiException`
   → `writeError(response, exception)`; catch `Exception` → `handle(response, exception)`, which
   logs and emits `500 INTERNAL_ERROR`.

Reads use the same gate minus steps 2, 3 and 4. A read that returns another user's data is still
an audited disclosure: `QuarantineServlet.doGet` writes `QUARANTINE_READ` before answering.

### 6. The error envelope and the cache header

Every failure, read or write, is:

```json
{ "error": { "code": "FORBIDDEN", "message": "The audit trail requires the administrator role." } }
```

It is produced by `ApiException` (the status/code/message triple) and rendered by
`ApiSupport.writeError` → `ApiSupport.writeJson` for servlets, and by the model's own `fail(...)`
for exporters. Codes are stable strings, not the reason phrase:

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

The cache directive has one source:

```java
public static void noStore(SlingHttpServletResponse response) {
    response.setHeader("Cache-Control", "no-store, private");
    response.setHeader("X-Content-Type-Options", "nosniff");
}
```

Both halves matter: `no-store` keeps the response out of caches, `private` keeps a shared proxy from
storing a per-operator answer even if it ignores `no-store`. Call it on the success path and on the
error path; never set a `Cache-Control` value yourself.

Two rules about the resolver:

- **No endpoint uses `sling.servlet.paths`.** Verified by grep: the string occurs only in
  `ApiResources`' javadoc and in `ArchitectureRulesTest`, which fails the build if any source file
  binds `sling.servlet.paths` or uses `SlingServletPaths`.
- **A read never opens the write resolver.** Repository reads go through the `read` subservice
  (`RoleResolver.roleViaServiceUser`, `OwnershipRegistryImpl`, `DeploymentProfileServiceImpl`,
  `ReadinessHealthCheckImpl`); the `write` subservice is opened only where the endpoint mutates
  (`QuarantineServiceImpl`, `MetricsServiceImpl`, `ElevationServiceImpl`,
  `ActionRequestStoreImpl`, `InstanceRegistrationImpl`). The one deliberate exception is
  `DiagnosticsModel`, which opens all four to *prove* their rights with `hasPermission` — it writes
  nothing.

### 7. Adding a DTO

A new response shape is three files plus two tests. All public nested records live in
`model/JobDtos.java`:

```java
public final class JobDtos {

    private JobDtos() {
    }

    public record RedriveResponse(String quarantineId, String jobId, String topic, String outcome,
                                  String message) {
    }
}
```

1. `core/src/main/java/io/github/rohithv16/aem/jobmanager/model/JobDtos.java` — the record.
2. `ui.frontend/src/api/types.ts` — the matching `export interface` with the same field names.
3. `core/src/test/resources/contract/dto-contract.json` — an entry in `dtos` (`{"dto": "RedriveResponse", "ts":
   "RedriveResponse", "fields": [...]}`) with the field list **in declaration order**, or an entry
   in `excluded` with a `reason`.

Skipping 3 fails both sides:

- `core/src/test/java/io/github/rohithv16/aem/jobmanager/model/DtoContractTest.java` reflects the
  record and compares `getRecordComponents()` to the fixture (`DTO <name> changed but
  dto-contract.json did not`), and separately fails any public record that is neither mapped nor excluded.
- `ui.frontend/src/test/dtoContract.test.ts` parses `types.ts` with the TypeScript compiler and
  compares interface members to the same fixture. It runs in the Maven build via `npm run test:coverage`.

Fields a Sling model adds on top of the record (rather than in it) go in the fixture's `tsExtras`
for that entry — that is how `HealthModel`'s composed readiness block is represented.

### 8. Tests

A read model is tested through a real request, not by calling getters, because everything happens in
`@PostConstruct`. `ReadModelsAemContextTest` is the template:

```java
context.registerService(ConsoleContext.class, console);
context.registerService(ConsoleMetrics.class, metrics);
context.addModelsForClasses(QueueModel.class, MetricsModel.class, StatsModel.class,
        ScheduledModel.class, AuditModel.class, HealthModel.class, MetaModel.class);

MockSlingHttpServletRequest request = request(ApiResources.QUEUE, Map.of());
QueueModel model = request.adaptTo(QueueModel.class);

assertNotNull(model, "the model must be registered for its resource type");
assertEquals(200, context.response().getStatus());
```

Its `request(...)` helper creates a resource with the resource type, wraps the resolver in a mock
whose `getUserID()` returns `"admin"`, and reuses the `AemContext` request's attributes. Copy that
helper rather than calling `context.request()` directly.

A servlet is tested through `ServletHarness`, which resolves the servlet the way Sling wires it —
from the OSGi registry, by `sling.servlet.resourceTypes`, `sling.servlet.methods` and
`sling.servlet.extensions` against the resource's *type*:

```java
Servlet servlet = ServletHarness.resolve(context, resource, "POST", "json");
ServletHarness.invoke(context, resource, "POST", "json");
```

A servlet registered under a path, or under the wrong resource type, does not resolve in the harness
and the test fails with `No servlet is bound to resource type '…'`. `QuarantineServletAemContextTest`
and `WriteServletsAemContextTest` are the models to copy; `QueueCsvServletHarnessTest` covers the
extension-bound CSV variant. Register every collaborator as a mock service and assert the status,
the error code and one value that would be wrong if the endpoint mis-derived it.

Run them with:

```bash
mvn -pl core test -Dtest=ReadModelsAemContextTest
mvn -pl core test -Dtest='*Servlet*AemContextTest,*HarnessTest'
npm run test --prefix ui.frontend
```

### 9. Documentation to update

- `docs/reference/api.md` — add the endpoint to the table under "Base path", using the same shape as its
  neighbours:

  ```text
  | …/api/<name>.model.json | exporter (`<Name>Model`) |
  | POST …/api/<name> | servlet, `resourceTypes=…/api/<name>`, `methods=POST` |
  ```

  Then a `## GET …/api/<name>.model.json` section with: the gate ("viewer" or "administrator only"),
  a parameter table, the response shape, the failure codes, and the closing line
  `Cache-Control: no-store, private` that every other section ends with.
- `README.md` — one row in the `## API` table, `| GET | <name>.model.json | <what it returns> |`,
  with the path column relative (no `/apps/` prefix), as the rest of the table does.

### Guardrails the build enforces

| Rule | Enforced by | What it catches |
| --- | --- | --- |
| no path-bound servlet | `ArchitectureRulesTest.no_path_bound_servlets` | `SlingServletPaths`, `sling.servlet.paths` |
| every concrete servlet declares a resource type | `ArchitectureRulesTest.servlets_have_a_resource_type` | a servlet with `sling.servlet.paths` only, or a missing property |
| resource-type wiring is real | `ServletHarness` in every servlet test | a servlet registered under a different type or a path |
| the model is registered for its type | `assertNotNull` on `request.adaptTo(...)` in the model tests | a wrong or missing `resourceType` on `@Model` |
| DTO ↔ fixture ↔ SPA agree | `DtoContractTest` + `dtoContract.test.ts` | a record or interface changed without the fixture |
| layer direction | `ArchitectureRulesTest.no_new_layer_dependency` | `api.model` reaching into a package it must not |
| resolver access stays in the service tier | `ArchitectureRulesTest.repository_access_stays_in_the_service_tier` | a `ResourceResolver` in `model`, `config` or `util` |

Not enforced, so do it by hand: the `<api>` content node (a missing node is a runtime `404`), the
last segment of the constant matching that node's name, `ApiSupport.noStore(...)` being the first
statement, and the two documentation tables.


---

## Adding a service

A backend service is an interface plus an `*Impl` in the **same** package,
`io.github.rohithv16.aem.jobmanager.service`. The `api` layer (`api.model`, `api.servlet`) depends on
the interface; the implementation is where a `ResourceResolver` for the console's own stores is
opened — the only other place that calls `getServiceResourceResolver` directly is
`DiagnosticsModel`, which opens all four subservices to prove their rights and writes nothing.
Adding a service touches: the interface, the implementation, and — depending on what it does — the
repoinit ACLs, a diagnostics probe, a configuration key, or a scheduled task.

Nothing in `service/` is registered by hand: `@Component(service = X.class)` is the registration, and
the `api` layer's `@Reference X x` is the lookup.

### 1. Shape: interface and Impl, side by side

```java
public interface QuarantineService {

    /**
     * Stores the job if it is a terminal failure that is not already stored.
     *
     * @return true when a new record was written
     */
    boolean capture(Job job);

    /** The Parked list, newest first. {@code fingerprint} narrows it to one issue. */
    JobDtos.QuarantinePage list(String fingerprint, int limit);

    /** One stored record, or null. The caller audits the read. */
    JobDtos.QuarantineRecord read(String id);
```

```java
@Component(service = QuarantineService.class, immediate = true)
public class QuarantineServiceImpl implements QuarantineService {

    @Reference
    private ResourceResolverFactory resolverFactory;

    @Reference
    private JobManagerSettings settings;

    @Reference
    private JobManager jobManager;

    /** Optional so an upgrade that has not run the new repoinit still evicts. */
    @Reference(cardinality = org.osgi.service.component.annotations.ReferenceCardinality.OPTIONAL,
            policy = org.osgi.service.component.annotations.ReferencePolicy.DYNAMIC)
    private volatile AuditSinkService sinks;
```

Rules:

- Interface and `*Impl` in the same package, `@Component(service = X.class, immediate = true)`.
  Every service component but the three `HealthCheck` registrations
  (`ConsoleHealthCheckImpl`, `PlatformHealthCheckImpl`, `ReadinessHealthCheckImpl`) sets
  `immediate = true`; those three are the exception because they are registered by `service` **and**
  `HealthCheck` with `hc.*` properties. Keep `immediate = true` for anything that is not a health
  check: the settings snapshot and the task classes must activate without a consumer.
- Return `JobDtos.*` records or plain values (`boolean`, `int`, `List<…>`). Never return a `Resource`,
  `Node`, `Session`, `ValueMap` or `ResourceResolver`: a resolver that escapes the service tier is
  closed underneath its caller, and `ArchitectureRulesTest` forbids `model`/`config`/`util` from
  touching one at all.
- A resolver parameter on an interface method is a request hint, not the store's session. Follow the
  two existing cases: `ReadinessService.report(ResourceResolver ignored)` ignores it, and its
  javadoc says why — every check runs on the service resolver, because using the caller's made a
  viewer and an administrator see different doctors for the same instance — while
  `DeploymentProfileService.topology(ResourceResolver resolver)` uses it only for the
  permission-derived `links` map and caches nothing permission-derived.
- State the failure contract in the javadoc, as the records above do: `null` means "not found",
  `true` means "a new record was written", an exception means the endpoint cannot answer.

#### `@Reference` rules

- Declare references on the concrete component class. OSGi DS does not inject a `@Reference` declared
  on a non-component superclass; `ConsoleContext` exists in `api.service` precisely because the
  servlet base class cannot hold them.
- Mandatory `@Reference` for anything the service cannot answer without. Use
  `cardinality = OPTIONAL, policy = DYNAMIC` on a `volatile` field only for a cross-feature
  dependency whose absence is a supported state (`AuditSinkService` above), and then handle `null` on
  every use.
- No `new`, no static singletons, no service locator. Tests build the Impl directly and inject
  fields by reflection (`PeriodicTasksTest.inject`), which only works while the fields stay
  instance fields of the component.

### 2. Pick the narrowest service user

There are four subservices. Choose the one whose ACL is the smallest thing that does the job:

| Subservice | Use it for | Grant / deny (from the repoinit) |
| --- | --- | --- |
| `aem-job-manager-read` | ownership, deployment profile, readiness, instance view, role membership | read `/conf/aem-job-manager`, `/home/groups`, `/home/users`, `/var/aem-job-manager/instances`, `/libs`; **deny** read on `audit`, `requests`, `elevation`, `metrics` |
| `aem-job-manager-write` | quarantine, request store, elevation record, metrics, instance registration | read/write those five subtrees with `jcr:nodeTypeManagement`; **deny** the audit tree |
| `aem-job-manager-audit` | appending and reading audit records | `jcr:addChildNodes`/`jcr:modifyProperties` on `/var/aem-job-manager/audit`; **deny** `jcr:removeNode` |
| `aem-job-manager-retention` | nightly retention and manual purge | read/write on `audit` |

The expectations `DiagnosticsModel` publishes for each are the contract, in the code:

```java
String[] expectations = {
        "no /var access; cannot write the console tree",
        "reads/writes quarantine, requests, elevation, metrics, instances; no audit access",
        "appends and reads audit records; cannot delete or modify one",
        "deletes an expired day bucket; never used to append" };
```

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

`open(...)` returns `null` for callers that pass the result straight into try-with-resources;
`tryOpen(...)` returns an `Optional` for callers that must branch and report. Use `tryOpen` when
there is something to say about a failed login, `open` when `null` is simply closed.

The failure mode is fixed: **degrade, never fall back to the system user.** There is no
`getAdministrativeResourceResolver` anywhere in the bundle (grep it), and no code path opens a
store resolver as the request's user: a background path or a store read either gets a service
resolver for its named subservice or degrades.

```java
private ResourceResolver serviceResolver() {
    Optional<ResourceResolver> opened =
            ServiceResolvers.tryOpen(resolverFactory, settings.writeSubservice());
    if (opened.isEmpty()) {
        LOG.warn("The quarantine store has no service resolver");
        return null;
    }
    return opened.get();
}
```

What "degrade" means depends on the caller, and the choice is visible to the operator:

| Caller | No resolver |
| --- | --- |
| sampler / sweep | return `0` or `false`, log WARN, try again on the next tick (`QuarantineServiceImpl.capture`, `sweep`) |
| operator-facing read | `throw ApiException.unavailable("The quarantine store is not available.")` → `503 UNAVAILABLE` |
| role lookup | return `Role.NONE`, log at DEBUG (`RoleResolver.roleViaServiceUser`) |
| metrics snapshot | return `SnapshotOutcome.FAILED` and log the subservice name |
| readiness / diagnostics | a named `FAIL` row with the fix ("Check the ServiceUserMapper amendment and the `aem-job-manager-audit` service user.") |

### 3. A new store path

A service that writes to a new location needs four edits, in this order.

#### 3.1 The repoinit path and ACE

`ui.config/src/main/content/jcr_root/apps/aem-job-manager/osgiconfig/config/org.apache.sling.jcr.repoinit.RepositoryInitializer~aem-job-manager.cfg.json`
applies to **every** instance. Its existing entries are the pattern:

```json
"create path (sling:Folder) /var/aem-job-manager",
"create path (sling:Folder) /var/aem-job-manager/quarantine",
...
"set ACL for aem-job-manager-write\n  allow jcr:read,jcr:write,jcr:nodeTypeManagement on /var/aem-job-manager/requests\n  allow jcr:read,jcr:write,jcr:nodeTypeManagement on /var/aem-job-manager/elevation\n  allow jcr:read,jcr:write,jcr:nodeTypeManagement on /var/aem-job-manager/quarantine\n  ...\n  deny jcr:read,jcr:addChildNodes,jcr:modifyProperties,jcr:removeNode,jcr:nodeTypeManagement on /var/aem-job-manager/audit\nend",
```

Add:

```json
"create path (sling:Folder) /var/aem-job-manager/<newstore>",
"set ACL for aem-job-manager-write\n  allow jcr:read,jcr:write,jcr:nodeTypeManagement on /var/aem-job-manager/<newstore>\nend",
```

- Grant to the **one** subservice that needs it, and add a matching `deny` to the other subservices'
  blocks. The split is only worth anything if the other users are explicitly refused.
- `jcr:nodeTypeManagement` is required in addition to `jcr:write` because Oak needs it to create a
  node under a `sling:Folder`.
- Oak evaluates `add_node`/`remove` against the **parent**, so an append needs the grant on the
  folder, not on the child.

There is **no `config.publish`**: the console is an author tool (`cloudManagerTarget=author`), so
the shared `config` file is the only repoinit that ships, and the `everyone` read on `/apps` it
grants covers the console page and clientlibs. Add every path and store ACE there exactly once. The
publish tier is a runtime fact only: `DeploymentProfileService` detects it and every write endpoint
refuses with `403 TIER_READ_ONLY` — a hand-installed publish copy gets the shared grants and needs
its own `viewerGroups`, but nothing extra to maintain in this package.

#### 3.2 The subservice mapping

Only when you introduce a **new** subservice name (do not, unless a new ACL tier is genuinely
needed): add it to
`…/osgiconfig/config/org.apache.sling.serviceusermapping.impl.ServiceUserMapperImpl.amended~aem-job-manager.cfg.json`.

```json
{
  "user.mapping": [
    "io.github.rohithv16.aem-job-manager.core:aem-job-manager-read=[aem-job-manager-read]",
    "io.github.rohithv16.aem-job-manager.core:aem-job-manager-write=[aem-job-manager-write]"
  ]
}
```

The bundle symbolic name prefix is part of the key; a mapping under a different bundle name resolves
to nothing and every `getServiceResourceResolver` call returns `null`, which the code will report as
a degraded service, not as a boot failure.

#### 3.3 A diagnostics probe

The repoinit states intent; `hasPermission` on the service user's own session states the effective
rights. Add a row for the new path in `DiagnosticsModel.probes(JobManagerSettings)`:

```java
probe(rows, "write", settings.writeSubservice(), List.of(
        new String[] { ReadinessService.AUDIT_PATH, "read", "deny" },
        new String[] { auditYear, "add_node", "deny" },
        new String[] { "/var/aem-job-manager/quarantine", "add_node", "allow" },
        new String[] { "/var/aem-job-manager/elevation", "set_property", "allow" }));
```

Each entry is `{path, action, expected}` with `action` one of `read`, `add_node`, `set_property`,
`remove`, mapped in `probe(...)` to `Session.ACTION_*`. Add both directions: an `allow` on the new
folder and a `deny` on a sibling the subservice must not reach. The model reports
`{"role","path","action","expected","actual","ok"}` per row, so a missing ACE shows up as one row
with `ok:false` instead of a 500 in a feature endpoint.

#### 3.4 A readiness row (optional)

If the store is required for the console to work, add a check to `ReadinessServiceImpl` so a broken
ACL is a named `FAIL` with a fix, not a silent empty list. `ReadinessService.report(...)` already
opens the read resolver inside try-with-resources and converts any throw into a
`Check.fail("readiness", …)`.

### 4. A new configuration key

Four edits. The key name is the **interface method name**, exactly; the file name is the PID.

1. `config/JobManagerConfig.java` — the `@ObjectClassDefinition` member, with a default that is safe
   for an existing deployment:

   ```java
   @AttributeDefinition(name = "Quarantine retention (days)",
           description = "A captured failure older than this is evicted, oldest first.",
           type = AttributeType.INTEGER)
   int quarantineRetentionDays() default 14;

   @AttributeDefinition(name = "Queue wait SLO (milliseconds)",
           description = "…", type = AttributeType.INTEGER)
   int queueWaitSloMs() default 300000;
   ```

2. `config/JobManagerSettings.java` — a `volatile` field, the copy in `activate(...)` with the clamp,
   and the accessor:

   ```java
   private volatile long queueWaitSloMs = 300000;

   @Activate
   @Modified
   void activate(JobManagerConfig config, Map<String, Object> properties) {
       ...
       queueWaitSloMs = Math.max(60_000L, config.queueWaitSloMs());
       quarantineRetentionDays = Math.max(1, config.quarantineRetentionDays());

   public long queueWaitSloMs() { return queueWaitSloMs; }
   ```

   Clamp in `activate(...)` (`Math.max`, `Math.min`, `trim`, `set(...)`), never in the accessor:
   the accessor runs on every request and must be a field read. `JobManagerSettings` is
   `@Component(service = JobManagerSettings.class, immediate = true, configurationPid =
   "io.github.rohithv16.aem.jobmanager.config.JobManagerConfig")` with `@Designate(ocd =
   JobManagerConfig.class)` — the only `@Designate` in the tree, and the only place a key is read.

3. `config.author/io.github.rohithv16.aem.jobmanager.config.JobManagerConfig.cfg.json` — add the
   key only if the shipped value must differ from the annotation default. The file is partial on
   purpose: keys such as `queueWaitSloMs`, `quarantineRetentionDays` and `requestRetentionHours` are
   absent and therefore come from the annotation default, which is what keeps an existing PID valid
   after an upgrade. A key that is not in the file behaves as its default — state in the PR whether
   that is intended. There is no publish configuration file to update.

4. If the key's **absence** must be distinguishable from its default (an upgrade-sensitive
   behaviour switch), read it from the properties map the way `activate(...)` already does:

   ```java
   topicPrefixesAbsent = properties != null && !properties.containsKey("topicPrefixes");
   ```

A key that is not a method on `JobManagerConfig` has no accessor and is silently ignored, and the
metatype UI will not show it. Never read a configuration value with `@Reference` on a different
component or by parsing `/system/console/configMgr` — nothing else in the tree does that.

### 5. Scheduled work

Two registration mechanisms. Choose the one that matches whether the period is a constant.

**Programmatic, when the period comes from configuration** (`MetricsSamplerTaskImpl`,
`QuarantineSamplerTaskImpl`, `ElevationExpiryTaskImpl`):

```java
@Component(service = QuarantineSamplerTask.class, immediate = true)
public class QuarantineSamplerTaskImpl implements QuarantineSamplerTask {

    @Reference
    private Scheduler scheduler;

    private volatile boolean scheduled;

    @Activate
    public void activate() {
        try {
            scheduled = scheduler.schedule(this, scheduler.NOW(-1, PERIOD_SECONDS)
                    .name(JOB_NAME)
                    .canRunConcurrently(false));
            if (!scheduled) {
                LOG.warn("Quarantine sampler was rejected by the Sling Scheduler; failures will only "
                        + "be captured when something else calls sweep()");
            }
        } catch (RuntimeException exception) {
            LOG.warn("Quarantine sampler could not be scheduled", exception);
        }
    }
```

**Whiteboard, when the schedule is a cron expression** (`AuditRetentionTask`):

```java
@Component(service = Runnable.class, property = {
        "scheduler.expression=0 30 3 * * ?",
        // MUST carry the :Boolean type hint: DS otherwise hands the whiteboard a String, which it
        // rejects ("Property scheduler.concurrent is not of type Boolean") and the task is silently
        // never scheduled - that is exactly what happened to the nightly audit purge.
        "scheduler.concurrent:Boolean=false",
        "scheduler.runOn=SINGLE",
        "scheduler.description=AEM Job Manager audit retention"
})
public class AuditRetentionTask implements Runnable {
```

Rules:

- `@Activate` must never throw and `@Deactivate` must unschedule. A scheduler problem may not take
  the bundle down: every activation body is wrapped in `try { … } catch (RuntimeException)` and logs.
- There is no leader election in this codebase. The task fires on every pod; correctness comes from
  making the write idempotent in the **service**, not from a lock in the task:

  ```java
  // The interval bucket is both the repository node name and the unit of the in-JVM guard.
  long bucketStart = now / interval * interval;
  long previous = lastWrite.get();
  if (previous >= bucketStart || !lastWrite.compareAndSet(previous, now)) {
      return SnapshotOutcome.SKIPPED;
  }
  ...
  // Cluster-wide arbitration: the node name is the interval bucket, so a second pod
  // writing the same interval finds the child (or loses the commit) and writes nothing.
  String bucket = Long.toString(bucketStart);
  if (resolver.getResource(base.getPath() + "/" + bucket) != null) {
      consoleMetrics.snapshotObserved(now);
      return SnapshotOutcome.ALREADY_PRESENT;
  }
  ```

  `QuarantineService.sweep()` uses the same idea with the job id as the node name: "Every pod runs
  it; `sweep()` is idempotent because the node name is the job id, so concurrent pods write one
  record, not several."
- The task interface carries the schedule constants and the lifecycle, so a test can assert both:

  ```java
  public interface QuarantineSamplerTask extends Runnable {
      public static final String JOB_NAME = "io.github.rohithv16.aem.jobmanager.quarantine-sampler";
      public static final int PERIOD_SECONDS = 60;
      @Override
      void run();
      void activate();
      void deactivate();
  }
  ```
- A task reads its settings from `JobManagerSettings` at run time; it does **not** get its own
  `@ObjectClassDefinition`. `MetricsSamplerTask` says why: the period "comes from
  `JobManagerSettings#metricsIntervalSeconds()` and therefore has to be a runtime value, not a
  component property constant." A period change therefore has to be picked up in `run()` (reschedule)
  or at the next activation — decide which and say so.
- The `-Impl` split exists so the logic is constructible in a unit test without OSGi.

### 6. Tests

Every `service/` class is inside the coverage gate, so an untested service fails the build:

```xml
<execution>
    <id>coverage-ratchet</id>
    <phase>package</phase>
    <goals><goal>check</goal></goals>
    <configuration>
        <includes>
            <include>io/github/rohithv16/aem/jobmanager/service/**/*</include>
            <include>io/github/rohithv16/aem/jobmanager/util/**/*</include>
        </includes>
        <rules>
            <rule>
                <element>BUNDLE</element>
                <limits>
                    <limit>
                        <counter>INSTRUCTION</counter>
                        <value>COVEREDRATIO</value>
                        <minimum>0.95</minimum>
                    </limit>
                    <limit>
                        <counter>BRANCH</counter>
                        <value>COVEREDRATIO</value>
                        <minimum>0.84</minimum>
                    </limit>
                </limits>
            </rule>
        </rules>
    </configuration>
</execution>
```

`coverage-baseline.properties` records the measured values (`0.9590` / `0.8437` on 2026-12-12) and
the ratchet rule. Bound to `package` because Cloud Manager runs `package`, not `verify`.

What to write:

- A plain JUnit test with Mockito for the logic, constructing `new <Name>Impl()` and injecting private
  fields by reflection — `PeriodicTasksTest` is the template for a task (`inject(task, "elevation",
  elevation)`), `MetricsServiceImplTest`, `QuarantineStoreTest` and
  `ActionRequestStoreImplTest` for services with a store.
- Assert the degradation paths explicitly: no resolver → `false`/`0`, `ApiException.unavailable`, no
  partial write. Those branches are the ones the branch floor measures.
- When the service can only be reached through an endpoint, cover it through the endpoint test
  instead (`ReadModelsAemContextTest`, `QuarantineServletAemContextTest`) — but the service's own
  class still has to be exercised, because the gate measures `service/**` instruction coverage, not
  endpoint behaviour.

```bash
mvn -pl core test -Dtest=QuarantineStoreTest
mvn -pl core verify          # coverage ratchet runs at package
```

### Guardrails the build enforces

| Rule | Enforced by | What it catches |
| --- | --- | --- |
| layer direction | `ArchitectureRulesTest.no_new_layer_dependency` | any new import edge between `api`, `audit`, `config`, `security`, `service`, `util` |
| no resolver outside the service tier | `ArchitectureRulesTest.repository_access_stays_in_the_service_tier` | `ResourceResolver` in `model`, `config` or `util` |
| coverage floor | jacoco `coverage-ratchet` in `core/pom.xml` | a new service (or branch) with no test |
| binary compatibility | `bnd-baseline-maven-plugin` (`failOnMissing=false`) | a changed signature in an exported package, once a previous release can be resolved as the baseline |
| exported packages | bnd `Export-Package` in `core/pom.xml` | a new package that other bundles must see (add it there, or keep it internal) |

The allowlist is frozen and it fails in both directions — an edge you add and a stale entry you leave
behind:

```java
private static final Set<String> ALLOWED_LAYER_DEPENDENCIES = Set.of(
        "api->audit", "api->config", "api->security", "api->service", "api->util",
        "audit->config", "audit->service", "audit->util",
        "security->config",
        "service->api", "service->audit", "service->config", "service->security", "service->util",
        "util->api", "util->config", "util->service");
```

The failure message ends with "the layer order is what makes 'api calls service' a rule, not luck."
A service that needs a new collaborator should use `service -> …` (already allowed for `api`,
`audit`, `config`, `security`, `util`); needing `service -> model` is fine because `model` is outside
the frozen set.

Exported packages are `api`, `audit`, `config`, `model`, `security`, `service`. A new package under
`io.github.rohithv16.aem.jobmanager` is internal unless it is added to the `Export-Package`
instruction in `core/pom.xml` — and `service` is exported, so a public type added there is part of
the bundle's API surface as far as the baseline plugin is concerned.

Not enforced, so verify by hand after a deploy:

- the repoinit path and ACE (prove it with the `diagnostics.model.json` probe row);
- the subservice mapping under the right bundle symbolic name;
- whether a new configuration key is present in `config.author` or intentionally left to its
  default.

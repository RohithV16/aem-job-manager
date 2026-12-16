# Adding an API endpoint

Every console endpoint is one JCR resource under

```text
/apps/aem-job-manager/content/dashboard/jcr:content/api
```

bound to a resource type declared in `ApiResources`. There is no `/bin` servlet and no
filter-based dispatch: the verb split lives in each endpoint's own registration, so a new endpoint
is always the same five edits. (The `RequestCorrelationFilter` only observes API requests for
correlation/access logging; it does not route them.)

| # | File | Edit |
| --- | --- | --- |
| 1 | `core/src/main/java/io/github/rohithv16/aem/jobmanager/api/ApiResources.java` | one constant |
| 2 | `ui.apps/src/main/content/jcr_root/apps/aem-job-manager/content/dashboard/.content.xml` | one `<api>` child |
| 3 | `core/src/main/java/io/github/rohithv16/aem/jobmanager/api/model/<Name>Model.java` | the read endpoint, a Sling Models exporter |
| 4 | `core/src/main/java/io/github/rohithv16/aem/jobmanager/api/servlet/<Name>Servlet.java` | the write endpoint, a resource-type servlet |
| 5 | `docs/api.md`, `README.md` | the endpoint tables and the section |

A read endpoint needs 1, 2, 3, 5. A write endpoint needs 1, 2, 4, 5. An endpoint that answers both a
JSON read and a mutation uses 3 and 4 on the same resource type.

## 1. Declare the resource type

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
  `docs/api.md` mirrors this list and is edited by hand.

## 2. Add the content node

`content/dashboard/.content.xml` holds one child per endpoint. The `<api>` node has 17 children;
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
Only five of the seventeen resource types have one (`detail`, `elevation`, `list`, `quarantine`,
`scheduled`), and those are plain markers:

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

## 3. Read endpoint: a Sling Models exporter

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

## 4. Write endpoint: a resource-type servlet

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

## 5. The authorisation order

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

## 6. The error envelope and the cache header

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

## 7. Adding a DTO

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
  record and compares `getRecordComponents()` to the fixture (`"DTO … changed but
  core/src/test/resources/contract/dto-contract.json did not"`), and separately fails any public record that is neither
  mapped nor excluded.
- `ui.frontend/src/test/dtoContract.test.ts` parses `types.ts` with the TypeScript compiler and
  compares interface members to the same fixture. It runs in the Maven build via `npm run test`.

Fields a Sling model adds on top of the record (rather than in it) go in the fixture's `tsExtras`
for that entry — that is how `HealthModel`'s composed readiness block is represented.

## 8. Tests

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

## 9. Documentation to update

- `docs/api.md` — add the endpoint to the table under "Base path", using the same shape as its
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

## Guardrails the build enforces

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

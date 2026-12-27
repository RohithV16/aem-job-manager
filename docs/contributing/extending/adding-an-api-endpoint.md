---
title: "Add an API endpoint"
description: "Add a read Sling Models exporter or a write resource-type servlet, plus its DTO, tests and documentation."
category: "Contributing"
order: 3
---
# Add an API endpoint

Add a JCR resource type and either a read-only Sling Models exporter or a resource-type servlet for
writes. The shared authorization order, error envelope and test harnesses live in the
[extending reference](./reference.md).

## Declare the resource type

Append one constant to `core/src/main/java/io/github/rohithv16/aem/jobmanager/api/ApiResources.java`:

```java
public static final String EXAMPLE = BASE + "/example";
```

`BASE` (`aem-job-manager/components/api`) never changes. The last segment must be **exactly** the
name of the `<api>` child node you add in step 2, because the node name is the URL segment. The
constant is a resource type, not a path — never prefix it with `/apps/` or append `.model.json`. Add
the `/** ... */` line stating the verbs; the endpoint table in `docs/reference/api.md` mirrors this
list by hand.

## Add the content node

Add one child under `<api>` in `ui.apps/src/main/content/jcr_root/apps/aem-job-manager/content/dashboard/.content.xml`:

```xml
<api jcr:primaryType="nt:unstructured">
    <example jcr:primaryType="nt:unstructured"
           sling:resourceType="aem-job-manager/components/api/example"/>
</api>
```

A `cq:Component` under `components/api/` is not required for the resource type to resolve. Only five
types have one as a plain marker (`detail`, `elevation`, `list`, `quarantine`, `views`); none is
required and no SPA or policy code references them. Skip adding one unless a concrete JCR consumer
needs it. No dialog or `cq:editConfig`. A missing node makes the resource resolver answer `404`, and
**no test fails**, because endpoint tests create their own mock resource for the resource type.

## Read endpoint: a Sling Models exporter

A read is a request-scoped Jackson exporter; the `jackson` exporter serves
`…/api/<name>.model.json`.

```java
@Model(adaptables = SlingHttpServletRequest.class, resourceType = ApiResources.EXAMPLE)
@Exporter(name = "jackson", extensions = "json")
@JsonAutoDetect(
        fieldVisibility = JsonAutoDetect.Visibility.NONE,
        getterVisibility = JsonAutoDetect.Visibility.NONE,
        isGetterVisibility = JsonAutoDetect.Visibility.NONE)
public class ExampleModel {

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
            fail(500, "INTERNAL_ERROR", "The example could not be read.");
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
on `request.getResource().getResourceType()`). A non-JSON read (CSV or attestation) is a servlet on
the same resource type with an extension; `AttestationServlet` serves both JSON and CSV via
`extensions = {"json", "csv"}`.

## Write endpoint: a resource-type servlet

```java
@Component(service = Servlet.class,
        property = "sling.servlet.description=AEM Job Manager - example")
@SlingServletResourceTypes(
        resourceTypes = ApiResources.EXAMPLE,
        methods = "POST")
public class ExampleServlet extends ApiServlet {
    @Reference private transient ExampleService exampleService;
    @Reference private transient ConsoleContext context;

    @Override
    protected void doPost(SlingHttpServletRequest request, SlingHttpServletResponse response)
            throws ServletException, IOException {
        long started = System.currentTimeMillis();
        try {
            JobDtos.Capabilities capabilities = requireView(request, context);
            context.requireWriteTier();
            RequestGuard.requirePost(request);
            Map<String, Object> payload = ApiSupport.readPayload(request);
            String id = string(payload.get("id"));
            // Validate write mode/elevation, role, topic scope (ApiSupport.requireTopic), and
            // state/reason here before writing INTENT.
            if (!capabilities.writable()) {
                throw new ApiException(403, JobActionPolicy.READ_ONLY, "Console is read-only.");
            }
            ApiSupport.requireTopic(capabilities, topic);
            boolean intent = audit(new ApiSupport.AuditParameters(request, context, capabilities,
                    "EXAMPLE", id, topic, "INTENT",
                    "Example requested for " + id + ".", started, Map.of()));
            if (!intent) {
                throw new ApiException(503, "AUDIT_UNAVAILABLE",
                        "The audit trail is unavailable, so the example was not executed.");
            }
            Map<String, Object> body;
            try {
                body = exampleService.run(id, payload);
            } catch (RuntimeException exception) {
                audit(new ApiSupport.AuditParameters(request, context, capabilities,
                        "EXAMPLE", id, topic, "FAIL",
                        "Example failed for " + id + ": " + exception.getMessage(), started, Map.of()));
                throw exception;
            }
            audit(new ApiSupport.AuditParameters(request, context, capabilities,
                    "EXAMPLE", id, topic, "OK",
                    "Example completed for " + id + ".", started, Map.of()));
            noStore(response);
            writeJson(response, 200, body);
        } catch (ApiException exception) {
            writeError(response, exception);
        } catch (Exception exception) {
            handle(response, exception);
        }
    }
}
```

- `service = Servlet.class`, not the concrete class: Sling resolves by the generated
  `sling.servlet.resourceTypes` property from `@SlingServletResourceTypes`, and `ServletHarness`
  queries the registry with that filter.
- One `methods` array entry per verb. Declare `methods = {"POST", "DELETE"}` as separate entries;
  a comma-joined `methods = "POST,DELETE"` is one verb literal that Sling never splits, so the
  servlet registers for none of the verbs.
  `ArchitectureRulesTest.servlet_methods_are_one_array_entry_per_verb` fails the build on the comma
  form. Raw routing/registration properties (`sling.servlet.resourceTypes`, `sling.servlet.resourceSuperType`,
  `sling.servlet.methods`, `sling.servlet.extensions`, `sling.servlet.selectors` and
  `sling.filter.*` except `sling.filter.description`) are rejected by
  `ArchitectureRulesTest.servlets_have_a_resource_type`.
- `sling.servlet.description` stays in `@Component(property = ...)` because the Sling annotation has
  no description attribute; it is the Felix console label, so keep the `AEM Job Manager - ` prefix.
  `sling.filter.description` is allowed for the same reason on filters.
- Extend `ApiServlet`. It answers `405` for an unimplemented verb it is actually invoked for (for
  example, a servlet bound to `{"GET","POST"}` that only overrides `doPost`); a verb omitted from
  `methods` is not dispatched to the servlet at all.
- Never register `@SlingServletPaths` / `sling.servlet.paths`.
- `@Reference private ConsoleContext context;` is mandatory on every servlet. OSGi DS does not inject
  references declared on a non-component superclass, which is why `ApiServlet` declares none;
  `ConsoleContext` carries settings, capabilities, audit sink, tier gate and elevation.
- A CSV export adds `extensions = "csv"` to `@SlingServletResourceTypes` instead of a second
  resource type, and sets content type/encoding/`Content-Disposition` itself. Truncation reporting is
  per export: `ListCsvServlet` sets `X-Jobs-Truncated`, `QueueCsvServlet` sets
  `X-Queue-Board-Truncated`, `AuditCsvServlet` sets `X-Audit-Truncated`/`X-Audit-Returned-Records`,
  and `AttestationServlet` puts `# truncated=` in its CSV comment preamble.
- Filters use `@SlingServletFilter` from the same Apache Sling annotations package; keep
  `service.ranking` and `sling.filter.description` in `@Component(property = ...)`.

## Adding a DTO

A new response shape consumed by the SPA is three file edits, checked by two existing tests. Public
nested records live in `core/src/main/java/io/github/rohithv16/aem/jobmanager/model/JobDtos.java`:

1. `JobDtos.java` — the record.
2. `ui.frontend/src/api/types.ts` — the matching interface with the same field names.
3. `core/src/test/resources/contract/dto-contract.json` — an entry in `dtos` with the field list
   **in declaration order**, or in `excluded` with a `reason`.

A request/API-only record that the SPA does not consume skips `types.ts` and goes in `excluded` with
a reason.

`DtoContractTest` reflects the records and fails on a mismatch or an unclassified public record;
`dtoContract.test.ts` parses `types.ts` and compares members against the same fixture. Fields a
Sling model adds on top of the record go in `tsExtras`. Full loop:
[testing.md — The DTO contract loop](../testing.md#the-dto-contract-loop).

## Wire the console client

Every HTTP call belongs in `ui.frontend/src/api/client.ts`; components and hooks never call `fetch`
directly. Add the response/request types to `src/api/types.ts` (and the DTO contract when it is a
public `JobDtos` record), then add a client function that uses the existing `request<T>(...)` helper
so CSRF headers, same-origin credentials, JSON headers, timeouts, session-expiry handling and the
one-time CSRF retry stay consistent:

```ts
export async function postExample(id: string, reason: string): Promise<ExampleResponse> {
  if (mockMode) {
    return (await import('./mock')).mockExample(id, reason);
  }
  const body: Record<string, unknown> = { id, reason };
  return request<ExampleResponse>('/example', {
    method: 'POST',
    body: JSON.stringify(body),
  });
}
```

Use `/example.model.json` for a read exporter (append the query string yourself, as
`fetchJobs` does) and `/example` or `/example.json` for a resource-type servlet, matching the
servlet's `extensions` value. If the endpoint should work under `?mock`, add a matching fixture to
`src/api/mock.ts`; then expose the call through a TanStack Query hook in `src/hooks.ts` rather than
copying server state into component state.

## Tests

Use the read-model and servlet test harnesses described in
[Test harnesses](./reference.md#test-harnesses). At minimum, assert the HTTP status, the error code
and one value that would be wrong if the endpoint mis-derived it.

## Documentation to update

- `docs/reference/api.md` — add the endpoint to the table under "Base path", update the resource
  count if you added one, and add a section with the gate, parameters, response shape and failure
  codes (the shared `Cache-Control: no-store, private` rule is documented once for all endpoints).
- `docs/architecture/architecture.md` — add the endpoint to the endpoint table.
- `docs/getting-started/configuration.md` — if the endpoint reads a new configuration key.
- `CHANGELOG.md` — one `## Unreleased` entry.

## Guardrails

The enforced rules for endpoints are listed under
[Guardrails the build enforces](./reference.md#guardrails-the-build-enforces). Not enforced, so do
by hand: the `<api>` content node, the constant's last segment matching the node name,
`ApiSupport.noStore(...)` first, and the docs.

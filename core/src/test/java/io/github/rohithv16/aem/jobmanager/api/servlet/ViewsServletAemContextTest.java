package io.github.rohithv16.aem.jobmanager.api.servlet;

import com.fasterxml.jackson.core.type.TypeReference;
import io.github.rohithv16.aem.jobmanager.api.ApiResources;
import io.github.rohithv16.aem.jobmanager.api.ServletHarness;
import io.github.rohithv16.aem.jobmanager.api.service.ConsoleContext;
import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.audit.AuditEvent;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.service.SharedViewStore;
import io.github.rohithv16.aem.jobmanager.util.Json;
import io.wcm.testing.mock.aem.junit5.AemContext;
import io.wcm.testing.mock.aem.junit5.AemContextExtension;
import org.apache.sling.api.resource.Resource;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.testing.mock.sling.servlet.MockRequestPathInfo;
import org.apache.sling.testing.mock.sling.servlet.MockSlingHttpServletRequest;
import org.apache.sling.testing.mock.sling.servlet.MockSlingHttpServletResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;

import javax.servlet.Servlet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The views endpoint, driven through the real {@code service()} dispatch on its resource type.
 *
 * <p>The product here is the line the console draws: any viewer reads the team's views, but only
 * an administrator may create, replace or remove one, and every write is audited INTENT-first
 * with the stable codes the SPA switches on.</p>
 */
@ExtendWith(AemContextExtension.class)
class ViewsServletAemContextTest {

    private final AemContext context = new AemContext();

    private ViewsServlet servlet;
    private ConsoleContext console;
    private SharedViewStore store;
    private JobManagerSettings settings;
    private int requestCount;

    @BeforeEach
    void setUp() {
        settings = mock(JobManagerSettings.class);
        when(settings.defaultScope()).thenReturn("custom");
        when(settings.requireReason()).thenReturn(false);
        when(settings.minReasonLength()).thenReturn(3);

        store = mock(SharedViewStore.class);
        console = mock(ConsoleContext.class);
        when(console.settings()).thenReturn(settings);
        when(console.capabilities(any())).thenReturn(admin());
        when(console.audit(any())).thenReturn(true);
        // The audit path stamps the environment and tier on every row, so the context has to answer
        // them; a null here would be swallowed by ApiSupport.recordAudit and silently drop the event.
        when(console.environment()).thenReturn(
                io.github.rohithv16.aem.jobmanager.service.EnvironmentIdentity.of("Production"));
        when(console.tierName()).thenReturn("author");

        context.registerService(ConsoleContext.class, console);
        context.registerService(SharedViewStore.class, store);
        servlet = context.registerInjectActivateService(new ViewsServlet());
    }

    // --- reads ----------------------------------------------------------------------------------

    @Test
    void aViewerReadsTheTeamViews() throws Exception {
        when(console.capabilities(any())).thenReturn(viewer());
        when(store.list()).thenReturn(List.of(
                new SharedViewStore.View("commerce-failures", "Commerce failures",
                        "{\"state\":\"FAILED\"}", "alice", 1_765_670_400_000L)));

        MockSlingHttpServletResponse response = invoke("GET", "viewer", Map.of(), null, false);

        assertEquals(200, response.getStatus());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> views = (List<Map<String, Object>>) body(response).get("views");
        assertEquals(1, views.size());
        assertEquals("commerce-failures", views.get(0).get("id"));
        assertEquals("Commerce failures", views.get(0).get("name"));
        assertEquals("{\"state\":\"FAILED\"}", views.get(0).get("filters"));
        assertEquals("alice", views.get(0).get("createdBy"));
        assertEquals(1_765_670_400_000L, views.get(0).get("savedAt"));
    }

    @Test
    void aTopicScopedViewerNeverSeesOutOfScopeTopicNamesInSavedFilters() throws Exception {
        when(console.capabilities(any())).thenReturn(new JobDtos.Capabilities("viewer", true,
                false, false, false, false, false, false, false, List.of("com/payments")));
        when(store.list()).thenReturn(List.of(
                new SharedViewStore.View("mixed", "Mixed",
                        "{\"topics\":[\"com/payments/import\",\"com/hr/salaries\"],"
                                + "\"q\":\"com/hr/salaries failed\",\"state\":\"FAILED\"}",
                        "admin", 1L),
                new SharedViewStore.View("in-scope", "Payments",
                        "{\"topics\":[\"com/payments/import\"],\"state\":\"FAILED\"}",
                        "admin", 2L)));

        MockSlingHttpServletResponse response = invoke("GET", "viewer", Map.of(), null, false);

        assertEquals(200, response.getStatus());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> views = (List<Map<String, Object>>) body(response).get("views");
        String mixed = String.valueOf(views.get(0).get("filters"));
        assertFalse(mixed.contains("com/hr/salaries"), mixed);
        assertTrue(mixed.contains("com/payments/import"), mixed);
        assertTrue(mixed.contains("[redacted]"), mixed);
        assertEquals("{\"topics\":[\"com/payments/import\"],\"state\":\"FAILED\"}",
                views.get(1).get("filters"), "an in-scope view stays readable");
    }

    @Test
    void anAdminStillSeesTheStoredFilterVerbatim() throws Exception {
        String filters = "{\"topics\":[\"com/payments/import\",\"com/hr/salaries\"],"
                + "\"q\":\"com/hr/salaries failed\"}";
        when(store.list()).thenReturn(List.of(
                new SharedViewStore.View("mixed", "Mixed", filters, "admin", 1L)));

        MockSlingHttpServletResponse response = invoke("GET", "admin", Map.of(), null, false);

        assertEquals(200, response.getStatus());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> views = (List<Map<String, Object>>) body(response).get("views");
        assertEquals(filters, views.get(0).get("filters"));
    }

    @Test
    void anEmptyStoreAnswersAnEmptyList() throws Exception {
        when(store.list()).thenReturn(List.of());

        MockSlingHttpServletResponse response = invoke("GET", "viewer", Map.of(), null, false);

        assertEquals(200, response.getStatus());
        assertEquals(List.of(), body(response).get("views"));
    }

    @Test
    void anUnreadableStoreListAnswers503RatherThanAnEmpty200() throws Exception {
        when(store.list()).thenThrow(new IllegalStateException("repo down"));

        MockSlingHttpServletResponse response = invoke("GET", "viewer", Map.of(), null, false);

        assertEquals(503, response.getStatus());
        assertEquals("VIEW_STORE_UNAVAILABLE", errorCode(response));
    }

    // --- save -----------------------------------------------------------------------------------

    @Test
    void anAdminMaySaveEvenWhenTheStopActionIsDisabled() throws Exception {
        // `canStop` is false whenever `allowStop` is off; the admin gate reads the role /
        // canViewAudit signal instead, so an unrelated action switch never denies a view write.
        when(console.capabilities(any())).thenReturn(new JobDtos.Capabilities("admin", true,
                false, false, false, false, true, false, true, null));
        when(store.save(any(), any(), any(), any())).thenReturn(new SharedViewStore.View(
                "commerce-failures", "Commerce failures", "{}", "alice", 7L));

        MockSlingHttpServletResponse response = invoke("POST", "alice", Map.of(),
                saveBody("commerce-failures", "Commerce failures", "{}"), true);

        assertEquals(200, response.getStatus());
        verify(store).save("commerce-failures", "Commerce failures", "{}", "alice");
    }

    @Test
    void anOperatorMayNotSaveAView() throws Exception {
        when(console.capabilities(any())).thenReturn(operator());

        MockSlingHttpServletResponse response = invoke("POST", "alice", Map.of(),
                saveBody("commerce-failures", "Commerce failures", "{}"), true);

        assertEquals(403, response.getStatus());
        assertEquals("ROLE_TOO_LOW", errorCode(response));
        verify(store, never()).save(any(), any(), any(), any());
        verify(console, never()).audit(any());
    }

    @Test
    void aViewerMayNotSaveAView() throws Exception {
        when(console.capabilities(any())).thenReturn(viewer());

        MockSlingHttpServletResponse response = invoke("POST", "viewer", Map.of(),
                saveBody("commerce-failures", "Commerce failures", "{}"), true);

        assertEquals(403, response.getStatus());
        assertEquals("ROLE_TOO_LOW", errorCode(response));
        verify(store, never()).save(any(), any(), any(), any());
        verify(console, never()).audit(any());
    }

    @Test
    void aReadOnlyAdminCannotSaveAView() throws Exception {
        when(console.capabilities(any())).thenReturn(readOnlyAdmin());

        MockSlingHttpServletResponse response = invoke("POST", "alice", Map.of(),
                saveBody("commerce-failures", "Commerce failures", "{}"), true);

        assertEquals(403, response.getStatus());
        assertEquals("READ_ONLY", errorCode(response));
        verify(store, never()).save(any(), any(), any(), any());
        verify(console, never()).audit(any());
    }

    @Test
    void aReadOnlyAdminCannotDeleteAView() throws Exception {
        when(console.capabilities(any())).thenReturn(readOnlyAdmin());

        MockSlingHttpServletResponse response = invoke("DELETE", "alice",
                Map.of("id", "commerce-failures"), null, true);

        assertEquals(403, response.getStatus());
        assertEquals("READ_ONLY", errorCode(response));
        verify(store, never()).delete(any());
        verify(console, never()).audit(any());
    }

    @Test
    void aSaveThatCannotBeAuditedIsRefusedBeforeTheStoreIsTouched() throws Exception {
        when(console.audit(any())).thenReturn(false);

        MockSlingHttpServletResponse response = invoke("POST", "alice", Map.of(),
                saveBody("commerce-failures", "Commerce failures", "{}"), true);

        assertEquals(503, response.getStatus());
        assertEquals("AUDIT_UNAVAILABLE", errorCode(response));
        verify(store, never()).save(any(), any(), any(), any());
    }

    @Test
    void anAdminSavesAViewAndEveryStepIsAudited() throws Exception {
        when(store.save(any(), any(), any(), any())).thenReturn(new SharedViewStore.View(
                "commerce-failures", "Commerce failures", "{\"q\":\"orders\"}", "alice", 7L));

        MockSlingHttpServletResponse response = invoke("POST", "alice", Map.of(),
                saveBody("commerce-failures", "Commerce failures", "{\"q\":\"orders\"}"), true);

        assertEquals(200, response.getStatus());
        assertEquals("commerce-failures", body(response).get("id"));
        assertEquals("alice", body(response).get("createdBy"));
        verify(store).save("commerce-failures", "Commerce failures", "{\"q\":\"orders\"}",
                "alice");

        List<AuditEvent> events = audits();
        assertEquals(2, events.size(), "INTENT before the act, OK after it");
        assertEquals("VIEW_SAVE", events.get(0).action());
        assertEquals("INTENT", events.get(0).outcome());
        assertEquals("VIEW_SAVE", events.get(1).action());
        assertEquals("OK", events.get(1).outcome());
        assertEquals("commerce-failures", events.get(1).metadata().get("viewId"));
    }

    @Test
    void aSaveStoreFailureClosesItsIntentRow() throws Exception {
        when(store.save(any(), any(), any(), any()))
                .thenThrow(new IllegalStateException("store down"));

        MockSlingHttpServletResponse response = invoke("POST", "alice", Map.of(),
                saveBody("commerce-failures", "Commerce failures", "{}"), true);

        assertEquals(503, response.getStatus());
        assertEquals("VIEW_STORE_UNAVAILABLE", errorCode(response));
        List<AuditEvent> events = audits();
        assertEquals(List.of("INTENT", "ERROR"), events.stream().map(AuditEvent::outcome).toList());
        assertEquals("VIEW_STORE_UNAVAILABLE", events.get(1).metadata().get("errorCode"));
    }

    @Test
    void aDeleteStoreFailureClosesItsIntentRow() throws Exception {
        when(store.owner("commerce-failures")).thenReturn("alice");
        when(store.delete("commerce-failures"))
                .thenThrow(new IllegalStateException("store down"));

        MockSlingHttpServletResponse response = invoke("DELETE", "alice",
                Map.of("id", "commerce-failures"), null, true);

        assertEquals(503, response.getStatus());
        assertEquals("VIEW_STORE_UNAVAILABLE", errorCode(response));
        List<AuditEvent> events = audits();
        assertEquals(List.of("INTENT", "ERROR"), events.stream().map(AuditEvent::outcome).toList());
        assertEquals("VIEW_DELETE", events.get(1).action());
    }

    @Test
    void aFilterPayloadPastTheCapIsRefusedBeforeTheStoreIsTouched() throws Exception {
        MockSlingHttpServletResponse response = invoke("POST", "alice", Map.of(),
                saveBody("commerce-failures", "Commerce failures",
                        "x".repeat(SharedViewStore.MAX_FILTERS_LENGTH + 1)), true);

        assertEquals(400, response.getStatus());
        assertEquals("VIEW_TOO_LARGE", errorCode(response));
        verify(store, never()).save(any(), any(), any(), any());
        verify(console, never()).audit(any());
    }

    @Test
    void aPayloadWithoutTheRequiredFieldsIs400() throws Exception {
        MockSlingHttpServletResponse response = invoke("POST", "alice", Map.of(),
                "{\"name\":\"Commerce failures\"}", true);

        assertEquals(400, response.getStatus());
        assertEquals("BAD_REQUEST", errorCode(response));
        verify(store, never()).save(any(), any(), any(), any());
    }

    @Test
    void anOperatorCannotSaveOverTheirOwnStoredView() throws Exception {
        when(console.capabilities(any())).thenReturn(operator());
        when(store.owner("commerce-failures")).thenReturn("alice");

        MockSlingHttpServletResponse response = invoke("POST", "alice", Map.of(),
                saveBody("commerce-failures", "Commerce failures", "{}"), true);

        assertEquals(403, response.getStatus());
        assertEquals("ROLE_TOO_LOW", errorCode(response));
        verify(store, never()).save(any(), any(), any(), any());
        verify(console, never()).audit(any());
    }

    @Test
    void anOperatorCannotOverwriteAnotherOperatorsView() throws Exception {
        when(console.capabilities(any())).thenReturn(operator());
        when(store.owner("commerce-failures")).thenReturn("alice");

        MockSlingHttpServletResponse response = invoke("POST", "bob", Map.of(),
                saveBody("commerce-failures", "Commerce failures", "{}"), true);

        assertEquals(403, response.getStatus());
        assertEquals("ROLE_TOO_LOW", errorCode(response));
        verify(store, never()).save(any(), any(), any(), any());
    }

    @Test
    void anAdministratorMayReplaceAnotherOperatorsView() throws Exception {
        when(console.capabilities(any())).thenReturn(admin());
        when(store.owner("commerce-failures")).thenReturn("alice");
        when(store.save(any(), any(), any(), any())).thenReturn(new SharedViewStore.View(
                "commerce-failures", "Commerce failures", "{}", "alice", 7L));

        MockSlingHttpServletResponse response = invoke("POST", "root", Map.of(),
                saveBody("commerce-failures", "Commerce failures", "{}"), true);

        assertEquals(200, response.getStatus());
        // Ownership is preserved by the store, so the record still names the operator who made it.
        assertEquals("alice", body(response).get("createdBy"));
    }

    @Test
    void aRejectedIdMapsToItsStableCode() throws Exception {
        when(store.save(any(), any(), any(), any()))
                .thenThrow(new IllegalArgumentException("VIEW_ID_INVALID"));

        MockSlingHttpServletResponse response = invoke("POST", "alice", Map.of(),
                saveBody("Not An Id", "Commerce failures", "{}"), true);

        assertEquals(400, response.getStatus());
        assertEquals("VIEW_ID_INVALID", errorCode(response));
    }

    @Test
    void anInvalidFilterPayloadMapsToViewFiltersInvalid() throws Exception {
        when(store.save(any(), any(), any(), any()))
                .thenThrow(new IllegalArgumentException("VIEW_FILTERS_INVALID"));

        MockSlingHttpServletResponse response = invoke("POST", "alice", Map.of(),
                saveBody("commerce-failures", "Commerce failures", "not-json"), true);

        assertEquals(400, response.getStatus());
        assertEquals("VIEW_FILTERS_INVALID", errorCode(response));
        assertTrue(body(response).get("error").toString().contains("filters"),
                body(response).toString());
        assertFalse(audits().stream().anyMatch(event ->
                "VIEW_SAVE".equals(event.action()) && "OK".equals(event.outcome())));
    }

    @Test
    void aDuplicateSharedViewNameMapsToA409Conflict() throws Exception {
        when(store.save(any(), any(), any(), any()))
                .thenThrow(new IllegalArgumentException("VIEW_NAME_CONFLICT"));

        MockSlingHttpServletResponse response = invoke("POST", "alice", Map.of(),
                saveBody("commerce-failures-2", "Commerce failures", "{}"), true);

        assertEquals(409, response.getStatus());
        assertEquals("VIEW_NAME_CONFLICT", errorCode(response));
        assertFalse(audits().stream().anyMatch(event ->
                "VIEW_SAVE".equals(event.action()) && "OK".equals(event.outcome())));
    }

    @Test
    void aStoreThatCannotWriteAnswers503RatherThanPretending() throws Exception {
        when(store.save(any(), any(), any(), any()))
                .thenThrow(new IllegalStateException("no resolver"));

        MockSlingHttpServletResponse response = invoke("POST", "alice", Map.of(),
                saveBody("commerce-failures", "Commerce failures", "{}"), true);

        assertEquals(503, response.getStatus());
        assertEquals("VIEW_STORE_UNAVAILABLE", errorCode(response));
    }

    @Test
    void aSaveWithoutACsrfTokenIs403BeforeTheStoreIsCalled() throws Exception {
        MockSlingHttpServletResponse response = invoke("POST", "alice", Map.of(),
                saveBody("commerce-failures", "Commerce failures", "{}"), false);

        assertEquals(403, response.getStatus());
        verify(store, never()).save(any(), any(), any(), any());
    }

    @Test
    void aPublishTierRefusesTheSaveWithItsOwnCode() throws Exception {
        doThrow(new ApiException(403, "TIER_READ_ONLY", "This instance is read-only."))
                .when(console).requireWriteTier();

        MockSlingHttpServletResponse response = invoke("POST", "alice", Map.of(),
                saveBody("commerce-failures", "Commerce failures", "{}"), true);

        assertEquals(403, response.getStatus());
        assertEquals("TIER_READ_ONLY", errorCode(response));
        verify(store, never()).save(any(), any(), any(), any());
    }

    // --- delete ---------------------------------------------------------------------------------

    @Test
    void aDeleteWhoseOwnerReadFailsAnswers503InsteadOfBypassingTheCheck() throws Exception {
        when(store.owner("commerce-failures")).thenThrow(new IllegalStateException("repo down"));

        MockSlingHttpServletResponse response = invoke("DELETE", "bob",
                Map.of("id", "commerce-failures"), null, true);

        assertEquals(503, response.getStatus());
        assertEquals("VIEW_STORE_UNAVAILABLE", errorCode(response));
        verify(store, never()).delete(any());
    }

    @Test
    void aDeleteWhoseOwnerReadRejectsTheIdAnswers400() throws Exception {
        when(store.owner("bad-id")).thenThrow(new IllegalArgumentException("VIEW_ID_INVALID"));

        MockSlingHttpServletResponse response = invoke("DELETE", "bob",
                Map.of("id", "bad-id"), null, true);

        assertEquals(400, response.getStatus());
        assertEquals("VIEW_ID_INVALID", errorCode(response));
        verify(store, never()).delete(any());
    }

    @Test
    void anOperatorCannotDeleteAnotherOperatorsView() throws Exception {
        when(console.capabilities(any())).thenReturn(operator());
        when(store.owner("commerce-failures")).thenReturn("alice");

        MockSlingHttpServletResponse response = invoke("DELETE", "bob",
                Map.of("id", "commerce-failures"), null, true);

        assertEquals(403, response.getStatus());
        assertEquals("ROLE_TOO_LOW", errorCode(response));
        verify(store, never()).delete(any());
        verify(console, never()).audit(any());
    }

    @Test
    void anOperatorCannotDeleteTheirOwnView() throws Exception {
        when(console.capabilities(any())).thenReturn(operator());
        when(store.owner("commerce-failures")).thenReturn("alice");

        MockSlingHttpServletResponse response = invoke("DELETE", "alice",
                Map.of("id", "commerce-failures"), null, true);

        assertEquals(403, response.getStatus());
        assertEquals("ROLE_TOO_LOW", errorCode(response));
        verify(store, never()).delete(any());
        verify(console, never()).audit(any());
    }

    @Test
    void anAdministratorDeletesAnyoneElsesViewAndItIsAudited() throws Exception {
        when(console.capabilities(any())).thenReturn(admin());
        when(store.owner("commerce-failures")).thenReturn("alice");
        when(store.delete("commerce-failures")).thenReturn(true);

        MockSlingHttpServletResponse response = invoke("DELETE", "root",
                Map.of("id", "commerce-failures"), null, true);

        assertEquals(200, response.getStatus());
        assertEquals(Boolean.TRUE, body(response).get("deleted"));
        verify(store).delete("commerce-failures");

        List<AuditEvent> events = audits();
        assertEquals(2, events.size());
        assertEquals("VIEW_DELETE", events.get(0).action());
        assertEquals("INTENT", events.get(0).outcome());
        assertEquals("VIEW_DELETE", events.get(1).action());
        assertEquals("OK", events.get(1).outcome());
        assertEquals("alice", events.get(1).metadata().get("viewOwner"));
    }

    @Test
    void aDeleteWithoutAnIdIs400() throws Exception {
        MockSlingHttpServletResponse response = invoke("DELETE", "alice", Map.of(), null, true);

        assertEquals(400, response.getStatus());
        assertEquals("VIEW_ID_REQUIRED", errorCode(response));
        verify(store, never()).delete(any());
    }

    @Test
    void aDeleteOfAnUnknownViewIs404() throws Exception {
        MockSlingHttpServletResponse response = invoke("DELETE", "alice",
                Map.of("id", "nobody"), null, true);

        assertEquals(404, response.getStatus());
        verify(store, never()).delete(any());
        verify(console, never()).audit(any());
    }

    @Test
    void theServletIsBoundToItsResourceTypeAndNotToAPath() {
        Resource resource = context.create().resource("/content/api/views-wiring",
                "sling:resourceType", ApiResources.VIEWS);

        Servlet resolved = ServletHarness.resolve(context, resource, "GET", "json");

        assertSame(servlet, resolved, "sling.servlet.resourceTypes must be the only binding");
        assertFalse(ApiResources.VIEWS.startsWith("/"), "a resource type, never a servlet path");
        assertEquals("aem-job-manager/components/api/views", ApiResources.VIEWS);
    }

    // --- harness --------------------------------------------------------------------------------

    private MockSlingHttpServletResponse invoke(String method, String user,
                                                Map<String, String> parameters, String body,
                                                boolean csrf) throws Exception {
        context.response().reset();
        ResourceResolver resolver = mock(ResourceResolver.class);
        when(resolver.getUserID()).thenReturn(user);
        Resource resource = context.create().resource("/content/api/views-" + (requestCount++),
                "sling:resourceType", ApiResources.VIEWS);
        MockSlingHttpServletRequest request = new MockSlingHttpServletRequest(resolver,
                context.bundleContext());
        request.setResource(resource);
        request.setMethod(method);
        request.setParameterMap(new LinkedHashMap<>(parameters));
        ((MockRequestPathInfo) request.getRequestPathInfo()).setExtension("json");
        if (body != null) {
            request.setContentType("application/json");
            request.setContent(body.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        if (csrf) {
            request.setHeader("CSRF-Token", "token");
        }
        // The wiring itself is part of the contract: Sling resolves this servlet from the resource
        // type, method and extension, not from a path.
        Servlet resolved = ServletHarness.resolve(context, resource, method, "json");
        assertSame(servlet, resolved, "the views servlet must be bound to its resource type");
        servlet.service(request, context.response());
        return context.response();
    }

    private List<AuditEvent> audits() {
        ArgumentCaptor<AuditEvent> captor = ArgumentCaptor.captor();
        verify(console, org.mockito.Mockito.atLeastOnce()).audit(captor.capture());
        return captor.getAllValues();
    }

    private static String saveBody(String id, String name, String filters) throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("id", id);
        payload.put("name", name);
        payload.put("filters", filters);
        return Json.MAPPER.writeValueAsString(payload);
    }

    private static Map<String, Object> body(MockSlingHttpServletResponse response) throws Exception {
        return Json.MAPPER.readValue(response.getOutputAsString(), new TypeReference<>() { });
    }

    private static String errorCode(MockSlingHttpServletResponse response) throws Exception {
        @SuppressWarnings("unchecked")
        Map<String, Object> error = (Map<String, Object>) body(response).get("error");
        return error == null ? null : String.valueOf(error.get("code"));
    }

    private static JobDtos.Capabilities operator() {
        return new JobDtos.Capabilities("operator", true, true, true, false, true, false,
                false, true, null);
    }

    private static JobDtos.Capabilities readOnlyAdmin() {
        return new JobDtos.Capabilities("admin", true, true, true, true, true, true, true,
                false, null);
    }

    private static JobDtos.Capabilities viewer() {
        return new JobDtos.Capabilities("viewer", true, false, false, false, false, false,
                false, false, null);
    }

    private static JobDtos.Capabilities admin() {
        return new JobDtos.Capabilities("admin", true, true, true, true, true, true, false,
                true, null);
    }
}

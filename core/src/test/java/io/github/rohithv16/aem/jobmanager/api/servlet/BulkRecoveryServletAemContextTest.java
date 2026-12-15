package io.github.rohithv16.aem.jobmanager.api.servlet;

import io.github.rohithv16.aem.jobmanager.api.ApiResources;
import io.github.rohithv16.aem.jobmanager.api.service.ConsoleContext;
import io.github.rohithv16.aem.jobmanager.api.support.ApiServlet;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.service.BulkRecoveryService;
import io.github.rohithv16.aem.jobmanager.service.EnvironmentIdentity;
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
import org.mockito.AdditionalAnswers;

import java.lang.reflect.Field;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * T10.7: {@code …/api/bulk} answers only for the roles that may act, and refuses the two mistakes a
 * polling client makes - no id, and an id that does not exist.
 */
@ExtendWith(AemContextExtension.class)
class BulkRecoveryServletAemContextTest {

    private final AemContext context = new AemContext();

    private JobManagerSettings settings;
    private ConsoleContext console;
    private BulkRecoveryService bulk;
    private int requestCount;
    private boolean auditAccepted = true;

    @BeforeEach
    void setUp() {
        settings = mock(JobManagerSettings.class);
        when(settings.requireReason()).thenReturn(true);
        when(settings.minReasonLength()).thenReturn(3);
        when(settings.maxBulkActions()).thenReturn(25);
        when(settings.bulkRecoveryMaxJobs()).thenReturn(2000);

        console = mock(ConsoleContext.class);
        when(console.settings()).thenReturn(settings);
        when(console.capabilities(any())).thenReturn(admin());
        when(console.record(any())).thenAnswer(invocation -> auditAccepted);
        when(console.tierName()).thenReturn("author");
        when(console.environment()).thenReturn(EnvironmentIdentity.of("prod", "eu", "Production"));

        bulk = mock(BulkRecoveryService.class);
        when(bulk.start(any(), any(), anyString())).thenReturn(
                new JobDtos.BulkStatus("1765670400000-a1b2c3", "RETRY", "QUEUED", 412, 0, 0, 0, 0,
                        "admin", 1765670400000L, null, null));
        when(bulk.status("1765670400000-a1b2c3")).thenReturn(
                new JobDtos.BulkStatus("1765670400000-a1b2c3", "RETRY", "RUNNING", 412, 100, 99, 1,
                        0, "admin", 1765670400000L, null, null));
        when(bulk.cancel(anyString())).thenReturn(true);

        context.registerService(JobManagerSettings.class, settings);
        context.registerService(ConsoleContext.class, console);
        context.registerService(BulkRecoveryService.class, bulk);
    }

    // --- POST ------------------------------------------------------------------------------------

    @Test
    void anOperatorStartsABatchAndGets202WithTheQueuedStatus() throws Exception {
        when(console.capabilities(any())).thenReturn(operator());
        BulkRecoveryServlet servlet = inject();

        var response = invoke(servlet, "POST", Map.of(), body(30),
                Map.of("CSRF-Token", "token"));

        assertEquals(202, response.getStatus());
        Map<String, Object> payload = body(response);
        assertEquals("QUEUED", payload.get("status"));
        assertEquals(412, payload.get("total"));
        verify(bulk).start(any(), eq(operator()), eq("admin"));
    }

    @Test
    void aBatchIsGatedByThePermissionOfTheActionItAsksFor() throws Exception {
        // stop allowed, retry not: the endpoint must answer for RETRY, not for the console's
        // strongest or weakest switch.
        JobDtos.Capabilities stopOnly = new JobDtos.Capabilities("operator", true, true, false,
                false, true, false, false, false, true);
        when(console.capabilities(any())).thenReturn(stopOnly);
        BulkRecoveryServlet servlet = inject();

        var refused = invoke(servlet, "POST", Map.of(), body(3), Map.of("CSRF-Token", "token"));
        assertEquals(403, refused.getStatus());
        verify(bulk, never()).start(any(), any(), anyString());

        var accepted = invoke(servlet, "POST", Map.of(),
                "{\"action\":\"STOP\",\"jobIds\":[\"job-0\"],\"reason\":\"vendor recovered\"}",
                Map.of("CSRF-Token", "token"));
        assertEquals(202, accepted.getStatus());
    }

    @Test
    void aScheduleActionIs400BulkActionUnsupportedNot403() throws Exception {
        when(console.capabilities(any())).thenReturn(operator());
        BulkRecoveryServlet servlet = inject();

        var response = invoke(servlet, "POST", Map.of(),
                "{\"action\":\"SCHEDULE\",\"jobIds\":[\"job-1\"],\"reason\":\"later\"}",
                Map.of("CSRF-Token", "token"));

        assertEquals(400, response.getStatus(),
                "SCHEDULE is a valid action but not a batchable one: 400, not a role refusal");
        assertEquals(BulkRecoveryService.ACTION_UNSUPPORTED, errorCode(response));
        verify(bulk, never()).start(any(), any(), anyString());
    }

    @Test
    void bulkAuditMetadataUsesIdempotencyKeyNotTheServerRequestId() throws Exception {
        when(console.capabilities(any())).thenReturn(operator());
        BulkRecoveryServlet servlet = inject();

        var response = invoke(servlet, "POST", Map.of(), body(2),
                Map.of("CSRF-Token", "token", "X-AJM-Request-Id", "corr-9"));

        assertEquals(202, response.getStatus());
        org.mockito.ArgumentCaptor<io.github.rohithv16.aem.jobmanager.audit.AuditEvent> events =
                org.mockito.ArgumentCaptor.forClass(
                        io.github.rohithv16.aem.jobmanager.audit.AuditEvent.class);
        verify(console, org.mockito.Mockito.atLeastOnce()).record(events.capture());
        io.github.rohithv16.aem.jobmanager.audit.AuditEvent started = events.getAllValues().stream()
                .filter(event -> "OK".equals(event.outcome())).findFirst().orElseThrow();
        assertEquals("recover-1", started.metadata().get("idempotencyKey"));
        assertEquals("corr-9", started.metadata().get("requestId"),
                "the client key must not clobber the server correlation id");
    }

    @Test
    void aViewerCannotStartABatch() throws Exception {
        when(console.capabilities(any())).thenReturn(viewer());
        BulkRecoveryServlet servlet = inject();

        var response = invoke(servlet, "POST", Map.of(), body(30), Map.of("CSRF-Token", "token"));

        assertEquals(403, response.getStatus());
        verify(bulk, never()).start(any(), any(), anyString());
    }

    @Test
    void aBatchOverTheCapIsABadRequestWithTheStableCode() throws Exception {
        when(console.capabilities(any())).thenReturn(operator());
        when(bulk.start(any(), any(), anyString()))
                .thenThrow(new IllegalArgumentException(BulkRecoveryService.TOO_LARGE));
        BulkRecoveryServlet servlet = inject();

        var response = invoke(servlet, "POST", Map.of(), body(2001), Map.of("CSRF-Token", "token"));

        assertEquals(400, response.getStatus());
        assertEquals(BulkRecoveryService.TOO_LARGE, errorCode(response));
    }

    @Test
    void aBatchThatCannotBeAuditedIsNotStarted() throws Exception {
        auditAccepted = false;
        when(console.capabilities(any())).thenReturn(operator());
        BulkRecoveryServlet servlet = inject();

        var response = invoke(servlet, "POST", Map.of(), body(30), Map.of("CSRF-Token", "token"));

        assertEquals(503, response.getStatus());
        assertEquals("AUDIT_UNAVAILABLE", errorCode(response));
        verify(bulk, never()).start(any(), any(), anyString());
    }

    @Test
    void aBatchWithoutAReasonIsRefusedWhenTheConsoleRequiresOne() throws Exception {
        when(console.capabilities(any())).thenReturn(operator());
        BulkRecoveryServlet servlet = inject();

        var response = invoke(servlet, "POST", Map.of(), "{\"action\":\"RETRY\",\"jobIds\":[\"job-1\"]}",
                Map.of("CSRF-Token", "token"));

        assertEquals(400, response.getStatus());
        verify(bulk, never()).start(any(), any(), anyString());
    }

    @Test
    void aPostWithoutACsrfTokenIsForbidden() throws Exception {
        when(console.capabilities(any())).thenReturn(operator());
        BulkRecoveryServlet servlet = inject();

        var response = invoke(servlet, "POST", Map.of(), body(2), Map.of());

        assertEquals(403, response.getStatus());
        verify(bulk, never()).start(any(), any(), anyString());
    }

    @Test
    void aReadOnlyOperatorCannotStartABatch() throws Exception {
        when(console.capabilities(any())).thenReturn(readOnlyOperator());
        BulkRecoveryServlet servlet = inject();

        var response = invoke(servlet, "POST", Map.of(), body(3), Map.of("CSRF-Token", "token"));

        assertEquals(403, response.getStatus());
        assertEquals(io.github.rohithv16.aem.jobmanager.api.support.JobActionPolicy.READ_ONLY,
                errorCode(response));
        verify(console, never()).record(any());
        verify(bulk, never()).start(any(), any(), anyString());
    }

    @Test
    void anEmptyRequestIsValidatedBeforeAnyIntentAudit() throws Exception {
        when(console.capabilities(any())).thenReturn(operator());
        BulkRecoveryServlet servlet = inject();

        var response = invoke(servlet, "POST", Map.of(),
                "{\"action\":\"RETRY\",\"jobIds\":[],\"reason\":\"vendor recovered\"}",
                Map.of("CSRF-Token", "token"));

        assertEquals(400, response.getStatus());
        assertEquals(BulkRecoveryService.IDS_REQUIRED, errorCode(response));
        verify(console, never()).record(any());
        verify(bulk, never()).start(any(), any(), anyString());
    }

    @Test
    void anOversizedRequestIsValidatedBeforeAnyIntentAudit() throws Exception {
        when(settings.bulkRecoveryMaxJobs()).thenReturn(2);
        when(console.capabilities(any())).thenReturn(operator());
        BulkRecoveryServlet servlet = inject();

        var response = invoke(servlet, "POST", Map.of(), body(3), Map.of("CSRF-Token", "token"));

        assertEquals(400, response.getStatus());
        assertEquals(BulkRecoveryService.TOO_LARGE, errorCode(response));
        verify(console, never()).record(any());
        verify(bulk, never()).start(any(), any(), anyString());
    }

    @Test
    void aFailedStartIs503Not202() throws Exception {
        when(console.capabilities(any())).thenReturn(operator());
        when(bulk.start(any(), any(), anyString())).thenReturn(
                new JobDtos.BulkStatus("1765670400000-a1b2c3", "RETRY", "FAILED", 3, 0, 0, 0, 0,
                        "admin", 1765670400000L, 1765670400001L, "The batch could not be scheduled."));
        BulkRecoveryServlet servlet = inject();

        var response = invoke(servlet, "POST", Map.of(), body(3), Map.of("CSRF-Token", "token"));

        assertEquals(503, response.getStatus());
        verify(bulk).start(any(), any(), anyString());
    }

    @Test
    void aStoreUnavailableStartIs503() throws Exception {
        when(console.capabilities(any())).thenReturn(operator());
        when(bulk.start(any(), any(), anyString()))
                .thenThrow(new IllegalStateException(BulkRecoveryService.STORE_UNAVAILABLE));
        BulkRecoveryServlet servlet = inject();

        var response = invoke(servlet, "POST", Map.of(), body(3), Map.of("CSRF-Token", "token"));

        assertEquals(503, response.getStatus());
    }

    // --- GET -------------------------------------------------------------------------------------

    @Test
    void aStatusReadReturnsTheLiveProgress() throws Exception {
        BulkRecoveryServlet servlet = inject();

        var response = invoke(servlet, "GET",
                Map.of("id", "1765670400000-a1b2c3"), null, null);

        assertEquals(200, response.getStatus());
        Map<String, Object> payload = body(response);
        assertEquals("RUNNING", payload.get("status"));
        assertEquals(100, payload.get("processed"));
    }

    @Test
    void aStatusReadOnAnUnavailableStoreIs503Not404() throws Exception {
        when(bulk.status("1765670400000-a1b2c3"))
                .thenThrow(new IllegalStateException(BulkRecoveryService.STORE_UNAVAILABLE));
        BulkRecoveryServlet servlet = inject();

        var response = invoke(servlet, "GET",
                Map.of("id", "1765670400000-a1b2c3"), null, null);

        assertEquals(503, response.getStatus());
    }

    @Test
    void aStatusReadWithoutAnIdIsABadRequestWithItsOwnCode() throws Exception {
        BulkRecoveryServlet servlet = inject();

        var response = invoke(servlet, "GET", Map.of(), null, null);

        assertEquals(400, response.getStatus());
        assertEquals(BulkRecoveryServlet.ID_REQUIRED, errorCode(response));
    }

    @Test
    void anUnknownBatchIsA404() throws Exception {
        BulkRecoveryServlet servlet = inject();

        var response = invoke(servlet, "GET", Map.of("id", "nope"), null, null);

        assertEquals(404, response.getStatus());
    }

    // --- DELETE ----------------------------------------------------------------------------------

    @Test
    void theCreatorCancelsTheirOwnBatch() throws Exception {
        BulkRecoveryServlet servlet = inject();

        var response = invoke(servlet, "DELETE", Map.of("id", "1765670400000-a1b2c3"), null,
                Map.of("CSRF-Token", "token"));

        assertEquals(200, response.getStatus());
        assertEquals(Boolean.TRUE, body(response).get("changed"));
        verify(bulk).cancel("1765670400000-a1b2c3");
    }

    @Test
    void anotherOperatorCannotCancelSomebodyElsesBatch() throws Exception {
        when(console.capabilities(any())).thenReturn(operator());
        when(bulk.status("1765670400000-a1b2c3")).thenReturn(
                new JobDtos.BulkStatus("1765670400000-a1b2c3", "RETRY", "RUNNING", 412, 100, 99, 1,
                        0, "bob", 1765670400000L, null, null));
        BulkRecoveryServlet servlet = inject();

        var response = invoke(servlet, "DELETE", Map.of("id", "1765670400000-a1b2c3"), null,
                Map.of("CSRF-Token", "token"));

        assertEquals(403, response.getStatus());
        verify(bulk, never()).cancel(anyString());
    }

    @Test
    void aCancelRefusesToRunWhenTheIntentCannotBeAudited() throws Exception {
        when(console.record(any())).thenReturn(false);
        BulkRecoveryServlet servlet = inject();

        var response = invoke(servlet, "DELETE", Map.of("id", "1765670400000-a1b2c3"), null,
                Map.of("CSRF-Token", "token"));

        assertEquals(503, response.getStatus());
        assertEquals("AUDIT_UNAVAILABLE", errorCode(response));
        verify(bulk, never()).cancel(anyString());
    }

    @Test
    void anAdministratorMayCancelAnybodyElsesBatch() throws Exception {
        when(bulk.status("1765670400000-a1b2c3")).thenReturn(
                new JobDtos.BulkStatus("1765670400000-a1b2c3", "RETRY", "RUNNING", 412, 100, 99, 1,
                        0, "bob", 1765670400000L, null, null));
        BulkRecoveryServlet servlet = inject();

        var response = invoke(servlet, "DELETE", Map.of("id", "1765670400000-a1b2c3"), null,
                Map.of("CSRF-Token", "token"));

        assertEquals(200, response.getStatus());
        verify(bulk).cancel("1765670400000-a1b2c3");
    }

    @Test
    void aCancelIsRefusedInReadOnlyModeBeforeAnythingIsRecordedOrCancelled() throws Exception {
        when(console.capabilities(any())).thenReturn(readOnlyOperator());
        BulkRecoveryServlet servlet = inject();

        var response = invoke(servlet, "DELETE", Map.of("id", "1765670400000-a1b2c3"), null,
                Map.of("CSRF-Token", "token"));

        assertEquals(403, response.getStatus());
        assertEquals(io.github.rohithv16.aem.jobmanager.api.support.JobActionPolicy.READ_ONLY,
                errorCode(response));
        verify(bulk, never()).cancel(anyString());
        verify(console, never()).record(any());
    }

    @Test
    void cancellingOnAnUnavailableStoreIs503Not404() throws Exception {
        when(bulk.status("1765670400000-a1b2c3"))
                .thenThrow(new IllegalStateException(BulkRecoveryService.STORE_UNAVAILABLE));
        BulkRecoveryServlet servlet = inject();

        var response = invoke(servlet, "DELETE",
                Map.of("id", "1765670400000-a1b2c3"), null,
                Map.of("CSRF-Token", "token"));

        assertEquals(503, response.getStatus());
        verify(bulk, never()).cancel(anyString());
    }

    @Test
    void cancellingAnUnknownBatchIsA404() throws Exception {
        BulkRecoveryServlet servlet = inject();

        var response = invoke(servlet, "DELETE", Map.of("id", "nope"), null,
                Map.of("CSRF-Token", "token"));

        assertEquals(404, response.getStatus());
        verify(bulk, never()).cancel(anyString());
    }

    // --- harness ---------------------------------------------------------------------------------

    private static String body(int count) {
        StringBuilder ids = new StringBuilder();
        for (int index = 0; index < count && index < 3; index++) {
            ids.append(index == 0 ? "" : ",").append("\"job-").append(index).append('"');
        }
        return "{\"action\":\"RETRY\",\"jobIds\":[" + ids
                + "],\"reason\":\"vendor recovered\",\"requestId\":\"recover-1\"}";
    }

    private MockSlingHttpServletResponse invoke(ApiServlet servlet, String method,
                                                Map<String, String> parameters, String body,
                                                Map<String, String> headers) throws Exception {
        context.response().reset();
        Resource resource = context.create().resource("/content/api/test-" + (requestCount++),
                "sling:resourceType", ApiResources.BULK);
        MockSlingHttpServletRequest request = new MockSlingHttpServletRequest(
                serviceResolver(), context.bundleContext());
        request.setResource(resource);
        request.setMethod(method);
        request.setParameterMap(new java.util.HashMap<>(parameters));
        ((MockRequestPathInfo) request.getRequestPathInfo()).setExtension("json");
        if (body != null) {
            request.setContentType("application/json");
            request.setContent(body.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        if (headers != null) {
            headers.forEach(request::setHeader);
        }
        servlet.service(request, context.response());
        return context.response();
    }

    private ResourceResolver serviceResolver() {
        ResourceResolver delegate = context.resourceResolver();
        ResourceResolver resolver = mock(ResourceResolver.class, AdditionalAnswers.delegatesTo(delegate));
        when(resolver.getUserID()).thenReturn("admin");
        return resolver;
    }

    private BulkRecoveryServlet inject() throws Exception {
        BulkRecoveryServlet servlet = new BulkRecoveryServlet();
        set(servlet, "bulk", bulk);
        set(servlet, "context", console);
        return servlet;
    }

    private static void set(Object target, String field, Object value) throws Exception {
        Field declared = target.getClass().getDeclaredField(field);
        declared.setAccessible(true);
        declared.set(target, value);
    }

    private static Map<String, Object> body(MockSlingHttpServletResponse response) throws Exception {
        return Json.MAPPER.readValue(response.getOutputAsString(),
                new com.fasterxml.jackson.core.type.TypeReference<>() { });
    }

    private static String errorCode(MockSlingHttpServletResponse response) throws Exception {
        @SuppressWarnings("unchecked")
        Map<String, Object> error = (Map<String, Object>) body(response).get("error");
        return error == null ? null : String.valueOf(error.get("code"));
    }

    private static JobDtos.Capabilities admin() {
        return new JobDtos.Capabilities("admin", true, true, true, true, true, true, true, false, true);
    }

    private static JobDtos.Capabilities operator() {
        return new JobDtos.Capabilities("operator", true, true, true, false, true, false, false,
                false, true);
    }

    private static JobDtos.Capabilities readOnlyOperator() {
        return new JobDtos.Capabilities("operator", true, true, true, false, true, false, false,
                true, false);
    }

    private static JobDtos.Capabilities viewer() {
        return new JobDtos.Capabilities("viewer", true, false, false, false, false, false, false,
                false, false);
    }
}

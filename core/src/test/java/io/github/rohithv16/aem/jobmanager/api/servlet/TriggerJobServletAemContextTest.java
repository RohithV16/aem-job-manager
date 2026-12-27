package io.github.rohithv16.aem.jobmanager.api.servlet;

import com.fasterxml.jackson.core.type.TypeReference;
import io.github.rohithv16.aem.jobmanager.api.ApiResources;
import io.github.rohithv16.aem.jobmanager.api.service.ConsoleContext;
import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.api.support.ChatOpsRelay;
import io.github.rohithv16.aem.jobmanager.audit.AuditEvent;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.service.JobTriggerService;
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

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The trigger endpoint is a write: the console's tier, CSRF, role, writable, topic-scope and
 * reason gates must hold before the service creates anything, and audit/relay metadata may name
 * parameter keys but never their values.
 */
@ExtendWith(AemContextExtension.class)
class TriggerJobServletAemContextTest {

    private final AemContext context = new AemContext();

    private TriggerJobServlet servlet;
    private ConsoleContext console;
    private JobTriggerService triggerService;
    private ChatOpsRelay relay;
    private JobManagerSettings settings;
    private int requestCount;

    @BeforeEach
    void setUp() {
        settings = mock(JobManagerSettings.class);
        when(settings.requireReason()).thenReturn(true);
        when(settings.minReasonLength()).thenReturn(3);
        when(settings.environmentAuthorDomain()).thenReturn(null);

        triggerService = mock(JobTriggerService.class);
        relay = mock(ChatOpsRelay.class);
        console = mock(ConsoleContext.class);
        when(console.settings()).thenReturn(settings);
        when(console.capabilities(any())).thenReturn(admin());
        when(console.audit(any())).thenReturn(true);
        when(console.environment()).thenReturn(
                io.github.rohithv16.aem.jobmanager.service.EnvironmentIdentity.of("Production"));
        when(console.tierName()).thenReturn("author");

        context.registerService(ConsoleContext.class, console);
        context.registerService(JobTriggerService.class, triggerService);
        context.registerService(ChatOpsRelay.class, relay);
        servlet = context.registerInjectActivateService(new TriggerJobServlet());
    }

    // --- GET template ---------------------------------------------------------------------------

    @Test
    void aTemplateByJobIdReturnsTheDisplayEntries() throws Exception {
        when(triggerService.template(eq("job-1"), any())).thenReturn(new JobTriggerService.Template(
                "job-1", "com/acme/import", List.of(
                new JobTriggerService.TemplateEntry("path", "/content/demo", "string", false, false),
                new JobTriggerService.TemplateEntry("apiToken", "[REDACTED]", "string", true, false)),
                false));

        MockSlingHttpServletResponse response = invoke("GET", "viewer",
                Map.of("jobId", "job-1"), null, false);

        assertEquals(200, response.getStatus());
        assertEquals("job-1", body(response).get("jobId"));
        assertEquals("com/acme/import", body(response).get("topic"));
        Object entriesValue = body(response).get("entries");
        List<?> entries = assertInstanceOf(List.class, entriesValue);
        assertEquals(2, entries.size());
        Map<?, ?> firstEntry = assertInstanceOf(Map.class, entries.get(0));
        Map<?, ?> secondEntry = assertInstanceOf(Map.class, entries.get(1));
        assertEquals("path", firstEntry.get("key"));
        assertEquals("/content/demo", firstEntry.get("value"));
        assertEquals("string", firstEntry.get("valueType"));
        assertEquals(false, firstEntry.get("redacted"));
        assertEquals(true, secondEntry.get("redacted"));
    }

    @Test
    void aTemplateByTopicAsksTheServiceForTheLastSuccessfulJob() throws Exception {
        when(triggerService.templateByTopic(eq("com/acme/import"), any())).thenReturn(
                new JobTriggerService.Template("job-ok", "com/acme/import", List.of(), false));

        MockSlingHttpServletResponse response = invoke("GET", "viewer",
                Map.of("topic", "com/acme/import"), null, false);

        assertEquals(200, response.getStatus());
        assertEquals("job-ok", body(response).get("jobId"));
        verify(triggerService).templateByTopic(eq("com/acme/import"), any());
    }

    @Test
    void aTemplateRequestNeedsExactlyOneOfJobIdOrTopic() throws Exception {
        assertEquals(400, invoke("GET", "viewer", Map.of(), null, false).getStatus());
        assertEquals(400, invoke("GET", "viewer",
                Map.of("jobId", "job-1", "topic", "com/acme/import"), null, false).getStatus());
        verify(triggerService, never()).template(anyString(), any());
        verify(triggerService, never()).templateByTopic(anyString(), any());
    }

    @Test
    void aTemplateForAnUnknownJobIs404() throws Exception {
        when(triggerService.template(eq("missing"), any()))
                .thenThrow(new ApiException(404, "JOB_NOT_FOUND", "No job with that id exists."));

        MockSlingHttpServletResponse response = invoke("GET", "viewer",
                Map.of("jobId", "missing"), null, false);

        assertEquals(404, response.getStatus());
        assertEquals("JOB_NOT_FOUND", errorCode(response));
    }

    // --- POST gates -----------------------------------------------------------------------------

    @Test
    void aViewerCannotTriggerAJob() throws Exception {
        when(console.capabilities(any())).thenReturn(viewer());

        MockSlingHttpServletResponse response = invoke("POST", "viewer", Map.of(),
                triggerBody("com/acme/import", Map.of("path", "/x"), "incident"), true);

        assertEquals(403, response.getStatus());
        assertEquals("ROLE_TOO_LOW", errorCode(response));
        verify(triggerService, never()).trigger(any());
        verify(console, never()).audit(any());
    }

    @Test
    void aViewerIsRefusedBeforeTheirPayloadIsParsedOrValidated() throws Exception {
        when(console.capabilities(any())).thenReturn(viewer());

        MockSlingHttpServletResponse response = invoke("POST", "viewer", Map.of(), "{}", true);

        assertEquals(403, response.getStatus());
        assertEquals("ROLE_TOO_LOW", errorCode(response));
        verify(triggerService, never()).trigger(any());
        verify(console, never()).audit(any());
    }

    @Test
    void aReadOnlyAdminCannotTriggerAJob() throws Exception {
        when(console.capabilities(any())).thenReturn(readOnlyAdmin());

        MockSlingHttpServletResponse response = invoke("POST", "admin", Map.of(),
                triggerBody("com/acme/import", Map.of("path", "/x"), "incident"), true);

        assertEquals(403, response.getStatus());
        assertEquals("READ_ONLY", errorCode(response));
        verify(triggerService, never()).trigger(any());
    }

    @Test
    void aMissingOrShortReasonIs400BeforeTheServiceRuns() throws Exception {
        assertEquals(400, invoke("POST", "admin", Map.of(),
                triggerBody("com/acme/import", Map.of("path", "/x"), null), true).getStatus());
        assertEquals(400, invoke("POST", "admin", Map.of(),
                triggerBody("com/acme/import", Map.of("path", "/x"), "ab"), true).getStatus());
        verify(triggerService, never()).trigger(any());
        verify(console, never()).audit(any());
    }

    @Test
    void aScopedCallerCannotTriggerOutsideTheirTopicScope() throws Exception {
        when(console.capabilities(any())).thenReturn(new JobDtos.Capabilities("operator", true,
                true, true, false, true, false, false, true, List.of("com/other/")));

        MockSlingHttpServletResponse response = invoke("POST", "alice", Map.of(),
                triggerBody("com/acme/import", Map.of("path", "/x"), "incident"), true);

        assertEquals(403, response.getStatus());
        assertEquals("TOPIC_NOT_PERMITTED", errorCode(response));
        verify(triggerService, never()).trigger(any());
    }

    @Test
    void anAuditThatCannotBeWrittenRefusesTheTriggerWith503() throws Exception {
        when(console.audit(any())).thenReturn(false);

        MockSlingHttpServletResponse response = invoke("POST", "admin", Map.of(),
                triggerBody("com/acme/import", Map.of("path", "/x"), "incident"), true);

        assertEquals(503, response.getStatus());
        assertEquals("AUDIT_UNAVAILABLE", errorCode(response));
        verify(triggerService, never()).trigger(any());
    }

    // --- POST success + refusals ----------------------------------------------------------------

    @Test
    void aSuccessfulTriggerAuditsKeysNotValuesAndNotifiesTheRelay() throws Exception {
        when(triggerService.trigger(any())).thenReturn(
                new JobTriggerService.TriggerResult("new-job-1", "com/acme/import", false));

        MockSlingHttpServletResponse response = invoke("POST", "admin", Map.of(),
                triggerBody("com/acme/import", Map.of("path", "/content/secret-name-value"),
                        "incident-42"), true);

        assertEquals(200, response.getStatus());
        assertEquals("new-job-1", body(response).get("jobId"));
        assertEquals("com/acme/import", body(response).get("topic"));
        assertEquals(false, body(response).get("replayed"));

        ArgumentCaptor<AuditEvent> audits = ArgumentCaptor.forClass(AuditEvent.class);
        verify(console, times(2)).audit(audits.capture());
        List<AuditEvent> events = audits.getAllValues();
        assertEquals("JOB_TRIGGER", events.get(0).action());
        assertEquals("INTENT", events.get(0).outcome());
        assertEquals("JOB_TRIGGER", events.get(1).action());
        assertEquals("OK", events.get(1).outcome());
        assertEquals("path", events.get(1).metadata().get("paramKeys"));
        assertEquals("new-job-1", events.get(1).metadata().get("createdJobId"));
        assertFalse(events.get(1).metadata().containsValue("/content/secret-name-value"),
                "parameter values must never be written to the audit metadata");

        verifyNotification(response, "admin", "admin", "incident-42", "new-job-1");
    }

    @Test
    void theTriggerIdempotencyKeyIsCarriedInTheAuditMetadata() throws Exception {
        String requestId = "00000000-0000-4000-8000-000000000001";
        when(triggerService.trigger(any())).thenReturn(
                new JobTriggerService.TriggerResult("new-job-1", "com/acme/import", false));

        MockSlingHttpServletResponse response = invoke("POST", "admin", Map.of(),
                "{\"topic\":\"com/acme/import\",\"reason\":\"incident\",\"requestId\":\""
                        + requestId + "\"}", true);

        assertEquals(200, response.getStatus());
        ArgumentCaptor<AuditEvent> audits = ArgumentCaptor.forClass(AuditEvent.class);
        verify(console, times(2)).audit(audits.capture());
        assertEquals(requestId, audits.getAllValues().get(0).metadata().get("idempotencyKey"));
        assertEquals(requestId, audits.getAllValues().get(1).metadata().get("idempotencyKey"),
                "both the INTENT and outcome rows must name the idempotency key");
    }

    @Test
    void aServiceRefusalIsAuditedAsAnErrorAndReturnedVerbatim() throws Exception {
        when(triggerService.trigger(any()))
                .thenThrow(new ApiException(400, "UNKNOWN_TOPIC", "Topic is not in the catalog."));

        MockSlingHttpServletResponse response = invoke("POST", "admin", Map.of(),
                triggerBody("com/acme/unknown", Map.of("path", "/x"), "incident"), true);

        assertEquals(400, response.getStatus());
        assertEquals("UNKNOWN_TOPIC", errorCode(response));
        ArgumentCaptor<AuditEvent> audits = ArgumentCaptor.forClass(AuditEvent.class);
        verify(console, times(2)).audit(audits.capture());
        assertEquals("INTENT", audits.getAllValues().get(0).outcome());
        assertEquals("ERROR", audits.getAllValues().get(1).outcome());
        assertEquals("UNKNOWN_TOPIC", audits.getAllValues().get(1).metadata().get("errorCode"));
        verify(relay, never()).afterOperation(any());
    }

    @Test
    void aReplayedTriggerDoesNotNotifyTheRelayASecondTime() throws Exception {
        when(triggerService.trigger(any())).thenReturn(
                new JobTriggerService.TriggerResult("new-job-1", "com/acme/import", true));

        MockSlingHttpServletResponse response = invoke("POST", "admin", Map.of(),
                triggerBody("com/acme/import", Map.of("path", "/x"), "incident"), true);

        assertEquals(200, response.getStatus());
        assertEquals(true, body(response).get("replayed"));
        verify(relay, never()).afterOperation(any());
    }

    @Test
    void theServletIsBoundToItsResourceTypeAndNotToAPath() {
        Resource resource = context.create().resource("/content/api/trigger-wiring",
                "sling:resourceType", ApiResources.TRIGGER);

        javax.servlet.Servlet resolved = io.github.rohithv16.aem.jobmanager.api.ServletHarness
                .resolve(context, resource, "GET", "json");

        org.junit.jupiter.api.Assertions.assertSame(servlet, resolved,
                "sling.servlet.resourceTypes must be the only binding");
        assertEquals("aem-job-manager/components/api/trigger", ApiResources.TRIGGER);
    }

    // --- request parsing, role shape and unexpected failures -------------------------------------

    @Test
    void anUnexpectedReadFailureAnswers500() throws Exception {
        when(triggerService.template(anyString(), any()))
                .thenThrow(new IllegalStateException("boom"));

        MockSlingHttpServletResponse response = invoke("GET", "viewer",
                Map.of("jobId", "job-1"), null, false);

        assertEquals(500, response.getStatus());
        assertEquals("INTERNAL_ERROR", errorCode(response));
    }

    @Test
    void anUnexpectedServiceFailureOnPostAnswers500() throws Exception {
        when(triggerService.trigger(any())).thenThrow(new IllegalStateException("boom"));

        MockSlingHttpServletResponse response = invoke("POST", "admin", Map.of(),
                triggerBody("com/acme/import", Map.of("path", "/x"), "incident"), true);

        assertEquals(500, response.getStatus());
        assertEquals("INTERNAL_ERROR", errorCode(response));
        ArgumentCaptor<AuditEvent> audits = ArgumentCaptor.forClass(AuditEvent.class);
        verify(console, times(2)).audit(audits.capture());
        assertEquals("INTENT", audits.getAllValues().get(0).outcome());
        assertEquals("ERROR", audits.getAllValues().get(1).outcome());
        assertEquals("IllegalStateException",
                audits.getAllValues().get(1).metadata().get("errorCode"));
    }

    @Test
    void aTemplateIdIsCarriedIntoAuditMetaAndASuccessfulOperatorTriggerWorks() throws Exception {
        when(console.capabilities(any())).thenReturn(new JobDtos.Capabilities("operator", true,
                true, true, false, true, false, false, true, null));
        when(triggerService.trigger(any())).thenReturn(
                new JobTriggerService.TriggerResult("new-job-2", "com/acme/import", false));

        MockSlingHttpServletResponse response = invoke("POST", "alice", Map.of(),
                "{\"topic\":\"com/acme/import\",\"reason\":\"incident\",\"templateJobId\":\"tpl-9\","
                        + "\"params\":{\"path\":\"/x\"},\"removeKeys\":[\"old\"]}", true);

        assertEquals(200, response.getStatus());
        ArgumentCaptor<AuditEvent> audits = ArgumentCaptor.forClass(AuditEvent.class);
        verify(console, times(2)).audit(audits.capture());
        assertEquals("tpl-9", audits.getAllValues().get(0).metadata().get("templateJobId"));
        assertEquals("tpl-9", audits.getAllValues().get(1).metadata().get("templateJobId"));
        verifyNotification(response, "alice", "operator", "incident", "new-job-2");
    }

    private void verifyNotification(MockSlingHttpServletResponse response, String user,
                                    String role, String reason, String jobId) {
        String topic = "com/acme/import";
        String summary = "Triggered job " + jobId + " on topic " + topic + ".";
        verify(relay).afterOperation(new ChatOpsRelay.OperationParameters(
                "JOB_TRIGGER", user, role, reason, summary,
                List.of(new ChatOpsRelay.Item(jobId, topic, "CREATED", summary)),
                null, response.getHeader("X-AJM-Request-Id")));
    }

    @Test
    void aTriggerStillSucceedsWhenTheOptionalRelayIsAbsent() throws Exception {
        java.lang.reflect.Field relayField = TriggerJobServlet.class.getDeclaredField("relay");
        relayField.setAccessible(true);
        Object original = relayField.get(servlet);
        relayField.set(servlet, null);
        try {
            when(triggerService.trigger(any())).thenReturn(
                    new JobTriggerService.TriggerResult("new-job-3", "com/acme/import", false));
            MockSlingHttpServletResponse response = invoke("POST", "admin", Map.of(),
                    triggerBody("com/acme/import", Map.of(), "incident"), true);
            assertEquals(200, response.getStatus());
        } finally {
            relayField.set(servlet, original);
        }
    }

    @Test
    void absentParamsAndRemoveKeysAreEmptyAndWrongShapesAre400() throws Exception {
        when(triggerService.trigger(any())).thenReturn(
                new JobTriggerService.TriggerResult("new-job-4", "com/acme/import", false));
        MockSlingHttpServletResponse ok = invoke("POST", "admin", Map.of(),
                "{\"topic\":\"com/acme/import\",\"reason\":\"incident\"}", true);
        assertEquals(200, ok.getStatus());

        MockSlingHttpServletResponse badParams = invoke("POST", "admin", Map.of(),
                "{\"topic\":\"com/acme/import\",\"reason\":\"incident\",\"params\":[\"x\"]}", true);
        assertEquals(400, badParams.getStatus());
        assertEquals("BAD_REQUEST", errorCode(badParams));

        MockSlingHttpServletResponse badRemove = invoke("POST", "admin", Map.of(),
                "{\"topic\":\"com/acme/import\",\"reason\":\"incident\",\"removeKeys\":\"nope\"}", true);
        assertEquals(400, badRemove.getStatus());
        assertEquals("BAD_REQUEST", errorCode(badRemove));

        MockSlingHttpServletResponse nonStringRemove = invoke("POST", "admin", Map.of(),
                "{\"topic\":\"com/acme/import\",\"reason\":\"incident\",\"removeKeys\":[\"ok\",7]}", true);
        assertEquals(400, nonStringRemove.getStatus());
        assertEquals("BAD_REQUEST", errorCode(nonStringRemove));
        verify(triggerService, times(1)).trigger(any());
    }

    @Test
    void aBlankOrNonStringTopicIsTreatedAsMissing() throws Exception {
        MockSlingHttpServletResponse blank = invoke("POST", "admin", Map.of(),
                "{\"topic\":\"   \",\"reason\":\"incident\"}", true);
        assertEquals(400, blank.getStatus());
        MockSlingHttpServletResponse numeric = invoke("POST", "admin", Map.of(),
                "{\"topic\":5,\"reason\":\"incident\"}", true);
        assertEquals(400, numeric.getStatus());
        verify(triggerService, never()).trigger(any());
    }

    @Test
    void anUnknownOrNullRoleIsRefusedByTheRoleGate() throws Exception {
        when(console.capabilities(any())).thenReturn(new JobDtos.Capabilities("ghost", true,
                true, true, false, true, false, false, true, null));
        MockSlingHttpServletResponse unknown = invoke("POST", "ghost", Map.of(),
                triggerBody("com/acme/import", Map.of(), "incident"), true);
        assertEquals(403, unknown.getStatus());
        assertEquals("ROLE_TOO_LOW", errorCode(unknown));

        when(console.capabilities(any())).thenReturn(new JobDtos.Capabilities(null, true,
                true, true, false, true, false, false, true, null));
        MockSlingHttpServletResponse noRole = invoke("POST", "nobody", Map.of(),
                triggerBody("com/acme/import", Map.of(), "incident"), true);
        assertEquals(403, noRole.getStatus());
        assertEquals("ROLE_TOO_LOW", errorCode(noRole));
        verify(triggerService, never()).trigger(any());
    }

    // --- harness --------------------------------------------------------------------------------

    private MockSlingHttpServletResponse invoke(String method, String user,
                                                Map<String, String> parameters, String body,
                                                boolean csrf) throws Exception {
        context.response().reset();
        ResourceResolver resolver = mock(ResourceResolver.class);
        when(resolver.getUserID()).thenReturn(user);
        Resource resource = context.create().resource("/content/api/trigger-" + (requestCount++),
                "sling:resourceType", ApiResources.TRIGGER);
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
        servlet.service(request, context.response());
        return context.response();
    }

    private static String triggerBody(String topic, Map<String, Object> params, String reason)
            throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("topic", topic);
        payload.put("params", params);
        if (reason != null) {
            payload.put("reason", reason);
        }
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

    private static JobDtos.Capabilities admin() {
        return new JobDtos.Capabilities("admin", true, true, true, true, true, true, false, true, null);
    }

    private static JobDtos.Capabilities readOnlyAdmin() {
        return new JobDtos.Capabilities("admin", true, true, true, true, true, true, true, false, null);
    }

    private static JobDtos.Capabilities viewer() {
        // Writable (read-only mode is off) so the refusal is the role, not the freeze.
        return new JobDtos.Capabilities("viewer", true, false, false, false, false, false, false, true, null);
    }
}

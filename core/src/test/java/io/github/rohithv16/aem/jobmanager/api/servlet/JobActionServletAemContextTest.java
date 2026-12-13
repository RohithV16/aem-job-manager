package io.github.rohithv16.aem.jobmanager.api.servlet;
import io.github.rohithv16.aem.jobmanager.api.ServletHarness;

import io.github.rohithv16.aem.jobmanager.api.ApiResources;

import io.github.rohithv16.aem.jobmanager.api.service.ConsoleContext;
import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.api.support.ChatOpsRelay;

import com.fasterxml.jackson.core.type.TypeReference;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.service.JobControlService;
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

import javax.servlet.Servlet;
import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The action endpoint is the only write path a console button reaches, so its answer envelope is
 * tested end to end: the servlet is mounted on its resource type through the OSGi registry, driven
 * through the real {@code service()} dispatch, and every status (200/202/207), refusal (400/403)
 * and failure (500) is asserted against a parsed body, not a string.
 */
@ExtendWith(AemContextExtension.class)
class JobActionServletAemContextTest {

    private final AemContext context = new AemContext();

    private JobActionServlet servlet;
    private JobControlService controlService;
    private ConsoleContext console;
    private ChatOpsRelay relay;
    private int requestCount;

    @BeforeEach
    void setUp() throws Exception {
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.defaultScope()).thenReturn("custom");
        when(settings.requireReason()).thenReturn(false);
        when(settings.minReasonLength()).thenReturn(3);

        controlService = mock(JobControlService.class);
        console = mock(ConsoleContext.class);
        when(console.settings()).thenReturn(settings);
        when(console.capabilities(any())).thenReturn(admin());

        relay = mock(ChatOpsRelay.class);

        // DS wiring, not hand-wiring: the servlet's own @Component descriptor supplies the
        // resource type it is bound to, and its references are resolved from the registry.
        context.registerService(ConsoleContext.class, console);
        context.registerService(JobControlService.class, controlService);
        context.registerService(ChatOpsRelay.class, relay);
        servlet = context.registerInjectActivateService(new JobActionServlet());
    }

    // --- the three answers ---------------------------------------------------------------------

    @Test
    void aDryRunAnswersThePlanAndNeverExecutes() throws Exception {
        when(controlService.plan(any(), any())).thenReturn(new JobDtos.ActionPlan("STOP", true,
                List.of(new JobDtos.ActionPlanItem("job-1", "STOP", true, "OK", "ACTIVE", "ACTIVE"),
                        new JobDtos.ActionPlanItem("job-2", "STOP", false, "STATE_NOT_STOPPABLE",
                                "QUEUED", "QUEUED")),
                1, 1));

        MockSlingHttpServletResponse response = invoke(
                "{\"action\":\"STOP\",\"jobIds\":[\"job-1\",\"job-2\"],\"dryRun\":true}", true);

        assertEquals(200, response.getStatus());
        Map<String, Object> body = body(response);
        assertEquals(Boolean.TRUE, body.get("dryRun"));
        assertEquals(2, ((List<?>) body.get("items")).size());
        assertEquals(1, body.get("allowed"));
        assertEquals(1, body.get("blocked"));
        @SuppressWarnings("unchecked")
        Map<String, Object> blockedItem = (Map<String, Object>) ((List<?>) body.get("items")).get(1);
        assertEquals("STATE_NOT_STOPPABLE", blockedItem.get("reason"));
        verify(controlService, never()).execute(any(), any(), any());
        verify(relay, never()).afterAction(any(), any(), any(), any(), any(), any());
    }

    @Test
    void anAppliedBatchAnswers200WithATallyAndPostsOneRelayCard() throws Exception {
        when(controlService.execute(any(), any(), any())).thenReturn(response(false,
                outcome("job-1", "STOPPED", false), outcome("job-2", "STOPPED", false)));

        MockSlingHttpServletResponse response = invoke(actionBody("STOP"), true);

        assertEquals(200, response.getStatus());
        Map<String, Object> body = body(response);
        assertEquals(2, ((List<?>) body.get("results")).size());
        @SuppressWarnings("unchecked")
        Map<String, Object> summary = (Map<String, Object>) body.get("summary");
        assertEquals(2, summary.get("applied"));
        assertEquals(Boolean.FALSE, body.get("replayed"));
        verify(relay).afterAction(eq("STOP"), eq("admin"), eq("admin"), any(),
                any(JobDtos.ActionResponse.class), any());
    }

    @Test
    void aStopThatIsStillPendingAnswers202SoTheClientKeepsPolling() throws Exception {
        when(controlService.execute(any(), any(), any())).thenReturn(response(false,
                outcome("job-1", "STOP_REQUESTED", true)));

        MockSlingHttpServletResponse response = invoke(actionBody("STOP"), true);

        assertEquals(202, response.getStatus());
        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) ((List<?>) body(response).get("results")).get(0);
        assertEquals(Boolean.TRUE, result.get("pending"));
    }

    @Test
    void aMixedBatchAnswers207WithPerItemResultsAndASummary() throws Exception {
        when(controlService.execute(any(), any(), any())).thenReturn(response(false,
                outcome("job-1", "STOPPED", false), outcome("job-2", "NOT_FOUND", false),
                outcome("job-3", "ERROR", false)));

        MockSlingHttpServletResponse response = invoke(actionBody("STOP"), true);

        assertEquals(207, response.getStatus());
        Map<String, Object> body = body(response);
        @SuppressWarnings("unchecked")
        Map<String, Object> summary = (Map<String, Object>) body.get("summary");
        assertEquals(1, summary.get("applied"));
        assertEquals(1, summary.get("skipped"));
        assertEquals(1, summary.get("failed"));
        assertTrue(String.valueOf(body.get("message")).contains("1 of 3"), String.valueOf(body.get("message")));
    }

    @Test
    void aReplayedBatchIs200ButIsNotPostedToTheRelayASecondTime() throws Exception {
        when(controlService.execute(any(), any(), any())).thenReturn(response(true,
                outcome("job-1", "STOPPED", false)));

        MockSlingHttpServletResponse response = invoke(actionBody("STOP"), true);

        assertEquals(200, response.getStatus());
        assertEquals(Boolean.TRUE, body(response).get("replayed"));
        verify(relay, never()).afterAction(any(), any(), any(), any(), any(), any());
    }

    @Test
    void anAppliedBatchStillAnswersWhenNoRelayIsBound() throws Exception {
        set("relay", null);
        when(controlService.execute(any(), any(), any())).thenReturn(response(false,
                outcome("job-1", "STOPPED", false)));

        MockSlingHttpServletResponse response = invoke(actionBody("STOP"), true);

        assertEquals(200, response.getStatus());
        assertEquals(1, ((List<?>) body(response).get("results")).size());
    }

    // --- refusals ------------------------------------------------------------------------------

    @Test
    void anInvalidJsonBodyIs400WithTheStableCodeAndTheServiceIsNeverCalled() throws Exception {
        MockSlingHttpServletResponse response = invoke("{\"action\":", true);

        assertEquals(400, response.getStatus());
        assertEquals("BAD_REQUEST", errorCode(response));
        verify(controlService, never()).execute(any(), any(), any());
        verify(controlService, never()).plan(any(), any());
    }

    @Test
    void aJsonNullBodyIs400BecauseThePayloadIsRequired() throws Exception {
        MockSlingHttpServletResponse response = invoke("null", true);

        assertEquals(400, response.getStatus());
        assertTrue(message(response).contains("required"), message(response));
    }

    @Test
    void aPostWithoutACsrfTokenIs403BeforeAnythingIsExecuted() throws Exception {
        MockSlingHttpServletResponse response = invoke(actionBody("STOP"), false);

        assertEquals(403, response.getStatus());
        assertEquals("FORBIDDEN", errorCode(response));
        verify(controlService, never()).execute(any(), any(), any());
    }

    @Test
    void aPublishTierRefusesTheActionWithItsOwnCode() throws Exception {
        doThrow(new ApiException(403, "TIER_READ_ONLY", "This instance is read-only."))
                .when(console).requireWriteTier();

        MockSlingHttpServletResponse response = invoke(actionBody("STOP"), true);

        assertEquals(403, response.getStatus());
        assertEquals("TIER_READ_ONLY", errorCode(response));
        verify(controlService, never()).execute(any(), any(), any());
    }

    @Test
    void anUnexpectedFailureIsA500WithAFixedSentence() throws Exception {
        when(controlService.execute(any(), any(), any()))
                .thenThrow(new IllegalStateException("jdbc:secret@db-host"));

        MockSlingHttpServletResponse response = invoke(actionBody("STOP"), true);

        assertEquals(500, response.getStatus());
        assertEquals("INTERNAL_ERROR", errorCode(response));
        assertFalse(message(response).contains("secret"), "an internal detail must not leak");
    }

    // --- the status rule -----------------------------------------------------------------------

    @Test
    void pendingWinsOverAMixedBatchAndAPlainBatchIs200() {
        JobDtos.ActionResponse pendingAndMixed = response(false,
                outcome("job-1", "STOPPED", false), outcome("job-2", "STOP_REQUESTED", true),
                outcome("job-3", "NOT_FOUND", false));
        assertEquals(202, JobActionServlet.status(pendingAndMixed),
                "L4: a client keying on 202 must not miss the keep-polling signal");

        assertEquals(207, JobActionServlet.status(response(false,
                outcome("job-1", "STOPPED", false), outcome("job-2", "NOT_FOUND", false))));
        assertEquals(200, JobActionServlet.status(response(false,
                outcome("job-1", "STOPPED", false))));
    }

    @Test
    void theStatusRuleFallsBackToSuccessAndSizeWhenNoSummaryIsCarried() {
        assertEquals(200, JobActionServlet.status(new JobDtos.ActionResponse(null, true, "ok")));
        assertEquals(200, JobActionServlet.status(new JobDtos.ActionResponse(null, false, "no")));
        assertEquals(200, JobActionServlet.status(new JobDtos.ActionResponse(
                List.of(outcome("job-1", "STOPPED", false), outcome("job-2", "STOPPED", false)),
                true, "ok")));
    }

    // --- harness -------------------------------------------------------------------------------

    private MockSlingHttpServletResponse invoke(String body, boolean csrf) throws Exception {
        context.response().reset();
        ResourceResolver resolver = mock(ResourceResolver.class);
        when(resolver.getUserID()).thenReturn("admin");
        Resource resource = context.create().resource("/content/api/action-" + (requestCount++),
                "sling:resourceType", ApiResources.ACTION);
        MockSlingHttpServletRequest request = new MockSlingHttpServletRequest(resolver,
                context.bundleContext());
        request.setResource(resource);
        request.setMethod("POST");
        request.setContentType("application/json");
        ((MockRequestPathInfo) request.getRequestPathInfo()).setExtension("json");
        if (body != null) {
            request.setContent(body.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        if (csrf) {
            request.setHeader("CSRF-Token", "token");
        }
        // The wiring itself is part of the contract: Sling resolves this servlet from the resource
        // type, not from a path.
        Servlet resolved = ServletHarness.resolve(context, resource, "POST", "json");
        assertSame(servlet, resolved, "the action servlet must be bound to its resource type");
        servlet.service(request, context.response());
        return context.response();
    }

    private static String actionBody(String action) {
        return "{\"action\":\"" + action + "\",\"jobIds\":[\"job-1\"],\"reason\":\"incident\"}";
    }

    private static Map<String, Object> body(MockSlingHttpServletResponse response) throws Exception {
        return Json.MAPPER.readValue(response.getOutputAsString(), new TypeReference<>() { });
    }

    private static String errorCode(MockSlingHttpServletResponse response) throws Exception {
        @SuppressWarnings("unchecked")
        Map<String, Object> error = (Map<String, Object>) body(response).get("error");
        return error == null ? null : String.valueOf(error.get("code"));
    }

    private static String message(MockSlingHttpServletResponse response) throws Exception {
        @SuppressWarnings("unchecked")
        Map<String, Object> error = (Map<String, Object>) body(response).get("error");
        return error == null ? "" : String.valueOf(error.get("message"));
    }

    private static JobDtos.ActionOutcome outcome(String jobId, String outcome, boolean pending) {
        return new JobDtos.ActionOutcome(jobId, "STOP", outcome, "message", null,
                !pending && !"ERROR".equals(outcome), true, "OK", "ACTIVE", null, pending);
    }

    private static JobDtos.ActionResponse response(boolean replayed, JobDtos.ActionOutcome... outcomes) {
        List<JobDtos.ActionOutcome> results = List.of(outcomes);
        int applied = 0;
        int skipped = 0;
        int failed = 0;
        for (JobDtos.ActionOutcome outcome : results) {
            switch (outcome.outcome()) {
                case "STOPPED", "STOP_REQUESTED", "RETRIED", "REMOVED", "REQUEUED" -> applied++;
                case "NOT_FOUND", "VANISHED", "FORBIDDEN", "CONFLICT" -> skipped++;
                default -> failed++;
            }
        }
        String message = applied == results.size()
                ? applied + " jobs updated."
                : applied + " of " + results.size() + " jobs updated.";
        return new JobDtos.ActionResponse(results, applied == results.size(), message,
                new JobDtos.ActionSummary(applied, skipped, failed), replayed);
    }

    private static JobDtos.Capabilities admin() {
        return new JobDtos.Capabilities("admin", true, true, true, true, true, true, true, false, true);
    }

    private void set(String field, Object value) throws Exception {
        Field declared = JobActionServlet.class.getDeclaredField(field);
        declared.setAccessible(true);
        declared.set(servlet, value);
    }
}

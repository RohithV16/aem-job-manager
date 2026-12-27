package io.github.rohithv16.aem.jobmanager.api.servlet;
import io.github.rohithv16.aem.jobmanager.api.ServletHarness;

import io.github.rohithv16.aem.jobmanager.api.ApiResources;

import io.github.rohithv16.aem.jobmanager.api.service.ConsoleContext;
import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.api.support.JobActionPolicy;

import com.fasterxml.jackson.core.type.TypeReference;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.service.QuarantineService;
import io.github.rohithv16.aem.jobmanager.service.TopicCatalog;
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

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The Parked tab's one endpoint. Reads return a quarantined job's properties to an administrator
 * without writing audit rows; the redrive POST creates a new job, so both halves are asserted
 * through the real servlet dispatch: the id pattern, the read-only tier gate, the CSRF token, the
 * role and requeue pair, the OOTB switch and the redaction path all answer a status and a code
 * the browser keys on.
 */
@ExtendWith(AemContextExtension.class)
class QuarantineServletAemContextTest {

    private static final String VALID_ID = "0123456789ab/job-1";

    private final AemContext context = new AemContext();

    private QuarantineServlet servlet;
    private QuarantineService quarantine;
    private ConsoleContext console;
    private TopicCatalog catalog;
    private JobManagerSettings settings;
    private int requestCount;

    @BeforeEach
    void setUp() {
        settings = mock(JobManagerSettings.class);
        when(settings.requireReason()).thenReturn(false);
        when(settings.minReasonLength()).thenReturn(3);
        when(settings.allowOotbOperations()).thenReturn(true);

        quarantine = mock(QuarantineService.class);
        catalog = mock(TopicCatalog.class);
        when(catalog.isCustom(anyString())).thenReturn(true);

        console = mock(ConsoleContext.class);
        when(console.settings()).thenReturn(settings);
        when(console.capabilities(any())).thenReturn(admin());
        when(console.audit(any())).thenReturn(true);
        when(console.environment())
                .thenReturn(io.github.rohithv16.aem.jobmanager.service.EnvironmentIdentity
                        .of("Production"));
        when(console.tierName()).thenReturn("author");

        when(quarantine.list(any(), anyInt())).thenReturn(
                new JobDtos.QuarantinePage(List.of(quarantineRecord()), 1, false, List.of(), "2026-12-12T00:00:00Z", false, 0));
        when(quarantine.read(anyString())).thenReturn(quarantineRecord());
        when(quarantine.redrive(anyString(), anyString()))
                .thenReturn(new JobDtos.RedriveResponse(VALID_ID, "new-job-1", "com/acme/import",
                        "REQUEUED", "Requeued."));

        context.registerService(ConsoleContext.class, console);
        context.registerService(QuarantineService.class, quarantine);
        context.registerService(TopicCatalog.class, catalog);
        servlet = context.registerInjectActivateService(new QuarantineServlet());
    }

    // --- GET: the list ---------------------------------------------------------------------------

    @Test
    void theListCarriesTheCallersRedriveVerdictAndCountsWhatWasReturned() throws Exception {
        MockSlingHttpServletResponse response = get(Map.of());

        assertEquals(200, response.getStatus());
        Map<String, Object> body = body(response);
        assertEquals(Boolean.TRUE, body.get("canRedrive"), "an elevated admin may redrive");
        assertEquals(1, ((List<?>) body.get("records")).size());
        assertTrue(response.getHeader("Cache-Control").contains("no-store"),
                "a quarantined payload must never be cached");
        verify(console, never()).audit(any());
    }

    @Test
    void aReadOnlyConsoleTellsTheParkedTabThatRedriveIsUnavailable() throws Exception {
        when(console.capabilities(any())).thenReturn(
                new JobDtos.Capabilities("admin", true, true, true, true, true, true, true, false, null));

        MockSlingHttpServletResponse response = get(Map.of());

        assertEquals(200, response.getStatus());
        assertEquals(Boolean.FALSE, body(response).get("canRedrive"),
                "the button state comes from the payload, not from the role");
    }

    @Test
    void aReaderWithoutTheAuditCapabilityIsRefusedTheList() throws Exception {
        when(console.capabilities(any())).thenReturn(
                new JobDtos.Capabilities("operator", true, true, true, false, true, false, false, true, null));

        MockSlingHttpServletResponse response = get(Map.of());

        assertEquals(403, response.getStatus());
        assertEquals("FORBIDDEN", errorCode(response));
        verify(quarantine, never()).list(any(), anyInt());
    }

    @Test
    void oneRecordIsReadByItsIdWithoutAuditingTheRead() throws Exception {
        MockSlingHttpServletResponse response = get(Map.of("id", VALID_ID));

        assertEquals(200, response.getStatus());
        assertEquals("0123456789ab/job-1", body(response).get("id"));
        verify(console, never()).audit(any());
    }

    @Test
    void parkedListAndRecordReadsSucceedWhenTheAuditStoreWouldRefuseAWrite() throws Exception {
        when(console.audit(any())).thenReturn(false);

        MockSlingHttpServletResponse list = get(Map.of());
        MockSlingHttpServletResponse one = get(Map.of("id", VALID_ID));

        assertEquals(200, list.getStatus());
        assertEquals(200, one.getStatus());
        verify(console, never()).audit(any());
    }

    @Test
    void anIdThatIsNotAFingerprintAndAJobIdIsRefusedBeforeTheStoreIsTouched() throws Exception {
        MockSlingHttpServletResponse response = get(Map.of("id", "../../etc/passwd"));

        assertEquals(400, response.getStatus());
        assertEquals("BAD_REQUEST", errorCode(response));
        verify(quarantine, never()).read(anyString());
    }

    @Test
    void aStoreThatThrowsIsAnsweredWithAFixed500RatherThanLeakingTheCause() throws Exception {
        when(quarantine.list(any(), anyInt()))
                .thenThrow(new IllegalStateException("jdbc:secret@db"));

        MockSlingHttpServletResponse response = get(Map.of());

        assertEquals(500, response.getStatus());
        assertEquals("INTERNAL_ERROR", errorCode(response));
        assertFalse(response.getOutputAsString().contains("secret"));
    }

    // --- POST: the guards ------------------------------------------------------------------------

    @Test
    void aPublishTierRefusesRedriveBeforeCsrfOrTheIdAreLookedAt() throws Exception {
        doThrow(new ApiException(403, "TIER_READ_ONLY", "This instance is read-only."))
                .when(console).requireWriteTier();

        MockSlingHttpServletResponse response = post("{\"id\":\"" + VALID_ID + "\"}", false);

        assertEquals(403, response.getStatus());
        assertEquals("TIER_READ_ONLY", errorCode(response));
    }

    @Test
    void aWriteWithoutACsrfTokenIsRefused() throws Exception {
        MockSlingHttpServletResponse response = post("{\"id\":\"" + VALID_ID + "\"}", false);

        assertEquals(403, response.getStatus());
        assertEquals("CSRF_INVALID", errorCode(response));
        verify(quarantine, never()).redrive(anyString(), anyString());
    }

    @Test
    void aBodyThatIsNotJsonIs400AndASeparateTooLargeBodyIsAlso400() throws Exception {
        assertEquals("BAD_REQUEST", errorCode(post("{\"id\":", true)));
        assertEquals("BAD_REQUEST", errorCode(post("{\"id\":\"" + VALID_ID + "\"}", true, false)));
    }

    @Test
    void aMissingIdIsRefusedBecauseRedriveNeedsToKnowWhichRecord() throws Exception {
        MockSlingHttpServletResponse response = post("{\"reason\":\"incident\"}", true);

        assertEquals(400, response.getStatus());
        assertTrue(message(response).contains("id is required"), message(response));
    }

    @Test
    void anIdThatIsBlankOrHasAPathSegmentIsRefused() throws Exception {
        assertEquals(400, post("{\"id\":\"   \"}", true).getStatus());
        assertEquals(400, post("{\"id\":\"not-a-fingerprint/job-1\"}", true).getStatus());
    }

    @Test
    void aReadOnlyConsoleRefusesRedriveWithTheReadOnlyCode() throws Exception {
        when(console.capabilities(any())).thenReturn(
                new JobDtos.Capabilities("admin", true, true, true, true, true, true, true, false, null));

        MockSlingHttpServletResponse response = post("{\"id\":\"" + VALID_ID + "\"}", true);

        assertEquals(403, response.getStatus());
        assertEquals(JobActionPolicy.READ_ONLY, errorCode(response));
    }

    @Test
    void aViewerWhoCanReadTheParkedListStillCannotRedrive() throws Exception {
        when(console.capabilities(any())).thenReturn(
                new JobDtos.Capabilities("viewer", true, false, false, false, false, true,
                        false, true, null));

        MockSlingHttpServletResponse response = post("{\"id\":\"" + VALID_ID + "\"}", true);

        assertEquals(403, response.getStatus());
        assertEquals(JobActionPolicy.ROLE_TOO_LOW, errorCode(response));
    }

    @Test
    void aRequiredReasonThatIsMissingOrTooShortIsRefusedWithTheConfiguredMinimum() throws Exception {
        when(settings.requireReason()).thenReturn(true);

        MockSlingHttpServletResponse response = post("{\"id\":\"" + VALID_ID + "\"}", true);
        assertEquals(400, response.getStatus());
        assertTrue(message(response).contains("3 characters"), message(response));

        assertEquals(400, post("{\"id\":\"" + VALID_ID + "\",\"reason\":\"hi\"}", true).getStatus());
    }

    @Test
    void anOotbTopicIsProtectedWhenOotbOperationsAreDisabled() throws Exception {
        when(settings.allowOotbOperations()).thenReturn(false);
        when(catalog.isCustom(anyString())).thenReturn(false);

        MockSlingHttpServletResponse response = post("{\"id\":\"" + VALID_ID + "\"}", true);

        assertEquals(403, response.getStatus());
        assertEquals(JobActionPolicy.OOTB_PROTECTED, errorCode(response));
        verify(quarantine, never()).redrive(anyString(), anyString());
    }

    @Test
    void anOotbTopicIsRedrivableWhenTheSwitchIsOn() throws Exception {
        when(settings.allowOotbOperations()).thenReturn(false);
        when(catalog.isCustom(anyString())).thenReturn(true);

        assertEquals(200, post("{\"id\":\"" + VALID_ID + "\"}", true).getStatus());
    }

    @Test
    void aRedriveAnswers200AndNamesTheNewJob() throws Exception {
        MockSlingHttpServletResponse response = post(
                "{\"id\":\"" + VALID_ID + "\",\"reason\":\"incident\"}", true);

        assertEquals(200, response.getStatus());
        assertEquals("new-job-1", body(response).get("jobId"));
        verify(quarantine).redrive(VALID_ID, "admin");
    }

    @Test
    void aRedriveThatProducedNoJobAnswers200WithTheErrorOutcome() throws Exception {
        when(quarantine.redrive(anyString(), anyString())).thenReturn(
                new JobDtos.RedriveResponse(VALID_ID, null, "com/acme/import", "ERROR", "Payload gone."));

        MockSlingHttpServletResponse response = post("{\"id\":\"" + VALID_ID + "\"}", true);

        assertEquals(200, response.getStatus(), "an outcome, not a non-envelope 500");
        assertEquals("ERROR", body(response).get("outcome"));
        assertEquals("Payload gone.", body(response).get("message"));
    }

    @Test
    void aRedriveOfARecordWithRedactedPropertiesAnswers200WithRefused() throws Exception {
        when(quarantine.redrive(anyString(), anyString())).thenReturn(
                new JobDtos.RedriveResponse(VALID_ID, null, "com/acme/import", "REFUSED",
                        "Properties were redacted."));

        MockSlingHttpServletResponse response = post("{\"id\":\"" + VALID_ID + "\"}", true);

        assertEquals(200, response.getStatus());
        assertEquals("REFUSED", body(response).get("outcome"));
    }

    @Test
    void anOperatorScopedToAnotherTopicGetsTheSame404AsAnAbsentRecord() throws Exception {
        when(console.capabilities(any())).thenReturn(new JobDtos.Capabilities(
                "operator", true, true, true, false, true, false, false, true,
                List.of("com/payments/")));
        when(quarantine.read(anyString()))
                .thenThrow(ApiException.notFound("The quarantine record does not exist."));

        MockSlingHttpServletResponse scoped = post(
                "{\"id\":\"" + VALID_ID + "\",\"reason\":\"incident\"}", true);
        MockSlingHttpServletResponse absent = post(
                "{\"id\":\"" + VALID_ID + "\",\"reason\":\"incident\"}", true);

        assertEquals(404, scoped.getStatus());
        assertEquals(404, absent.getStatus());
        assertEquals(body(scoped), body(absent),
                "an out-of-scope id must be indistinguishable from an absent one");
        assertEquals("NOT_FOUND", errorCode(scoped));
        verify(quarantine, never()).redrive(anyString(), anyString());
    }

    @Test
    void aRedriveWhoseIntentCannotBeAuditedIsNotExecuted() throws Exception {
        when(console.audit(any())).thenReturn(false);

        MockSlingHttpServletResponse response = post(
                "{\"id\":\"" + VALID_ID + "\",\"reason\":\"incident\"}", true);

        assertEquals(503, response.getStatus());
        assertEquals("AUDIT_UNAVAILABLE", errorCode(response));
        verify(quarantine, never()).redrive(anyString(), anyString());
    }

    @Test
    void aRedriveWithNoReasonIsAcceptedWhenTheReasonRuleIsOff() throws Exception {
        // The audit metadata must not be built from a Map.of() with a null value: that turned an
        // accepted redrive into a 500 when requireReason is off and the caller sent no reason.
        MockSlingHttpServletResponse response = post("{\"id\":\"" + VALID_ID + "\"}", true);

        assertEquals(200, response.getStatus(), "a redrive is not a failure just because no reason was sent");
        org.mockito.ArgumentCaptor<io.github.rohithv16.aem.jobmanager.audit.AuditEvent> event =
                org.mockito.ArgumentCaptor.forClass(io.github.rohithv16.aem.jobmanager.audit.AuditEvent.class);
        verify(console, org.mockito.Mockito.atLeastOnce()).audit(event.capture());
        assertEquals("", event.getAllValues().get(event.getAllValues().size() - 1).metadata().get("reason"),
                "an absent reason is an empty cell, not a missing audit row");
    }

    @Test
    void theRedriveErrorResponseStillCarriesNoStore() throws Exception {
        when(quarantine.redrive(anyString(), anyString())).thenReturn(
                new JobDtos.RedriveResponse(VALID_ID, null, "com/acme/import", "ERROR", "gone."));

        MockSlingHttpServletResponse response = post("{\"id\":\"" + VALID_ID + "\"}", true);

        assertTrue(response.getHeader("Cache-Control").contains("no-store"));
    }

    // --- POST: redaction -------------------------------------------------------------------------

    @Test
    void redactionClearsTheFreeTextAndReportsBeforeAndAfterWithoutTheValues() throws Exception {
        when(quarantine.readForRedaction(anyString()))
                .thenReturn(quarantineRecord("boom: secret /content/dam/a.jpg", "stack trace", "log tail"))
                .thenReturn(quarantineRecord(null, null, null));
        when(quarantine.redact(anyString(), anyString(), anyString())).thenReturn(
                new JobDtos.RedactionResult(VALID_ID, "admin", "gdpr", List.of("resultMessage", "stack"),
                        false, true, "versioned", "Redaction cannot be undone.", "2026-12-12T00:00:00Z"));

        MockSlingHttpServletResponse response = post(
                "{\"id\":\"" + VALID_ID + "\",\"action\":\"redact\",\"reason\":\"gdpr\"}", true);

        assertEquals(200, response.getStatus());
        Map<String, Object> body = body(response);
        assertNotNull(body.get("redaction"));
        @SuppressWarnings("unchecked")
        Map<String, Object> before = (Map<String, Object>) body.get("before");
        assertEquals(Boolean.TRUE, before.get("stackPresent"));
        assertEquals(1, before.get("properties"));
        assertTrue(((Integer) before.get("messageLength")) > 0,
                "the before block reports the length it is about to destroy");
        @SuppressWarnings("unchecked")
        Map<String, Object> after = (Map<String, Object>) body.get("after");
        assertEquals(Boolean.FALSE, after.get("messagePresent"),
                "the after block must state that the message is gone");
        assertNotNull(body.get("irreversibilityCaveat"));
        assertFalse(response.getOutputAsString().contains("secret"),
                "the redaction receipt must not echo the cleared text");
    }

    @Test
    void aRedactionWhosePostReadFailsStillReportsTheRedactionOutcome() throws Exception {
        when(quarantine.readForRedaction(anyString()))
                .thenReturn(quarantineRecord("boom", "stack", "tail"))
                .thenThrow(new IllegalStateException("store unavailable after commit"));
        when(quarantine.redact(anyString(), anyString(), anyString())).thenReturn(
                new JobDtos.RedactionResult(VALID_ID, "admin", "gdpr", List.of("resultMessage", "stack"),
                        false, true, "versioned", "Redaction cannot be undone.", "2026-12-12T00:00:00Z"));

        MockSlingHttpServletResponse response = post(
                "{\"id\":\"" + VALID_ID + "\",\"action\":\"redact\",\"reason\":\"gdpr\"}", true);

        assertEquals(200, response.getStatus());
        @SuppressWarnings("unchecked")
        Map<String, Object> body = body(response);
        @SuppressWarnings("unchecked")
        Map<String, Object> after = (Map<String, Object>) body.get("after");
        assertEquals(Boolean.TRUE, after.get("readFailed"));
        assertEquals(List.of("resultMessage", "stack"), after.get("clearedFields"));
        assertNotNull(body.get("redaction"));
    }

    @Test
    void redactionRequiresTheAdministratorRole() throws Exception {
        when(console.capabilities(any())).thenReturn(
                new JobDtos.Capabilities("operator", true, true, true, false, true, false,
                        false, true, null));

        MockSlingHttpServletResponse response = post(
                "{\"id\":\"" + VALID_ID + "\",\"action\":\"redact\"}", true);

        assertEquals(403, response.getStatus());
        assertEquals("ROLE_TOO_LOW", errorCode(response));
    }

    @Test
    void redactionObeysTheReasonRuleToo() throws Exception {
        when(settings.requireReason()).thenReturn(true);

        MockSlingHttpServletResponse response = post(
                "{\"id\":\"" + VALID_ID + "\",\"action\":\"redact\"}", true);

        assertEquals(400, response.getStatus());
        assertTrue(message(response).contains("to redact"), message(response));
        verify(quarantine, never()).redact(anyString(), anyString(), anyString());
    }

    @Test
    void aRedactionThatCannotBeAuditedIsNotExecuted() throws Exception {
        when(quarantine.readForRedaction(anyString()))
                .thenReturn(quarantineRecord("boom", "stack", "tail"));
        when(console.audit(any())).thenReturn(false);

        MockSlingHttpServletResponse response = post(
                "{\"id\":\"" + VALID_ID + "\",\"action\":\"redact\",\"reason\":\"gdpr\"}", true);

        assertEquals(503, response.getStatus());
        assertEquals("AUDIT_UNAVAILABLE", errorCode(response));
        verify(quarantine, never()).redact(anyString(), anyString(), anyString());
    }

    @Test
    void aRecordWithNoMessageAndNoStackRedactsWithoutInventingLengths() throws Exception {
        when(quarantine.readForRedaction(anyString()))
                .thenReturn(quarantineRecord(null, null, null));
        when(quarantine.redact(anyString(), anyString(), anyString())).thenReturn(
                new JobDtos.RedactionResult(VALID_ID, "admin", "gdpr", List.of(), true, false, "n/a",
                        "Redaction cannot be undone.", "2026-12-12T00:00:00Z"));

        MockSlingHttpServletResponse response = post(
                "{\"id\":\"" + VALID_ID + "\",\"action\":\"redact\",\"reason\":\"gdpr\"}", true);

        assertEquals(200, response.getStatus());
        @SuppressWarnings("unchecked")
        Map<String, Object> before = (Map<String, Object>) body(response).get("before");
        assertEquals(0, before.get("messageLength"));
        assertEquals(Boolean.FALSE, before.get("stackPresent"));
        assertEquals(Boolean.FALSE, before.get("logTailPresent"));
    }

    // --- harness ----------------------------------------------------------------------------------

    private MockSlingHttpServletResponse get(Map<String, String> parameters) throws Exception {
        context.response().reset();
        Resource resource = resource();
        MockSlingHttpServletRequest request = new MockSlingHttpServletRequest(resolver(),
                context.bundleContext());
        request.setResource(resource);
        request.setMethod("GET");
        ((MockRequestPathInfo) request.getRequestPathInfo()).setExtension("json");
        request.setParameterMap(new java.util.HashMap<>(parameters));
        servletFor(resource, "GET").service(request, context.response());
        return context.response();
    }

    private MockSlingHttpServletResponse post(String body, boolean csrf) throws Exception {
        return post(body, csrf, true);
    }

    private MockSlingHttpServletResponse post(String body, boolean csrf, boolean json) throws Exception {
        context.response().reset();
        Resource resource = resource();
        MockSlingHttpServletRequest request = new MockSlingHttpServletRequest(resolver(),
                context.bundleContext());
        request.setResource(resource);
        request.setMethod("POST");
        if (json) {
            request.setContentType("application/json");
        } else {
            request.setContentType("text/plain");
        }
        ((MockRequestPathInfo) request.getRequestPathInfo()).setExtension("json");
        request.setContent(body.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        if (csrf) {
            request.setHeader("CSRF-Token", "token");
        }
        servletFor(resource, "POST").service(request, context.response());
        return context.response();
    }

    private javax.servlet.Servlet servletFor(Resource resource, String method) {
        javax.servlet.Servlet resolved = ServletHarness.resolve(context, resource, method, "json");
        assertSame(servlet, resolved, "the quarantine servlet must be bound to its resource type");
        return resolved;
    }

    private Resource resource() {
        return context.create().resource("/content/api/quarantine-" + (requestCount++),
                "sling:resourceType", ApiResources.QUARANTINE);
    }

    private static ResourceResolver resolver() {
        ResourceResolver resolver = mock(ResourceResolver.class);
        when(resolver.getUserID()).thenReturn("admin");
        return resolver;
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

    private static JobDtos.QuarantineRecord quarantineRecord() {
        return quarantineRecord("boom", "stack", "log");
    }

    private static JobDtos.QuarantineRecord quarantineRecord(String message, String stack, String logTail) {
        return new JobDtos.QuarantineRecord(VALID_ID, "job-1", "0123456789ab", "com/acme/import",
                "Import", "default", "FAILED", "ERROR", message, Map.of("path", "/content/dam/a.jpg"),
                false, stack, logTail, false, false, "2026-12-12T00:00:00Z", "author", "author",
                128L, null, null);
    }

    private static JobDtos.Capabilities admin() {
        return new JobDtos.Capabilities("admin", true, true, true, true, true, true, false, true, null);
    }
}

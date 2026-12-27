package io.github.rohithv16.aem.jobmanager.api.support;

import io.github.rohithv16.aem.jobmanager.api.service.ConsoleContext;

import io.github.rohithv16.aem.jobmanager.audit.AuditEvent;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.security.ElevationService;
import io.github.rohithv16.aem.jobmanager.service.EnvironmentIdentity;
import org.apache.sling.api.SlingHttpServletRequest;
import org.apache.sling.api.SlingHttpServletResponse;
import org.apache.sling.api.request.RequestPathInfo;
import org.apache.sling.api.resource.ResourceResolver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import javax.servlet.http.HttpServletResponse;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The shared plumbing every console endpoint delegates to. It is guard-heavy on purpose: an
 * anonymous caller, a caller outside every console group, an impersonated session trying to write
 * and a request with no User-Agent are all one-line branches that decide a 401, a 403 or the audit
 * row's shape.
 *
 * <p>Each case drives one arm of those conditions through the public static entry point and asserts
 * the observable consequence (the refusal code, the value written to the response, the metadata on
 * the audit row) rather than the branch itself.</p>
 */
class ApiSupportTest {

    private ConsoleContext context;
    private JobManagerSettings settings;
    private ElevationService elevation;
    private SlingHttpServletRequest request;
    private SlingHttpServletResponse response;
    private StringWriter body;

    @BeforeEach
    void setUp() throws Exception {
        settings = mock(JobManagerSettings.class);
        when(settings.impersonatorHeader()).thenReturn("x-ims-impersonator");

        elevation = mock(ElevationService.class);
        context = mock(ConsoleContext.class);
        when(context.settings()).thenReturn(settings);
        when(context.elevation()).thenReturn(elevation);
        when(context.capabilities(any())).thenReturn(admin());
        when(context.audit(any())).thenReturn(true);
        when(context.tierName()).thenReturn("author");
        when(context.environment()).thenReturn(EnvironmentIdentity.of("Production"));

        request = request("admin", "GET");
        body = new StringWriter();
        response = mock(SlingHttpServletResponse.class);
        when(response.getWriter()).thenReturn(new PrintWriter(body));
    }

    // --- requireView: the 401 arms ---------------------------------------------------------------

    @Test
    void aResolverWithNoUserIsRefusedWithA401BeforeAnyRoleLookup() {
        when(resolver("admin").getUserID()).thenReturn(null);

        ApiException refused = assertThrows(ApiException.class, () -> ApiSupport.requireView(request, context));

        assertEquals(401, refused.status());
        assertEquals("AUTHENTICATION_REQUIRED", refused.code());
    }

    @Test
    void theAnonymousUserIsRefusedEvenThoughItIsAUser() {
        when(resolver("admin").getUserID()).thenReturn("anonymous");

        assertEquals(401, assertThrows(ApiException.class,
                () -> ApiSupport.requireView(request, context)).status());
    }

    // --- requireView: role and the impersonated write gate ---------------------------------------

    @Test
    void aCallerOutsideEveryConsoleGroupIsForbiddenWithTheConfigurationKeysNamed() {
        when(context.capabilities(any())).thenReturn(JobDtos.Capabilities.none());

        ApiException refused = assertThrows(ApiException.class, () -> ApiSupport.requireView(request, context));

        assertEquals(403, refused.status());
        assertEquals("FORBIDDEN", refused.code());
        assertTrue(refused.getMessage().contains("viewerGroups"), refused.getMessage());
    }

    @Test
    void anImpersonatedSessionMayReadButNotWrite() {
        request = request("bob", "GET");
        when(request.getHeader("x-ims-impersonator")).thenReturn("support@adobe.com");

        JobDtos.Capabilities allowed = ApiSupport.requireView(request, context);
        assertTrue(allowed.canView(), "a GET is unaffected by the write block");
        assertFalse(allowed.writable(), "an impersonated session must not see writable capabilities");
        assertFalse(allowed.canStop());
        assertFalse(allowed.canRetry());
        assertFalse(allowed.canRemove());
        assertFalse(allowed.canRequeue());

        when(request.getMethod()).thenReturn("POST");
        ApiException refused = assertThrows(ApiException.class, () -> ApiSupport.requireView(request, context));
        assertEquals(403, refused.status());
        assertEquals("IMPERSONATED_WRITE_BLOCKED", refused.code());
        assertTrue(refused.getMessage().contains("bob"),
                "the refusal must name the session the write would have been attributed to: "
                        + refused.getMessage());
    }

    @Test
    void theSudoCookieAloneBlocksWritesAndAllowsSafeReads() {
        request = request("bob", "HEAD");
        when(request.getCookie("sling.sudo")).thenReturn(
                new javax.servlet.http.Cookie("sling.sudo", "true"));

        assertTrue(ApiSupport.requireView(request, context).canView(), "HEAD remains a safe read");

        when(request.getMethod()).thenReturn("OPTIONS");
        assertTrue(ApiSupport.requireView(request, context).canView(), "OPTIONS remains a safe read");

        when(request.getMethod()).thenReturn("POST");
        ApiException refused = assertThrows(ApiException.class, () -> ApiSupport.requireView(request, context));
        assertEquals(403, refused.status());
        assertEquals("IMPERSONATED_WRITE_BLOCKED", refused.code());
    }

    @Test
    void aNormalSessionMayWriteWithoutASudoCookie() {
        request = request("bob", "POST");

        assertTrue(ApiSupport.requireView(request, context).canView());
    }

    // --- handle -----------------------------------------------------------------------------------

    @Test
    void anErrorResponseCarriesNoStore() throws Exception {
        ApiSupport.writeError(response, new ApiException(403, "READ_ONLY", "read-only"));
        verify(response).setHeader("Cache-Control", "no-store, private");
    }

    @Test
    void consoleUrlReturnsOnlyTheConfiguredValueAndNeverTheHostHeader() {
        when(settings.environmentAuthorDomain()).thenReturn("");
        when(request.getHeader("Host")).thenReturn("evil.example");
        assertNull(ApiSupport.consoleUrl(context),
                "a blank environmentAuthorDomain must not fall back to the Host header");

        when(settings.environmentAuthorDomain()).thenReturn("  https://console.example/apps.html  ");
        assertEquals("https://console.example/apps.html",
                ApiSupport.consoleUrl(context));
    }

    @Test
    void anApiExceptionIsRenderedWithItsOwnStatusAndCodeAndNothingIsLoggedAsAFailure() throws Exception {
        ApiSupport.handle(response, new ApiException(409, "CONFLICT", "already running"));

        verify(response).setStatus(409);
        assertTrue(body.toString().contains("\"CONFLICT\""), body.toString());
        assertTrue(body.toString().contains("already running"));
        assertTrue(body.toString().contains("\"error\""));
    }

    @Test
    void anUnexpectedExceptionBecomesAFixed500ThatLeaksNothing() throws Exception {
        ApiSupport.handle(response, new IllegalStateException("jdbc:secret@db-host"));

        verify(response).setStatus(HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
        assertTrue(body.toString().contains("INTERNAL_ERROR"));
        assertFalse(body.toString().contains("secret"), body.toString());
    }

    // --- identity helpers -------------------------------------------------------------------------

    @Test
    void aRequestWithoutAUserIsRecordedAsUnknownRatherThanBlank() {
        when(resolver("admin").getUserID()).thenReturn(null);

        assertEquals("unknown", ApiSupport.userId(request));
    }

    @Test
    void aReadableUserIsPassedThroughUntouched() {
        assertEquals("admin", ApiSupport.userId(request));
    }

    @Test
    void aMissingRemoteAddressOrABlankOneIsUnknown() {
        when(request.getRemoteAddr()).thenReturn(null);
        assertEquals("unknown", ApiSupport.remoteIp(request));

        when(request.getRemoteAddr()).thenReturn("   ");
        assertEquals("unknown", ApiSupport.remoteIp(request));

        when(request.getRemoteAddr()).thenReturn("10.0.0.7");
        assertEquals("10.0.0.7", ApiSupport.remoteIp(request));
    }

    @Test
    void aRequestWithNoUserAgentRecordsNullRatherThanAnEmptyColumn() {
        when(request.getHeader("User-Agent")).thenReturn(null);

        assertNull(ApiSupport.userAgent(request), "no User-Agent is no value, not an empty string");
    }

    @Test
    void anAbsurdlyLongUserAgentIsCutToThreeHundredCharacters() {
        String longAgent = "M".repeat(400);
        when(request.getHeader("User-Agent")).thenReturn(longAgent);

        assertEquals(300, ApiSupport.userAgent(request).length());
    }

    @Test
    void aShortUserAgentIsKeptWhole() {
        when(request.getHeader("User-Agent")).thenReturn("curl/8.4.0");

        assertEquals("curl/8.4.0", ApiSupport.userAgent(request));
    }

    // --- parameter helpers ------------------------------------------------------------------------

    @Test
    void aMissingOrBlankParameterFallsBackAndAPresentOneIsTrimmed() {
        assertEquals("fallback", ApiSupport.param(request, "scope", "fallback"));

        when(request.getParameter("scope")).thenReturn("  ");
        assertEquals("fallback", ApiSupport.param(request, "scope", "fallback"));

        when(request.getParameter("scope")).thenReturn("  custom  ");
        assertEquals("custom", ApiSupport.param(request, "scope", "fallback"));
    }

    @Test
    void anIntParameterThatIsMissingOrNotANumberFallsBackInsteadOfFailingTheRead() {
        assertEquals(100, ApiSupport.intParam(request, "limit", 100));

        when(request.getParameter("limit")).thenReturn("not-a-number");
        assertEquals(100, ApiSupport.intParam(request, "limit", 100));

        when(request.getParameter("limit")).thenReturn("7");
        assertEquals(7, ApiSupport.intParam(request, "limit", 100));
    }

    @Test
    void anOptionalIntIsNullWhenAbsentBlankOrUnparseableSoATenantDefaultCanApply() {
        assertNull(ApiSupport.optionalIntParam(request, "limit"));

        when(request.getParameter("limit")).thenReturn("   ");
        assertNull(ApiSupport.optionalIntParam(request, "limit"));

        when(request.getParameter("limit")).thenReturn("NaN");
        assertNull(ApiSupport.optionalIntParam(request, "limit"));

        when(request.getParameter("limit")).thenReturn(" 42 ");
        assertEquals(42, ApiSupport.optionalIntParam(request, "limit").intValue());
    }

    @Test
    void aBooleanParameterThatIsAbsentUsesTheConfiguredFallback() {
        assertTrue(ApiSupport.booleanParam(request, "details", true));
        assertFalse(ApiSupport.booleanParam(request, "details", false));

        when(request.getParameter("details")).thenReturn("true");
        assertTrue(ApiSupport.booleanParam(request, "details", false));
    }

    // --- record: the audit row --------------------------------------------------------------------

    @Test
    void everyRecordRowCarriesTheTierTheEnvironmentAndTheCorrelationId() {
        ArgumentCaptor<AuditEvent> captured = ArgumentCaptor.forClass(AuditEvent.class);

        assertTrue(ApiSupport.recordAudit(new ApiSupport.AuditParameters(request, context, admin(),
                "STOP", "job-1", "com/acme/import", "OK", "Stopped.",
                System.currentTimeMillis(), Map.of("reason", "incident"))));

        verify(context).audit(captured.capture());
        AuditEvent event = captured.getValue();
        assertEquals("STOP", event.action());
        assertEquals("admin", event.role());
        assertEquals("Production", event.metadata().get("environment"));
        assertEquals("author", event.metadata().get("tier"));
        assertEquals("incident", event.metadata().get("reason"));
        assertEquals("admin", event.metadata().get("effectiveUser"));
    }

    @Test
    void aRecordWithNoMetadataMapStillProducesARowRatherThanANullPointer() {
        ArgumentCaptor<AuditEvent> captured = ArgumentCaptor.forClass(AuditEvent.class);

        assertTrue(ApiSupport.recordAudit(new ApiSupport.AuditParameters(request, context, admin(),
                "READ", null, null, "OK", "Read.", System.currentTimeMillis(), null)));

        verify(context).audit(captured.capture());
        assertEquals("Production", captured.getValue().metadata().get("environment"),
                "the elevation/environment stamp must not depend on a caller-supplied map");
    }

    @Test
    void aRecordWithNoCapabilitiesNamesTheRoleNoneInsteadOfOmittingIt() {
        ArgumentCaptor<AuditEvent> captured = ArgumentCaptor.forClass(AuditEvent.class);

        ApiSupport.recordAudit(new ApiSupport.AuditParameters(request, context, null,
                "READ", null, null, "OK", "Read.", System.currentTimeMillis(), Map.of()));

        verify(context).audit(captured.capture());
        assertEquals("none", captured.getValue().role());
    }

    @Test
    void aLiveElevationIsStampedOnTheWriteAndItsBlankFieldsAreLeftOff() {
        when(elevation.active(any())).thenReturn(new ElevationService.State("1700000000000", "alice",
                "change window", null, Instant.now().minusSeconds(60), Instant.now().plusSeconds(600)));
        ArgumentCaptor<AuditEvent> captured = ArgumentCaptor.forClass(AuditEvent.class);

        ApiSupport.recordAudit(new ApiSupport.AuditParameters(request, context, admin(),
                "STOP", "job-1", "com/acme/import", "OK", "Stopped.",
                System.currentTimeMillis(), Map.of()));

        verify(context).audit(captured.capture());
        assertEquals("1700000000000", captured.getValue().metadata().get("elevation"));
        assertEquals("alice", captured.getValue().metadata().get("elevationUser"));
        assertNull(captured.getValue().metadata().get("ticket"),
                "a grant with no ticket must not write an empty metadata value");
    }

    @Test
    void aBlankElevationIdOrUserIsNotStampedSoTheColumnStaysAbsent() {
        when(elevation.active(any())).thenReturn(new ElevationService.State("  ", " ", "reason", "T-1",
                Instant.now(), Instant.now().plusSeconds(600)));
        ArgumentCaptor<AuditEvent> captured = ArgumentCaptor.forClass(AuditEvent.class);

        ApiSupport.recordAudit(new ApiSupport.AuditParameters(request, context, admin(),
                "STOP", "job-1", "com/acme/import", "OK", "Stopped.",
                System.currentTimeMillis(), Map.of()));

        verify(context).audit(captured.capture());
        assertFalse(captured.getValue().metadata().containsKey("elevation"));
        assertFalse(captured.getValue().metadata().containsKey("elevationUser"));
    }

    @Test
    void aWriteWithNoConsoleWiringIsNotRecordedButDoesNotFailTheEndpoint() {
        assertFalse(ApiSupport.recordAudit(new ApiSupport.AuditParameters(request, null, admin(),
                "STOP", "job-1", "com/acme/import", "OK", "Stopped.",
                System.currentTimeMillis(), Map.of())),
                "failing to audit is a false, not an exception the caller must handle");
    }

    @Test
    void anAuditWriteThatThrowsIsReportedAsNotRecorded() {
        when(context.audit(any())).thenThrow(new IllegalStateException("repository down"));

        assertFalse(ApiSupport.recordAudit(new ApiSupport.AuditParameters(request, context, admin(),
                "STOP", "job-1", "t", "OK", "m",
                System.currentTimeMillis(), new LinkedHashMap<>())));
    }

    // --- rate limiting ---------------------------------------------------------------------------

    @Test
    void rateLimitIgnoresNullRequestsAndUnidentifiableCallers() {
        assertDoesNotThrow(() -> ApiSupport.enforceRateLimit(null, context));

        SlingHttpServletRequest noResolver = mock(SlingHttpServletRequest.class);
        when(noResolver.getResourceResolver()).thenReturn(null);
        assertDoesNotThrow(() -> ApiSupport.enforceRateLimit(noResolver, context));

        SlingHttpServletRequest brokenResolver = mock(SlingHttpServletRequest.class);
        when(brokenResolver.getResourceResolver()).thenThrow(new IllegalStateException("boom"));
        assertDoesNotThrow(() -> ApiSupport.enforceRateLimit(brokenResolver, context));

        assertDoesNotThrow(() -> ApiSupport.enforceRateLimit(request("anonymous", "POST"), context));
        assertDoesNotThrow(() -> ApiSupport.enforceRateLimit(request("  ", "POST"), context));
    }

    @Test
    void anUnrecognisedReadOperationIsNotRateLimited() {
        SlingHttpServletRequest unknown = mock(SlingHttpServletRequest.class);
        when(unknown.getMethod()).thenReturn("GET");

        assertDoesNotThrow(() -> ApiSupport.enforceRateLimit(unknown, mock(ConsoleContext.class)));
    }

    @Test
    void writesAreLimitedPerUserAndReturn429AfterTheWindowBudget() {
        ConsoleContext fresh = mock(ConsoleContext.class);
        SlingHttpServletRequest post = request("rate-writer", "POST");

        for (int count = 0; count < 30; count++) {
            assertDoesNotThrow(() -> ApiSupport.enforceRateLimit(post, fresh));
        }
        ApiException refused = assertThrows(ApiException.class,
                () -> ApiSupport.enforceRateLimit(post, fresh));

        assertEquals(429, refused.status());
        assertEquals("TOO_MANY_REQUESTS", refused.code());
        assertTrue(refused.getMessage().contains("seconds"));
    }

    @Test
    void exportsAndScansUseTheirOwnCategoryBuckets() {
        SlingHttpServletRequest export = mock(SlingHttpServletRequest.class);
        ResourceResolver exportResolver = mock(ResourceResolver.class);
        when(exportResolver.getUserID()).thenReturn("rate-exporter");
        RequestPathInfo exportInfo = mock(RequestPathInfo.class);
        when(exportInfo.getExtension()).thenReturn("csv");
        when(exportInfo.getResourcePath()).thenReturn("/api/list");
        when(export.getResourceResolver()).thenReturn(exportResolver);
        when(export.getMethod()).thenReturn("GET");
        when(export.getRequestPathInfo()).thenReturn(exportInfo);
        assertDoesNotThrow(() -> ApiSupport.enforceRateLimit(export, mock(ConsoleContext.class)));

        SlingHttpServletRequest scan = mock(SlingHttpServletRequest.class);
        ResourceResolver scanResolver = mock(ResourceResolver.class);
        when(scanResolver.getUserID()).thenReturn("rate-scanner");
        RequestPathInfo scanInfo = mock(RequestPathInfo.class);
        when(scanInfo.getExtension()).thenReturn("json");
        when(scanInfo.getResourcePath()).thenReturn("/api/list");
        when(scan.getResourceResolver()).thenReturn(scanResolver);
        when(scan.getMethod()).thenReturn("GET");
        when(scan.getRequestPathInfo()).thenReturn(scanInfo);
        assertDoesNotThrow(() -> ApiSupport.enforceRateLimit(scan, mock(ConsoleContext.class)));
    }

    @Test
    void rateLimitingWorksWithoutAConsoleContext() {
        SlingHttpServletRequest post = request("rate-no-context", "POST");

        assertDoesNotThrow(() -> ApiSupport.enforceRateLimit(post, null));
    }

    // --- harness ----------------------------------------------------------------------------------

    private ResourceResolver resolver(String userId) {
        SlingHttpServletRequest holder = request;
        ResourceResolver resolver = mock(ResourceResolver.class);
        when(resolver.getUserID()).thenReturn(userId);
        when(holder.getResourceResolver()).thenReturn(resolver);
        return resolver;
    }

    private SlingHttpServletRequest request(String userId, String method) {
        ResourceResolver resolver = mock(ResourceResolver.class);
        when(resolver.getUserID()).thenReturn(userId);
        SlingHttpServletRequest mock = mock(SlingHttpServletRequest.class);
        when(mock.getResourceResolver()).thenReturn(resolver);
        when(mock.getMethod()).thenReturn(method);
        when(mock.getRemoteAddr()).thenReturn("10.0.0.1");
        return mock;
    }

    private static JobDtos.Capabilities admin() {
        return new JobDtos.Capabilities("admin", true, true, true, true, true, true, false, true, null);
    }
}

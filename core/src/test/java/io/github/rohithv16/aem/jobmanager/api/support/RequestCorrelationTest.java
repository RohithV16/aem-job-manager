package io.github.rohithv16.aem.jobmanager.api.support;

import io.github.rohithv16.aem.jobmanager.api.model.DiagnosticsModel;

import io.github.rohithv16.aem.jobmanager.util.Json;
import org.apache.sling.api.SlingHttpServletRequest;
import org.apache.sling.api.request.RequestPathInfo;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The client may suggest a correlation id, but only in a safe, bounded form; the log line
 * must stay valid JSON and carry no request input beyond the path and the id.
 */
@SuppressWarnings("java:S5778")
class RequestCorrelationTest {

    @Test
    void acceptsTraceShapedIds() {
        assertEquals("abc-123", RequestCorrelation.sanitize("abc-123"));
        assertEquals("0f8c_2f.1:9", RequestCorrelation.sanitize("0f8c_2f.1:9"));
        assertEquals("a", RequestCorrelation.sanitize(" a "), "surrounding whitespace is trimmed");
    }

    @Test
    void rejectsEverythingThatCouldEscapeIntoAPathOrALog() {
        assertNull(RequestCorrelation.sanitize(null));
        assertNull(RequestCorrelation.sanitize(""));
        assertNull(RequestCorrelation.sanitize("../../etc/passwd"));
        assertNull(RequestCorrelation.sanitize("a b"));
        assertNull(RequestCorrelation.sanitize("a/b"));
        assertNull(RequestCorrelation.sanitize("-leading-separator"));
        assertNull(RequestCorrelation.sanitize("\"quoted\""));
        assertNull(RequestCorrelation.sanitize("a".repeat(RequestCorrelation.MAX_LENGTH + 1)));
        assertEquals("a".repeat(RequestCorrelation.MAX_LENGTH),
                RequestCorrelation.sanitize("a".repeat(RequestCorrelation.MAX_LENGTH)));
    }

    @Test
    void anUnsafeHeaderIsIgnoredAndTheServerIdIsAlwaysAUuid() {
        SlingHttpServletRequest request = mock(SlingHttpServletRequest.class);
        when(request.getHeader(RequestCorrelation.HEADER)).thenReturn("../../etc");
        String id = RequestCorrelation.resolve(request);
        assertNotNull(id);
        assertTrue(id.matches("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$"),
                "a rejected client value must not be echoed: " + id);
        assertNull(RequestCorrelation.clientRequestId(request));
    }

    @Test
    void aSafeClientHeaderIsPreservedSeparatelyNotUsedAsTheAuditRequestId() {
        SlingHttpServletRequest request = mock(SlingHttpServletRequest.class);
        when(request.getHeader(RequestCorrelation.HEADER)).thenReturn("trace-7f3a");
        assertEquals("trace-7f3a", RequestCorrelation.clientRequestId(request));
        String first = RequestCorrelation.resolve(request);
        String second = RequestCorrelation.resolve(request);
        assertTrue(first.matches("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$"));
        assertNotEquals(first, second, "every request gets a server-generated id");
    }

    @Test
    void stampingKeepsTheClientTraceInItsOwnMetadataField() {
        SlingHttpServletRequest request = mock(SlingHttpServletRequest.class);
        when(request.getAttribute(RequestCorrelation.ATTRIBUTE)).thenReturn("server-uuid");
        when(request.getAttribute(RequestCorrelation.CLIENT_ATTRIBUTE)).thenReturn("trace-7f3a");
        Map<String, String> stamped = RequestCorrelation.stamp(request, Map.of("tier", "author"));
        assertEquals("server-uuid", stamped.get("requestId"));
        assertEquals("trace-7f3a", stamped.get("clientRequestId"));
    }

    @Test
    void outcomeMappingKeepsDeniedApartFromClientErrors() {
        assertEquals("success", RequestCorrelation.outcome(200));
        assertEquals("success", RequestCorrelation.outcome(302));
        assertEquals("denied", RequestCorrelation.outcome(401));
        assertEquals("denied", RequestCorrelation.outcome(403));
        assertEquals("client_error", RequestCorrelation.outcome(404));
        assertEquals("error", RequestCorrelation.outcome(500));
        assertEquals("unknown", RequestCorrelation.outcome(0));
    }

    @Test
    void operationComesFromTheLastPathSegment() {
        assertEquals("queue", RequestCorrelation.operation(
                "/apps/aem-job-manager/content/dashboard/jcr:content/api/queue.csv"));
        assertEquals("meta", RequestCorrelation.operation(
                "/apps/aem-job-manager/content/dashboard/jcr:content/api/meta.model.json"));
        assertEquals("other", RequestCorrelation.operation(
                "/apps/aem-job-manager/content/dashboard/jcr:content/api/../../etc"));
        assertEquals("other", RequestCorrelation.operation(null));
        assertEquals("explain", RequestCorrelation.operation(
                "/apps/aem-job-manager/content/dashboard/jcr:content/api/explain.model.json"));
        assertEquals("attestation", RequestCorrelation.operation(
                "/apps/aem-job-manager/content/dashboard/jcr:content/api/attestation.model.json"));
        assertEquals("views", RequestCorrelation.operation(
                "/apps/aem-job-manager/content/dashboard/jcr:content/api/views.json"));
        assertEquals("trigger", RequestCorrelation.operation(
                "/apps/aem-job-manager/content/dashboard/jcr:content/api/trigger.json"));
    }

    @Test
    void aCsvRequestIsLabelledExportEvenThoughItSharesTheReadResourceType() {
        // /api/list.csv binds to the list resource type, so the path-derived label was
        // "list" and the export bucket could never be incremented.
        SlingHttpServletRequest request = mock(SlingHttpServletRequest.class);
        RequestPathInfo pathInfo = mock(RequestPathInfo.class);
        when(pathInfo.getResourcePath()).thenReturn(
                "/apps/aem-job-manager/content/dashboard/jcr:content/api/list");
        when(pathInfo.getExtension()).thenReturn("csv");
        when(request.getRequestPathInfo()).thenReturn(pathInfo);

        assertEquals("export", RequestCorrelation.operationFor(request));

        when(pathInfo.getExtension()).thenReturn("json");
        assertEquals("list", RequestCorrelation.operationFor(request));
    }

    @Test
    void theLogLineIsValidJsonAndEscapesHostilePaths() throws Exception {
        String line = RequestCorrelation.line(new RequestCorrelation.Access(
                "id-1", "admin", "meta", "success", 200, 12, "author", "pod-a", "/api/\"weird\"\\path"));
        assertTrue(line.startsWith("{") && line.endsWith("}"));
        @SuppressWarnings("unchecked")
        Map<String, Object> parsed = Json.MAPPER.readValue(line, Map.class);
        assertEquals("DEBUG", parsed.get("level"));
        assertEquals("id-1", parsed.get("requestId"));
        assertEquals("admin", parsed.get("actor"));
        assertEquals("meta", parsed.get("operation"));
        assertEquals(200, parsed.get("status"));
        assertEquals("/api/\"weird\"\\path", parsed.get("path"));
        assertNull(parsed.get("password"));
    }

    @Test
    void diagnosticsRefusesEveryRoleBelowAdmin() {
        for (String role : new String[] { "none", "viewer", "operator" }) {
            ApiException exception = assertThrows(ApiException.class,
                    () -> DiagnosticsModel.requireAdmin(capabilities(role)));
            assertEquals(403, exception.status());
            assertEquals("FORBIDDEN", exception.code());
        }
        assertDoesNotThrow(() -> DiagnosticsModel.requireAdmin(capabilities("admin")));
        assertThrows(ApiException.class, () -> DiagnosticsModel.requireAdmin(null));
    }

    private static io.github.rohithv16.aem.jobmanager.model.JobDtos.Capabilities capabilities(
            String role) {
        boolean admin = "admin".equals(role);
        return new io.github.rohithv16.aem.jobmanager.model.JobDtos.Capabilities(role, true,
                admin, admin, admin, admin, admin, true, false, null);
    }

    @Test
    void stampingAnAuditMetadataKeepsTheCallersValues() {
        SlingHttpServletRequest request = mock(SlingHttpServletRequest.class);
        when(request.getAttribute(RequestCorrelation.ATTRIBUTE)).thenReturn("req-1");
        Map<String, String> stamped = RequestCorrelation.stamp(request, Map.of("tier", "author"));
        assertEquals("req-1", stamped.get("requestId"));
        assertEquals("author", stamped.get("tier"));
    }

    // --- the remaining correlation arms -----------------------------------------------------------

    @Test
    void beginIsIdempotentSoAModelAndAServletInOneDispatchShareOneId() {
        SlingHttpServletRequest request = mock(SlingHttpServletRequest.class);
        org.apache.sling.api.SlingHttpServletResponse response =
                mock(org.apache.sling.api.SlingHttpServletResponse.class);
        when(request.getAttribute(RequestCorrelation.ATTRIBUTE)).thenReturn("req-existing");

        assertEquals("req-existing", RequestCorrelation.begin(request, response));
        verify(response, never())
                .setHeader(org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void stampingWithNoMetadataMapStillCarriesTheRequestId() {
        SlingHttpServletRequest request = mock(SlingHttpServletRequest.class);
        when(request.getAttribute(RequestCorrelation.ATTRIBUTE)).thenReturn("req-1");

        Map<String, String> stamped = RequestCorrelation.stamp(request, null);

        assertEquals("req-1", stamped.get("requestId"));
    }

    @Test
    void stampingARequestWithNoIdAddsNothingRatherThanAnEmptyCell() {
        SlingHttpServletRequest request = mock(SlingHttpServletRequest.class);

        assertTrue(RequestCorrelation.stamp(request, null).isEmpty());
        assertEquals("", RequestCorrelation.id(request));
    }

    @Test
    void aStoredAttributeThatIsNotATextIdIsIgnored() {
        SlingHttpServletRequest request = mock(SlingHttpServletRequest.class);
        when(request.getAttribute(RequestCorrelation.ATTRIBUTE)).thenReturn(42);
        assertEquals("", RequestCorrelation.id(request));

        when(request.getAttribute(RequestCorrelation.ATTRIBUTE)).thenReturn("   ");
        assertEquals("", RequestCorrelation.id(request), "a blank id is no id");

        assertEquals("", RequestCorrelation.id(null), "no request is no id");
    }

    @Test
    void aNullRequestIsToleratedByEveryHelperThatReadsOne() {
        // The null-tolerant contract is what Sonar used to prove the dereferences: it must hold for
        // the whole chain `begin` -> `putMdc` -> `operationFor`, not just for `resolve`.
        assertDoesNotThrow(() -> RequestCorrelation.begin(null, null));
        assertEquals("other", RequestCorrelation.operationFor(null));
        assertDoesNotThrow(() -> RequestCorrelation.stamp(null, null));
    }

    @Test
    void completingARequestWithNoResponseStillLogsWithStatusZero() {
        SlingHttpServletRequest request = mock(SlingHttpServletRequest.class);
        org.apache.sling.api.resource.ResourceResolver resolver =
                mock(org.apache.sling.api.resource.ResourceResolver.class);
        when(request.getResourceResolver()).thenReturn(resolver);

        assertDoesNotThrow(() -> RequestCorrelation.complete(request, null, "meta", null, null,
                System.currentTimeMillis()));

        assertNull(org.slf4j.MDC.get("ajmRequestId"), "the MDC must not leak between requests");
        assertNull(org.slf4j.MDC.get("ajmTier"));
    }

    @Test
    void aRequestWithNoAuthenticatedActorIsLoggedAsUnknown() {
        SlingHttpServletRequest request = mock(SlingHttpServletRequest.class);
        RequestPathInfo pathInfo = mock(RequestPathInfo.class);
        when(pathInfo.getResourcePath()).thenReturn("/api/meta");
        when(request.getRequestPathInfo()).thenReturn(pathInfo);
        org.apache.sling.api.resource.ResourceResolver resolver =
                mock(org.apache.sling.api.resource.ResourceResolver.class);
        when(resolver.getUserID()).thenReturn("   ");
        when(request.getResourceResolver()).thenReturn(resolver);

        assertDoesNotThrow(() -> RequestCorrelation.complete(request,
                mock(org.apache.sling.api.SlingHttpServletResponse.class), "meta", "author", "pod-a",
                System.currentTimeMillis()));
        assertNull(org.slf4j.MDC.get("ajmActor"));
    }

    @Test
    void aSelectorNamedExportIsLabelledExportToo() {
        SlingHttpServletRequest request = mock(SlingHttpServletRequest.class);
        RequestPathInfo pathInfo = mock(RequestPathInfo.class);
        when(pathInfo.getResourcePath()).thenReturn(
                "/apps/aem-job-manager/content/dashboard/jcr:content/api/list");
        when(pathInfo.getExtension()).thenReturn("json");
        when(pathInfo.getSelectors()).thenReturn(new String[] { "something", "export" });
        when(request.getRequestPathInfo()).thenReturn(pathInfo);

        assertEquals("export", RequestCorrelation.operationFor(request),
                "the export selector is how a non-CSV export is addressed");
    }

    @Test
    void aRequestWhosePathInfoCannotBeReadFallsBackToThePathLabel() {
        SlingHttpServletRequest request = mock(SlingHttpServletRequest.class);
        when(request.getRequestPathInfo()).thenThrow(new IllegalStateException("not dispatched"));

        assertEquals("other", RequestCorrelation.operationFor(request));
    }

    @Test
    void escapingCoversTheCharactersThatWouldBreakTheLogLine() {
        assertEquals("", RequestCorrelation.escape(null));
        assertEquals("a\\nb\\rc\\td", RequestCorrelation.escape("a\nb\rc\td"));
        assertEquals("\\u0001", RequestCorrelation.escape("\u0001"),
                "a raw control character must not reach the log stream");
        assertEquals("plain", RequestCorrelation.escape("plain"));
    }
}

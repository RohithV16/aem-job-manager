package io.github.rohithv16.aem.jobmanager.api.support;

import org.apache.sling.api.SlingHttpServletRequest;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.StringReader;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The write guards: a JSON content type, a CSRF token and a same-origin request. Each refusal names
 * what was missing, because these are the checks that stand between a cross-site form post and a
 * job action.
 */
class RequestGuardTest {

    @Test
    void aPostMustBeJson() {
        assertEquals("POST bodies must use application/json.",
                assertThrows(ApiException.class,
                        () -> RequestGuard.requirePost(request(null, null, null))).getMessage());

        assertEquals("POST bodies must use application/json.",
                assertThrows(ApiException.class,
                        () -> RequestGuard.requirePost(request("text/plain", "t", null))).getMessage());
    }

    @Test
    void aJsonPostStillNeedsACsrfToken() {
        SlingHttpServletRequest request = request("application/json; charset=UTF-8", null, null);

        ApiException failure = assertThrows(ApiException.class, () -> RequestGuard.requirePost(request));

        assertEquals(403, failure.status());
        assertTrue(failure.getMessage().contains("CSRF token"), failure.getMessage());
    }

    @Test
    void aBlankCsrfTokenIsNotAToken() {
        SlingHttpServletRequest request = request("application/json", "  ", null);

        assertEquals(403, assertThrows(ApiException.class,
                () -> RequestGuard.requireWrite(request)).status());
    }

    @Test
    void aSameOriginWriteIsAllowed() {
        SlingHttpServletRequest request = request("application/json", "token-1",
                "https://author.example.com:4502");
        when(request.getScheme()).thenReturn("https");
        when(request.getHeader("Host")).thenReturn("author.example.com:4502");

        // The assertion is that nothing is thrown: a same-origin write passes every guard.
        assertDoesNotThrow(() -> RequestGuard.requirePost(request));
    }

    @Test
    void schemeAndPortArePartOfTheOriginTuple() {
        SlingHttpServletRequest wrongScheme = request("application/json", "token-1",
                "http://author.example.com");
        when(wrongScheme.getScheme()).thenReturn("https");
        when(wrongScheme.getHeader("Host")).thenReturn("author.example.com");
        assertEquals(403, assertThrows(ApiException.class,
                () -> RequestGuard.requireWrite(wrongScheme)).status());

        SlingHttpServletRequest wrongPort = request("application/json", "token-1",
                "https://author.example.com:8443");
        when(wrongPort.getScheme()).thenReturn("https");
        when(wrongPort.getHeader("Host")).thenReturn("author.example.com");
        assertEquals(403, assertThrows(ApiException.class,
                () -> RequestGuard.requireWrite(wrongPort)).status());

        SlingHttpServletRequest defaultPorts = request("application/json", "token-1",
                "https://author.example.com");
        when(defaultPorts.getScheme()).thenReturn("https");
        when(defaultPorts.getHeader("Host")).thenReturn("author.example.com:443");
        assertDoesNotThrow(() -> RequestGuard.requireWrite(defaultPorts));
    }

    @Test
    void anOpaqueNullOriginIsRefused() {
        ApiException failure = assertThrows(ApiException.class,
                () -> RequestGuard.requireWrite(request("application/json", "token-1", "null")));
        assertEquals(403, failure.status());
    }

    @Test
    void aCrossOriginWriteIsRefused() {
        SlingHttpServletRequest request = request("application/json", "token-1", "https://evil.example.com");
        when(request.getHeader("Host")).thenReturn("author.example.com");

        ApiException failure = assertThrows(ApiException.class, () -> RequestGuard.requirePost(request));

        assertEquals(403, failure.status());
        assertTrue(failure.getMessage().contains("Cross-origin"), failure.getMessage());
    }

    @Test
    void anAbsentNullOrUnparseableOriginIsHandledSeparately() {
        RequestGuard.requireWrite(request("application/json", "token-1", null));
        RequestGuard.requireWrite(request("application/json", "token-1", "  "));
        assertEquals(403, assertThrows(ApiException.class,
                () -> RequestGuard.requireWrite(request("application/json", "token-1", "null")))
                .status());

        SlingHttpServletRequest unparseable = request("application/json", "token-1", "http://[::bad");
        assertEquals(403, assertThrows(ApiException.class,
                () -> RequestGuard.requireWrite(unparseable)).status());

        SlingHttpServletRequest noHost = request("application/json", "token-1", "file:///tmp/x");
        when(noHost.getHeader("Host")).thenReturn("author.example.com");
        ApiException failure = assertThrows(ApiException.class,
                () -> RequestGuard.requireWrite(noHost));
        assertTrue(failure.getMessage().contains("not allowed"), failure.getMessage());
    }

    @Test
    void theForwardedHostIsOnlyAFallbackAndAnIpv6LiteralKeepsItsBrackets() {
        SlingHttpServletRequest forwarded = request("application/json", "token-1", "http://[::1]:4502");
        when(forwarded.getScheme()).thenReturn("http");
        when(forwarded.getHeader("X-Forwarded-Host")).thenReturn("[::1]:4502");
        RequestGuard.requireWrite(forwarded);

        SlingHttpServletRequest serverName = request("application/json", "token-1", "https://author.example.com");
        when(serverName.getScheme()).thenReturn("https");
        when(serverName.getServerName()).thenReturn("author.example.com");
        RequestGuard.requireWrite(serverName);

        SlingHttpServletRequest mismatched = request("application/json", "token-1", "https://other.example.com");
        when(mismatched.getScheme()).thenReturn("https");
        when(mismatched.getHeader("X-Forwarded-Host")).thenReturn("author.example.com");
        assertThrows(ApiException.class, () -> RequestGuard.requireWrite(mismatched));
    }

    @Test
    void theBodyCapCountsUtf8BytesNotChars() throws Exception {
        // 4,500 four-byte emoji = 18,000 bytes, while its Java char count is only 9,000.
        String emojiBody = "😀".repeat(4_500);
        assertTrue(emojiBody.length() < 16 * 1024);
        SlingHttpServletRequest multibyte = mock(SlingHttpServletRequest.class);
        when(multibyte.getReader()).thenReturn(
                new java.io.BufferedReader(new StringReader(emojiBody)));
        ApiException failure = assertThrows(ApiException.class, () -> RequestGuard.readBody(multibyte));
        assertTrue(failure.getMessage().contains("too large"), failure.getMessage());

        SlingHttpServletRequest fits = mock(SlingHttpServletRequest.class);
        String small = "😀".repeat(100);
        when(fits.getReader()).thenReturn(new java.io.BufferedReader(new StringReader(small)));
        assertEquals(small, RequestGuard.readBody(fits));
    }

    @Test
    void aBodyIsReadWholeAndAnOversizedOneIsRefused() throws Exception {
        SlingHttpServletRequest small = mock(SlingHttpServletRequest.class);
        when(small.getReader()).thenReturn(new java.io.BufferedReader(new StringReader("{\"action\":\"STOP\"}")));
        assertEquals("{\"action\":\"STOP\"}", RequestGuard.readBody(small));

        SlingHttpServletRequest large = mock(SlingHttpServletRequest.class);
        when(large.getReader()).thenReturn(new java.io.BufferedReader(new StringReader("x".repeat(20_000))));
        ApiException failure = assertThrows(ApiException.class, () -> RequestGuard.readBody(large));
        assertTrue(failure.getMessage().contains("too large"), failure.getMessage());
    }

    @Test
    void anUnreadableBodyIsABadRequest() throws Exception {
        SlingHttpServletRequest broken = mock(SlingHttpServletRequest.class);
        when(broken.getReader()).thenThrow(new IOException("stream closed"));

        assertEquals("Unable to read the request body.",
                assertThrows(ApiException.class, () -> RequestGuard.readBody(broken)).getMessage());
    }

    private static SlingHttpServletRequest request(String contentType, String csrf, String origin) {
        SlingHttpServletRequest request = mock(SlingHttpServletRequest.class);
        when(request.getContentType()).thenReturn(contentType);
        when(request.getHeader("CSRF-Token")).thenReturn(csrf);
        when(request.getHeader("Origin")).thenReturn(origin);
        return request;
    }
}

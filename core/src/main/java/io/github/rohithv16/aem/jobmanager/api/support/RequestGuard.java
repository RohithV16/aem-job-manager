package io.github.rohithv16.aem.jobmanager.api.support;

import org.apache.sling.api.SlingHttpServletRequest;

import javax.servlet.http.HttpServletRequest;
import java.net.URI;

/**
 * Request-level guards shared by the servlets. AEM's Granite CSRF filter is the primary
 * defence for authenticated POSTs; these checks add origin and content-type constraints so a
 * mistakenly excluded endpoint cannot be abused by a cross-site form post.
 */
public final class RequestGuard {

    private static final String CSRF_HEADER = "CSRF-Token";
    private static final int MAX_BODY_BYTES = 16 * 1024;

    private RequestGuard() {
    }

    public static void requirePost(SlingHttpServletRequest request) {
        String contentType = request.getContentType();
        if (contentType == null || !contentType.toLowerCase(java.util.Locale.ROOT).startsWith("application/json")) {
            throw ApiException.badRequest("POST bodies must use application/json.");
        }
        requireWrite(request);
    }

    /**
     * The guard every write shares: CSRF token and same-origin. A body-less write (a DELETE, a
     * revoke) has no JSON content type to check, so it uses this rather than {@link #requirePost}.
     */
    public static void requireWrite(SlingHttpServletRequest request) {
        if (request.getHeader(CSRF_HEADER) == null || request.getHeader(CSRF_HEADER).isBlank()) {
            throw ApiException.forbidden("A CSRF token is required for write operations.");
        }
        requireSameOrigin(request);
    }

    public static String readBody(SlingHttpServletRequest request) {
        try (var reader = request.getReader()) {
            StringBuilder body = new StringBuilder();
            char[] buffer = new char[2048];
            int total = 0;
            int read;
            while ((read = reader.read(buffer)) != -1) {
                total += read;
                if (total > MAX_BODY_BYTES) {
                    throw ApiException.badRequest("Request body is too large.");
                }
                body.append(buffer, 0, read);
            }
            return body.toString();
        } catch (ApiException exception) {
            throw exception;
        } catch (Exception exception) {
            throw ApiException.badRequest("Unable to read the request body.");
        }
    }

    private static void requireSameOrigin(HttpServletRequest request) {
        String origin = request.getHeader("Origin");
        if (origin == null || origin.isBlank() || "null".equalsIgnoreCase(origin)) {
            // Non-browser clients and same-origin navigations may omit Origin. The CSRF header
            // remains mandatory, so this is not a bypass for a browser form post.
            return;
        }
        try {
            URI uri = URI.create(origin);
            String originHost = uri.getHost();
            // Host is what the browser actually addressed and cannot be set by page script;
            // X-Forwarded-Host is client-controlled when AEM is reached without the dispatcher,
            // so it is only a fallback when no Host header was sent.
            String requestHost = firstNonBlank(request.getHeader("Host"),
                    request.getHeader("X-Forwarded-Host"), request.getServerName());
            if (originHost == null || requestHost == null) {
                throw ApiException.forbidden("The request origin is not allowed.");
            }
            if (!originHost.equalsIgnoreCase(hostOnly(requestHost))) {
                throw ApiException.forbidden("Cross-origin write operations are not allowed.");
            }
        } catch (IllegalArgumentException exception) {
            throw ApiException.forbidden("The request origin is not valid.");
        }
    }

    /**
     * Strips the port, keeping IPv6 literals intact: {@code [::1]:4502} becomes {@code [::1]}.
     */
    private static String hostOnly(String value) {
        String trimmed = value.trim();
        if (trimmed.startsWith("[")) {
            int end = trimmed.indexOf(']');
            return end > 0 ? trimmed.substring(0, end + 1) : trimmed;
        }
        int colon = trimmed.indexOf(':');
        return colon > 0 ? trimmed.substring(0, colon) : trimmed;
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }
}

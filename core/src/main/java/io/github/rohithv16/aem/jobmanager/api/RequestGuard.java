package io.github.rohithv16.aem.jobmanager.api;

import org.apache.sling.api.SlingHttpServletRequest;

import javax.servlet.http.HttpServletRequest;
import java.net.URI;

/**
 * Request-level guards shared by the servlets. AEM's Granite CSRF filter is the primary
 * defence for authenticated POSTs; these checks add origin and content-type constraints so a
 * mistakenly excluded servlet path cannot be abused by a cross-site form post.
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
            String requestHost = firstNonBlank(request.getHeader("X-Forwarded-Host"), request.getHeader("Host"),
                    request.getServerName());
            if (uri.getHost() == null || requestHost == null) {
                throw ApiException.forbidden("The request origin is not allowed.");
            }
            String forwardedHost = requestHost.split(":")[0];
            if (!uri.getHost().equalsIgnoreCase(forwardedHost)) {
                throw ApiException.forbidden("Cross-origin write operations are not allowed.");
            }
        } catch (IllegalArgumentException exception) {
            throw ApiException.forbidden("The request origin is not valid.");
        }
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

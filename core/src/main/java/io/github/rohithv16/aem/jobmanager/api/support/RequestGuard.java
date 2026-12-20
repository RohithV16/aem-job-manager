package io.github.rohithv16.aem.jobmanager.api.support;

import org.apache.sling.api.SlingHttpServletRequest;

import javax.servlet.http.HttpServletRequest;
import java.net.URI;
import java.util.Locale;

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
        String mediaType = contentType == null ? null
                : contentType.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
        if (!"application/json".equals(mediaType)) {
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
            throw new ApiException(403, "CSRF_INVALID",
                    "A CSRF token is required for write operations.");
        }
        requireSameOrigin(request);
    }

    public static String readBody(SlingHttpServletRequest request) {
        try (var reader = request.getReader()) {
            StringBuilder body = new StringBuilder();
            char[] buffer = new char[2048];
            int bytes = 0;
            boolean pendingHighSurrogate = false;
            int read;
            while ((read = reader.read(buffer)) != -1) {
                for (int index = 0; index < read; index++) {
                    char character = buffer[index];
                    Utf8Count count = utf8Count(character, bytes, pendingHighSurrogate);
                    bytes = count.bytes();
                    pendingHighSurrogate = count.pendingHighSurrogate();
                    if (bytes > MAX_BODY_BYTES) {
                        throw ApiException.badRequest("Request body is too large.");
                    }
                }
                body.append(buffer, 0, read);
            }
            if (pendingHighSurrogate) {
                bytes += 3;
            }
            if (bytes > MAX_BODY_BYTES) {
                throw ApiException.badRequest("Request body is too large.");
            }
            return body.toString();
        } catch (ApiException exception) {
            throw exception;
        } catch (Exception exception) {
            throw ApiException.badRequest("Unable to read the request body.");
        }
    }

    private record Utf8Count(int bytes, boolean pendingHighSurrogate) {
    }

    private static Utf8Count utf8Count(char character, int bytes,
                                       boolean pendingHighSurrogate) {
        if (pendingHighSurrogate) {
            if (Character.isLowSurrogate(character)) {
                return new Utf8Count(bytes + 4, false);
            }
            bytes += 3;
        }
        if (Character.isHighSurrogate(character)) {
            return new Utf8Count(bytes, true);
        }
        if (Character.isLowSurrogate(character)) {
            return new Utf8Count(bytes + 3, false);
        }
        if (character < 0x80) {
            return new Utf8Count(bytes + 1, false);
        }
        if (character < 0x800) {
            return new Utf8Count(bytes + 2, false);
        }
        return new Utf8Count(bytes + 3, false);
    }

    private static void requireSameOrigin(HttpServletRequest request) {
        String origin = request.getHeader("Origin");
        if (origin == null || origin.isBlank()) {
            // Non-browser clients and same-origin navigations may omit Origin. The CSRF header
            // remains mandatory, so this is not a bypass for a browser form post.
            return;
        }
        if ("null".equalsIgnoreCase(origin.trim())) {
            // An opaque origin (sandboxed iframe / data: URL) is not same-origin; never treat it
            // as absent.
            throw ApiException.forbidden("The request origin is not allowed.");
        }
        try {
            URI uri = URI.create(origin.trim());
            validateSameOrigin(request, uri);
        } catch (ApiException exception) {
            throw exception;
        } catch (IllegalArgumentException exception) {
            throw ApiException.forbidden("The request origin is not valid.");
        }
    }

    private record RequestInfo(String scheme, String host, int port) {
    }

    private static void validateSameOrigin(HttpServletRequest request, URI uri) {
        String originScheme = uri.getScheme();
        String originHost = uri.getHost();
        int originPort = uri.getPort();
        if (!validOriginScheme(originScheme) || originHost == null) {
            throw ApiException.forbidden("The request origin is not allowed.");
        }
        RequestInfo requestInfo = requestInfo(request, originScheme);
        int effectiveOriginPort = originPort > 0 ? originPort : defaultPort(originScheme);
        if (requestInfo.host() == null
                || !normalizeHost(originHost).equalsIgnoreCase(normalizeHost(requestInfo.host()))
                || !originScheme.equalsIgnoreCase(requestInfo.scheme())
                || effectiveOriginPort != requestInfo.port()) {
            throw ApiException.forbidden("Cross-origin write operations are not allowed.");
        }
    }

    private static boolean validOriginScheme(String scheme) {
        return scheme != null
                && ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme));
    }

    private static RequestInfo requestInfo(HttpServletRequest request, String originScheme) {
        String authority = firstNonBlank(request.getHeader("Host"),
                request.getHeader("X-Forwarded-Host"));
        String host;
        Integer port = null;
        if (authority != null) {
            HostPort parsed = parseAuthority(authority.trim());
            host = parsed.host();
            port = parsed.port();
        } else {
            host = request.getServerName();
        }
        String scheme = request.getScheme();
        if (scheme == null || scheme.isBlank()) {
            // Never synthesize the scheme from the attacker-controlled Origin header.
            scheme = null;
        }
        int effectivePort;
        if (port != null && port > 0) {
            effectivePort = port;
        } else if (authority != null && defaultPort(scheme) > 0) {
            // A Host header without a port carries the scheme's default port.
            effectivePort = defaultPort(scheme);
        } else {
            int serverPort = request.getServerPort();
            effectivePort = serverPort > 0 ? serverPort : defaultPort(scheme);
        }
        return new RequestInfo(scheme, host, effectivePort);
    }

    private record HostPort(String host, Integer port) {
    }

    private static HostPort parseAuthority(String authority) {
        String host;
        Integer port = null;
        if (authority.startsWith("[")) {
            int close = authority.indexOf(']');
            if (close > 0) {
                host = authority.substring(0, close + 1);
                if (close + 1 < authority.length() && authority.charAt(close + 1) == ':') {
                    port = parsePort(authority.substring(close + 2));
                }
            } else {
                host = authority;
            }
        } else {
            int firstColon = authority.indexOf(':');
            int lastColon = authority.lastIndexOf(':');
            if (firstColon > 0 && firstColon == lastColon) {
                host = authority.substring(0, firstColon);
                port = parsePort(authority.substring(firstColon + 1));
            } else {
                host = authority;
            }
        }
        return new HostPort(host, port);
    }

    private static Integer parsePort(String value) {
        try {
            int port = Integer.parseInt(value.trim());
            if (port < 1 || port > 65535) {
                throw new NumberFormatException("port out of range");
            }
            return port;
        } catch (NumberFormatException exception) {
            throw ApiException.forbidden("The request host is not valid.");
        }
    }

    private static int defaultPort(String scheme) {
        if ("https".equalsIgnoreCase(scheme)) {
            return 443;
        }
        if ("http".equalsIgnoreCase(scheme)) {
            return 80;
        }
        return -1;
    }

    private static String normalizeHost(String host) {
        String trimmed = host.trim();
        if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
            return trimmed.substring(1, trimmed.length() - 1);
        }
        return trimmed;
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

package io.github.rohithv16.aem.jobmanager.api.support;

import org.apache.sling.api.SlingHttpServletRequest;
import org.apache.sling.api.SlingHttpServletResponse;
import org.apache.sling.api.resource.ResourceResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * One correlation id per request, carried everywhere the request is described.
 *
 * <p>/: the server generates an unguessable UUID for every request as
 * {@code metadata.requestId}. A client-supplied {@code X-AJM-Request-Id} is <em>never</em> used as
 * the audit record's identity (which would let a caller reuse or forge correlation IDs); when it
 * matches a bounded charset and length it is preserved separately as
 * {@code metadata.clientRequestId}. The server UUID is echoed in the response header, the SLF4J
 * MDC, the one JSON access-log line and the audit metadata, so an operator quoting the response
 * header finds the exact audit row.</p>
 *
 * <p>The id is only ever a value - it is never turned into a path, a node name or a query - so a
 * hostile value cannot escape into the repository.</p>
 */
public final class RequestCorrelation {

    static final String HEADER = "X-AJM-Request-Id";
    static final String ATTRIBUTE = "io.github.rohithv16.aem.jobmanager.requestId";
    static final String CLIENT_ATTRIBUTE = "io.github.rohithv16.aem.jobmanager.clientRequestId";
    static final String FILTER_OWNED = "io.github.rohithv16.aem.jobmanager.requestCorrelationFilterOwned";
    static final int MAX_LENGTH = 64;

    /**
     * Accepted client ids: letters, digits and the three separators an upstream tracer normally
     * uses, starting with an alphanumeric. No whitespace, no slash, no control characters.
     */
    private static final Pattern SAFE = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._:-]{0,63}$");

    private static final Logger LOG = LoggerFactory.getLogger("io.github.rohithv16.aem.jobmanager.access");

    /** The label used when a value is not known yet: before authentication, before a tier probe. */
    private static final String UNKNOWN = "unknown";
    /** The operation label for the CSV export, whether it arrives as an extension or a selector. */
    private static final String EXPORT = "export";
    private static final String OTHER = "other";
    /** Fixed endpoint operation allowlist for the access log's operation label. */
    private static final Set<String> OPERATIONS = Set.of(
            "meta", "health", "stats", "audit", "list", "detail", "explain", "action",
            "elevation", "quarantine", "queue", "diagnostics", "attestation", "views",
            "trigger", EXPORT, OTHER);

    static final String MDC_REQUEST_ID = "ajmRequestId";
    static final String MDC_ACTOR = "ajmActor";
    static final String MDC_OPERATION = "ajmOperation";
    static final String MDC_OUTCOME = "ajmOutcome";
    static final String MDC_DURATION = "ajmDurationMs";
    static final String MDC_INSTANCE = "ajmInstanceId";
    static final String MDC_TIER = "ajmTier";

    private RequestCorrelation() {
    }

    /** @return the value when it is safe to echo, otherwise {@code null} */
    static String sanitize(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || trimmed.length() > MAX_LENGTH) {
            return null;
        }
        return SAFE.matcher(trimmed).matches() ? trimmed : null;
    }

        /** The server-generated correlation id: unique per request, independent of client input. */
    static String resolve(SlingHttpServletRequest request) {
        return UUID.randomUUID().toString();
    }

    /** @return the value when it is safe to echo, otherwise {@code null} */
    static String clientRequestId(SlingHttpServletRequest request) {
        return request == null ? null : sanitize(request.getHeader(HEADER));
    }

    /**
     * Establishes the id for this request and returns it. Idempotent: a second call inside the
     * same request (for example a model and a servlet in one dispatch) reuses the first id.
     * The response header carries the server UUID (not the client trace), so quoting it always
     * identifies one audit row.
     */
    static String begin(SlingHttpServletRequest request, SlingHttpServletResponse response) {
        String existing = attribute(request);
        if (existing != null) {
            return existing;
        }
        String id = resolve(request);
        // `resolve` tolerates a null request (a unit test or a non-servlet dispatch), so `begin` must
        // not assume one is there: the id is still worth returning.
        if (request != null) {
            request.setAttribute(ATTRIBUTE, id);
            String clientTrace = clientRequestId(request);
            if (clientTrace != null) {
                request.setAttribute(CLIENT_ATTRIBUTE, clientTrace);
            }
        }
        // Set before anything else can fail, so even a 401 carries the id.
        if (response != null) {
            response.setHeader(HEADER, id);
        }
        putMdc(id, request);
        return id;
    }

    public static String id(SlingHttpServletRequest request) {
        String value = attribute(request);
        return value == null ? "" : value;
    }

    /**
     * Adds the server request id (and a valid client trace id separately) to an audit record's
     * metadata without overwriting a caller's value.
     */
    static Map<String, String> stamp(SlingHttpServletRequest request, Map<String, String> metadata) {
        Map<String, String> copy = metadata == null
                ? new LinkedHashMap<>() : new LinkedHashMap<>(metadata);
        String id = id(request);
        if (!id.isEmpty()) {
            copy.putIfAbsent("requestId", id);
        }
        Object clientTrace = request == null ? null : request.getAttribute(CLIENT_ATTRIBUTE);
        if (clientTrace instanceof String text && !text.isBlank()) {
            copy.putIfAbsent("clientRequestId", text);
        }
        return copy;
    }

    /** Emits the one JSON line for this request and clears the MDC. */
    static void complete(SlingHttpServletRequest request, SlingHttpServletResponse response,
                         String operation, String tier, String instanceId, long startedMs) {
        String id = id(request);
        long duration = Math.max(0L, System.currentTimeMillis() - startedMs);
        int status = response == null ? 0 : response.getStatus();
        String outcome = outcome(status);
        try {
            // The actor is resolved after the chain, when authentication has run. Capturing
            // it at filter entry produced "unknown"/"anonymous" on application log lines.
            String actor = actor(request);
            MDC.put(MDC_ACTOR, actor);
            MDC.put(MDC_OUTCOME, outcome);
            MDC.put(MDC_DURATION, Long.toString(duration));
            MDC.put(MDC_TIER, tier == null ? UNKNOWN : tier);
            MDC.put(MDC_INSTANCE, instanceId == null ? UNKNOWN : instanceId);
            // DEBUG keeps routine polling out of the default INFO log. The line is built only
            // when the logger is enabled for it.
            if (LOG.isDebugEnabled()) {
                LOG.debug(line(new Access(id, actor, operation, outcome, status, duration, tier,
                        instanceId, path(request))));
            }
        } catch (RuntimeException exception) {
            // Logging must never fail a request. This is the only place that could throw.
            LOG.debug("Unable to write the access log line", exception);
        } finally {
            clearMdc();
        }
    }

    static void clearMdc() {
        MDC.remove(MDC_REQUEST_ID);
        MDC.remove(MDC_ACTOR);
        MDC.remove(MDC_OPERATION);
        MDC.remove(MDC_OUTCOME);
        MDC.remove(MDC_DURATION);
        MDC.remove(MDC_INSTANCE);
        MDC.remove(MDC_TIER);
    }

    static String outcome(int status) {
        if (status >= 200 && status < 400) {
            return "success";
        }
        if (status == 401 || status == 403) {
            return "denied";
        }
        if (status >= 500) {
            return "error";
        }
        if (status >= 400) {
            return "client_error";
        }
        return UNKNOWN;
    }

    /** The operation label, derived from the last path segment and never from a query string. */
    static String operation(String path) {
        if (path == null || path.isEmpty()) {
            return OTHER;
        }
        String last = path.substring(path.lastIndexOf('/') + 1);
        int dot = last.indexOf('.');
        if (dot > 0) {
            last = last.substring(0, dot);
        }
        return OPERATIONS.contains(last) ? last : OTHER;
    }

    /**
     * The request's own selectors/extension decide the label, because the CSV servlets are
     * bound to the same resource type as the JSON reads. {@code /api/list.csv} used to resolve to
     * {@code list}, so the {@code export} bucket could never be incremented.
     */
    static String operationFor(SlingHttpServletRequest request) {
        if (request == null) {
            // The null-tolerant path in `begin()`/`resolve()` reaches here with no request; there is
            // no selector to read, so the label is the neutral one.
            return OTHER;
        }
        try {
            String extension = request.getRequestPathInfo() == null ? null
                    : request.getRequestPathInfo().getExtension();
            if ("csv".equalsIgnoreCase(extension)) {
                return EXPORT;
            }
            String[] selectors = request.getRequestPathInfo() == null ? null
                    : request.getRequestPathInfo().getSelectors();
            if (selectors != null) {
                for (String selector : selectors) {
                    if (EXPORT.equalsIgnoreCase(selector)) {
                        return EXPORT;
                    }
                }
            }
        } catch (RuntimeException exception) {
            // Fall through to the path-derived label.
        }
        return operation(path(request));
    }

    /**
     * One access-log line, as a value. Nine positional fields on a call site invite the actor and
     * the tier to be swapped without a compile error; a record cannot be read in the wrong order.
     */
    record Access(String requestId, String actor, String operation, String outcome, int status,
                  long durationMs, String tier, String instanceId, String path) {
    }

    static String line(Access access) {
        StringBuilder json = new StringBuilder(320);
        json.append('{');
        field(json, "ts", Instant.now().toString(), true);
        field(json, "level", "DEBUG", false);
        field(json, "logger", "io.github.rohithv16.aem.jobmanager.access", false);
        field(json, "msg", "api.request", false);
        field(json, "requestId", access.requestId(), false);
        field(json, "actor", access.actor(), false);
        field(json, "operation", access.operation(), false);
        field(json, "outcome", access.outcome(), false);
        json.append(",\"status\":").append(access.status());
        json.append(",\"durationMs\":").append(access.durationMs());
        field(json, "tier", access.tier(), false);
        field(json, "instanceId", access.instanceId(), false);
        field(json, "path", access.path(), false);
        json.append('}');
        return json.toString();
    }

    private static void field(StringBuilder json, String name, String value, boolean first) {
        if (!first) {
            json.append(',');
        }
        json.append('"').append(name).append("\":\"").append(escape(value)).append('"');
    }

    /** Minimal JSON string escaping: this line must parse even when a path contains a quote. */
    static String escape(String value) {
        if (value == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(value.length() + 8);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format(java.util.Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.toString();
    }

    private static void putMdc(String id, SlingHttpServletRequest request) {
        try {
            MDC.put(MDC_REQUEST_ID, id);
            // The actor is intentionally not set here; it is set in complete(), after the
            // request chain has authenticated.
            MDC.put(MDC_OPERATION, operationFor(request));
        } catch (RuntimeException exception) {
            LOG.debug("Unable to populate the MDC", exception);
        }
    }

    private static String attribute(SlingHttpServletRequest request) {
        if (request == null) {
            return null;
        }
        Object value = request.getAttribute(ATTRIBUTE);
        return value instanceof String text && !text.isBlank() ? text : null;
    }

    private static String actor(SlingHttpServletRequest request) {
        if (request == null) {
            return UNKNOWN;
        }
        try {
            // getResourceResolver() is null for a request that has not been bound to a repository
            // resource — a unit-test stand-in, or a dispatch that never reached Sling.
            ResourceResolver resolver = request.getResourceResolver();
            String user = resolver == null ? null : resolver.getUserID();
            return user == null || user.isBlank() ? UNKNOWN : user;
        } catch (RuntimeException exception) {
            return UNKNOWN;
        }
    }

    private static String path(SlingHttpServletRequest request) {
        if (request == null) {
            return "";
        }
        try {
            String path = request.getRequestPathInfo() == null ? null
                    : request.getRequestPathInfo().getResourcePath();
            return path == null ? "" : path;
        } catch (RuntimeException exception) {
            return "";
        }
    }
}


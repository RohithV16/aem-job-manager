package io.github.rohithv16.aem.jobmanager.api.support;

import io.github.rohithv16.aem.jobmanager.api.service.ConsoleContext;
import io.github.rohithv16.aem.jobmanager.security.ElevationService;

import io.github.rohithv16.aem.jobmanager.audit.AuditEvent;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.security.Identity;
import io.github.rohithv16.aem.jobmanager.security.TopicPolicy;
import io.github.rohithv16.aem.jobmanager.util.Json;
import org.apache.sling.api.SlingHttpServletRequest;
import org.apache.sling.api.SlingHttpServletResponse;
import org.apache.sling.api.resource.ResourceResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Shared plumbing for the console API whether the endpoint is exposed as a Sling Models exporter
 * or as a resource-type bound servlet.
 *
 * <p>Sling Models cannot extend {@code ApiServlet}, so the request guards, response envelopes and
 * audit helpers live here as statics and both layers delegate to them. Keeping one copy matters:
 * the 401/403 handling and the {@code no-store} headers must not drift between the exporter reads
 * and the servlet writes.</p>
 */
public final class ApiSupport {

    private static final Logger LOG = LoggerFactory.getLogger(ApiSupport.class);

    /**
     * The one 403 body for "you are not in a console group". It names the exact configuration keys
     * because a BYO deployment has no conventional names to guess: the fix is a group name in
     * viewerGroups/operatorGroups/adminGroups, not membership of a group this add-on used to ship.
     */
    static final String NOT_MEMBER_MESSAGE =
            "Your user is not a member of any group listed in viewerGroups, operatorGroups or "
            + "adminGroups in the AEM Job Manager OSGi configuration. Ask an administrator to add "
            + "your group to viewerGroups, or to add you to a group already listed there.";

    /** Request attribute set by the filter after it has checked the rate limit for this dispatch. */
    static final String RATE_CHECKED_ATTRIBUTE =
            "io.github.rohithv16.aem.jobmanager.rateLimitChecked";

    private static final long RATE_WINDOW_MS = 60_000L;
    private static final int SCAN_LIMIT = 60;
    private static final int EXPORT_LIMIT = 30;
    private static final int WRITE_LIMIT = 30;
    private static final String EXPORT_CATEGORY = "export";
    private static final Object NO_CONTEXT = new Object();
    private static final Map<Object, Map<String, Window>> RATE_WINDOWS =
            Collections.synchronizedMap(new WeakHashMap<>());

    private static final class Window {
        long startedAt;
        int count;
    }

    private ApiSupport() {
    }

    /**
     * Lightweight per-user fixed-window guard for expensive reads (job scans and statistics),
     * CSV/attestation exports and writes. The keys are scoped to the console context so
     * a unit test with a fresh context starts clean, and a missing context still shares a guard.
     */
    static void enforceRateLimit(SlingHttpServletRequest request, ConsoleContext context) {
        if (request == null) {
            return;
        }
        String userId;
        try {
            ResourceResolver resolver = request.getResourceResolver();
            userId = resolver == null ? null : resolver.getUserID();
        } catch (RuntimeException exception) {
            return;
        }
        if (userId == null || userId.isBlank() || "anonymous".equals(userId)) {
            return;
        }
        String category = rateCategory(request);
        int limit = switch (category) {
            case EXPORT_CATEGORY -> EXPORT_LIMIT;
            case "write" -> WRITE_LIMIT;
            default -> SCAN_LIMIT;
        };
        Object scope = context == null ? NO_CONTEXT : context;
        Map<String, Window> buckets;
        synchronized (RATE_WINDOWS) {
            buckets = RATE_WINDOWS.computeIfAbsent(scope, key -> new HashMap<>());
        }
        long now = System.currentTimeMillis();
        synchronized (buckets) {
            if (buckets.size() > 32) {
                buckets.entrySet().removeIf(entry -> now - entry.getValue().startedAt >= RATE_WINDOW_MS);
            }
            String key = userId.toLowerCase(Locale.ROOT) + "|" + category;
            Window window = buckets.get(key);
            if (window == null || now - window.startedAt >= RATE_WINDOW_MS) {
                window = new Window();
                window.startedAt = now;
                buckets.put(key, window);
            }
            window.count++;
            if (window.count > limit) {
                long retryAfter = Math.max(1L,
                        (RATE_WINDOW_MS - (now - window.startedAt) + 999L) / 1000L);
                throw new ApiException(429, "TOO_MANY_REQUESTS",
                        "Too many requests for this user; retry after " + retryAfter + " seconds.");
            }
        }
    }

    private static String rateCategory(SlingHttpServletRequest request) {
        String method = request.getMethod();
        if (method != null && !"GET".equalsIgnoreCase(method)
                && !"HEAD".equalsIgnoreCase(method) && !"OPTIONS".equalsIgnoreCase(method)) {
            return "write";
        }
        String operation = RequestCorrelation.operationFor(request);
        if (EXPORT_CATEGORY.equals(operation)) {
            return EXPORT_CATEGORY;
        }
        // Every console API read is bounded per user, including quarantine, attestation, trigger
        // templates and saved views. A new endpoint must not silently bypass the guard.
        return "scan";
    }

    /** Explicit administrator predicate; do not use canViewAudit as a proxy for admin actions. */
    public static boolean isAdmin(JobDtos.Capabilities capabilities) {
        return capabilities != null && "admin".equals(capabilities.role());
    }

    public static JobDtos.Capabilities requireView(SlingHttpServletRequest request, ConsoleContext context) {
        // F6.2: every API request gets one correlation id, before any guard can refuse it, so the
        // response header, the access log and an audit row carry the same value. The request filter
        // normally establishes it (with the response header); this call stays as an idempotent,
        // reuse-safe fallback for direct dispatches and tests.
        if (request == null) {
            throw ApiException.unauthorized();
        }
        RequestCorrelation.begin(request, null);
        if (!Boolean.TRUE.equals(request.getAttribute(RATE_CHECKED_ATTRIBUTE))) {
            enforceRateLimit(request, context);
        }
        ResourceResolver resolver = request.getResourceResolver();
        String userId = resolver == null ? null : resolver.getUserID();
        if (userId == null || "anonymous".equals(userId)) {
            throw ApiException.unauthorized();
        }
        Identity identity = Identity.resolve(request, context == null ? null : context.settings());
        JobDtos.Capabilities capabilities = context.capabilities(request.getResourceResolver());
        if (!capabilities.canView()) {
            throw ApiException.forbidden(NOT_MEMBER_MESSAGE);
        }
        // F7.5: an impersonated session is always read-only. Safe reads are unaffected, so the
        // banner and the audit trail stay reachable while the session cannot act.
        if (!isReadMethod(request.getMethod()) && identity.impersonating()) {
            throw new ApiException(403, "IMPERSONATED_WRITE_BLOCKED",
                    "Writes are disabled while impersonating '" + identity.effectiveUser()
                            + "'. End the impersonation to resume writes.");
        }
        if (identity.impersonating()) {
            // Capabilities/actions/explain answers must tell the UI and API callers the same
            // read-only truth the write gate enforces, not just block the POST itself.
            capabilities = readOnly(capabilities);
        }
        return capabilities;
    }

    /** Narrows capabilities to the view-only shape an impersonated session is allowed. */
    public static JobDtos.Capabilities readOnly(JobDtos.Capabilities capabilities) {
        if (capabilities == null) {
            return JobDtos.Capabilities.none();
        }
        if (!capabilities.canView()) {
            return capabilities;
        }
        return new JobDtos.Capabilities(capabilities.role(), true,
                false, false, false, false, capabilities.canViewAudit(),
                capabilities.readOnlyMode(), false, capabilities.topicPrefixes());
    }

    private static boolean isReadMethod(String method) {
        return "GET".equalsIgnoreCase(method)
                || "HEAD".equalsIgnoreCase(method)
                || "OPTIONS".equalsIgnoreCase(method);
    }

    static void writeJson(SlingHttpServletResponse response, int status, Object body) throws IOException {
        response.setStatus(status);
        response.setCharacterEncoding("UTF-8");
        response.setContentType("application/json");
        Json.MAPPER.writeValue(response.getWriter(), body);
    }

    static void writeError(SlingHttpServletResponse response, ApiException exception) throws IOException {
        // F8.x: the no-store directive is promised for every API response, including the ones that
        // are refused before an endpoint reaches its own noStore(response) call.
        noStore(response);
        Map<String, Object> error = new java.util.LinkedHashMap<>();
        error.put("code", exception.code());
        error.put("message", exception.getMessage());
        writeJson(response, exception.status(), Map.of("error", error));
    }

    /**
     * The topic decision every write must make. {@code JobActionPolicy} makes it for job actions;
     * redrive reaches Sling through its own path and was the gate that forgot, so an operator
     * scoped to {@code com/payments} could act on {@code com/hr}.
     */
    public static void requireTopic(JobDtos.Capabilities capabilities, String topic) {
        if (capabilities == null
                || !TopicPolicy.allows(capabilities.topicPrefixes(), topic)) {
            throw new ApiException(403, "TOPIC_NOT_PERMITTED",
                    "This job is outside the topics your role may operate on.");
        }
    }

    static void handle(SlingHttpServletResponse response, Exception exception) throws IOException {
        if (exception instanceof ApiException apiException) {
            writeError(response, apiException);
            return;
        }
        LOG.error("Unhandled jobs console API error", exception);
        writeError(response, new ApiException(500, "INTERNAL_ERROR", "The request could not be completed."));
    }

    /**
     * The single cache directive for every API response, read or write. Both halves matter:
     * {@code no-store} keeps the response out of caches, {@code private} keeps a shared proxy from
     * storing a per-operator answer even if a cache ignores {@code no-store}.
     */
    public static void noStore(SlingHttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store, private");
        response.setHeader("X-Content-Type-Options", "nosniff");
    }

    /**
     * The write endpoints' JSON body, parsed once.
     *
     * <p>Four servlets had their own copy of this ten-line block; a copy that drifts changes what
     * "invalid body" means per endpoint. An absent or blank body is an empty map, not an error,
     * because several writes legitimately send none.</p>
     */
    public static Map<String, Object> readPayload(SlingHttpServletRequest request) {
        try {
            String raw = RequestGuard.readBody(request);
            if (raw == null || raw.isBlank()) {
                return Map.of();
            }
            Map<String, Object> payload = Json.MAPPER.readValue(raw,
                    new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() { });
            if (payload == null) {
                throw ApiException.badRequest("The request body must be a JSON object.");
            }
            return payload;
        } catch (IOException exception) {
            throw ApiException.badRequest("The request body is not valid JSON.");
        }
    }

    public static String userId(SlingHttpServletRequest request) {
        String userId = request.getResourceResolver().getUserID();
        return userId == null ? "unknown" : userId;
    }

    static String remoteIp(SlingHttpServletRequest request) {
        String remote = request.getRemoteAddr();
        return remote == null || remote.isBlank() ? "unknown" : remote;
    }

    static String userAgent(SlingHttpServletRequest request) {
        String userAgent = request.getHeader("User-Agent");
        if (userAgent == null) {
            return null;
        }
        return userAgent.length() > 300 ? userAgent.substring(0, 300) : userAgent;
    }

    /**
     * H3: every servlet-layer write made while a break-glass grant was live names that grant, so an
     * auditor can attribute it without correlating timestamps. The grant is the caller's own: it is
     * read for the session user, never for "whoever holds one".
     */
    private static Map<String, String> withElevation(String userId, ConsoleContext context,
                                                     JobDtos.Capabilities capabilities,
                                                     Map<String, String> metadata) {
        Map<String, String> copy = metadata == null
                ? new java.util.LinkedHashMap<>() : new java.util.LinkedHashMap<>(metadata);
        if (context != null) {
            copy.putIfAbsent("environment", context.environment().stamp());
            copy.putIfAbsent("tier", context.tierName());
        }
        ElevationService elevation = context == null ? null : context.elevation();
        boolean admin = capabilities != null && "admin".equals(capabilities.role());
        ElevationService.State state = elevation == null || userId == null || userId.isBlank() || !admin
                ? null : elevation.active(userId);
        if (state != null) {
            if (state.id() != null && !state.id().isBlank()) {
                copy.putIfAbsent("elevation", state.id());
            }
            if (state.userId() != null && !state.userId().isBlank()) {
                copy.putIfAbsent("elevationActor", state.userId());
            }
        }
        return copy;
    }

    public static String param(SlingHttpServletRequest request, String name, String fallback) {
        String value = request.getParameter(name);
        return value == null || value.isBlank() ? fallback : value.trim();
    }

    static int intParam(SlingHttpServletRequest request, String name, int fallback) {
        try {
            return Integer.parseInt(param(request, name, Integer.toString(fallback)));
        } catch (NumberFormatException exception) {
            return fallback;
        }
    }

    /**
     * M1: null when the caller omitted the parameter or sent a non-integer, so the server default
     * can apply.
     */
    public static Integer optionalIntParam(SlingHttpServletRequest request, String name) {
        String value = request.getParameter(name);
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    static boolean booleanParam(SlingHttpServletRequest request, String name, boolean fallback) {
        String value = request.getParameter(name);
        return value == null ? fallback : Boolean.parseBoolean(value);
    }

    /**
     * F8.11: the link line in a notification. Only an explicit {@code relayConsoleUrl} is used;
     * the Host header is client-controlled and must never become a link in an outbound message.
     * A blank configuration therefore omits the link, and readiness warns about it.
     */
    public static String consoleUrl(ConsoleContext context) {
        JobManagerSettings settings = context == null ? null : context.settings();
        String configured = settings == null ? "" : settings.relayConsoleUrl();
        return configured == null || configured.isBlank() ? null : configured.trim();
    }

    public record AuditParameters(SlingHttpServletRequest request, ConsoleContext context,
                                  JobDtos.Capabilities capabilities, String action,
                                  String jobId, String topic, String outcome, String message,
                                  long started, Map<String, String> metadata) {
    }

    /**
     * @return true when the audit row was written. Write endpoints use this to fail closed.
     */
    public static boolean recordAudit(AuditParameters parameters) {
        SlingHttpServletRequest request = parameters.request();
        ConsoleContext context = parameters.context();
        JobDtos.Capabilities capabilities = parameters.capabilities();
        String action = parameters.action();
        String jobId = parameters.jobId();
        String topic = parameters.topic();
        String outcome = parameters.outcome();
        String message = parameters.message();
        long started = parameters.started();
        Map<String, String> metadata = parameters.metadata();
        try {
            JobManagerSettings settings = context == null ? null : context.settings();
            Identity identity = Identity.resolve(request, settings);
            // F7.5: both identities are stamped on every servlet-layer write, and the actor column
            // names both when impersonating, so a row can never be attributed to the impersonated
            // user alone.
            Map<String, String> stampedMetadata = new java.util.LinkedHashMap<>();
            if (metadata != null) {
                stampedMetadata.putAll(metadata);
            }
            identity.metadata().forEach(stampedMetadata::putIfAbsent);
            // F6.2: the audit row and the access log line must carry the same id, or neither
            // correlates with the other. Stamped here so every write path gets it for free.
            String sessionUser = request == null ? null : request.getResourceResolver().getUserID();
            Map<String, String> stamped = RequestCorrelation.stamp(request,
                    withElevation(sessionUser, context, capabilities, stampedMetadata));
            return context.audit(new AuditEvent(action, identity.actor(),
                    capabilities == null ? "none" : capabilities.role(),
                    jobId, topic, outcome, message, remoteIp(request), userAgent(request),
                    System.currentTimeMillis() - started, stamped,
                    System.currentTimeMillis()));
        } catch (RuntimeException exception) {
            LOG.warn("Audit write failed for {}", action, exception);
            return false;
        }
    }
}

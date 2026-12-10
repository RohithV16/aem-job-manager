package io.github.rohithv16.aem.jobmanager.api;

import io.github.rohithv16.aem.jobmanager.audit.AuditEvent;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.util.Json;
import org.apache.sling.api.SlingHttpServletRequest;
import org.apache.sling.api.SlingHttpServletResponse;
import org.apache.sling.api.servlets.SlingAllMethodsServlet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.servlet.ServletException;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Shared plumbing for the console API: authentication, role checks, error envelopes and audit.
 *
 * <p>Dependencies arrive through {@link ConsoleContext}; OSGi DS does not inject references
 * declared on a non-component superclass.</p>
 */
public abstract class ApiServlet extends SlingAllMethodsServlet {

    private static final Logger LOG = LoggerFactory.getLogger(ApiServlet.class);

    protected JobDtos.Capabilities requireView(SlingHttpServletRequest request, ConsoleContext context) {
        String userId = request.getResourceResolver().getUserID();
        if (userId == null || "anonymous".equals(userId)) {
            throw ApiException.unauthorized();
        }
        JobDtos.Capabilities capabilities = context.capabilities(request.getResourceResolver());
        if (!capabilities.canView()) {
            throw ApiException.forbidden("You are not a member of a Jobs console group.");
        }
        return capabilities;
    }

    protected JobManagerSettings settings(ConsoleContext context) {
        return context.settings();
    }

    protected String userId(SlingHttpServletRequest request) {
        String userId = request.getResourceResolver().getUserID();
        return userId == null ? "unknown" : userId;
    }

    protected void writeJson(SlingHttpServletResponse response, int status, Object body) throws IOException {
        response.setStatus(status);
        response.setCharacterEncoding("UTF-8");
        response.setContentType("application/json");
        Json.MAPPER.writeValue(response.getWriter(), body);
    }

    protected void writeError(SlingHttpServletResponse response, ApiException exception) throws IOException {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", exception.code());
        error.put("message", exception.getMessage());
        writeJson(response, exception.status(), Map.of("error", error));
    }

    protected void handle(SlingHttpServletResponse response, Exception exception) throws IOException {
        if (exception instanceof ApiException apiException) {
            writeError(response, apiException);
            return;
        }
        LOG.error("Unhandled jobs console API error", exception);
        writeError(response, new ApiException(500, "INTERNAL_ERROR", "The request could not be completed."));
    }

    protected void noStore(SlingHttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("X-Content-Type-Options", "nosniff");
    }

    protected void record(SlingHttpServletRequest request, ConsoleContext context,
                          JobDtos.Capabilities capabilities, String action,
                          String jobId, String topic, String outcome, String message, long started,
                          Map<String, String> metadata) {
        try {
            context.record(new AuditEvent(action, userId(request),
                    capabilities == null ? "none" : capabilities.role(),
                    jobId, topic, outcome, message, remoteIp(request), userAgent(request),
                    System.currentTimeMillis() - started, metadata, System.currentTimeMillis()));
        } catch (RuntimeException exception) {
            LOG.debug("Audit write failed for {}", action, exception);
        }
    }

    protected String remoteIp(SlingHttpServletRequest request) {
        String remote = request.getRemoteAddr();
        return remote == null || remote.isBlank() ? "unknown" : remote;
    }

    protected String userAgent(SlingHttpServletRequest request) {
        String userAgent = request.getHeader("User-Agent");
        if (userAgent == null) {
            return null;
        }
        return userAgent.length() > 300 ? userAgent.substring(0, 300) : userAgent;
    }

    protected String param(SlingHttpServletRequest request, String name, String fallback) {
        String value = request.getParameter(name);
        return value == null || value.isBlank() ? fallback : value.trim();
    }

    protected int intParam(SlingHttpServletRequest request, String name, int fallback) {
        try {
            return Integer.parseInt(param(request, name, Integer.toString(fallback)));
        } catch (NumberFormatException exception) {
            return fallback;
        }
    }

    protected boolean booleanParam(SlingHttpServletRequest request, String name, boolean fallback) {
        String value = request.getParameter(name);
        return value == null ? fallback : Boolean.parseBoolean(value);
    }

    protected void doGet(SlingHttpServletRequest request, SlingHttpServletResponse response)
            throws ServletException, IOException {
        response.sendError(405);
    }

    protected void doPost(SlingHttpServletRequest request, SlingHttpServletResponse response)
            throws ServletException, IOException {
        response.sendError(405);
    }
}

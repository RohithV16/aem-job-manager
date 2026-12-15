package io.github.rohithv16.aem.jobmanager.api.support;

import io.github.rohithv16.aem.jobmanager.api.service.ConsoleContext;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import org.apache.sling.api.SlingHttpServletRequest;
import org.apache.sling.api.SlingHttpServletResponse;
import org.apache.sling.api.servlets.SlingAllMethodsServlet;

import javax.servlet.ServletException;
import java.io.IOException;
import java.util.Map;

/**
 * Shared base for the remaining write endpoints, which are bound to a resource type rather than a
 * path.
 *
 * <p>Read endpoints are Sling Models exporters (see
 * {@link io.github.rohithv16.aem.jobmanager.api.model.JobApiExportModel},
 * {@link io.github.rohithv16.aem.jobmanager.api.model.MetaModel},
 * {@link io.github.rohithv16.aem.jobmanager.api.model.StatsModel},
 * {@link io.github.rohithv16.aem.jobmanager.api.model.AuditModel},
 * {@link io.github.rohithv16.aem.jobmanager.api.model.HealthModel}). Only requests that mutate state
 * need a servlet, and those are bound with {@code sling.servlet.resourceTypes} so no path-based
 * servlet remains in the bundle.</p>
 *
 * <p>Dependencies arrive through {@link ConsoleContext}; OSGi DS does not inject references declared
 * on a non-component superclass.</p>
 */
public abstract class ApiServlet extends SlingAllMethodsServlet {

    @Override
    public void service(SlingHttpServletRequest request, SlingHttpServletResponse response)
            throws ServletException, IOException {
        // F6.2: the request filter establishes the correlation id for the whole console API tree;
        // this begin stays as an idempotent fallback for direct dispatches (and tests) so every
        // write audit row and the response header carry it even when a guard refuses the request.
        RequestCorrelation.begin(request, response);
        super.service(request, response);
    }

    protected JobDtos.Capabilities requireView(SlingHttpServletRequest request, ConsoleContext context) {
        return ApiSupport.requireView(request, context);
    }

    protected JobManagerSettings settings(ConsoleContext context) {
        return context.settings();
    }

    protected String userId(SlingHttpServletRequest request) {
        return ApiSupport.userId(request);
    }

    protected void writeJson(SlingHttpServletResponse response, int status, Object body) throws IOException {
        ApiSupport.writeJson(response, status, body);
    }

    protected void writeError(SlingHttpServletResponse response, ApiException exception) throws IOException {
        ApiSupport.writeError(response, exception);
    }

    protected void handle(SlingHttpServletResponse response, Exception exception) throws IOException {
        ApiSupport.handle(response, exception);
    }

    protected void noStore(SlingHttpServletResponse response) {
        ApiSupport.noStore(response);
    }

    protected boolean record(SlingHttpServletRequest request, ConsoleContext context,
                          JobDtos.Capabilities capabilities, String action,
                          String jobId, String topic, String outcome, String message, long started,
                          Map<String, String> metadata) {
        return ApiSupport.record(request, context, capabilities, action, jobId, topic, outcome, message,
                started, metadata);
    }

    protected String remoteIp(SlingHttpServletRequest request) {
        return ApiSupport.remoteIp(request);
    }

    protected String userAgent(SlingHttpServletRequest request) {
        return ApiSupport.userAgent(request);
    }

    protected String param(SlingHttpServletRequest request, String name, String fallback) {
        return ApiSupport.param(request, name, fallback);
    }

    protected int intParam(SlingHttpServletRequest request, String name, int fallback) {
        return ApiSupport.intParam(request, name, fallback);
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

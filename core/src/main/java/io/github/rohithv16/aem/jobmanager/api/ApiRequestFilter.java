package io.github.rohithv16.aem.jobmanager.api;

import io.github.rohithv16.aem.jobmanager.audit.AuditEvent;
import io.github.rohithv16.aem.jobmanager.security.Identity;
import io.github.rohithv16.aem.jobmanager.service.ConsoleMetrics;
import io.github.rohithv16.aem.jobmanager.service.DeploymentProfileService;
import org.apache.sling.api.SlingHttpServletRequest;
import org.apache.sling.api.SlingHttpServletResponse;
import org.apache.sling.settings.SlingSettingsService;
import org.osgi.framework.FrameworkUtil;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;
import org.osgi.service.component.annotations.ReferencePolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.servlet.Filter;
import javax.servlet.FilterChain;
import javax.servlet.FilterConfig;
import javax.servlet.ServletException;
import javax.servlet.ServletRequest;
import javax.servlet.ServletResponse;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * F6.2 / F6.1: the one place a console API request is measured and logged.
 *
 * <p>Bound as a Sling request filter on the API subtree (not a servlet path, which the project
 * forbids). It runs before the model/servlet, so the correlation header is present even on a
 * 401/403, and after it, so the log line and the timer carry the real status and duration.</p>
 *
 * <p>Everything here fails soft: a filter that throws would break the console it is measuring.
 * Requests outside the console API tree are passed through untouched.</p>
 */
@Component(service = Filter.class, property = {
        "sling.filter.scope=REQUEST",
        "sling.filter.order=-700",
        "sling.filter.pattern=^/.*/jcr:content/api/.*$",
        "sling.filter.description=AEM Job Manager - request correlation and metrics"
})
public class ApiRequestFilter implements Filter {

    private static final Logger LOG = LoggerFactory.getLogger(ApiRequestFilter.class);

    @Reference
    private ConsoleMetrics metrics;

    /** Optional: a tier probe failure must not remove request correlation. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    private volatile DeploymentProfileService deployment;

    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    private volatile SlingSettingsService slingSettings;

    /**
     * Optional so a harness without the audit store still measures requests. This filter is the one
     * place that sees the status of every API request, whatever the verb, so it is where a refusal
     * (401/403) becomes an audit row — reads and writes alike.
     */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    private volatile ConsoleContext context;

    @Override
    public void init(FilterConfig filterConfig) {
        // no state
    }

    @Override
    public void doFilter(ServletRequest servletRequest, ServletResponse servletResponse,
                         FilterChain chain) throws IOException, ServletException {
        if (!(servletRequest instanceof SlingHttpServletRequest request)
                || !(servletResponse instanceof SlingHttpServletResponse response)) {
            chain.doFilter(servletRequest, servletResponse);
            return;
        }
        long started = System.currentTimeMillis();
        String operation = RequestCorrelation.operationFor(request);
        String tier = tier();
        String instanceId = instanceId();
        try {
            RequestCorrelation.begin(request, response);
        } catch (RuntimeException exception) {
            LOG.debug("Unable to establish a request id", exception);
        }
        try {
            chain.doFilter(servletRequest, servletResponse);
        } finally {
            try {
                String outcome = RequestCorrelation.outcome(response.getStatus());
                metrics.api(operation, tier, outcome, System.currentTimeMillis() - started);
                RequestCorrelation.complete(request, response, operation, tier, instanceId, started);
            } catch (RuntimeException exception) {
                LOG.debug("Unable to record the request", exception);
            }
            recordRefusal(request, response.getStatus(), operation, started);
        }
    }

    @Override
    public void destroy() {
        // no state
    }

    /**
     * Every 401/403 on the console API is a security event and is recorded, at any verb. Successful
     * reads are not (see {@code auditReadOperations}); a refusal is the half that must never be
     * lost, because it is the only trace of an attempt that was not allowed to happen.
     *
     * <p>Fail-soft by construction: the filter wraps a response that already exists, so a failed
     * audit write is logged and swallowed rather than turned into a 500.</p>
     */
    private void recordRefusal(SlingHttpServletRequest request, int status, String operation,
                               long started) {
        if (status != 401 && status != 403) {
            return;
        }
        ConsoleContext sink = context;
        if (sink == null) {
            return;
        }
        try {
            Identity identity = Identity.resolve(request, sink.settings());
            String role = "none";
            try {
                role = sink.capabilities(request.getResourceResolver()).role();
            } catch (RuntimeException ignored) {
                // A resolver that cannot answer still gets a row; the status is the fact.
            }
            Map<String, String> metadata = new LinkedHashMap<>();
            metadata.put("operation", operation == null ? "unknown" : operation);
            metadata.put("method", request.getMethod() == null ? "" : request.getMethod());
            metadata.put("status", Integer.toString(status));
            metadata.put("path", path(request));
            sink.record(new AuditEvent("REFUSED", identity.actor(), role, null, null, "DENIED",
                    "Request refused with HTTP " + status + ".",
                    request.getRemoteAddr(), request.getHeader("User-Agent"),
                    Math.max(0, System.currentTimeMillis() - started), metadata,
                    System.currentTimeMillis()));
        } catch (RuntimeException exception) {
            LOG.debug("Unable to record a refused request", exception);
        }
    }

    private String path(SlingHttpServletRequest request) {
        try {
            return request.getRequestPathInfo() == null ? ""
                    : request.getRequestPathInfo().getResourcePath();
        } catch (RuntimeException exception) {
            return "";
        }
    }

    private String tier() {
        DeploymentProfileService probe = deployment;
        if (probe == null) {
            return "unknown";
        }
        try {
            String name = probe.tierName();
            return name == null || name.isBlank() ? "unknown" : name;
        } catch (RuntimeException exception) {
            return "unknown";
        }
    }

    private String instanceId() {
        try {
            SlingSettingsService settings = slingSettings;
            if (settings != null) {
                String id = settings.getSlingId();
                if (id != null && !id.isBlank()) {
                    return id;
                }
            }
            var context = FrameworkUtil.getBundle(ApiRequestFilter.class).getBundleContext();
            Object id = context == null ? null : context.getProperty("sling.id");
            return id instanceof String text && !text.isBlank() ? text : "unknown";
        } catch (RuntimeException exception) {
            return "unknown";
        }
    }
}

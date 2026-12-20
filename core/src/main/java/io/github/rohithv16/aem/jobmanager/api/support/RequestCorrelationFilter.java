package io.github.rohithv16.aem.jobmanager.api.support;

import io.github.rohithv16.aem.jobmanager.api.service.ConsoleContext;
import io.github.rohithv16.aem.jobmanager.config.InstanceId;
import io.github.rohithv16.aem.jobmanager.service.ConsoleMetrics;
import io.github.rohithv16.aem.jobmanager.config.AemRepositoryPaths;
import org.apache.sling.api.SlingHttpServletRequest;
import org.apache.sling.api.SlingHttpServletResponse;
import org.apache.sling.api.resource.Resource;
import org.apache.sling.settings.SlingSettingsService;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;
import org.osgi.service.component.annotations.ReferencePolicy;
import org.slf4j.MDC;

import javax.servlet.Filter;
import javax.servlet.FilterChain;
import javax.servlet.FilterConfig;
import javax.servlet.ServletException;
import javax.servlet.ServletRequest;
import javax.servlet.ServletResponse;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicReference;

/**
 * F6.2: owns the per-request correlation lifecycle for the console API tree.
 *
 * <p>The servlets and Sling Models exporters cannot share a single {@code finally} by themselves:
 * a model has no exit hook after its exporter rendered, and the servlet base class has no response
 * for the access-log line. A request-scoped filter is the one place that sees both the start and
 * the end of every API request, so it establishes the id (and response header) before any guard can
 * refuse the request and emits the one access-log line, increments the API counter and clears the
 * MDC in its {@code finally}.</p>
 *
 * <p>{@link RequestCorrelation#begin} stays idempotent: the servlet base class and
 * {@code ApiSupport.requireView} still call it as a fallback for direct dispatches (and tests), and
 * they reuse the id this filter already attached without rewriting the header.</p>
 */
@Component(service = Filter.class, property = {
        "sling.filter.scope=REQUEST",
        "service.ranking=1000",
        "sling.filter.description=AEM Job Manager - request correlation and access log"
})
public class RequestCorrelationFilter implements Filter {

    /** The endpoint resource tree under the console page. */
    private static final String API_RESOURCE_PATH = AemRepositoryPaths.DASHBOARD_API_PATH;
    /** Mirrors {@code ApiResources.BASE}: the resource types of the console API endpoints. */
    private static final String API_RESOURCE_TYPE_BASE = "aem-job-manager/components/api";

    private final AtomicReference<ConsoleContext> context = new AtomicReference<>();
    private final AtomicReference<SlingSettingsService> slingSettings = new AtomicReference<>();
    private final AtomicReference<ConsoleMetrics> metrics = new AtomicReference<>();

    // DS can bind a replacement before unbinding the previous service.
    @Reference(name = "context", cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    void bindContext(ConsoleContext service) {
        context.set(service);
    }

    void unbindContext(ConsoleContext service) {
        context.compareAndSet(service, null);
    }

    @Reference(name = "slingSettings", cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    void bindSlingSettings(SlingSettingsService service) {
        slingSettings.set(service);
    }

    void unbindSlingSettings(SlingSettingsService service) {
        slingSettings.compareAndSet(service, null);
    }

    @Reference(name = "metrics", cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    void bindMetrics(ConsoleMetrics service) {
        metrics.set(service);
    }

    void unbindMetrics(ConsoleMetrics service) {
        metrics.compareAndSet(service, null);
    }

    @Override
    public void init(FilterConfig filterConfig) {
        // No state to initialise.
    }

    @Override
    public void destroy() {
        // No state to release.
    }

    @Override
    public void doFilter(ServletRequest servletRequest, ServletResponse servletResponse,
                         FilterChain chain) throws IOException, ServletException {
        if (!(servletRequest instanceof SlingHttpServletRequest request)
                || !(servletResponse instanceof SlingHttpServletResponse response)
                || !isConsoleApi(request)) {
            chain.doFilter(servletRequest, servletResponse);
            return;
        }
        long started = System.currentTimeMillis();
        String operation = RequestCorrelation.operationFor(request);
        request.setAttribute(RequestCorrelation.FILTER_OWNED, Boolean.TRUE);
        RequestCorrelation.begin(request, response);
        try {
            try {
                ApiSupport.enforceRateLimit(request, context.get());
                request.setAttribute(ApiSupport.RATE_CHECKED_ATTRIBUTE, Boolean.TRUE);
            } catch (ApiException exception) {
                long retryAfter = retryAfterSeconds(exception);
                response.setHeader("Retry-After", Long.toString(retryAfter));
                ApiSupport.writeError(response, exception);
                return;
            }
            chain.doFilter(request, response);
        } finally {
            complete(request, response, operation, started);
        }
    }

    private void complete(SlingHttpServletRequest request, SlingHttpServletResponse response,
                          String operation, long started) {
        String tier = tier();
        try {
            RequestCorrelation.complete(request, response, operation, tier,
                    InstanceId.stamp(slingSettings.get()), started);
        } catch (RuntimeException exception) {
            // Logging must never fail a request; the MDC still must not leak.
            MDC.clear();
        }
        ConsoleMetrics currentMetrics = metrics.get();
        if (currentMetrics != null) {
            try {
                currentMetrics.api(operation, tier == null ? "unknown" : tier,
                        RequestCorrelation.outcome(status(response)),
                        Math.max(0L, System.currentTimeMillis() - started));
            } catch (RuntimeException exception) {
                // Metrics are best effort and must never fail a request.
            }
        }
    }

    private static long retryAfterSeconds(ApiException exception) {
        String message = exception == null ? null : exception.getMessage();
        if (message != null) {
            java.util.regex.Matcher matcher = java.util.regex.Pattern
                    .compile("retry after\\s+(\\d+)\\s+seconds").matcher(message);
            if (matcher.find()) {
                try {
                    return Math.max(1L, Long.parseLong(matcher.group(1)));
                } catch (NumberFormatException ignored) {
                    // Fall through to the conservative default.
                }
            }
        }
        return 60L;
    }

    /** The console's tier name, or null when the context cannot be read. */
    private String tier() {
        ConsoleContext current = context.get();
        if (current == null) {
            return null;
        }
        try {
            return current.tierName();
        } catch (RuntimeException exception) {
            return null;
        }
    }

    private static int status(SlingHttpServletResponse response) {
        try {
            return response.getStatus();
        } catch (RuntimeException exception) {
            return 0;
        }
    }

    /**
     * Whether this request is one of the console API endpoints (read exporter or write servlet).
     * Both the resolved resource type and the request path are checked because a filter can see a
     * request before Sling has bound the resource in a synthetic dispatch.
     */
    private static boolean isConsoleApi(SlingHttpServletRequest request) {
        try {
            Resource resource = request.getResource();
            if (resource != null) {
                String type = resource.getResourceType();
                if (type != null && (type.equals(API_RESOURCE_TYPE_BASE)
                        || type.startsWith(API_RESOURCE_TYPE_BASE + "/"))) {
                    return true;
                }
                String path = resource.getPath();
                if (path != null && (path.equals(API_RESOURCE_PATH)
                        || path.startsWith(API_RESOURCE_PATH + "/"))) {
                    return true;
                }
            }
        } catch (RuntimeException exception) {
            // Fall through to the path info check.
        }
        try {
            if (request.getRequestPathInfo() != null) {
                String path = request.getRequestPathInfo().getResourcePath();
                return path != null && (path.equals(API_RESOURCE_PATH)
                        || path.startsWith(API_RESOURCE_PATH + "/"));
            }
        } catch (RuntimeException exception) {
            return false;
        }
        return false;
    }
}

package io.github.rohithv16.aem.jobmanager.api.servlet;

import io.github.rohithv16.aem.jobmanager.api.ApiResources;
import io.github.rohithv16.aem.jobmanager.api.service.ConsoleContext;
import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.api.support.ApiServlet;
import io.github.rohithv16.aem.jobmanager.service.ConsoleMetrics;
import io.github.rohithv16.aem.jobmanager.service.DeploymentProfileService;
import org.apache.sling.api.SlingHttpServletRequest;
import org.apache.sling.api.SlingHttpServletResponse;
import org.apache.sling.settings.SlingSettingsService;
import org.osgi.framework.FrameworkUtil;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

import javax.servlet.Servlet;
import javax.servlet.ServletException;
import java.io.IOException;
import io.github.rohithv16.aem.jobmanager.config.InstanceId;

/**
 * F6.1: {@code GET …/api/metrics.prom} — the same counters in Prometheus text format.
 *
 * <p>A servlet rather than a model because the exporter layer only speaks JSON. Bound to the
 * {@code metrics} resource type with the {@code prom} extension, so no servlet path is introduced.
 * Viewer role required; the scrape credential is the same one that reads the console.</p>
 */
@Component(service = Servlet.class, property = {
        "sling.servlet.resourceTypes=" + ApiResources.METRICS,
        "sling.servlet.methods=GET",
        "sling.servlet.extensions=prom",
        "sling.servlet.description=AEM Job Manager - Prometheus metrics"
})
public class MetricsPromServlet extends ApiServlet {

    private static final String UNKNOWN = "unknown";

    @Reference
    private transient ConsoleContext context;

    @Reference
    private transient ConsoleMetrics metrics;

    @Reference
    private transient DeploymentProfileService deployment;

    @Reference
    private transient SlingSettingsService slingSettings;

    @Override
    protected void doGet(SlingHttpServletRequest request, SlingHttpServletResponse response)
            throws ServletException, IOException {
        try {
            io.github.rohithv16.aem.jobmanager.model.JobDtos.Capabilities capabilities =
                    requireView(request, context);
            noStore(response);
            response.setStatus(200);
            response.setContentType("text/plain; version=0.0.4; charset=utf-8");
            if (capabilities != null && capabilities.topicPrefixes() != null) {
                // Prometheus counters are instance-wide and have no topic label, so a topic-scoped
                // caller gets no global series at all rather than another team's traffic numbers.
                response.getWriter().write("# topic-scoped view: instance-wide metrics are omitted\n");
                return;
            }
            response.getWriter().write(metrics.prometheus(version(), tier(), instanceId()));
        } catch (ApiException exception) {
            writeError(response, exception);
        } catch (Exception exception) {
            handle(response, exception);
        }
    }

    private String version() {
        try {
            return FrameworkUtil.getBundle(MetricsPromServlet.class).getVersion().toString();
        } catch (RuntimeException exception) {
            return UNKNOWN;
        }
    }

    private String tier() {
        try {
            return deployment == null ? UNKNOWN : deployment.tierName();
        } catch (RuntimeException exception) {
            return UNKNOWN;
        }
    }

    private String instanceId() {
        return InstanceId.stamp(slingSettings);
    }
}

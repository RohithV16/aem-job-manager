package io.github.rohithv16.aem.jobmanager.api;

import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import org.apache.sling.api.SlingHttpServletRequest;
import org.apache.sling.api.SlingHttpServletResponse;
import org.apache.sling.event.jobs.JobManager;
import org.apache.sling.settings.SlingSettingsService;
import org.osgi.framework.FrameworkUtil;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

import javax.servlet.Servlet;
import javax.servlet.ServletException;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.time.Instant;

/**
 * {@code GET /bin/aem-job-manager/health}
 */
@Component(service = Servlet.class, property = {
        "sling.servlet.paths=/bin/aem-job-manager/health",
        "sling.servlet.methods=GET",
        "sling.servlet.description=AEM Job Manager - health"
})
public class HealthServlet extends ApiServlet {

    @Reference
    private JobManager jobManager;

    @Reference
    private ConsoleContext context;

    @Reference
    private SlingSettingsService slingSettings;

    @Override
    protected void doGet(SlingHttpServletRequest request, SlingHttpServletResponse response)
            throws ServletException, IOException {
        try {
            requireView(request, context);
            boolean available = jobManager != null;
            JobDtos.Health health = new JobDtos.Health(available ? "UP" : "DEGRADED",
                    version(), instanceId(), available, ManagementFactory.getRuntimeMXBean().getUptime());
            noStore(response);
            writeJson(response, available ? 200 : 503, health);
        } catch (ApiException exception) {
            writeError(response, exception);
        } catch (Exception exception) {
            handle(response, exception);
        }
    }

    private String version() {
        try {
            return FrameworkUtil.getBundle(HealthServlet.class).getVersion().toString();
        } catch (RuntimeException exception) {
            return "unknown";
        }
    }

    private String instanceId() {
        try {
            String id = slingSettings.getSlingId();
            return id == null || id.isBlank() ? "unknown" : id;
        } catch (RuntimeException exception) {
            return "unknown";
        }
    }
}

package io.github.rohithv16.aem.jobmanager.api;

import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.service.TopicCatalog;
import io.github.rohithv16.aem.jobmanager.service.VendorRegistry;
import org.apache.sling.api.SlingHttpServletRequest;
import org.apache.sling.api.SlingHttpServletResponse;
import org.apache.sling.settings.SlingSettingsService;
import org.osgi.framework.FrameworkUtil;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

import javax.servlet.Servlet;
import javax.servlet.ServletException;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * {@code GET /bin/aem-job-manager/meta} - everything the React shell needs before its first query.
 */
@Component(service = Servlet.class, property = {
        "sling.servlet.paths=/bin/aem-job-manager/meta",
        "sling.servlet.methods=GET",
        "sling.servlet.description=AEM Job Manager - console metadata"
})
public class MetaServlet extends ApiServlet {

    @Reference
    private TopicCatalog catalog;

    @Reference
    private VendorRegistry vendors;

    @Reference
    private ConsoleContext context;

    @Reference
    private SlingSettingsService slingSettings;

    @Override
    protected void doGet(SlingHttpServletRequest request, SlingHttpServletResponse response)
            throws ServletException, IOException {
        try {
            JobDtos.Capabilities capabilities = requireView(request, context);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("title", settings(context).consoleTitle());
            body.put("version", version());
            body.put("instanceId", instanceId());
            body.put("generatedAt", java.time.Instant.now().toString());
            body.put("csrfTokenUrl", "/libs/granite/csrf/token.json");
            body.put("user", Map.of("id", userId(request), "role", capabilities.role()));
            body.put("capabilities", capabilities);
            body.put("topics", catalog.topics());
            body.put("vendors", vendors.list());
            body.put("defaults", Map.of("scope", settings(context).defaultScope(), "limit", settings(context).defaultLimit()));
            body.put("limits", Map.of("maxLimit", settings(context).maxLimit(),
                    "maxBulkActions", settings(context).maxBulkActions(),
                    "maxExportRows", settings(context).maxExportRows()));
            body.put("features", Map.of(
                    "stop", settings(context).allowStop() && !settings(context).readOnlyMode(),
                    "retry", settings(context).allowRetry() && !settings(context).readOnlyMode(),
                    "remove", settings(context).allowRemove() && !settings(context).readOnlyMode(),
                    "requeue", settings(context).allowRequeue() && !settings(context).readOnlyMode(),
                    "audit", capabilities.canViewAudit(),
                    "metrics", settings(context).metricsEnabled(),
                    "requireReason", settings(context).requireReason(),
                    "vendorHealth", settings(context).vendorHealthEnabled()));
            body.put("readOnlyMode", settings(context).readOnlyMode());
            body.put("runModes", runModes());
            response.setHeader("Cache-Control", "private, max-age=30");
            writeJson(response, 200, body);
        } catch (ApiException exception) {
            writeError(response, exception);
        } catch (Exception exception) {
            handle(response, exception);
        }
    }

    private String version() {
        try {
            return FrameworkUtil.getBundle(MetaServlet.class).getVersion().toString();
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

    private String runModes() {
        try {
            var context = FrameworkUtil.getBundle(MetaServlet.class).getBundleContext();
            Object value = context == null ? null : context.getProperty("sling.run.modes");
            if (value instanceof String text) {
                return text;
            }
            if (value instanceof String[] array) {
                return String.join(",", array);
            }
            return "";
        } catch (RuntimeException exception) {
            return "";
        }
    }
}

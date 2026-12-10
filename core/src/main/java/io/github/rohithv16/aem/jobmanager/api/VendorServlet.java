package io.github.rohithv16.aem.jobmanager.api;

import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.service.VendorRegistry;
import org.apache.sling.api.SlingHttpServletRequest;
import org.apache.sling.api.SlingHttpServletResponse;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

import javax.servlet.Servlet;
import javax.servlet.ServletException;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * {@code GET /bin/aem-job-manager/vendors} and {@code ?health=<id|all>}.
 */
@Component(service = Servlet.class, property = {
        "sling.servlet.paths=/bin/aem-job-manager/vendors",
        "sling.servlet.methods=GET",
        "sling.servlet.description=AEM Job Manager - vendors and OAG health"
})
public class VendorServlet extends ApiServlet {

    @Reference
    private VendorRegistry vendors;

    @Reference
    private ConsoleContext context;

    @Override
    protected void doGet(SlingHttpServletRequest request, SlingHttpServletResponse response)
            throws ServletException, IOException {
        try {
            JobDtos.Capabilities capabilities = requireView(request, context);
            String health = param(request, "health", null);
            noStore(response);
            if (health != null) {
                if ("all".equalsIgnoreCase(health)) {
                    Map<String, Object> result = new LinkedHashMap<>();
                    for (JobDtos.Vendor vendor : vendors.list()) {
                        result.put(vendor.id(), health(vendor.id()));
                    }
                    writeJson(response, 200, Map.of("health", result));
                    return;
                }
                writeJson(response, 200, health(health));
                return;
            }
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("vendors", vendors.list());
            body.put("healthEnabled", settings(context).vendorHealthEnabled());
            writeJson(response, 200, body);
        } catch (ApiException exception) {
            writeError(response, exception);
        } catch (Exception exception) {
            handle(response, exception);
        }
    }

    private Map<String, Object> health(String vendorId) {
        try {
            return vendors.health(vendorId);
        } catch (IllegalArgumentException exception) {
            throw ApiException.notFound("Unknown vendor: " + vendorId);
        }
    }
}

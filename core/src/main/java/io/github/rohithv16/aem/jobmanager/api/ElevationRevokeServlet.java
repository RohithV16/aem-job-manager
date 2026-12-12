package io.github.rohithv16.aem.jobmanager.api;

import io.github.rohithv16.aem.jobmanager.security.ElevationService;

import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import org.apache.sling.api.SlingHttpServletRequest;
import org.apache.sling.api.SlingHttpServletResponse;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;

import javax.servlet.Servlet;
import javax.servlet.ServletException;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code DELETE …/api/elevation} ends a break-glass elevation early.
 *
 * <p>A separate component because Sling's servlet resolver did not honour a combined
 * {@code sling.servlet.methods=POST,DELETE} registration: the POST silently fell through to the Sling
 * POST servlet, which answered "Content modified". One method per servlet is the reliable form.</p>
 */
@Component(service = Servlet.class, property = {
        "sling.servlet.resourceTypes=" + ApiResources.ELEVATION,
        "sling.servlet.methods=DELETE",
        "sling.servlet.description=AEM Job Manager - break-glass elevation revoke"
})
public class ElevationRevokeServlet extends ApiServlet {

    @Reference
    private ElevationService elevation;

    @Reference
    private ConsoleContext context;

    @Reference(cardinality = ReferenceCardinality.OPTIONAL)
    private ChatOpsRelay relay;

    @Override
    protected void doDelete(SlingHttpServletRequest request, SlingHttpServletResponse response)
            throws ServletException, IOException {
        long started = System.currentTimeMillis();
        try {
            JobDtos.Capabilities capabilities = requireView(request, context);
            if (!capabilities.canViewAudit()) {
                throw ApiException.forbidden("Disabling writes requires the administrator role.");
            }
            // M4: the tier gate is an invariant for every write endpoint, including one whose
            // direction is benign (it ends a write window).
            context.requireWriteTier();
            RequestGuard.requireWrite(request);
            String actor = ApiSupport.userId(request);
            record(request, context, capabilities, "ELEVATION", null, null, "INTENT",
                    "Write mode disable requested.", started, Map.of());
            boolean revoked = elevation.revoke(actor);
            record(request, context, capabilities, "ELEVATION", null, null, "OK",
                    revoked ? "Write mode disabled early by " + actor + "." : "No elevation to disable.",
                    started, Map.of());
            if (relay != null && revoked) {
                relay.afterOperation("ELEVATION_REVOKE", actor, capabilities.role(), null,
                        "Write mode disabled early.", List.of(), ApiSupport.consoleUrl(request, context));
            }
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("changed", revoked);
            body.put("elevation", null);
            body.put("capabilities", context.capabilities(request.getResourceResolver()));
            body.put("readOnlyMode", settings(context).readOnlyMode());
            noStore(response);
            writeJson(response, 200, body);
        } catch (ApiException exception) {
            writeError(response, exception);
        } catch (Exception exception) {
            writeError(response, exception instanceof ApiException api ? api
                    : new ApiException(500, "INTERNAL_ERROR", "The request failed."));
        }
    }
}

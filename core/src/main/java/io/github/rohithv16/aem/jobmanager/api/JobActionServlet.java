package io.github.rohithv16.aem.jobmanager.api;

import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.service.JobControlService;
import io.github.rohithv16.aem.jobmanager.util.Json;
import org.apache.sling.api.SlingHttpServletRequest;
import org.apache.sling.api.SlingHttpServletResponse;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

import javax.servlet.Servlet;
import javax.servlet.ServletException;
import java.io.IOException;

/**
 * {@code POST /bin/aem-job-manager/action}
 *
 * <pre>{"action":"STOP","jobIds":["..."],"reason":"..."}</pre>
 */
@Component(service = Servlet.class, property = {
        "sling.servlet.paths=/bin/aem-job-manager/action",
        "sling.servlet.methods=POST",
        "sling.servlet.description=AEM Job Manager - job actions"
})
public class JobActionServlet extends ApiServlet {

    @Reference
    private JobControlService controlService;

    @Reference
    private ConsoleContext context;

    @Override
    protected void doPost(SlingHttpServletRequest request, SlingHttpServletResponse response)
            throws ServletException, IOException {
        try {
            JobDtos.Capabilities capabilities = requireView(request, context);
            RequestGuard.requirePost(request);
            String body = RequestGuard.readBody(request);
            JobDtos.ActionRequest actionRequest;
            try {
                actionRequest = Json.MAPPER.readValue(body, JobDtos.ActionRequest.class);
            } catch (Exception exception) {
                throw ApiException.badRequest("The action payload is not valid JSON.");
            }
            if (actionRequest == null) {
                throw ApiException.badRequest("The action payload is required.");
            }
            JobDtos.ActionResponse result = controlService.execute(actionRequest, capabilities,
                    new JobControlService.AuditContext(userId(request), capabilities.role(),
                            remoteIp(request), userAgent(request)));
            noStore(response);
            writeJson(response, 200, result);
        } catch (ApiException exception) {
            writeError(response, exception);
        } catch (Exception exception) {
            handle(response, exception);
        }
    }
}

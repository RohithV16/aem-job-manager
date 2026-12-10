package io.github.rohithv16.aem.jobmanager.api;

import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.service.JobQueryService;
import org.apache.sling.api.SlingHttpServletRequest;
import org.apache.sling.api.SlingHttpServletResponse;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

import javax.servlet.Servlet;
import javax.servlet.ServletException;
import java.io.IOException;

/**
 * {@code GET /bin/aem-job-manager/stats}
 */
@Component(service = Servlet.class, property = {
        "sling.servlet.paths=/bin/aem-job-manager/stats",
        "sling.servlet.methods=GET",
        "sling.servlet.description=AEM Job Manager - statistics"
})
public class StatsServlet extends ApiServlet {

    @Reference
    private JobQueryService queryService;

    @Reference
    private ConsoleContext context;

    @Override
    protected void doGet(SlingHttpServletRequest request, SlingHttpServletResponse response)
            throws ServletException, IOException {
        try {
            JobDtos.Capabilities capabilities = requireView(request, context);
            JobDtos.Stats stats = queryService.statistics(
                    param(request, "scope", settings(context).defaultScope()),
                    ApiParams.values(request, "topic"),
                    param(request, "vendor", null),
                    capabilities);
            response.setHeader("Cache-Control", "private, max-age=" + settings(context).statsCacheSeconds());
            writeJson(response, 200, stats);
        } catch (ApiException exception) {
            writeError(response, exception);
        } catch (Exception exception) {
            handle(response, exception);
        }
    }
}

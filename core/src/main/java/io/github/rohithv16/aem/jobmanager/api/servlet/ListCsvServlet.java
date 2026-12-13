package io.github.rohithv16.aem.jobmanager.api.servlet;

import io.github.rohithv16.aem.jobmanager.api.model.JobApiExportModel;
import io.github.rohithv16.aem.jobmanager.api.service.ConsoleContext;
import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.api.support.ApiParams;
import io.github.rohithv16.aem.jobmanager.api.support.ApiServlet;
import io.github.rohithv16.aem.jobmanager.api.support.ApiSupport;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.service.JobQuery;
import io.github.rohithv16.aem.jobmanager.service.JobQueryService;
import org.apache.sling.api.SlingHttpServletRequest;
import org.apache.sling.api.SlingHttpServletResponse;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

import javax.servlet.Servlet;
import javax.servlet.ServletException;
import java.io.IOException;
import java.util.Map;
import java.util.Set;

/**
 * {@code GET …/api/list.csv} — the current job view as CSV.
 *
 * <p>Bound to the list resource type with the {@code csv} extension so the JSON read stays on the
 * Sling Models exporter. The columns include the ownership annotation (site, owner, SLA breach)
 * and the environment stamp: an exported row must answer "whose job is this and where did it run"
 * without the console open next to it.</p>
 */
@Component(service = Servlet.class, property = {
        "sling.servlet.resourceTypes=" + JobApiExportModel.RESOURCE_TYPE_LIST,
        "sling.servlet.methods=GET",
        "sling.servlet.extensions=csv",
        "sling.servlet.description=AEM Job Manager - job list CSV export"
})
public class ListCsvServlet extends ApiServlet {

    @Reference
    private JobQueryService queryService;

    @Reference
    private ConsoleContext context;

    @Override
    protected void doGet(SlingHttpServletRequest request, SlingHttpServletResponse response)
            throws ServletException, IOException {
        long started = System.currentTimeMillis();
        try {
            JobDtos.Capabilities capabilities = requireView(request, context);
            JobDtos.ListResponse page = queryService.list(
                    query(request, settings(context).maxExportRows()), capabilities, true);
            noStore(response);
            response.setStatus(200);
            response.setCharacterEncoding("UTF-8");
            response.setContentType("text/csv");
            response.setHeader("Content-Disposition", "attachment; filename=\"aem-job-manager-jobs.csv\"");
            response.setHeader("X-Jobs-Returned", Integer.toString(page.jobs().size()));
            response.setHeader("X-Jobs-Available", Integer.toString(page.pagination().available()));
            StringBuilder csv = new StringBuilder();
            csv.append("id,topic,topicLabel,state,slingState,created,finished,durationMs,queue,retryCount,"
                    + "vendorId,site,owner,slaBreached,environment\n");
            String environment = context.environment().unresolved() ? "unresolved"
                    : context.environment().configured() ? context.environment().label() : "unconfigured";
            for (JobDtos.Job job : page.jobs()) {
                csv.append(escape(job.id())).append(',')
                        .append(escape(job.topic())).append(',')
                        .append(escape(job.topicLabel())).append(',')
                        .append(escape(job.state())).append(',')
                        .append(escape(job.slingState())).append(',')
                        .append(escape(job.created())).append(',')
                        .append(escape(job.finished())).append(',')
                        .append(job.durationMs() == null ? "" : job.durationMs()).append(',')
                        .append(escape(job.queue())).append(',')
                        .append(job.retryCount()).append(',')
                        .append(escape(job.vendorId())).append(',')
                        .append(escape(job.site())).append(',')
                        .append(escape(job.owner())).append(',')
                        .append(job.slaBreached()).append(',')
                        .append(escape(environment)).append('\n');
            }
            response.getWriter().write(csv.toString());
            if (settings(context).auditExports()) {
                record(request, context, capabilities, "EXPORT", null, null, "OK",
                        "Exported job list CSV.", started,
                        Map.of("returned", Integer.toString(page.jobs().size())));
            }
        } catch (ApiException exception) {
            writeError(response, exception);
        } catch (Exception exception) {
            handle(response, exception);
        }
    }

    private JobQuery query(SlingHttpServletRequest request, int maxRows) {
        String scope = ApiSupport.param(request, "scope", settings(context).defaultScope());
        String vendor = ApiSupport.param(request, "vendor", null);
        String queue = ApiSupport.param(request, "queue", null);
        String search = ApiSupport.param(request, "q", "");
        Integer requested = ApiSupport.optionalIntParam(request, "limit");
        // No clamp here: the ceiling is the service's decision, and it knows this is an export
        // (maxExportRows) rather than a page (maxLimit). Clamping to maxLimit in this servlet
        // silently turned every download into a single page.
        int limit = requested == null || requested <= 0 ? maxRows : requested;
        Set<String> topics = ApiParams.values(request, "topic");
        ApiParams.requireKnownStates(request);
        return new JobQuery(scope, topics, ApiParams.states(request), ApiParams.rawStates(request),
                vendor, queue, search, ApiParams.instant(request, "from"),
                ApiParams.instant(request, "to"), limit, null,
                ApiSupport.param(request, "sort", "created"), ApiSupport.param(request, "order", "desc"),
                false, ApiSupport.param(request, "group", null),
                ApiSupport.param(request, "fingerprint", null));
    }

    private static String escape(String value) {
        if (value == null) {
            return "";
        }
        String safe = value.replace('\r', ' ').replace('\n', ' ');
        if (!safe.isEmpty() && "=+-@".indexOf(safe.charAt(0)) >= 0) {
            safe = "'" + safe;
        }
        String escaped = safe.replace("\"", "\"\"");
        return escaped.contains(",") || escaped.contains("\"") ? "\"" + escaped + "\"" : escaped;
    }
}

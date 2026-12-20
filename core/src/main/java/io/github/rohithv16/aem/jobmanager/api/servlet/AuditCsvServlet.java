package io.github.rohithv16.aem.jobmanager.api.servlet;

import io.github.rohithv16.aem.jobmanager.api.ApiResources;
import io.github.rohithv16.aem.jobmanager.api.service.ConsoleContext;
import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.api.support.ApiServlet;
import io.github.rohithv16.aem.jobmanager.api.support.ApiSupport;
import io.github.rohithv16.aem.jobmanager.api.support.AuditRequest;
import io.github.rohithv16.aem.jobmanager.audit.AuditService;
import io.github.rohithv16.aem.jobmanager.audit.AuditUnavailableException;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import org.apache.sling.api.SlingHttpServletRequest;
import org.apache.sling.api.SlingHttpServletResponse;
import org.apache.sling.servlets.annotations.SlingServletResourceTypes;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

import javax.servlet.Servlet;
import javax.servlet.ServletException;
import java.io.IOException;
import java.util.Map;

/**
 * {@code GET …/api/audit.csv} — the audit trail as CSV, administrator only.
 *
 * <p>A servlet rather than an exporter: the Jackson exporter always serialises JSON. Bound to the
 * {@link ApiResources#AUDIT} resource type with the {@code csv} extension, so the JSON read stays on
 * {@link io.github.rohithv16.aem.jobmanager.api.model.AuditModel}.</p>
 */
@Component(service = Servlet.class,
        property = "sling.servlet.description=AEM Job Manager - audit CSV export")
@SlingServletResourceTypes(
        resourceTypes = ApiResources.AUDIT,
        methods = "GET",
        extensions = "csv")
public class AuditCsvServlet extends ApiServlet {

    @Reference
    private transient AuditService auditService;

    @Reference
    private transient ConsoleContext context;

    @Override
    protected void doGet(SlingHttpServletRequest request, SlingHttpServletResponse response)
            throws ServletException, IOException {
        long started = System.currentTimeMillis();
        try {
            JobDtos.Capabilities capabilities = requireView(request, context);
            if (!capabilities.canViewAudit()) {
                throw ApiException.forbidden("The audit trail requires the administrator role.");
            }
            JobDtos.AuditPage page = auditService.query(
                    AuditRequest.parseForExport(request, settings(context).maxExportRows()));
            noStore(response);
            // Say out loud when the file is partial; a silently short evidence file is worse than none.
            response.setHeader("X-Audit-Truncated", Boolean.toString(page.truncated()));
            response.setHeader("X-Audit-Total-Records", Integer.toString(page.total()));
            response.setHeader("X-Audit-Returned-Records", Integer.toString(page.records().size()));
            AuditRequest.writeCsv(response, page, context.environment().stamp());
            if (settings(context).auditExports()) {
                audit(new ApiSupport.AuditParameters(request, context, capabilities,
                        "EXPORT", null, null, "OK", "Exported audit CSV.", started,
                        Map.of("records", Integer.toString(page.records().size()))));
            }
        } catch (AuditUnavailableException exception) {
            writeError(response, new ApiException(503, AuditUnavailableException.CODE,
                    exception.getMessage()));
        } catch (ApiException exception) {
            writeError(response, exception);
        } catch (Exception exception) {
            handle(response, exception);
        }
    }
}

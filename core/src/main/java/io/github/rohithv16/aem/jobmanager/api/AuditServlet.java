package io.github.rohithv16.aem.jobmanager.api;

import com.fasterxml.jackson.core.type.TypeReference;
import io.github.rohithv16.aem.jobmanager.audit.AuditQuery;
import io.github.rohithv16.aem.jobmanager.audit.AuditService;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.util.Json;
import org.apache.sling.api.SlingHttpServletRequest;
import org.apache.sling.api.SlingHttpServletResponse;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

import javax.servlet.Servlet;
import javax.servlet.ServletException;
import java.io.IOException;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * {@code GET /bin/aem-job-manager/audit} and {@code POST /bin/aem-job-manager/audit} (purge).
 */
@Component(service = Servlet.class, property = {
        "sling.servlet.paths=/bin/aem-job-manager/audit",
        "sling.servlet.methods=GET,POST",
        "sling.servlet.description=AEM Job Manager - audit trail"
})
public class AuditServlet extends ApiServlet {

    @Reference
    private AuditService auditService;

    @Reference
    private ConsoleContext context;

    @Override
    protected void doGet(SlingHttpServletRequest request, SlingHttpServletResponse response)
            throws ServletException, IOException {
        long started = System.currentTimeMillis();
        try {
            JobDtos.Capabilities capabilities = requireView(request, context);
            if (!capabilities.canViewAudit()) {
                throw ApiException.forbidden("The audit trail requires the administrator role.");
            }
            AuditQuery query = new AuditQuery(
                    date(request, "from", LocalDate.now().minusDays(6)),
                    date(request, "to", LocalDate.now()),
                    param(request, "action", null),
                    param(request, "actor", null),
                    param(request, "jobId", null),
                    param(request, "outcome", null),
                    intParam(request, "limit", 500));
            JobDtos.AuditPage page = auditService.query(query);
            noStore(response);
            if ("csv".equalsIgnoreCase(param(request, "format", "json"))) {
                writeCsv(response, page);
                if (settings(context).auditExports()) {
                    record(request, context, capabilities, "EXPORT", null, null, "OK",
                            "Exported audit CSV.", started, Map.of("records", Integer.toString(page.records().size())));
                }
                return;
            }
            writeJson(response, 200, page);
        } catch (ApiException exception) {
            writeError(response, exception);
        } catch (Exception exception) {
            handle(response, exception);
        }
    }

    @Override
    protected void doPost(SlingHttpServletRequest request, SlingHttpServletResponse response)
            throws ServletException, IOException {
        long started = System.currentTimeMillis();
        try {
            JobDtos.Capabilities capabilities = requireView(request, context);
            if (!capabilities.canPurgeAudit()) {
                throw ApiException.forbidden("Purging the audit trail requires the administrator role.");
            }
            RequestGuard.requirePost(request);
            String body = RequestGuard.readBody(request);
            int days = settings(context).auditRetentionDays();
            if (!body.isBlank()) {
                Map<String, Object> payload = Json.MAPPER.readValue(body, new TypeReference<Map<String, Object>>() { });
                Object requested = payload.get("days");
                if (requested instanceof Number number) {
                    days = number.intValue();
                }
            }
            days = Math.max(settings(context).auditRetentionDays(), days);
            int removed = auditService.purge(days);
            record(request, context, capabilities, "PURGE", null, null, "OK",
                    "Purged audit buckets older than " + days + " days.", started,
                    Map.of("days", Integer.toString(days), "buckets", Integer.toString(removed)));
            noStore(response);
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("removedBuckets", removed);
            result.put("olderThanDays", days);
            writeJson(response, 200, result);
        } catch (ApiException exception) {
            writeError(response, exception);
        } catch (Exception exception) {
            handle(response, exception);
        }
    }

    private void writeCsv(SlingHttpServletResponse response, JobDtos.AuditPage page) throws IOException {
        response.setStatus(200);
        response.setCharacterEncoding("UTF-8");
        response.setContentType("text/csv");
        response.setHeader("Content-Disposition", "attachment; filename=\"aem-job-manager-audit-"
                + LocalDate.now() + ".csv\"");
        StringBuilder csv = new StringBuilder();
        csv.append("created,action,actor,role,jobId,topic,outcome,message,remoteIp,durationMs\n");
        for (JobDtos.AuditRecord record : page.records()) {
            csv.append(record.created()).append(',')
                    .append(escape(record.action())).append(',')
                    .append(escape(record.actor())).append(',')
                    .append(escape(record.role())).append(',')
                    .append(escape(record.jobId())).append(',')
                    .append(escape(record.topic())).append(',')
                    .append(escape(record.outcome())).append(',')
                    .append(escape(record.message())).append(',')
                    .append(escape(record.remoteIp())).append(',')
                    .append(record.durationMs()).append('\n');
        }
        response.getWriter().write(csv.toString());
    }

    private String escape(String value) {
        if (value == null) {
            return "";
        }
        String safe = value.replace('\r', ' ').replace('\n', ' ');
        if (!safe.isEmpty() && "=+-@".indexOf(safe.charAt(0)) >= 0) {
            safe = "'" + safe;
        }
        String escaped = safe.replace("\"", "\"\"");
        return escaped.contains(",") || escaped.contains("\"") || escaped.contains("\n")
                ? "\"" + escaped + "\"" : escaped;
    }

    private LocalDate date(SlingHttpServletRequest request, String name, LocalDate fallback) {
        String value = param(request, name, null);
        if (value == null) {
            return fallback;
        }
        try {
            return LocalDate.parse(value);
        } catch (RuntimeException exception) {
            throw ApiException.badRequest(name + " must be an ISO-8601 date (yyyy-MM-dd).");
        }
    }
}

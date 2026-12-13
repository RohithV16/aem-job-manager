package io.github.rohithv16.aem.jobmanager.api.support;

import io.github.rohithv16.aem.jobmanager.audit.AuditQuery;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.service.EnvironmentIdentity;
import org.apache.sling.api.SlingHttpServletRequest;
import org.apache.sling.api.SlingHttpServletResponse;

import java.io.IOException;
import java.time.LocalDate;

/**
 * Audit trail request parsing and CSV rendering, shared by the
 * {@link io.github.rohithv16.aem.jobmanager.api.model.AuditModel} exporter and the
 * {@link io.github.rohithv16.aem.jobmanager.api.servlet.AuditCsvServlet}.
 */
public final class AuditRequest {

    private AuditRequest() {
    }

    public static AuditQuery parse(SlingHttpServletRequest request) {
        return parse(request, ApiSupport.intParam(request, "limit", 500));
    }

    /**
     * Parse for an export: the caller's page size is ignored and {@code maxRows} applies, so a CSV
     * download is never limited by the rows visible in the UI.
     */
    public static AuditQuery parseForExport(SlingHttpServletRequest request, int maxRows) {
        return parse(request, Math.max(1, maxRows));
    }

    private static AuditQuery parse(SlingHttpServletRequest request, int limit) {
        return new AuditQuery(
                date(request, "from", LocalDate.now().minusDays(6)),
                date(request, "to", LocalDate.now()),
                ApiSupport.param(request, "action", null),
                ApiSupport.param(request, "actor", null),
                ApiSupport.param(request, "jobId", null),
                ApiSupport.param(request, "outcome", null),
                ApiSupport.param(request, "requestId", null),
                limit);
    }

    static void writeCsv(SlingHttpServletResponse response, JobDtos.AuditPage page) throws IOException {
        writeCsv(response, page, "unconfigured");
    }

    /**
     * F5.3/H4: the file name and every row carry the environment stamp, so two environments'
     * exports cannot be mixed up once they are on the same operator's disk. A row written before
     * the central stamp existed still gets the current stamp rather than a blank cell.
     */
    public static void writeCsv(SlingHttpServletResponse response, JobDtos.AuditPage page, String environmentStamp)
            throws IOException {
        String stamp = environmentStamp == null || environmentStamp.isBlank()
                ? "unconfigured" : environmentStamp;
        response.setStatus(200);
        response.setCharacterEncoding("UTF-8");
        response.setContentType("text/csv");
        response.setHeader("Content-Disposition", "attachment; filename=\"aem-job-manager-audit-"
                + fileStamp(stamp) + "-" + LocalDate.now() + ".csv\"");
        StringBuilder csv = new StringBuilder();
        csv.append("created,action,actor,role,jobId,topic,outcome,message,remoteIp,durationMs,environment\n");
        for (JobDtos.AuditRecord record : page.records()) {
            String environment = record.metadata() == null ? null : record.metadata().get("environment");
            csv.append(record.created()).append(',')
                    .append(escape(record.action())).append(',')
                    .append(escape(record.actor())).append(',')
                    .append(escape(record.role())).append(',')
                    .append(escape(record.jobId())).append(',')
                    .append(escape(record.topic())).append(',')
                    .append(escape(record.outcome())).append(',')
                    .append(escape(record.message())).append(',')
                    .append(escape(record.remoteIp())).append(',')
                    .append(record.durationMs()).append(',')
                    .append(escape(environment == null || environment.isBlank() ? stamp : environment))
                    .append('\n');
        }
        response.getWriter().write(csv.toString());
    }

    /**
     * H4: the download name is charset-limited and can never be a path. A literal
     * {@code $[env:...]} placeholder is an error, not an environment name, so it becomes
     * {@code unresolved} instead of leaking the placeholder into an artefact that leaves the
     * instance.
     */
    static String fileStamp(String environment) {
        if (environment == null || environment.isBlank()) {
            return "unconfigured";
        }
        String trimmed = environment.trim();
        if (EnvironmentIdentity.isPlaceholder(trimmed) || trimmed.contains("$[")) {
            return "unresolved";
        }
        String cleaned = trimmed.replaceAll("[^A-Za-z0-9._-]", "_").replaceAll("^\\.+", "");
        if (cleaned.isEmpty() || ".".equals(cleaned) || "..".equals(cleaned)) {
            return "unconfigured";
        }
        return cleaned.length() > 60 ? cleaned.substring(0, 60) : cleaned;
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
        return escaped.contains(",") || escaped.contains("\"") || escaped.contains("\n")
                ? "\"" + escaped + "\"" : escaped;
    }

    private static LocalDate date(SlingHttpServletRequest request, String name, LocalDate fallback) {
        String value = ApiSupport.param(request, name, null);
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

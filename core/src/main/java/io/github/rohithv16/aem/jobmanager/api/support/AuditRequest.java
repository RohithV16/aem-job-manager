package io.github.rohithv16.aem.jobmanager.api.support;

import io.github.rohithv16.aem.jobmanager.audit.AuditQuery;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.service.EnvironmentIdentity;
import io.github.rohithv16.aem.jobmanager.audit.AuditDates;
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

    /** The label a row or file name carries when no environment stamp is configured. */
    private static final String UNCONFIGURED = "unconfigured";
    /** legacy rows without metadata.environment are never relabelled with today's stamp. */
    private static final String UNCONFIGURED_LEGACY = "unconfigured-legacy";
    private static final int CSV_BATCH_ROWS = 500;

    private AuditRequest() {
    }

    public static AuditQuery parse(SlingHttpServletRequest request) {
        Integer requested = ApiParams.strictInt(request, "limit");
        return parse(request, requested == null ? 500 : Math.min(requested, 5000));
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
                date(request, "from", AuditDates.today().minusDays(6)),
                date(request, "to", AuditDates.today()),
                ApiSupport.param(request, "action", null),
                ApiSupport.param(request, "actor", null),
                ApiSupport.param(request, "jobId", null),
                ApiSupport.param(request, "outcome", null),
                ApiSupport.param(request, "requestId", null),
                limit);
    }

    static void writeCsv(SlingHttpServletResponse response, JobDtos.AuditPage page) throws IOException {
        writeCsv(response, page, UNCONFIGURED);
    }

    /**
     * the file name carries the current environment stamp; a legacy row
     * without {@code metadata.environment} carries the explicit {@code unconfigured-legacy} sentinel
     * rather than being relabelled with today's environment. {@code requestId} and {@code userAgent}
     * are appended as trailing columns so an operator exporting by requestId can verify correlation.
     *
     * <p>: rows are streamed in small batches and flushed, never accumulated into one big
     * StringBuilder for a 100k-row export.</p>
     */
    public static void writeCsv(SlingHttpServletResponse response, JobDtos.AuditPage page, String environmentStamp)
            throws IOException {
        String stamp = environmentStamp == null || environmentStamp.isBlank()
                ? UNCONFIGURED : environmentStamp;
        response.setStatus(200);
        response.setCharacterEncoding("UTF-8");
        response.setContentType("text/csv");
        response.setHeader("Content-Disposition", "attachment; filename=\"aem-job-manager-audit-"
                + fileStamp(stamp) + "-" + AuditDates.today() + ".csv\"");
        java.io.PrintWriter writer = response.getWriter();
        writer.write("created,action,actor,role,jobId,topic,outcome,message,remoteIp,durationMs,"
                + "environment,authenticatedAs,effectiveUser,requestId,userAgent\n");
        writer.flush();
        StringBuilder batch = new StringBuilder(CSV_BATCH_ROWS * 256);
        int inBatch = 0;
        for (JobDtos.AuditRecord auditRecord : page.records()) {
            String environment = auditRecord.metadata() == null ? null
                    : auditRecord.metadata().get("environment");
            String requestId = auditRecord.metadata() == null ? null
                    : auditRecord.metadata().get("requestId");
            batch.append(auditRecord.created()).append(',')
                    .append(escape(auditRecord.action())).append(',')
                    .append(escape(auditRecord.actor())).append(',')
                    .append(escape(auditRecord.role())).append(',')
                    .append(escape(auditRecord.jobId())).append(',')
                    .append(escape(auditRecord.topic())).append(',')
                    .append(escape(auditRecord.outcome())).append(',')
                    .append(escape(auditRecord.message())).append(',')
                    .append(escape(auditRecord.remoteIp())).append(',')
                    .append(auditRecord.durationMs()).append(',')
                    .append(escape(environment == null || environment.isBlank()
                            ? UNCONFIGURED_LEGACY : environment))
                    .append(',')
                    .append(escape(auditRecord.authenticatedAs())).append(',')
                    .append(escape(auditRecord.effectiveUser())).append(',')
                    .append(escape(requestId)).append(',')
                    .append(escape(auditRecord.userAgent()))
                    .append('\n');
            if (++inBatch >= CSV_BATCH_ROWS) {
                writer.write(batch.toString());
                writer.flush();
                batch.setLength(0);
                inBatch = 0;
        }
        }
        if (inBatch > 0) {
            writer.write(batch.toString());
            writer.flush();
        }
    }

    /**
     * The download name is charset-limited and can never be a path. A literal
     * {@code $[env:...]} placeholder is an error, not an environment name, so it becomes
     * {@code unresolved} instead of leaking the placeholder into an artefact that leaves the
     * instance.
     */
    static String fileStamp(String environment) {
        if (environment == null || environment.isBlank()) {
            return UNCONFIGURED;
        }
        String trimmed = environment.trim();
        if (EnvironmentIdentity.isPlaceholder(trimmed) || trimmed.contains("$[")) {
            return "unresolved";
        }
        String cleaned = trimmed.replaceAll("[^A-Za-z0-9._-]", "_").replaceAll("^\\.+", "");
        if (cleaned.isEmpty() || ".".equals(cleaned) || "..".equals(cleaned)) {
            return UNCONFIGURED;
        }
        return cleaned.length() > 60 ? cleaned.substring(0, 60) : cleaned;
    }

    private static String escape(String value) {
        // One escaped-cell implementation for every export: the audit CSV uses the shared writer so
        // a leading tab or carriage return is neutralised the same way as = + - @.
        return Csv.cell(value);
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

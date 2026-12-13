package io.github.rohithv16.aem.jobmanager.audit;

import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.audit.AuditDates;

import java.time.LocalDate;

/**
 * Read model for the audit view.
 */
public record AuditQuery(LocalDate from, LocalDate to, String action, String actor,
                         String jobId, String outcome, String requestId, int limit) {

    public static AuditQuery defaults() {
        LocalDate today = AuditDates.today();
        return new AuditQuery(today.minusDays(6), today, null, null, null, null, null, 500);
    }

    public AuditQuery normalized() {
        LocalDate end = to == null ? AuditDates.today() : to;
        LocalDate start = from == null ? end.minusDays(6) : from;
        if (start.isAfter(end)) {
            LocalDate swap = start;
            start = end;
            end = swap;
        }
        if (start.isBefore(end.minusDays(90))) {
            start = end.minusDays(90);
        }
        int bounded = Math.max(1, Math.min(limit <= 0 ? 500 : limit, 5000));
        return new AuditQuery(start, end, blankToNull(action), blankToNull(actor), blankToNull(jobId),
                blankToNull(outcome), blankToNull(requestId), bounded);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    public boolean matches(JobDtos.AuditRecord record) {
        return (action == null || action.equalsIgnoreCase(record.action()))
                && (actor == null || record.actor() != null && record.actor().toLowerCase(java.util.Locale.ROOT)
                        .contains(actor.toLowerCase(java.util.Locale.ROOT)))
                && (jobId == null || jobId.equals(record.jobId()))
                && (outcome == null || outcome.equalsIgnoreCase(record.outcome()))
                // P6-18: the Request column is correlatable server-side, not only by eye.
                && (requestId == null || requestId.equals(metadataValue(record, "requestId")));
    }

    private static String metadataValue(JobDtos.AuditRecord record, String key) {
        return record.metadata() == null ? null : record.metadata().get(key);
    }
}

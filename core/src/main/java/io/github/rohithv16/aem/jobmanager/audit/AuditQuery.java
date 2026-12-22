package io.github.rohithv16.aem.jobmanager.audit;

import io.github.rohithv16.aem.jobmanager.model.JobDtos;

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
        return normalized(5000);
    }

    /** Normalizes with an explicit upper limit, used by exports configured above 5,000 rows. */
    public AuditQuery normalized(int maxLimit) {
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
        int bounded = Math.clamp(limit <= 0 ? 500 : limit, 1, Math.max(1, maxLimit));
        return new AuditQuery(start, end, blankToNull(action), blankToNull(actor), blankToNull(jobId),
                blankToNull(outcome), blankToNull(requestId), bounded);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    public boolean matches(JobDtos.AuditRecord entry) {
        return (action == null || action.equalsIgnoreCase(entry.action()))
                && (actor == null || entry.actor() != null && entry.actor().toLowerCase(java.util.Locale.ROOT)
                        .contains(actor.toLowerCase(java.util.Locale.ROOT)))
                && (jobId == null || jobId.equals(entry.jobId()))
                && (outcome == null || outcome.equalsIgnoreCase(entry.outcome()))
                // P6-18: the Request column is correlatable server-side, not only by eye.
                && (requestId == null || requestId.equals(metadataValue(entry, "requestId")));
    }

    private static String metadataValue(JobDtos.AuditRecord entry, String key) {
        return entry.metadata() == null ? null : entry.metadata().get(key);
    }
}

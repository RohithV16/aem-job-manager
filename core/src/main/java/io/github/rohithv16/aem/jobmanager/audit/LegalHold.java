package io.github.rohithv16.aem.jobmanager.audit;

import java.time.Instant;
import java.time.LocalDate;

/**
 * F7.3: a legal hold on audit (or quarantine) data.
 *
 * <p>A hold is a fact about a time range, not a flag on a record: an investigator who needs the
 * window 2026-11-03..2026-11-05 cannot enumerate and protect every record that may be written
 * later. So the hold carries the scope, and every purge path asks the same question -
 * {@link #blocks(LocalDate)} - before it deletes anything.</p>
 *
 * @param id        stable id (also the node name under {@code /var/aem-job-manager/holds})
 * @param scope     {@code environment} (every day bucket) or {@code day} (the {@code from..to} range)
 * @param from      first day covered; null for an environment hold
 * @param to        last day covered; equal to {@code from} for a single day
 * @param reason    why the hold exists (required)
 * @param actor     who created it
 * @param createdAt when it was created
 * @param until     when it lapses, or null for an indefinite hold
 */
public record LegalHold(String id, String scope, LocalDate from, LocalDate to, String reason,
                        String actor, Instant createdAt, Instant until) {

    public static final String SCOPE_ENVIRONMENT = "environment";
    public static final String SCOPE_DAY = "day";

    /** A hold with no expiry is active until it is released explicitly. */
    public boolean active() {
        return until == null || until.isAfter(Instant.now());
    }

    /** Whether this hold forbids deleting the bucket for {@code day}. */
    public boolean blocks(LocalDate day) {
        if (day == null || !active()) {
            return false;
        }
        if (SCOPE_ENVIRONMENT.equals(scope)) {
            return true;
        }
        if (from == null) {
            return false;
        }
        LocalDate end = to == null ? from : to;
        return !day.isBefore(from) && !day.isAfter(end);
    }

    public boolean indefinite() {
        return until == null;
    }
}

package io.github.rohithv16.aem.jobmanager.audit;

import java.time.LocalDate;
import java.util.List;

/**
 * F7.3: legal holds. Every purge path - scheduled retention, the admin purge endpoint and quarantine
 * eviction - asks this service before it deletes, and a refusal is audited.
 */
public interface LegalHoldService {

    String BASE_PATH = "/var/aem-job-manager/holds";

    /** Holds in creation order (oldest first), including lapsed ones so the history is visible. */
    List<LegalHold> holds();

    /**
     * @param scope {@link LegalHold#SCOPE_ENVIRONMENT} or {@link LegalHold#SCOPE_DAY}
     * @param from  the day (or first day) covered; ignored for an environment hold
     * @param to    the last day covered, or null for a single day
     * @param until when the hold lapses, or null for an indefinite hold
     */
    LegalHold hold(String scope, LocalDate from, LocalDate to, String reason, String actor,
                   java.time.Instant until);

    /** Releases a hold early. Returns false when it does not exist. */
    boolean release(String id, String actor);

    /**
     * The first active hold that forbids deleting {@code day}, or null when the day may be purged.
     * Returning the hold (not a boolean) is what lets the refusal name the hold in the audit row.
     */
    LegalHold blockFor(LocalDate day);

    /** True when any active hold covers today (used by quarantine eviction's safety check). */
    boolean anyEnvironmentHold();
}

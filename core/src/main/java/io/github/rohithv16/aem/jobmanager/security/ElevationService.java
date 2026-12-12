package io.github.rohithv16.aem.jobmanager.security;

import java.time.Instant;

/**
 * Time-boxed break-glass elevation of the console's write mode.
 *
 * <p>Read-only mode is the shipped default and is meant to be changed deliberately. A config change
 * is neither attributable, nor time-boxed, nor tied to a change window — so the moment writes are
 * enabled is the highest-risk transition the product has. This service makes it an auditable,
 * expiring act instead: an administrator grants writes for a bounded number of minutes with a
 * reason and an optional ticket, and the grant lapses on its own.</p>
 *
 * <p>The config remains the ceiling: elevation is only possible when {@code allowElevation} is on,
 * and it never overrides a config-level lock.</p>
 */
public interface ElevationService {

    /** Base path of the single elevation record; written by the service user only. */
    String BASE_PATH = "/var/aem-job-manager/elevation";

    /** Shortest and longest grant accepted, regardless of configuration. */
    int MIN_MINUTES = 5;
    int MAX_MINUTES = 240;

    /**
     * @param id        stable identifier of this grant (epoch millis, as a string). Carried into the
     *                  audit metadata of every write made while the grant was live, so an auditor can
     *                  attribute a write to the break-glass request that permitted it.
     * @param grantedAt when writes were enabled
     * @param expiresAt when they lapse without any further action
     */
    record State(String id, String actor, String reason, String ticket, Instant grantedAt,
                 Instant expiresAt) {

        public boolean active() {
            return expiresAt != null && expiresAt.isAfter(Instant.now());
        }
    }

    /** The live grant, or {@code null} when there is none, it was revoked, or it has lapsed. */
    State active();

    /** Grants (or replaces) the elevation and returns the new state. */
    State grant(String actor, String reason, String ticket, int minutes);

    /** Revokes early; returns false when there was nothing to revoke. */
    boolean revoke(String actor);

    /**
     * Deletes a record that has lapsed, so the expiry is a fact in the audit trail rather than
     * something inferred from a timestamp.
     *
     * @return the state that lapsed, or {@code null} when nothing did
     */
    State expireIfDue();
}

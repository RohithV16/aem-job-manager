package io.github.rohithv16.aem.jobmanager.security;

import io.github.rohithv16.aem.jobmanager.config.AemRepositoryPaths;

import java.time.Instant;
import java.util.List;

/**
 * Time-boxed break-glass elevation of the console's write mode, held per user.
 *
 * <p>Read-only mode is the shipped default and is meant to be changed deliberately. A config change
 * is neither attributable, nor time-boxed, nor tied to a change window — so the moment writes are
 * enabled is the highest-risk transition the product has. This service makes it an auditable,
 * expiring act instead: an administrator grants <em>their own session</em> writes for a bounded
 * number of minutes with a reason and an optional ticket, and the grant lapses on its own.</p>
 *
 * <p>A grant belongs to exactly one user. The store keeps one record per user under
 * {@link #BASE_PATH}, and every read verifies the id stored on the record against the id it was
 * asked about, so a grant for one person can never elevate another.</p>
 *
 * <p>Eligibility is role-based: any resolved administrator can elevate their own session, while
 * the ceiling on the window is fixed by configuration rather than a separate global switch.</p>
 */
public interface ElevationService {

    /** Base path of the per-user elevation records; written by the service user only. */
    String BASE_PATH = AemRepositoryPaths.ELEVATION_PATH;

    /** Shortest and longest grant accepted, regardless of configuration. */
    int MIN_MINUTES = 5;
    int MAX_MINUTES = 240;

    /**
     * @param id        stable identifier of this grant (epoch millis, as a string). Carried into the
     *                  audit metadata of every write made while the grant was live, so an auditor can
     *                  attribute a write to the break-glass request that permitted it.
     * @param userId    the grant holder. A record is only ever returned to this user.
     * @param grantedAt when writes were enabled for {@code userId}
     * @param expiresAt when they lapse without any further action
     */
    record State(String id, String userId, String reason, String ticket, Instant grantedAt,
                 Instant expiresAt) {

        public boolean active() {
            return expiresAt != null && expiresAt.isAfter(Instant.now());
        }
    }

    /** The live grant for this user, or {@code null}. A grant never applies to anyone else. */
    State active(String userId);

    /** Grants (or replaces) the caller's own elevation and returns the new state. */
    State grant(String userId, String reason, String ticket, int minutes);

    /** Revokes this user's grant early; false when there was nothing to revoke. */
    boolean revoke(String userId);

    /**
     * Every lapsed grant still on record, without clearing anything, so the caller can audit each
     * holder before the evidence is removed. Called by the nightly retention task and followed by
     * {@link #clearLapsed(State)} once the audit row is recorded.
     *
     * @return the grants that have lapsed, empty when none have
     */
    List<State> lapsed();

    /** This user's lapsed grant still on record, or {@code null} when none is due. */
    State lapsedFor(String userId);

    /**
     * Clears one lapsed record after its expiry was audited. Refuses when the record is absent,
     * belongs to someone else, is revoked, has not lapsed, or was replaced by a newer grant.
     *
     * @return true when the record was cleared and committed
     */
    boolean clearLapsed(State state);

    /**
     * Clears every revoked record. A revocation is not a lapse, so no expiry audit is recorded.
     *
     * @return the number of revoked records cleared
     */
    int clearRevoked();
}

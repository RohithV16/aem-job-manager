package io.github.rohithv16.aem.jobmanager.audit;

import io.github.rohithv16.aem.jobmanager.model.JobDtos;

import java.util.Set;

/**
 * Append-only audit store and read model.
 *
 * <p>Tamper evidence belongs to the platform's log forwarder, not to an in-repo hash chain: the
 * durable rows here are for operators, and a copy shipped to an external SIEM is what an auditor
 * relies on.</p>
 */
public interface AuditService {

    String BASE_PATH = String.join("/", "", "var", "aem-job-manager", "audit");

    /**
     * Persists an event. Returns false when the service resolver or repository write fails;
     * callers must not fail the underlying operation because auditing failed.
     */
    boolean append(AuditEvent event);

    JobDtos.AuditPage query(AuditQuery query);

    /** Deletes expired day buckets. */
    JobDtos.PurgeOutcome purge(int olderThanDays, String actor);

    /** Backwards-compatible form: the actor is {@code system}. */
    default int purge(int olderThanDays) {
        return purge(olderThanDays, "system").buckets();
    }

    long count();

    /** Newest audit timestamp per user, over at most {@code maxDays} day buckets. */
    java.util.Map<String, Long> lastActivity(Set<String> userIds, int maxDays);
}

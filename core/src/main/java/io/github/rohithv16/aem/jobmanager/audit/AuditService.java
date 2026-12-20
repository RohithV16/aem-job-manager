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
     * Persists an event. Returns false when the service resolver, repository write, or (in a
     * sink-only deployment) sink delivery fails. Write paths must refuse to mutate when this
     * returns false.
     */
    boolean append(AuditEvent event);

    JobDtos.AuditPage query(AuditQuery query);

    /**
     * Deletes expired day buckets. Called only by the scheduled {@code AuditRetentionJobExecutor}; there is
     * no HTTP or console entry point that triggers a purge.
     */
    JobDtos.PurgeOutcome purge(int olderThanDays);

    long count();

    /** Newest audit timestamp per user, over at most {@code maxDays} day buckets. */
    java.util.Map<String, Long> lastActivity(Set<String> userIds, int maxDays);
}

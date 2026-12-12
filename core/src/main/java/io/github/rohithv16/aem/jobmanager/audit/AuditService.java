package io.github.rohithv16.aem.jobmanager.audit;

import io.github.rohithv16.aem.jobmanager.model.JobDtos;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

/**
 * Append-only audit store and read model.
 */
public interface AuditService {

    String BASE_PATH = "/var/aem-job-manager/audit";
    /** F7.3: purge receipts live outside the retention tree and are never purged. */
    String RECEIPT_PATH = "/var/aem-job-manager/receipts";

    /**
     * Persists an event. Returns false when the service resolver or repository write fails;
     * callers must not fail the underlying operation because auditing failed.
     */
    boolean record(AuditEvent event);

    JobDtos.AuditPage query(AuditQuery query);

    /**
     * F7.3: deletes expired day buckets, refusing any bucket a legal hold covers.
     *
     * @param actor the principal that requested the purge, recorded on the receipt
     */
    JobDtos.PurgeOutcome purge(int olderThanDays, String actor);

    /** Backwards-compatible form: the actor is {@code system}. */
    default int purge(int olderThanDays) {
        return purge(olderThanDays, "system").buckets();
    }

    long count();

    // --- F7.2 chain -----------------------------------------------------------------------------

    /** Verifies every day bucket in {@code from..to}, reporting the first break. */
    JobDtos.AuditVerify verify(LocalDate from, LocalDate to);

    /**
     * Writes (or rewrites) the seal for one day bucket. Idempotent: an existing seal that matches
     * is left alone.
     *
     * @return the seal, or null when the bucket has no chained rows or the store is unavailable
     */
    AuditChain.Seal seal(LocalDate day);

    /** The stored seal for a day, or null. */
    AuditChain.Seal sealOf(LocalDate day);

    // --- F7.3 receipts and holds ----------------------------------------------------------------

    /** Purge receipts, newest first. */
    List<JobDtos.PurgeReceipt> receipts(int limit);

    /** The most recent hash of the audit chain, for a receipt or a dashboard column. */
    String headHash();

    /** Newest audit timestamp per user, over at most {@code maxDays} day buckets. */
    java.util.Map<String, Long> lastActivity(Set<String> userIds, int maxDays);
}

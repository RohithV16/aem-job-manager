package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import org.apache.sling.event.jobs.Job;

/**
 * Captures the evidence of a terminal failure before the history entry is removed or ages out
 * (F2.5), and redrives it as a new job.
 */
public interface QuarantineService {

    /**
     * Stores the job if it is a terminal failure that is not already stored.
     *
     * @return true when a new record was written
     */
    boolean capture(Job job);

    /**
     * Captures every recent failure it has not seen, up to a fixed per-state read cap, then evicts
     * expired and over-ceiling records. Only console-owned topics are captured.
     *
     * @return the number of records written by this pass
     */
    int sweep();

    /** The Parked list, newest first. {@code fingerprint} narrows it to one issue. */
    JobDtos.QuarantinePage list(String fingerprint, int limit);

    /**
     * One stored record. The caller audits the read.
     *
     * @throws io.github.rohithv16.aem.jobmanager.api.support.ApiException when the id is invalid,
     *                                                              the record is missing or hidden,
     *                                                              or the store is unavailable
     */
    JobDtos.QuarantineRecord read(String id);

    /**
     * One stored record for the administrator-only redact action, including a record whose topic is
     * now hidden. Redaction must stay possible for evidence captured before the topic was hidden.
     *
     * @throws io.github.rohithv16.aem.jobmanager.api.support.ApiException when the id is invalid,
     *         the record is missing, or the store is unavailable
     */
    JobDtos.QuarantineRecord readForRedaction(String id);

    /**
     * Creates a new job from the stored payload and records the new id on the quarantine node.
     *
     * @throws io.github.rohithv16.aem.jobmanager.api.support.ApiException when the id is invalid,
     *                                                              the record is missing or hidden,
     *                                                              or the store is unavailable; a payload
     *                                                              with redacted or omitted properties is
     *                                                              refused in the returned response
     */
    JobDtos.RedriveResponse redrive(String id, String actor);

    /**
     * Like {@link #redrive(String, String)}, with an optional caller-supplied idempotency key.
     * Implementations that do not support keys keep the two-argument behaviour.
     */
    default JobDtos.RedriveResponse redrive(String id, String actor, String requestId) {
        return redrive(id, actor);
    }

    /**
     * F7.3: blanks the free text of one quarantine record and returns what changed plus the
     * irreversibility caveat (versioning / backups). The stored copy is overwritten in place.
     */
    JobDtos.RedactionResult redact(String id, String actor, String reason);

    /** Total bytes currently stored, for the ceiling warning. */
    long sizeBytes();

    /**
     * Applies the TTL and the total-size ceiling. Called after capture activity (a sweep and
     * throttled listener batches) and from the nightly retention job, so expired or oversized
     * records are reclaimed even on a quiet instance.
     */
    void evict();
}

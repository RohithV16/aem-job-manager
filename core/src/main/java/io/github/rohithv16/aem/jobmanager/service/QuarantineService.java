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
     * Captures every recent failure it has not seen, then evicts expired and over-ceiling records.
     *
     * @return the number of records written by this pass
     */
    int sweep();

    /** The Parked list, newest first. {@code fingerprint} narrows it to one issue. */
    JobDtos.QuarantinePage list(String fingerprint, int limit);

    /** One stored record, or null. The caller audits the read. */
    JobDtos.QuarantineRecord read(String id);

    /**
     * Creates a new job from the stored payload and records the new id on the quarantine node.
     *
     * @throws io.github.rohithv16.aem.jobmanager.api.support.ApiException when the record is missing or the
     *                                                              payload cannot be replayed
     */
    JobDtos.RedriveResponse redrive(String id, String actor);

    /**
     * F7.3: blanks the free text of one quarantine record and returns what changed plus the
     * irreversibility caveat (versioning / backups). The stored copy is overwritten in place.
     */
    JobDtos.RedactionResult redact(String id, String actor, String reason);

    /** Total bytes currently stored, for the ceiling warning. */
    long sizeBytes();
}

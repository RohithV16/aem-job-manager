package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.model.JobDtos;

/**
 * T10.3: a server-side, chunked and cancellable recovery batch.
 *
 * <p>{@code maxBulkActions} is the right bound for an interactive request and the wrong shape for an
 * incident that left hundreds of jobs {@code FAILED}: an HTTP write holds a servlet thread while it
 * stops, retries or clones each job. This service takes the whole selection, records a batch, and
 * works through it in the background in chunks of {@link
 * io.github.rohithv16.aem.jobmanager.config.JobManagerSettings#maxBulkActions()}, pausing between
 * chunks so a recovery cannot saturate the job manager.</p>
 *
 * <p>The safety property is that a batch never exceeds the caller's own authorization: the
 * capabilities captured at request time are handed back to {@link JobControlService#execute} for
 * every chunk, so each job is re-authorized by {@code JobActionPolicy} exactly as an interactive
 * action would be. Batching is a throughput change, never a permission change.</p>
 */
public interface BulkRecoveryService {

    /** Where one batch record lives: {@code /var/aem-job-manager/bulk/<id>}. */
    String BASE_PATH = "/var/aem-job-manager/bulk";

    /** Stable refusal codes, mapped by the endpoint to its own status and wording. */
    String ACTION_UNSUPPORTED = "BULK_ACTION_UNSUPPORTED";
    String IDS_REQUIRED = "BULK_IDS_REQUIRED";
    String TOO_LARGE = "BULK_TOO_LARGE";
    String STORE_UNAVAILABLE = "BULK_STORE_UNAVAILABLE";

    /**
     * Claims a record and starts the batch on a single-threaded executor, returning the initial
     * {@code QUEUED} status.
     *
     * @param capabilities the caller's capabilities, captured now and re-applied per job
     * @param actor        the caller, recorded as the batch creator and on every runner audit row
     * @throws IllegalArgumentException with a stable code as its message: {@code
     *                                  BULK_ACTION_UNSUPPORTED}, {@code BULK_IDS_REQUIRED} or
     *                                  {@code BULK_TOO_LARGE}
     * @throws IllegalStateException    when the batch record cannot be claimed, so nothing runs
     */
    JobDtos.BulkStatus start(JobDtos.BulkRequest request, JobDtos.Capabilities capabilities,
                             String actor);

    /** The live progress record, or {@code null} when no batch has that id. */
    JobDtos.BulkStatus status(String id);

    /**
     * Cooperative cancel: the chunk in flight finishes, the next one does not start.
     *
     * @return true when the batch was still {@code QUEUED} or {@code RUNNING}; false when it was
     *         unknown or already finished, in which case nothing changed
     */
    boolean cancel(String id);

    /**
     * Deletes finished batch records older than the cutoff, so the tree cannot grow for the life of
     * the instance. A batch that is still {@code QUEUED} or {@code RUNNING} is never removed.
     *
     * @return the number of records removed
     */
    int purgeOlderThan(long maxAgeMillis);
}

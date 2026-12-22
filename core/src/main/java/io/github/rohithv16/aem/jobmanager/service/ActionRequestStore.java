package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.config.AemRepositoryPaths;

import java.util.Set;

/**
 * Idempotency record for {@code POST …/api/action}.
 *
 * <p>A client that times out cannot tell whether the stop happened. Sending the same batch again
 * would stop twice, retry twice or clone a job twice, so the applied result is kept under
 * {@code /var/aem-job-manager/requests/<requestId>} and replayed instead.</p>
 *
 * <p>Three facts are needed to replay safely: the stored response, the fingerprint of the request
 * that produced it, and which items were already applied. A client that reuses a request id for a
 * different batch is a bug, not a retry, and it is refused rather than answered with a result that
 * belongs to another set of ids. The per-item markers are what makes the stale-claim recovery
 * safe: a pod that died mid-batch leaves markers behind, and the retry skips those ids instead of
 * stopping or requeueing them a second time.</p>
 *
 * <p>The store is written by the bundle service user only; request users never read it directly.</p>
 */
public interface ActionRequestStore {

    String BASE_PATH = AemRepositoryPaths.REQUESTS_PATH;

    /** {@code COMPLETED} carries a replayable response; {@code IN_PROGRESS} is a concurrent claim. */
    String STATUS_IN_PROGRESS = "IN_PROGRESS";
    String STATUS_COMPLETED = "COMPLETED";
    /**
     * Applied, but the result could not be stored. The claim is kept — with its per-job markers —
     * so a retry of the same id skips the jobs that already ran instead of executing the batch a
     * second time. Abandoning it would delete exactly the evidence the retry needs. A claim marked
     * INCOMPLETE before any applied marker was stored is refused on reclaim: the executed item is
     * unknown, so it must never run again.
     */
    String STATUS_INCOMPLETE = "INCOMPLETE";

    /**
     * @param created epoch millis of the claim, used to expire a caller that died mid-request
     */
    record Entry(String status, String fingerprint, long created, JobDtos.ActionResponse response) {
    }

    /** Returns the stored entry, or {@code null} when the id has never been claimed. */
    Entry find(String requestId);

    /**
     * Claims the id for this request.
     *
     * @return true when the caller may execute; false when the id is already completed or is held
     *         by a live request, in which case {@link #find(String)} answers why.
     */
    boolean claim(String requestId, String fingerprint, String action, String actor, int jobCount);

    /**
     * The ids of this request that were already applied by an earlier, interrupted attempt.
     *
     * <p>Empty for a fresh claim. This is the recovery path for C1: a stale claim is re-claimed in
     * place, keeping its markers, and the caller must not execute those ids again.</p>
     */
    Set<String> applied(String requestId);

    /**
     * Records that one item of the batch finished, so a reclaim can skip it.
     *
     * @return true when the marker was persisted (or was already present); false when it could
     *         not be recorded, in which case the caller must stop the batch rather than risk a
     *         retry re-executing an item whose marker is missing
     */
    boolean markApplied(String requestId, String jobId);

    /**
     * Stores the applied result so a repeat request replays it.
     *
     * @return true when the response was persisted. A false return is load-bearing: the caller must
     *         not report success, because a request that believes it completed but stored nothing
     *         would be re-executed once the claim went stale.
     */
    boolean complete(String requestId, JobDtos.ActionResponse response);

    /**
     * Marks a claim as applied-but-not-stored, keeping its per-job markers for the retry.
     *
     * @return false when the record could not be updated
     */
    boolean markIncomplete(String requestId);

    /** Removes a claim whose execution failed, so the client may retry the same id. */
    void abandon(String requestId);

    /**
     * Deletes every record older than {@code maxAgeMillis}, so the store cannot grow for the life of
     * the instance. Records exist to replay a retry of the same request id; once that window has
     * passed they are dead weight.
     *
     * @return the number of records removed
     * @throws IllegalStateException when the store is unavailable, a delete or the commit fails;
     *         the caller records the retention outcome as an error
     */
    int purgeOlderThan(long maxAgeMillis);
}

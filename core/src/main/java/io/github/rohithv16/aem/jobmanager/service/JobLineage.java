package io.github.rohithv16.aem.jobmanager.service;

import org.apache.sling.event.jobs.Job;

/**
 * Finds the clone a job produced (F2.1), for the duplicate guard and the reverse link.
 *
 * <p>{@code JobManager#getJob(String, Map)} is the intended API and is tried first, but its
 * template filter does not reliably match job properties whose name contains a namespace prefix on
 * every Sling version this console runs on (observed on the local SDK: the clone exists and its
 * property is readable, {@code getJob} still returns null). So the guard falls back to a bounded
 * scan of the clone's own topic - the same answer, at the cost of a few small queries on a rare
 * write.</p>
 */
public interface JobLineage {

    /** Written on a clone; never read into a clone's own payload. */
    String REQUEUED_FROM = "ajm:requeuedFrom";
    String REQUEUED_BY = "ajm:requeuedBy";
    String REQUEUED_AT = "ajm:requeuedAt";
    String ROOT_JOB_ID = "ajm:rootJobId";

    /** The clone this job produced, or null. Short-lived cached for display/reverse-link reads. */
    Job cloneOf(Job job);

    /**
     * Fresh lookup for write guards (requeue duplicate check): bypasses the display cache so a clone
     * created a moment ago cannot be missed.
     *
     * @throws LookupIncompleteException when the source topic has at least the scan cap's worth of
     *         candidates and no clone matched, so the guard cannot prove that none exists
     */
    default Job cloneOfFresh(Job job) {
        return cloneOf(job);
    }

    /** The bounded scan could not prove whether a clone exists; a write guard must not guess. */
    final class LookupIncompleteException extends RuntimeException {
        public LookupIncompleteException(String jobId) {
            super("The clone lookup for " + jobId + " reached the scan limit without a conclusive "
                    + "answer.");
        }
    }
}

package io.github.rohithv16.aem.jobmanager.service;

import org.apache.sling.event.jobs.Job;
import org.apache.sling.event.jobs.JobManager;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * Finds the clone a job produced (F2.1), for the duplicate guard and the reverse link.
 *
 * <p>{@link JobManager#getJob(String, Map)} is the intended API and is tried first, but its
 * template filter does not reliably match job properties whose name contains a namespace prefix on
 * every Sling version this console runs on (observed on the local SDK: the clone exists and its
 * property is readable, {@code getJob} still returns null). So the guard falls back to a bounded
 * scan of the clone's own topic - the same answer, at the cost of a few small queries on a rare
 * write.</p>
 */
@Component(service = JobLineage.class, immediate = true)
public class JobLineage {

    /** Written on a clone; never read into a clone's own payload. */
    public static final String REQUEUED_FROM = "ajm:requeuedFrom";
    public static final String REQUEUED_BY = "ajm:requeuedBy";
    public static final String REQUEUED_AT = "ajm:requeuedAt";
    public static final String ROOT_JOB_ID = "ajm:rootJobId";

    private static final Logger LOG = LoggerFactory.getLogger(JobLineage.class);
    /** Bounded: the guard only has to find a clone that was made from this exact job. */
    private static final int SCAN = 25;

    @Reference
    private JobManager jobManager;

    /** The clone this job produced, or null. */
    public Job cloneOf(Job job) {
        if (job == null || job.getId() == null || job.getTopic() == null) {
            return null;
        }
        try {
            Job direct = jobManager.getJob(job.getTopic(),
                    Map.of(REQUEUED_FROM, job.getId()));
            if (direct != null) {
                return direct;
            }
        } catch (RuntimeException exception) {
            LOG.debug("getJob template lookup failed for {}", job.getId(), exception);
        }
        for (JobManager.QueryType type : List.of(JobManager.QueryType.ALL,
                JobManager.QueryType.SUCCEEDED, JobManager.QueryType.ERROR,
                JobManager.QueryType.STOPPED, JobManager.QueryType.GIVEN_UP,
                JobManager.QueryType.DROPPED)) {
            Job match = scan(type, job);
            if (match != null) {
                return match;
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private Job scan(JobManager.QueryType type, Job job) {
        try {
            Collection<Job> candidates = jobManager.findJobs(type, job.getTopic(), SCAN,
                    (Map<String, Object>[]) null);
            if (candidates == null) {
                return null;
            }
            for (Job candidate : candidates) {
                if (candidate == null || candidate.getId() == null) {
                    continue;
                }
                if (job.getId().equals(String.valueOf(candidate.getProperty(REQUEUED_FROM)))) {
                    return candidate;
                }
            }
        } catch (RuntimeException exception) {
            LOG.debug("Clone scan failed for {} in {}", job.getId(), type, exception);
        }
        return null;
    }
}

package io.github.rohithv16.aem.jobmanager.service.impl;

import io.github.rohithv16.aem.jobmanager.service.JobLineage;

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
 * Finds the clone a job produced, for the duplicate guard and the reverse link.
 *
 * <p>{@link JobManager#getJob(String, Map)} is the intended API and is tried first, but its
 * template filter does not reliably match job properties whose name contains a namespace prefix on
 * every Sling version this console runs on (observed on the local SDK: the clone exists and its
 * property is readable, {@code getJob} still returns null). So the guard falls back to a bounded
 * scan of the clone's own topic - the same answer, at the cost of a few small queries on a rare
 * write.</p>
 */
@Component(service = JobLineage.class, immediate = true)
public class JobLineageImpl implements JobLineage {

    private static final Logger LOG = LoggerFactory.getLogger(JobLineageImpl.class);
    /** Bounded scan per query type; hitting the cap without a match fails a write guard closed. */
    private static final int SCAN = 200;
    /** Avoids repeating the two-type fallback on every detail poll for the same unchanged job. */
    private static final long CACHE_MS = 2_000L;
    private static final int CACHE_MAX = 128;

    @Reference
    private JobManager jobManager;

    private final Map<String, CachedClone> cache = java.util.Collections.synchronizedMap(
            new java.util.LinkedHashMap<>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, CachedClone> eldest) {
                    return size() > CACHE_MAX;
                }
            });

    private record CachedClone(long at, long state, Job cloneJob) {
    }

    @Override
    public Job cloneOf(Job job) {
        if (job == null || job.getId() == null || job.getTopic() == null) {
            return null;
        }
        long now = System.currentTimeMillis();
        long state = job.getJobState() == null ? -1L : job.getJobState().ordinal();
        CachedClone cached = cache.get(job.getId());
        if (cached != null && cached.state() == state && now - cached.at() >= 0
                && now - cached.at() < CACHE_MS) {
            return cached.cloneJob();
        }
        Job resolved = resolveClone(job, false);
        cache.put(job.getId(), new CachedClone(now, state, resolved));
        return resolved;
    }

    @Override
    public Job cloneOfFresh(Job job) {
        if (job == null || job.getId() == null || job.getTopic() == null) {
            return null;
        }
        Job resolved = resolveClone(job, true);
        long state = job.getJobState() == null ? -1L : job.getJobState().ordinal();
        cache.put(job.getId(), new CachedClone(System.currentTimeMillis(), state, resolved));
        return resolved;
    }

    private Job resolveClone(Job job, boolean strict) {
        String claimKey = AjmProperties.requeueClaimKey(job.getId());
        // REQUEUED_FROM is kept for clones created before the deterministic stamp existed; the
        // stamp is the exact lookup that stays conclusive on a busy topic where the
                // bounded scan cannot prove absence. Both are tried before any scan on a write guard.
        List<Map<String, Object>> filters = strict
                ? List.of(Map.of(REQUEUED_FROM, job.getId()),
                        Map.of(AjmProperties.KEY_REQUEUE_CLAIM, claimKey))
                : List.of(Map.of(REQUEUED_FROM, job.getId()));
        for (Map<String, Object> filter : filters) {
        try {
                Job direct = jobManager.getJob(job.getTopic(), filter);
            if (direct != null) {
                return direct;
            }
        } catch (RuntimeException exception) {
            LOG.debug("getJob template lookup failed for {}", job.getId(), exception);
        }
        }
        boolean primaryCapped = false;
        for (JobManager.QueryType type : List.of(
                JobManager.QueryType.ALL, JobManager.QueryType.HISTORY)) {
            ScanMatch match = scan(type, job, claimKey);
            if (match.job() != null) {
                return match.job();
            }
            primaryCapped |= match.capped();
        }
        if (!primaryCapped) {
            return null;
        }
        // A mixed-state topic can fill the shared ALL/HISTORY window with newer jobs of one
        // state; check each state's own window before concluding the clone is absent.
        boolean fallbackCapped = false;
        for (JobManager.QueryType type : List.of(
                JobManager.QueryType.ACTIVE, JobManager.QueryType.QUEUED,
                JobManager.QueryType.SUCCEEDED, JobManager.QueryType.ERROR,
                JobManager.QueryType.STOPPED, JobManager.QueryType.GIVEN_UP,
                JobManager.QueryType.DROPPED)) {
            ScanMatch match = scan(type, job, claimKey);
            if (match.job() != null) {
                return match.job();
            }
            fallbackCapped |= match.capped();
        }
        if (strict && fallbackCapped) {
            // The scan window contained only unrelated jobs: an older clone may exist beyond it,
            // so a write guard must refuse rather than create a second clone.
            throw new LookupIncompleteException(job.getId());
        }
        return null;
    }

    private static boolean matchesClone(Job candidate, String sourceId, String claimKey) {
        if (candidate == null || candidate.getId() == null) {
            return false;
        }
        return sourceId.equals(String.valueOf(candidate.getProperty(REQUEUED_FROM)))
                || claimKey.equals(String.valueOf(candidate.getProperty(AjmProperties.KEY_REQUEUE_CLAIM)));
    }

    private record ScanMatch(Job job, boolean capped) {
    }

    private ScanMatch scan(JobManager.QueryType type, Job job, String claimKey) {
        try {
            Collection<Job> candidates = jobManager.findJobs(type, job.getTopic(), SCAN,
                    (Map<String, Object>[]) null);
            if (candidates == null) {
                return new ScanMatch(null, false);
            }
            boolean capped = candidates.size() >= SCAN;
            if (capped) {
                LOG.warn("Clone lookup for {} reached the {}-job scan cap on {}; a clone older "
                        + "than the cap may not be found", job.getId(), SCAN, type);
            }
            for (Job candidate : candidates) {
                if (matchesClone(candidate, job.getId(), claimKey)) {
                    return new ScanMatch(candidate, capped);
                }
            }
            return new ScanMatch(null, capped);
        } catch (RuntimeException exception) {
            LOG.debug("Clone scan failed for {} in {}", job.getId(), type, exception);
            return new ScanMatch(null, true);
        }
    }
}

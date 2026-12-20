package io.github.rohithv16.aem.jobmanager.util;

import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import org.apache.sling.event.jobs.Job;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * T8.5: the orphan flag is an observation about a live job on an instance the heartbeat registry no
 * longer knows.
 *
 * <p>The three cases below are the whole contract. A fourth (an empty but readable registry) pins the
 * difference between "nothing is alive" and "we could not look": only the first may flag, because an
 * unreadable registry that flagged everything would train operators to ignore the pill.</p>
 */
class JobMapperOrphanTest {

    private static JobDtos.Capabilities admin() {
        return new JobDtos.Capabilities("admin", true, true, true, true, true, true, true, false, true, null);
    }

    private static Job job(Job.JobState state, String created, String target) {
        Job job = mock(Job.class);
        when(job.getJobState()).thenReturn(state);
        when(job.getCreatedInstance()).thenReturn(created);
        when(job.getTargetInstance()).thenReturn(target);
        return job;
    }

    private static JobDtos.Job map(Job job, Set<String> activeInstances) {
        return JobMapper.toDtoWithDetails(job, null, false, admin(), null,
                new JobMapper.Details(null, false, null, JobMapper.Annotations.NONE, activeInstances));
    }

    @Test
    void anActiveJobOnAnUnknownInstanceIsOrphaned() {
        JobDtos.Job mapped = map(job(Job.JobState.ACTIVE, "live-1", "gone-1"), Set.of("live-1"));

        assertTrue(mapped.orphaned());
        // The two facts the pill's tooltip names travel with the flag.
        assertEquals("live-1", mapped.createdInstance());
        assertEquals("gone-1", mapped.targetInstance());
    }

    @Test
    void aTerminalJobIsNeverOrphaned() {
        JobDtos.Job mapped = map(job(Job.JobState.SUCCEEDED, "live-1", "gone-1"), Set.of("live-1"));

        assertFalse(mapped.orphaned(), "a finished job's instance no longer matters");
    }

    @Test
    void withoutATopologySnapshotNothingIsFlagged() {
        JobDtos.Job mapped = map(job(Job.JobState.ACTIVE, "live-1", "gone-1"), null);

        assertFalse(mapped.orphaned(), "an unreadable registry is not 'no instance is alive'");
    }

    @Test
    void aLiveInstanceIsNotFlagged() {
        assertFalse(map(job(Job.JobState.ACTIVE, "live-1", "live-1"), Set.of("live-1")).orphaned());
    }

    /** An unpinned job carries only its creator, which is not where it runs: nothing is judged. */
    @Test
    void withoutATargetNothingIsJudged() {
        assertFalse(map(job(Job.JobState.QUEUED, "gone-2", null), Set.of("live-1")).orphaned(),
                "the pod that enqueued it may be gone while another pod runs the job");
        assertFalse(map(job(Job.JobState.ACTIVE, "live-1", null), Set.of()).orphaned());
    }

    /** A readable-but-empty registry is a real answer: a pinned job has nowhere to run. */
    @Test
    void anEmptyRegistryFlagsAPinnedJob() {
        assertTrue(map(job(Job.JobState.ACTIVE, "live-1", "live-1"), Set.of()).orphaned());
    }

    /** Nothing to compare against: a job with no instance fact is never called orphaned. */
    @Test
    void aJobWithoutInstanceFactsIsNotFlagged() {
        assertFalse(map(job(Job.JobState.ACTIVE, null, null), Set.of()).orphaned());
        assertFalse(map(job(Job.JobState.ACTIVE, "  ", null), Set.of()).orphaned());
    }

    /** The helper itself, so a caller can judge a job without building a DTO. */
    @Test
    void theFlagIsTheSameThroughTheHelper() {
        assertTrue(JobMapper.orphaned(job(Job.JobState.ACTIVE, "live-1", "gone-1"), Set.of("live-1")));
        assertFalse(JobMapper.orphaned(job(Job.JobState.ACTIVE, "live-1", "gone-1"), null));
        assertFalse(JobMapper.orphaned(null, Set.of("live-1")));
    }
}

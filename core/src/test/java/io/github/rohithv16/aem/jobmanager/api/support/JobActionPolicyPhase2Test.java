package io.github.rohithv16.aem.jobmanager.api.support;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.service.TopicCatalog;
import org.apache.sling.event.jobs.Job;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * F2.1/F2.2/F2.6: re-running a succeeded job needs its own switch, a suspended queue blocks
 * requeue, and SCHEDULE follows the same state rules as a clone.
 */
class JobActionPolicyPhase2Test {

    private static final String TOPIC = "com/mandg/import";

    private static JobDtos.Capabilities operator() {
        return new JobDtos.Capabilities("operator", true, true, true, false, true, false, false,
                false, true);
    }

    private static JobManagerSettings settings() {
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.allowStop()).thenReturn(true);
        when(settings.allowRetry()).thenReturn(true);
        when(settings.allowRemove()).thenReturn(true);
        when(settings.allowRequeue()).thenReturn(true);
        when(settings.allowSchedule()).thenReturn(true);
        when(settings.allowOotbOperations()).thenReturn(true);
        return settings;
    }

    private static TopicCatalog catalog() {
        TopicCatalog catalog = mock(TopicCatalog.class);
        when(catalog.isCustom(anyString())).thenReturn(true);
        return catalog;
    }

    private static Job job(Job.JobState state) {
        Job job = mock(Job.class);
        when(job.getId()).thenReturn("job-1");
        when(job.getTopic()).thenReturn(TOPIC);
        when(job.getJobState()).thenReturn(state);
        when(job.getRetryCount()).thenReturn(0);
        when(job.getNumberOfRetries()).thenReturn(10);
        return job;
    }

    @Test
    void requeueingASucceededJobIsRefusedWithoutTheRerunSwitch() {
        JobActionPolicy.Decision decision = JobActionPolicy.decide(JobActionPolicy.Action.REQUEUE,
                job(Job.JobState.SUCCEEDED), operator(), catalog(), settings(), false);

        assertFalse(decision.allowed());
        assertEquals(JobActionPolicy.RERUN_NOT_ALLOWED, decision.reason());
        assertTrue(JobActionPolicy.message(decision).contains("already succeeded"));
    }

    @Test
    void theRerunSwitchAllowsRequeueingASucceededJob() {
        JobManagerSettings settings = settings();
        when(settings.allowRerun()).thenReturn(true);

        assertTrue(JobActionPolicy.decide(JobActionPolicy.Action.REQUEUE,
                job(Job.JobState.SUCCEEDED), operator(), catalog(), settings, false).allowed());
    }

    @Test
    void aFailedJobIsStillRequeueableWithoutTheRerunSwitch() {
        assertTrue(JobActionPolicy.decide(JobActionPolicy.Action.REQUEUE, job(Job.JobState.ERROR),
                operator(), catalog(), settings(), false).allowed());
    }

    @Test
    void aSuspendedQueueBlocksRequeueButNotSchedule() {
        Job failed = job(Job.JobState.ERROR);

        assertEquals(JobActionPolicy.QUEUE_SUSPENDED, JobActionPolicy.decide(
                JobActionPolicy.Action.REQUEUE, failed, operator(), catalog(), settings(), true).reason());
        assertTrue(JobActionPolicy.decide(JobActionPolicy.Action.SCHEDULE, failed, operator(),
                catalog(), settings(), true).allowed(),
                "scheduling is a later announcement; it is not blocked by today's queue state");
    }

    @Test
    void scheduleNeedsAFinishedJobAndTheSameRoleAsRequeue() {
        assertEquals(JobActionPolicy.TERMINAL, JobActionPolicy.decide(JobActionPolicy.Action.SCHEDULE,
                job(Job.JobState.ACTIVE), operator(), catalog(), settings(), false).reason());
        assertEquals(JobActionPolicy.ROLE_TOO_LOW, JobActionPolicy.decide(JobActionPolicy.Action.SCHEDULE,
                job(Job.JobState.ERROR),
                new JobDtos.Capabilities("viewer", true, false, false, false, false, false, false,
                        false, true),
                catalog(), settings(), false).reason());
    }

    @Test
    void scheduleIsDisabledByItsOwnSwitch() {
        JobManagerSettings settings = settings();
        when(settings.allowSchedule()).thenReturn(false);

        assertEquals(JobActionPolicy.ACTION_DISABLED, JobActionPolicy.decide(
                JobActionPolicy.Action.SCHEDULE, job(Job.JobState.ERROR), operator(), catalog(),
                settings, false).reason());
    }
}

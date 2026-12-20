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
 * F2.1/F2.2: re-running a succeeded job needs its own switch, and a suspended queue blocks
 * requeue.
 */
class JobActionPolicyPhase2Test {

    private static final String TOPIC = "com/mandg/import";

    private static JobDtos.Capabilities operator() {
        return new JobDtos.Capabilities("operator", true, true, true, false, true, false, false,
                false, true, null);
    }

    private static JobManagerSettings settings() {
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.allowStop()).thenReturn(true);
        when(settings.allowRetry()).thenReturn(true);
        when(settings.allowRemove()).thenReturn(true);
        when(settings.allowRequeue()).thenReturn(true);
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
    void aSuspendedQueueBlocksRequeue() {
        Job failed = job(Job.JobState.ERROR);

        assertEquals(JobActionPolicy.QUEUE_SUSPENDED, JobActionPolicy.decide(
                JobActionPolicy.Action.REQUEUE, failed, operator(), catalog(), settings(), true).reason());
    }

}

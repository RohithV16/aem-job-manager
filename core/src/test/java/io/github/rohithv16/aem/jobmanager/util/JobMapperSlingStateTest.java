package io.github.rohithv16.aem.jobmanager.util;

import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import org.apache.sling.event.jobs.Job;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * F1.1: the DTO must carry the real Sling state next to the normalised bucket, and an unreadable
 * state must never look terminal (that would offer Remove/Requeue on a live job).
 */
class JobMapperSlingStateTest {

    private static JobDtos.Capabilities admin() {
        return new JobDtos.Capabilities("admin", true, true, true, true, true, true, true, false, true, null);
    }

    private static Job job(Job.JobState state) {
        Job job = mock(Job.class);
        when(job.getJobState()).thenReturn(state);
        return job;
    }

    @Test
    void rawStateNamesEverySlingStateUnchanged() {
        for (Job.JobState state : Job.JobState.values()) {
            assertEquals(state.name(), JobMapper.rawState(job(state)));
        }
    }

    @Test
    void givenUpReportsTheFailedBucketAndTheRawState() {
        JobDtos.Job dto = JobMapper.toDto(job(Job.JobState.GIVEN_UP), null, false, admin(), null);

        assertEquals("FAILED", dto.state());
        assertEquals("GIVEN_UP", dto.slingState());
        assertEquals(true, dto.terminal());
    }

    @Test
    void droppedReportsTheFailedBucketAndTheRawState() {
        JobDtos.Job dto = JobMapper.toDto(job(Job.JobState.DROPPED), null, false, admin(), null);

        assertEquals("FAILED", dto.state());
        assertEquals("DROPPED", dto.slingState());
    }

    @Test
    void errorKeepsItsRawIdentity() {
        assertEquals("ERROR", JobMapper.rawState(job(Job.JobState.ERROR)));
    }

    @Test
    void nullStateIsUnknownAndNotTerminal() {
        Job unreadable = job(null);
        JobDtos.Job dto = JobMapper.toDto(unreadable, null, false, admin(), null);

        assertEquals("UNKNOWN", JobMapper.rawState(unreadable));
        assertEquals("UNKNOWN", dto.slingState());
        assertFalse(JobMapper.terminal(unreadable), "an unreadable state must not be terminal");
        assertFalse(dto.terminal(), "an unreadable state must not be terminal");
        assertFalse(dto.allowedActions().contains("REMOVE"), "Remove must not be offered for an unreadable state");
        assertFalse(dto.allowedActions().contains("REQUEUE"), "Requeue must not be offered for an unreadable state");
    }

    @Test
    void aReadableFinishedStateIsStillTerminal() {
        assertTrue(JobMapper.terminal(job(Job.JobState.GIVEN_UP)));
        assertFalse(JobMapper.terminal(job(Job.JobState.ACTIVE)));
        assertFalse(JobMapper.terminal(job(Job.JobState.QUEUED)));
    }
}

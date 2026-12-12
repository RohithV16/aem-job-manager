package io.github.rohithv16.aem.jobmanager.util;

import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JobMapperPhasesTest {

    @Test
    void parsesPhaseMarkersFromTheLog() {
        List<JobDtos.Phase> phases = JobMapper.phases(
                new String[] { "Phase 1: download", "Phase 2: transform", "unrelated line" }, 1, 0, "ACTIVE");

        assertEquals(2, phases.size());
        assertEquals("download", phases.get(0).detail());
        assertEquals("COMPLETED", phases.get(0).status());
        assertEquals("IN_PROGRESS", phases.get(1).status());
    }

    @Test
    void derivesCardsFromTheStepCounterWhenTheLogHasNoMarkers() {
        List<JobDtos.Phase> phases = JobMapper.phases(
                new String[] { "starting", "working", "still working" }, 3, 10, "ACTIVE");

        assertEquals(10, phases.size());
        assertEquals("COMPLETED", phases.get(0).status());
        assertEquals("COMPLETED", phases.get(2).status());
        assertEquals("IN_PROGRESS", phases.get(3).status());
        assertEquals("PENDING", phases.get(4).status());
        assertEquals("Step 4 of 10", phases.get(3).detail());
    }

    @Test
    void marksTheCurrentStepFailedWhenTheJobFailed() {
        List<JobDtos.Phase> phases = JobMapper.phases(new String[0], 2, 5, "FAILED");

        assertEquals("COMPLETED", phases.get(1).status());
        assertEquals("FAILED", phases.get(2).status());
    }

    @Test
    void marksEveryStepCompletedForASucceededJob() {
        List<JobDtos.Phase> phases = JobMapper.phases(null, 4, 4, "SUCCEEDED");

        assertEquals(4, phases.size());
        assertTrue(phases.stream().allMatch(phase -> "COMPLETED".equals(phase.status())));
    }

    @Test
    void returnsNothingWhenThereIsNeitherALogNorAStepCount() {
        assertTrue(JobMapper.phases(null, 0, 0, "QUEUED").isEmpty());
        assertTrue(JobMapper.phases(new String[] { "no markers here" }, 0, -1, "QUEUED").isEmpty());
    }

    @Test
    void capsTheNumberOfSynthesisedCards() {
        assertEquals(40, JobMapper.phases(null, 0, 5_000, "ACTIVE").size());
    }
}

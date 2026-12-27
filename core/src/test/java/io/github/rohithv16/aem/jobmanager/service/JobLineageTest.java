package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.service.impl.JobLineageImpl;
import org.apache.sling.event.jobs.Job;
import org.apache.sling.event.jobs.JobManager;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The duplicate guard's lineage lookup: the template query first, then a bounded scan of the clone's
 * own topic, because the template filter does not match a namespaced property on every Sling
 * version. A lookup that cannot run must mean "no clone", never a broken write.
 */
class JobLineageTest {

    @Test
    void anIncompleteJobCannotHaveProducedAClone() throws Exception {
        JobLineage lineage = lineage(mock(JobManager.class));

        assertNull(lineage.cloneOf(null));
        assertNull(lineage.cloneOf(job(null, "com/acme/x")));
        assertNull(lineage.cloneOf(job("job-1", null)));
    }

    @Test
    void theTemplateQueryAnswersFirstWhenItWorks() throws Exception {
        JobManager jobManager = mock(JobManager.class);
        Job original = job("job-1", "com/acme/x");
        Job clone = job("clone-1", "com/acme/x");
        when(jobManager.getJob("com/acme/x", Map.of(JobLineage.REQUEUED_FROM, "job-1")))
                .thenReturn(clone);
        JobLineage lineage = lineage(jobManager);

        assertSame(clone, lineage.cloneOf(original));
    }

    @Test
    void aFailedTemplateQueryFallsBackToTheBoundedScan() throws Exception {
        JobManager jobManager = mock(JobManager.class);
        Job original = job("job-1", "com/acme/x");
        Job clone = job("clone-1", "com/acme/x");
        when(jobManager.getJob(any(), anyMap())).thenThrow(new IllegalStateException("no index"));
        when(jobManager.findJobs(JobManager.QueryType.ALL, "com/acme/x", 200, (Map<String, Object>[]) null))
                .thenReturn(List.of(clone));
        when(clone.getProperty(JobLineage.REQUEUED_FROM)).thenReturn("job-1");
        JobLineage lineage = lineage(jobManager);

        assertSame(clone, lineage.cloneOf(original),
                "the scan finds the same answer the template query could not");
    }

    @Test
    void theScanSkipsCandidatesThatAreNotTheCloneAndKeepsLooking() throws Exception {
        JobManager jobManager = mock(JobManager.class);
        Job original = job("job-1", "com/acme/x");
        Job other = job("clone-9", "com/acme/x");
        Job anonymous = job(null, "com/acme/x");
        Job match = job("clone-1", "com/acme/x");
        List<Job> candidates = new ArrayList<>();
        candidates.add(null);
        candidates.add(anonymous);
        candidates.add(other);
        candidates.add(match);
        when(jobManager.getJob(any(), anyMap())).thenReturn(null);
        when(jobManager.findJobs(any(), anyString(), anyLong(), any())).thenReturn(null);
        when(jobManager.findJobs(eq(JobManager.QueryType.HISTORY), anyString(), anyLong(), any()))
                .thenReturn(candidates);
        when(other.getProperty(JobLineage.REQUEUED_FROM)).thenReturn("someone-else");
        when(match.getProperty(JobLineage.REQUEUED_FROM)).thenReturn("job-1");
        JobLineage lineage = lineage(jobManager);

        assertSame(match, lineage.cloneOf(original));
    }

    @Test
    void aScanThatCannotRunIsJustNoClone() throws Exception {
        JobManager jobManager = mock(JobManager.class);
        Job original = job("job-1", "com/acme/x");
        when(jobManager.getJob(any(), anyMap())).thenThrow(new IllegalStateException("no index"));
        when(jobManager.findJobs(any(), anyString(), anyLong(), any()))
                .thenThrow(new IllegalStateException("query rejected"));
        JobLineage lineage = lineage(jobManager);

        assertNull(lineage.cloneOf(original));
    }

    @Test
    void aJobWithNoCloneReportsNullRatherThanTheOriginal() throws Exception {
        JobManager jobManager = mock(JobManager.class);
        Job original = job("job-1", "com/acme/x");
        when(jobManager.getJob(any(), anyMap())).thenReturn(null);
        when(jobManager.findJobs(any(), anyString(), anyLong(), any())).thenReturn(List.of());
        JobLineage lineage = lineage(jobManager);

        assertNull(lineage.cloneOf(original));
    }

    @Test
    void theScanIsBoundedAndCoversEveryTerminalState() throws Exception {
        List<JobManager.QueryType> asked = new ArrayList<>();
        JobManager jobManager = mock(JobManager.class);
        when(jobManager.getJob(any(), anyMap())).thenReturn(null);
        when(jobManager.findJobs(any(), anyString(), anyLong(), any())).thenAnswer(invocation -> {
            asked.add(invocation.getArgument(0));
            return null;
        });

        assertNull(lineage(jobManager).cloneOf(job("job-1", "com/acme/x")));

        assertEquals(List.of(JobManager.QueryType.ALL, JobManager.QueryType.HISTORY), asked,
                "ALL + HISTORY covers every live and terminal state in two bounded scans");
    }

    @Test
    void aScanThatReachesTheCapStillReturnsTheMatchItFound() throws Exception {
        JobManager jobManager = mock(JobManager.class);
        Job original = job("job-1", "com/acme/x");
        List<Job> candidates = new ArrayList<>();
        for (int i = 0; i < 199; i++) {
            candidates.add(job("other-" + i, "com/acme/x"));
        }
        Job match = job("clone-1", "com/acme/x");
        candidates.add(match);
        when(jobManager.getJob(any(), anyMap())).thenReturn(null);
        when(jobManager.findJobs(any(), anyString(), anyLong(), any())).thenReturn(candidates);
        when(match.getProperty(JobLineage.REQUEUED_FROM)).thenReturn("job-1");

        assertSame(match, lineage(jobManager).cloneOf(original));
    }

    @Test
    void aCappedPrimaryScanFallsBackToPerStateWindows() throws Exception {
        JobManager jobManager = mock(JobManager.class);
        Job original = job("job-1", "com/acme/x");
        List<Job> capped = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            capped.add(job("other-" + i, "com/acme/x"));
        }
        Job match = job("clone-1", "com/acme/x");
        when(match.getProperty(JobLineage.REQUEUED_FROM)).thenReturn("job-1");
        List<JobManager.QueryType> asked = new ArrayList<>();
        when(jobManager.getJob(any(), anyMap())).thenReturn(null);
        when(jobManager.findJobs(any(), anyString(), anyLong(), any())).thenAnswer(invocation -> {
            JobManager.QueryType type = invocation.getArgument(0);
            asked.add(type);
            if (type == JobManager.QueryType.ALL || type == JobManager.QueryType.HISTORY) {
                return capped;
            }
            return type == JobManager.QueryType.ERROR ? List.of(match) : List.of();
        });

        assertSame(match, lineage(jobManager).cloneOfFresh(original));
        assertTrue(asked.contains(JobManager.QueryType.ERROR));
    }

    @Test
    void aCappedPrimaryScanWithCleanStateWindowsCanConcludeNoClone() throws Exception {
        JobManager jobManager = mock(JobManager.class);
        Job original = job("job-1", "com/acme/x");
        List<Job> capped = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            capped.add(job("other-" + i, "com/acme/x"));
        }
        List<JobManager.QueryType> asked = new ArrayList<>();
        when(jobManager.getJob(any(), anyMap())).thenReturn(null);
        when(jobManager.findJobs(any(), anyString(), anyLong(), any())).thenAnswer(invocation -> {
            JobManager.QueryType type = invocation.getArgument(0);
            asked.add(type);
            return type == JobManager.QueryType.ALL || type == JobManager.QueryType.HISTORY
                    ? capped : List.of();
        });

        assertNull(lineage(jobManager).cloneOfFresh(original));
        assertTrue(asked.contains(JobManager.QueryType.ERROR));
    }

    @Test
    void aFreshGuardFailsClosedWhenAScanThrows() throws Exception {
        JobManager jobManager = mock(JobManager.class);
        Job original = job("job-1", "com/acme/x");
        when(jobManager.getJob(any(), anyMap())).thenReturn(null);
        when(jobManager.findJobs(any(), anyString(), anyLong(), any()))
                .thenThrow(new IllegalStateException("repository unavailable"));
        JobLineage lineage = lineage(jobManager);

        assertNull(lineage.cloneOf(original), "a display lookup stays best-effort");
        org.junit.jupiter.api.Assertions.assertThrows(JobLineage.LookupIncompleteException.class,
                () -> lineage.cloneOfFresh(original),
                "a requeue guard must not create a duplicate when the scan could not run");
    }

    @Test
    void aFreshGuardFailsClosedWhenTheScanCapIsHitWithoutAMatch() throws Exception {
        JobManager jobManager = mock(JobManager.class);
        Job original = job("job-1", "com/acme/x");
        List<Job> capped = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            capped.add(job("other-" + i, "com/acme/x"));
        }
        when(jobManager.getJob(any(), anyMap())).thenReturn(null);
        when(jobManager.findJobs(any(), anyString(), anyLong(), any())).thenReturn(capped);
        JobLineage lineage = lineage(jobManager);

        assertNull(lineage.cloneOf(original), "a display lookup stays best-effort");
        org.junit.jupiter.api.Assertions.assertThrows(JobLineage.LookupIncompleteException.class,
                () -> lineage.cloneOfFresh(original),
                "the requeue guard must not assume no clone exists beyond the scan cap");
    }

    @Test
    void aFreshGuardFindsTheCloneWithinTheCappedWindow() throws Exception {
        JobManager jobManager = mock(JobManager.class);
        Job original = job("job-1", "com/acme/x");
        List<Job> candidates = new ArrayList<>();
        for (int i = 0; i < 199; i++) {
            candidates.add(job("other-" + i, "com/acme/x"));
        }
        Job match = job("clone-1", "com/acme/x");
        candidates.add(match);
        when(jobManager.getJob(any(), anyMap())).thenReturn(null);
        when(jobManager.findJobs(any(), anyString(), anyLong(), any())).thenReturn(candidates);
        when(match.getProperty(JobLineage.REQUEUED_FROM)).thenReturn("job-1");

        assertSame(match, lineage(jobManager).cloneOfFresh(original));
    }

    @Test
    void aDisplayLookupIsCachedAndTheFreshGuardLookupBypassesTheCache() throws Exception {
        JobManager jobManager = mock(JobManager.class);
        Job original = job("job-1", "com/acme/x");
        Job clone = job("clone-1", "com/acme/x");
        when(jobManager.getJob("com/acme/x", Map.of(JobLineage.REQUEUED_FROM, "job-1")))
                .thenReturn(clone);
        JobLineage lineage = lineage(jobManager);

        assertSame(clone, lineage.cloneOf(original));
        assertSame(clone, lineage.cloneOf(original));
        assertSame(clone, lineage.cloneOfFresh(original));
        assertNull(lineage.cloneOfFresh(null));
        assertNull(lineage.cloneOfFresh(job("job-2", null)));
        assertEquals(2, org.mockito.Mockito.mockingDetails(jobManager).getInvocations().size(),
                "cached display lookup does not repeat the template query; fresh lookup does");
    }

    private static Job job(String id, String topic) {
        Job job = mock(Job.class);
        when(job.getId()).thenReturn(id);
        when(job.getTopic()).thenReturn(topic);
        return job;
    }

    private static JobLineage lineage(JobManager jobManager) throws Exception {
        JobLineage lineage = new JobLineageImpl();
        Field field = JobLineageImpl.class.getDeclaredField("jobManager");
        field.setAccessible(true);
        field.set(lineage, jobManager);
        return lineage;
    }
}

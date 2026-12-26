package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.apache.sling.api.resource.observation.ResourceChange;
import org.apache.sling.event.jobs.Job;
import org.apache.sling.event.jobs.JobManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The listener is the failure trigger now, so the two things that must not regress are its path
 * parsing (a wrong id silently captures nothing) and its scoping (a stop is not a failure, and a
 * platform topic is not this console's work). The worker is exercised through {@link
 * QuarantineJobChangeListener#drain()} so no test depends on thread timing.
 */
class QuarantineJobChangeListenerTest {

    private static final String ROOT = QuarantineJobChangeListener.CANCELLED_PATH;
    private static final String LEAF = ROOT
            + "/com.rohithaem.demo.hang/2026/12/13/11/57/f66ffee0-18fb-4e47-b840-28fc643a4c58_60";

    private QuarantineJobChangeListener listener;
    private JobManager jobManager;
    private QuarantineService quarantine;
    private TopicCatalog catalog;
    private JobManagerSettings settings;

    @BeforeEach
    void setUp() throws Exception {
        listener = new QuarantineJobChangeListener();
        jobManager = mock(JobManager.class);
        quarantine = mock(QuarantineService.class);
        catalog = mock(TopicCatalog.class);
        settings = mock(JobManagerSettings.class);
        when(settings.quarantineRetentionDays()).thenReturn(14);
        when(catalog.isOperable(any())).thenReturn(true);
        inject("jobManager", jobManager);
        inject("quarantine", quarantine);
        inject("catalog", catalog);
        inject("settings", settings);
    }

    @AfterEach
    void tearDown() {
        listener.deactivate();
    }

    // --- path parsing ---------------------------------------------------------------------------

    @Test
    void theJobIdIsTheLastSixPathSegments() {
        assertEquals("2026/12/13/11/57/f66ffee0-18fb-4e47-b840-28fc643a4c58_60",
                QuarantineJobChangeListener.jobId(LEAF));
    }

    @Test
    void intermediateFoldersAndForeignPathsAreNotJobIds() {
        assertNull(QuarantineJobChangeListener.jobId(null));
        assertNull(QuarantineJobChangeListener.jobId(""));
        assertNull(QuarantineJobChangeListener.jobId("/var/eventing/jobs/finished/com.acme/2026/12/13/11/57/x"));
        // The minute folder itself is created before the leaf; it is not a job.
        assertNull(QuarantineJobChangeListener.jobId(ROOT + "/com.acme/2026/12/13/11/57"));
        assertNull(QuarantineJobChangeListener.jobId(ROOT + "/com.acme/26/12/13/11/57/node"));
        assertNull(QuarantineJobChangeListener.jobId(ROOT + "/com.acme/2026/12/13/11/xx/node"));
        assertNull(QuarantineJobChangeListener.jobId(ROOT + "/com.acme/2026/12/13/11/57/"));
        assertNull(QuarantineJobChangeListener.jobId(LEAF + "/"));
    }

    @Test
    void aNestedTopicFolderStillResolvesTheLastSixSegments() {
        assertEquals("2026/12/13/11/57/node_1",
                QuarantineJobChangeListener.jobId(ROOT + "/com/acme/topic/2026/12/13/11/57/node_1"));
    }

    @Test
    void anIntermediateFolderAtLeafDepthWithoutAYearDoesNotAskForASweep() {
        // A deeper folder layout must not look like an unparseable leaf and trigger a sweep.
        listener.onChange(List.of(added(ROOT + "/com/acme/topic/2026/12/13/11/57")));
        listener.drain();
        verify(quarantine, never()).sweep();
    }

    // --- event intake ---------------------------------------------------------------------------

    @Test
    void aCancelledLeafIsCapturedAfterTheJobIsResolved() {
        Job job = job("2026/12/13/11/57/f66ffee0-18fb-4e47-b840-28fc643a4c58_60",
                "com/rohithaem/demo/hang");
        when(jobManager.getJobById(job.getId())).thenReturn(job);

        listener.onChange(List.of(added(LEAF)));
        listener.drain();

        verify(quarantine).capture(job);
    }

    @Test
    void aLeafUnderANestedTopicFolderIsCaptured() {
        Job job = job("2026/12/13/11/57/node_1", "com/acme/topic");
        when(jobManager.getJobById(job.getId())).thenReturn(job);

        listener.onChange(List.of(added(ROOT + "/com/acme/topic/2026/12/13/11/57/node_1")));
        listener.drain();

        verify(quarantine).capture(job);
    }

    @Test
    void nonAddedChangesAndEmptyBatchesAreIgnored() {
        listener.onChange(null);
        listener.onChange(List.of());
        listener.onChange(List.of(new ResourceChange(ResourceChange.ChangeType.REMOVED, LEAF, false)));

        listener.drain();

        verify(jobManager, never()).getJobById(any());
        verify(quarantine, never()).capture(any());
    }

    @Test
    void anIntermediateFolderDoesNotTriggerAReconciliationSweep() {
        listener.onChange(List.of(added(ROOT + "/com.acme/2026/12/13/11/57")));

        listener.drain();

        verify(quarantine, never()).sweep();
    }

    @Test
    void anUnparseableLeafAsksForAReconciliationSweep() {
        listener.onChange(List.of(added(ROOT + "/com.acme/2026/12/13/11/xx/node")));

        listener.drain();

        verify(quarantine).sweep();
    }

    // --- scoping and lifecycle ------------------------------------------------------------------

    @Test
    void aStoppedJobIsPassedThroughForTheServiceToReject() {
        // Sling writes STOPPED to the same cancelled subtree; the service's FAILED check is what
        // keeps an operator's stop out of the Parked tab. The listener must not lose it silently.
        Job stopped = job("2026/12/13/11/57/node_1", "com/rohithaem/demo/hang");
        when(stopped.getJobState()).thenReturn(Job.JobState.STOPPED);
        when(jobManager.getJobById(stopped.getId())).thenReturn(stopped);

        listener.onChange(List.of(added(ROOT
                + "/com.rohithaem.demo.hang/2026/12/13/11/57/node_1")));
        listener.drain();

        verify(quarantine).capture(stopped);
    }

    @Test
    void platformAndHiddenTopicsAreNotCaptured() {
        Job platform = job("2026/12/13/11/57/node_1", "org/apache/sling/discovery");
        Job hidden = job("2026/12/13/11/58/node_2", "com/acme/hidden");
        when(jobManager.getJobById(platform.getId())).thenReturn(platform);
        when(jobManager.getJobById(hidden.getId())).thenReturn(hidden);
        when(catalog.isOperable("org/apache/sling/discovery")).thenReturn(false);
        when(catalog.isHidden("com/acme/hidden")).thenReturn(true);

        listener.onChange(List.of(
                added(ROOT + "/org.apache.sling.discovery/2026/12/13/11/57/node_1"),
                added(ROOT + "/com.acme.hidden/2026/12/13/11/58/node_2")));
        listener.drain();

        verify(quarantine, never()).capture(any());
    }

    @Test
    void retentionOffSkipsResolutionCaptureAndEviction() {
        when(settings.quarantineRetentionDays()).thenReturn(0);

        listener.onChange(List.of(added(LEAF)));
        listener.drain();

        verify(jobManager, never()).getJobById(any());
        verify(quarantine, never()).capture(any());
        verify(quarantine, never()).evict();
    }

    @Test
    void reEnablingRetentionEvictsOnTheNextCaptureWithoutWaitingForTheThrottleWindow() {
        AtomicInteger retentionDays = new AtomicInteger(0);
        when(settings.quarantineRetentionDays()).thenAnswer(invocation -> retentionDays.get());
        String unparseable = ROOT + "/com.acme/2026/12/13/11/xx/node";

        listener.onChange(List.of(added(unparseable)));
        listener.drain();
        verify(quarantine, never()).sweep();
        verify(quarantine, never()).evict();

        retentionDays.set(14);
        Job job = job("2026/12/13/11/57/node_1", "com/rohithaem/demo/hang");
        when(jobManager.getJobById(job.getId())).thenReturn(job);
        listener.onChange(List.of(added(ROOT
                + "/com.rohithaem.demo.hang/2026/12/13/11/57/node_1")));
        listener.drain();

        verify(quarantine).capture(job);
        verify(quarantine, times(1)).evict();
    }

    @Test
    void repeatedUnresolvableJobsDoNotTriggerMoreThanOneSweepPerInterval() {
        when(jobManager.getJobById(any())).thenReturn(null);

        listener.onChange(List.of(added(LEAF)));
        listener.drain();
        verify(quarantine, times(1)).sweep();

        listener.onChange(List.of(added(ROOT
                + "/com.rohithaem.demo.hang/2026/12/13/11/58/node_2")));
        listener.drain();
        verify(quarantine, times(1)).sweep();
    }

    @Test
    void aJobThatIsNotYetReadableIsRetriedThenPickedUp() {
        Job job = job("2026/12/13/11/57/node_1", "com/rohithaem/demo/hang");
        when(jobManager.getJobById(job.getId())).thenReturn(null, job);

        listener.onChange(List.of(added(ROOT
                + "/com.rohithaem.demo.hang/2026/12/13/11/57/node_1")));
        listener.drain();

        verify(jobManager, times(2)).getJobById(job.getId());
        verify(quarantine).capture(job);
    }

    @Test
    void aJobThatNeverAppearsIsGivenUpAfterTheBoundedRetryAndAsksForOneSweep() {
        when(jobManager.getJobById(any())).thenReturn(null);

        listener.onChange(List.of(added(LEAF)));
        listener.drain();

        verify(jobManager, times(QuarantineJobChangeListener.RESOLVE_ATTEMPTS)).getJobById(any());
        verify(quarantine, never()).capture(any());
        // Losing the event would lose the failure; one reconciliation sweep is requested instead.
        verify(quarantine, times(1)).sweep();
    }

    @Test
    void oneUnreadableJobDoesNotStopTheRestOfTheQueue() {
        Job second = job("2026/12/13/11/57/node_2", "com/rohithaem/demo/hang");
        when(jobManager.getJobById("2026/12/13/11/57/node_1"))
                .thenThrow(new IllegalStateException("history index down"));
        when(jobManager.getJobById(second.getId())).thenReturn(second);

        listener.onChange(List.of(
                added(ROOT + "/com.rohithaem.demo.hang/2026/12/13/11/57/node_1"),
                added(ROOT + "/com.rohithaem.demo.hang/2026/12/13/11/57/node_2")));
        assertDoesNotThrow(listener::drain);

        verify(quarantine).capture(second);
        verify(quarantine, times(1)).sweep();
    }

    @Test
    void anOverflowingQueueAsksForAReconciliationSweep() {
        List<ResourceChange> flood = new ArrayList<>();
        for (int index = 0; index < QuarantineJobChangeListener.QUEUE_CAPACITY + 1; index++) {
            flood.add(added(ROOT + "/com.rohithaem.demo.hang/2026/12/13/11/57/node_" + index));
        }
        // Every event resolves to a platform job, so the flood costs a lookup but no writes.
        Job platform = job("2026/12/13/11/57/node_0", "org/apache/sling/discovery");
        when(jobManager.getJobById(any())).thenReturn(platform);
        when(catalog.isOperable("org/apache/sling/discovery")).thenReturn(false);

        listener.onChange(flood);
        listener.drain();

        verify(quarantine).sweep();
    }

    @Test
    void evictionIsThrottledAcrossBatches() {
        Job job = job("2026/12/13/11/57/node_1", "com/rohithaem/demo/hang");
        when(jobManager.getJobById(any())).thenReturn(job);

        listener.onChange(List.of(added(ROOT
                + "/com.rohithaem.demo.hang/2026/12/13/11/57/node_1")));
        listener.drain();
        listener.drain();

        verify(quarantine, times(1)).evict();
    }

    @Test
    void activationReconcilesOnceAndDeactivationStopsTheWorker() throws Exception {
        assertFalse(listener.workerAlive());
        listener.activate();
        verify(quarantine, timeout(2000)).sweep();
        assertTrue(listener.workerAlive());
        listener.deactivate();
        assertFalse(listener.workerAlive());

        // Deactivation must be idempotent; a second call cannot throw or re-start anything.
        assertDoesNotThrow(listener::deactivate);
    }

    @Test
    void deactivationStopsFurtherQueueCaptureAndSweeps() {
        listener.activate();
        listener.deactivate();
        clearInvocations(quarantine, jobManager);

        Job job = job("2026/12/13/11/57/node_1", "com/rohithaem/demo/hang");
        when(jobManager.getJobById(job.getId())).thenReturn(job);
        listener.onChange(List.of(added(ROOT
                + "/com.rohithaem.demo.hang/2026/12/13/11/57/node_1")));
        listener.drain();

        verify(jobManager, never()).getJobById(any());
        verify(quarantine, never()).capture(any());
        verify(quarantine, never()).sweep();
        verify(quarantine, never()).evict();
    }

    @Test
    void aResyncRequestedDuringASweepRunsOneMoreSweep() {
        AtomicInteger sweeps = new AtomicInteger();
        String unparseable = ROOT + "/com.acme/2026/12/13/11/xx/node";
        when(quarantine.sweep()).thenAnswer(invocation -> {
            if (sweeps.getAndIncrement() == 0) {
                // A new change arrives while the reconciliation sweep is running.
                listener.onChange(List.of(added(unparseable)));
            }
            return 0;
        });

        listener.onChange(List.of(added(unparseable)));
        listener.drain();
        verify(quarantine, times(1)).sweep();

        listener.drain();
        verify(quarantine, times(2)).sweep();

        listener.drain();
        verify(quarantine, times(2)).sweep();
    }

    @Test
    void aFailingSweepIsLoggedAndTheListenerKeepsCapturing() {
        when(quarantine.sweep()).thenThrow(new IllegalStateException("job manager unavailable"));
        String unparseable = ROOT + "/com.acme/2026/12/13/11/xx/node";

        listener.onChange(List.of(added(unparseable)));
        assertDoesNotThrow(listener::drain);
        verify(quarantine, times(1)).sweep();

        Job job = job("2026/12/13/11/57/node_1", "com/rohithaem/demo/hang");
        when(jobManager.getJobById(job.getId())).thenReturn(job);
        listener.onChange(List.of(added(ROOT
                + "/com.rohithaem.demo.hang/2026/12/13/11/57/node_1")));
        assertDoesNotThrow(listener::drain);
        verify(quarantine).capture(job);
    }

    @Test
    void aFailingEvictionIsLoggedAndTheListenerKeepsCapturing() {
        doThrow(new IllegalStateException("store unavailable")).when(quarantine).evict();
        Job first = job("2026/12/13/11/57/node_1", "com/rohithaem/demo/hang");
        Job second = job("2026/12/13/11/57/node_2", "com/rohithaem/demo/hang");
        when(jobManager.getJobById(first.getId())).thenReturn(first);
        when(jobManager.getJobById(second.getId())).thenReturn(second);

        listener.onChange(List.of(added(ROOT
                + "/com.rohithaem.demo.hang/2026/12/13/11/57/node_1")));
        assertDoesNotThrow(listener::drain);
        verify(quarantine, times(1)).evict();

        listener.onChange(List.of(added(ROOT
                + "/com.rohithaem.demo.hang/2026/12/13/11/57/node_2")));
        assertDoesNotThrow(listener::drain);
        verify(quarantine).capture(second);
    }

    @Test
    void theComponentDeclaresTheObservationPropertiesAndNoScheduler() throws Exception {
        String resource = "OSGI-INF/" + QuarantineJobChangeListener.class.getName() + ".xml";
        try (InputStream stream = QuarantineJobChangeListener.class.getClassLoader()
                .getResourceAsStream(resource)) {
            assertNotNull(stream, "bnd-process must generate the SCR descriptor");
            String xml = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(xml.contains(
                    "<property name=\"resource.paths\" type=\"String\" value=\"/var/eventing/jobs/cancelled\"/>"),
                    "the listener must observe the cancelled-job persistence subtree");
            assertTrue(xml.contains(
                    "<property name=\"resource.change.types\" type=\"String\" value=\"ADDED\"/>"),
                    "only ADDED changes are observed");
            assertTrue(xml.contains(
                    "<provide interface=\"org.apache.sling.api.resource.observation.ResourceChangeListener\"/>"));
            assertFalse(xml.contains("org.apache.sling.commons.scheduler"),
                    "quarantine capture must not register with the Sling Scheduler");
        }
        for (Field field : QuarantineJobChangeListener.class.getDeclaredFields()) {
            assertFalse(field.getType().getName().contains("scheduler"),
                    "quarantine capture must not depend on a Scheduler: " + field.getName());
        }
    }

    @Test
    void workerProcessesQueuedLeafAndInterruptsCleanly() throws Exception {
        Job job = job("2026/12/13/11/57/node_1", "com/rohithaem/demo/hang");
        when(jobManager.getJobById(job.getId())).thenReturn(job);

        listener.activate();
        verify(quarantine, timeout(2000)).sweep();
        listener.onChange(List.of(added(ROOT
                + "/com.rohithaem.demo.hang/2026/12/13/11/57/node_1")));
        verify(quarantine, timeout(2000)).capture(job);
        listener.deactivate();
    }

    @Test
    void aReconciliationSweepThatCapturesFailuresStillSucceeds() {
        when(quarantine.sweep()).thenReturn(3);

        listener.onChange(List.of(added(ROOT + "/com.acme/2026/12/13/11/xx/node")));
        listener.drain();

        verify(quarantine, times(1)).sweep();
    }

    @Test
    void aJobWithNoTopicIsIgnored() {
        Job noTopic = mock(Job.class);
        String id = "2026/12/13/11/57/node_1";
        when(noTopic.getId()).thenReturn(id);
        when(jobManager.getJobById(id)).thenReturn(noTopic);

        listener.onChange(List.of(added(ROOT
                + "/com.rohithaem.demo.hang/2026/12/13/11/57/node_1")));
        listener.drain();

        verify(quarantine, never()).capture(any());
    }

    @Test
    void aMissingCatalogTreatsTheResolvedJobAsInScope() throws Exception {
        inject("catalog", null);
        Job job = job("2026/12/13/11/57/node_1", "com/rohithaem/demo/hang");
        when(jobManager.getJobById(job.getId())).thenReturn(job);

        listener.onChange(List.of(added(ROOT
                + "/com.rohithaem.demo.hang/2026/12/13/11/57/node_1")));
        listener.drain();

        verify(quarantine).capture(job);
    }

    @Test
    void aForeignChangePathIsNotTreatedAsAJobLeaf() {
        listener.onChange(List.of(added("/var/eventing/jobs/finished/com.acme/2026/12/13/11/57/x")));
        listener.drain();

        verify(quarantine, never()).sweep();
        verify(quarantine, never()).capture(any());
    }

    // --- harness --------------------------------------------------------------------------------

    private static ResourceChange added(String path) {
        return new ResourceChange(ResourceChange.ChangeType.ADDED, path, false);
    }

    private static Job job(String id, String topic) {
        Job job = mock(Job.class);
        when(job.getId()).thenReturn(id);
        when(job.getTopic()).thenReturn(topic);
        when(job.getJobState()).thenReturn(Job.JobState.ERROR);
        return job;
    }

    private void inject(String field, Object value) throws Exception {
        Field declared = QuarantineJobChangeListener.class.getDeclaredField(field);
        declared.setAccessible(true);
        declared.set(listener, value);
    }
}

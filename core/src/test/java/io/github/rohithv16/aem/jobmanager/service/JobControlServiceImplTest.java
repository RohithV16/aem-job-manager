package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.audit.AuditEvent;
import io.github.rohithv16.aem.jobmanager.audit.AuditService;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import org.apache.sling.event.jobs.Job;
import org.apache.sling.event.jobs.JobManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * C1 (a retry must never execute the batch twice) and H4 (a bulk stop must observe the batch once).
 *
 * <p>These use an in-memory request store and a fake job manager, so they assert the contract the
 * review asked for rather than a JCR implementation detail.</p>
 */
class JobControlServiceImplTest {

    private static final String REASON = "Vendor endpoint is returning 503";

    private JobControlServiceImpl service;
    private JobManager jobManager;
    private MemoryStore store;
    private final Set<String> stopped = new HashSet<>();
    /** When false the fake consumer ignores the stop, so the observation budget is exercised. */
    private boolean stopTakesEffect = true;
    private final List<AuditEvent> events = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        jobManager = mock(JobManager.class);
        store = new MemoryStore();

        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.allowStop()).thenReturn(true);
        when(settings.allowRetry()).thenReturn(true);
        when(settings.allowRemove()).thenReturn(true);
        when(settings.allowRequeue()).thenReturn(true);
        when(settings.allowSchedule()).thenReturn(true);
        when(settings.allowOotbOperations()).thenReturn(true);
        when(settings.requireReason()).thenReturn(false);
        when(settings.minReasonLength()).thenReturn(3);
        when(settings.maxBulkActions()).thenReturn(100);

        TopicCatalog catalog = mock(TopicCatalog.class);
        when(catalog.isHidden(anyString())).thenReturn(false);
        when(catalog.isCustom(anyString())).thenReturn(true);
        when(catalog.label(anyString())).thenReturn("Import");

        AuditService audit = mock(AuditService.class);
        when(audit.append(any())).thenAnswer(invocation -> {
            events.add(invocation.getArgument(0));
            return true;
        });

        QueueInspector queue = mock(QueueInspector.class);
        when(queue.isSuspended(any())).thenReturn(false);

        service = new JobControlServiceImpl();
        set("jobManager", jobManager);
        set("settings", settings);
        set("catalog", catalog);
        set("audit", audit);
        set("requestStore", store);
        set("queueInspector", queue);

        org.mockito.Mockito.doAnswer(invocation -> {
            if (stopTakesEffect) {
                stopped.add(invocation.getArgument(0));
            }
            return null;
        }).when(jobManager).stopJobById(anyString());
        when(jobManager.getJobById(anyString())).thenAnswer(invocation -> {
            String id = invocation.getArgument(0);
            return job(id, stopped.contains(id) ? Job.JobState.STOPPED : Job.JobState.ACTIVE);
        });
    }

    @Test
    void aResultThatCouldNotBeStoredFailsTheRequestAndKeepsTheClaimForADedupedRetry() {
        store.claimGranted = true;
        store.completeResult = false;

        ApiException failure = assertThrows(ApiException.class,
                () -> service.execute(request(List.of("job-1"), "8f14e45f-ea2f-4c1b-9c1a-2b3c4d5e6f70"),
                        admin(), context()));

        assertEquals(503, failure.status());
        assertEquals("REQUEST_STORE_UNAVAILABLE", failure.code());
        // The claim must NOT be abandoned: abandoning deletes the per-job markers, so the retry
        // would re-execute the batch. It is marked INCOMPLETE and kept, markers and all.
        assertTrue(store.incomplete, "the claim must be kept, marked incomplete, so the retry skips applied jobs");
        assertFalse(store.abandoned, "abandoning would delete the markers and repeat the batch");
        assertTrue(stopped.contains("job-1"), "the action itself was applied before the store failed");
        assertTrue(events.stream().anyMatch(event -> "STOPPED".equals(event.outcome())),
                "the applied outcome is audited even though the request failed");
    }

    @Test
    void everyActionAuditRowCarriesTheRequestCorrelationId() {
        store.claimGranted = true;
        store.completeResult = true;

        service.execute(request(List.of("job-1"), "8f14e45f-ea2f-4c1b-9c1a-2b3c4d5e6f73"),
                admin(), context());

        assertTrue(events.stream().anyMatch(event -> "INTENT".equals(event.outcome())),
                "the INTENT row is the one that must carry the correlation id");
        assertTrue(events.stream().allMatch(event ->
                        "corr-junit".equals(event.metadata().get("requestId"))),
                "P6-02: no action audit row may be missing the request id");
        assertTrue(events.stream().allMatch(event ->
                        "8f14e45f-ea2f-4c1b-9c1a-2b3c4d5e6f70"
                                .equals(event.metadata().get("idempotencyKey"))),
                "the client idempotency key is recorded alongside it");
    }

    @Test
    void aStaleClaimSkipsTheItemsAnEarlierAttemptAlreadyApplied() {
        store.claimGranted = true;
        store.applied = new LinkedHashSet<>(List.of("job-a", "job-b"));
        store.completeResult = true;

        JobDtos.ActionResponse response = service.execute(
                request(List.of("job-a", "job-b", "job-c"), "8f14e45f-ea2f-4c1b-9c1a-2b3c4d5e6f71"),
                admin(), context());

        assertEquals(3, response.results().size());
        // normalizeIds de-duplicates through a HashSet, so the batch order is not the input order.
        Map<String, String> outcomes = new LinkedHashMap<>();
        response.results().forEach(result -> outcomes.put(result.jobId(), result.outcome()));
        assertEquals("ALREADY_APPLIED", outcomes.get("job-a"));
        assertEquals("ALREADY_APPLIED", outcomes.get("job-b"));
        assertEquals("STOPPED", outcomes.get("job-c"));
        verify(jobManager, never()).stopJobById("job-a");
        verify(jobManager, never()).stopJobById("job-b");
        verify(jobManager).stopJobById("job-c");
        verify(jobManager, never()).getJobById("job-a");
        assertTrue(response.success(), "a replayed item is a success for the retry, not a failure");
    }

    @Test
    void aTwentyFiveJobStopUsesOneObservationBudgetNotOnePerJob() {
        List<String> ids = new ArrayList<>();
        for (int index = 0; index < 25; index++) {
            ids.add("job-" + index);
        }
        store.claimGranted = true;
        store.completeResult = true;
        // The fake consumer never acknowledges: every outcome must come from the single budget.
        stopTakesEffect = false;

        long started = System.nanoTime();
        JobDtos.ActionResponse response = service.execute(
                request(ids, "8f14e45f-ea2f-4c1b-9c1a-2b3c4d5e6f72"), admin(), context());
        long elapsedMs = (System.nanoTime() - started) / 1_000_000L;

        assertEquals(25, response.results().size());
        ids.forEach(id -> verify(jobManager).stopJobById(id));
        // One 500 ms budget for the batch, not 25 x 500 ms = 12.5 s. Generous headroom for CI.
        assertTrue(elapsedMs < 2_000L, "bulk stop took " + elapsedMs + " ms; the budget is per batch");
        assertTrue(response.results().stream().allMatch(JobDtos.ActionOutcome::pending),
                "every job is still active, so every outcome is STOP_REQUESTED");
    }

    // --- fixtures -------------------------------------------------------------------------------

    private JobDtos.ActionRequest request(List<String> ids, String requestId) {
        return new JobDtos.ActionRequest("STOP", ids, REASON, false, requestId, null);
    }

    private static JobControlService.AuditContext context() {
        return new JobControlService.AuditContext("admin", "admin", "127.0.0.1", "junit", "corr-junit",
                "8f14e45f-ea2f-4c1b-9c1a-2b3c4d5e6f70");
    }

    private static JobDtos.Capabilities admin() {
        return new JobDtos.Capabilities("admin", true, true, true, true, true, true, true, false, true);
    }

    private static Job job(String id, Job.JobState state) {
        Job job = mock(Job.class);
        when(job.getId()).thenReturn(id);
        when(job.getTopic()).thenReturn("com/mandg/import");
        when(job.getQueueName()).thenReturn("queue");
        when(job.getJobState()).thenReturn(state);
        when(job.getRetryCount()).thenReturn(0);
        when(job.getNumberOfRetries()).thenReturn(10);
        return job;
    }

    private void set(String field, Object value) throws Exception {
        Field declared = JobControlServiceImpl.class.getDeclaredField(field);
        declared.setAccessible(true);
        declared.set(service, value);
    }

    /** In-memory request store: records what the executor asked it to do. */
    private static final class MemoryStore implements ActionRequestStore {
        private boolean claimGranted;
        private boolean completeResult = true;
        private boolean abandoned;
        private boolean incomplete;
        private Set<String> applied = Set.of();
        private final Map<String, String> marked = new LinkedHashMap<>();

        @Override
        public Entry find(String requestId) {
            return null;
        }

        @Override
        public boolean claim(String requestId, String fingerprint, String action, String actor, int jobCount) {
            return claimGranted;
        }

        @Override
        public Set<String> applied(String requestId) {
            return applied;
        }

        @Override
        public boolean markApplied(String requestId, String jobId) {
            marked.put(jobId, requestId);
            return true;
        }

        @Override
        public boolean complete(String requestId, JobDtos.ActionResponse response) {
            return completeResult;
        }

        @Override
        public boolean markIncomplete(String requestId) {
            incomplete = true;
            return true;
        }

        @Override
        public void abandon(String requestId) {
            abandoned = true;
        }

        /** Retention is the sweeper's concern; this double has nothing to expire. */
        @Override
        public int purgeOlderThan(long maxAgeMillis) {
            return 0;
        }
    }
}

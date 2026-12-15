package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.api.support.JobActionPolicy;
import io.github.rohithv16.aem.jobmanager.audit.AuditEvent;
import io.github.rohithv16.aem.jobmanager.audit.AuditService;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.security.ElevationService;
import org.apache.sling.event.jobs.Job;
import org.apache.sling.event.jobs.JobBuilder;
import org.apache.sling.event.jobs.JobManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.lang.reflect.Field;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The apply path's remaining arms: a job that is gone or hidden when the action is applied, a policy
 * refusal that is not a permission problem, an extension narrowing the decision, the payload a
 * requeue may carry, an unreadable queue or lineage property, a stop poll that is interrupted, and
 * the elevation stamp on a break-glass write.
 */
@SuppressWarnings("java:S5778")
class JobControlServiceImplErrorPathsTest {

    private static final String TOPIC = "com/acme/import";
    private static final String JOB_ID = "job-1";
    private static final String UUID = "8f14e45f-ea2f-4c1b-9c1a-2b3c4d5e6f70";

    private JobControlServiceImpl service;
    private JobManager jobManager;
    private JobManagerSettings settings;
    private TopicCatalog catalog;
    private AuditService audit;
    private Store store;
    private QueueInspector queues;
    private JobLineage lineage;
    private final List<AuditEvent> events = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        jobManager = mock(JobManager.class);
        settings = mock(JobManagerSettings.class);
        catalog = mock(TopicCatalog.class);
        audit = mock(AuditService.class);
        queues = mock(QueueInspector.class);
        lineage = mock(JobLineage.class);
        store = new Store();

        when(settings.allowStop()).thenReturn(true);
        when(settings.allowRetry()).thenReturn(true);
        when(settings.allowRemove()).thenReturn(true);
        when(settings.allowRequeue()).thenReturn(true);
        when(settings.allowSchedule()).thenReturn(true);
        when(settings.allowOotbOperations()).thenReturn(true);
        when(settings.requireReason()).thenReturn(false);
        when(settings.minReasonLength()).thenReturn(3);
        when(settings.maxBulkActions()).thenReturn(5);
        when(settings.scheduleHorizonDays()).thenReturn(30);
        when(catalog.isHidden(any())).thenReturn(false);
        when(catalog.isCustom(anyString())).thenReturn(true);
        when(audit.append(any())).thenAnswer(invocation -> {
            events.add(invocation.getArgument(0));
            return true;
        });
        when(queues.isSuspended(any())).thenReturn(false);

        service = new JobControlServiceImpl();
        set("jobManager", jobManager);
        set("settings", settings);
        set("catalog", catalog);
        set("audit", audit);
        set("requestStore", store);
        set("queueInspector", queues);
        set("lineage", lineage);
    }

    // --- resolve and policy ----------------------------------------------------------------------

    @Test
    void anAppliedActionOnAGoneJobIsNOTFOUNDAndNamesTheReasonCode() {
        when(jobManager.getJobById(JOB_ID)).thenReturn(null);

        JobDtos.ActionResponse response = service.execute(
                request("RETRY", List.of(JOB_ID)), admin(), context());

        JobDtos.ActionOutcome outcome = response.results().get(0);
        assertEquals("NOT_FOUND", outcome.outcome());
        assertEquals(JobActionPolicy.NOT_FOUND, outcome.reason());
        assertFalse(response.success());
        assertEquals("0 of 1 job updated, 1 skipped.", response.message());
        assertEquals(1, events.size(), "the refusal is audited");
        verify(jobManager, never()).retryJobById(anyString());
    }

    @Test
    void aHiddenTopicIsReportedAsNotAvailableAndNothingIsExecuted() {
        Job hidden = job(JOB_ID, Job.JobState.ERROR);
        when(jobManager.getJobById(JOB_ID)).thenReturn(hidden);
        when(catalog.isHidden(TOPIC)).thenReturn(true);

        JobDtos.ActionOutcome outcome = service.execute(
                request("RETRY", List.of(JOB_ID)), admin(), context()).results().get(0);

        assertEquals("NOT_FOUND", outcome.outcome());
        assertTrue(outcome.message().contains("not available in this console"), outcome.message());
        verify(jobManager, never()).retryJobById(anyString());
    }

    @Test
    void anOutOfScopeJobIsReportedAsNotFoundWithNoPreviousState() {
        Job job = job(JOB_ID, Job.JobState.ERROR);
        when(jobManager.getJobById(JOB_ID)).thenReturn(job);
        JobDtos.Capabilities scoped = new JobDtos.Capabilities("operator", true, true, true, false,
                true, false, false, false, true, List.of("com/payments/"));

        JobDtos.ActionOutcome outcome = service.execute(
                request("RETRY", List.of(JOB_ID)), scoped, context()).results().get(0);

        assertEquals("NOT_FOUND", outcome.outcome());
        assertEquals(JobActionPolicy.NOT_FOUND, outcome.reason());
        assertNull(outcome.previousState(),
                "an out-of-scope job must be indistinguishable from a missing one");
        verify(jobManager, never()).retryJobById(anyString());
    }

    @Test
    void aPolicyRefusalThatIsNotAPermissionProblemIsAConflictWithItsReasonCode() {
        Job active = job(JOB_ID, Job.JobState.ACTIVE);
        when(jobManager.getJobById(JOB_ID)).thenReturn(active);

        JobDtos.ActionOutcome outcome = service.execute(
                request("RETRY", List.of(JOB_ID)), admin(), context()).results().get(0);

        assertEquals("CONFLICT", outcome.outcome());
        assertNotEquals(JobActionPolicy.OK, outcome.reason(), "a refusal always names its rule");
        assertFalse(outcome.message().isEmpty());
        verify(jobManager, never()).retryJobById(anyString());
    }

    @Test
    void aPermissionRefusalIsFORBIDDENWithItsPolicyReason() {
        Job failed = job(JOB_ID, Job.JobState.ERROR);
        when(jobManager.getJobById(JOB_ID)).thenReturn(failed);
        when(settings.allowOotbOperations()).thenReturn(false);
        when(catalog.isCustom(TOPIC)).thenReturn(false);

        JobDtos.ActionOutcome outcome = service.execute(
                request("RETRY", List.of(JOB_ID)), admin(), context()).results().get(0);

        assertEquals("FORBIDDEN", outcome.outcome());
        assertEquals(JobActionPolicy.OOTB_PROTECTED, outcome.reason());
        verify(jobManager, never()).retryJobById(anyString());
    }

    @Test
    void aDisabledActionIsRefusedAtTheRequestGateWith403() {
        Job failed = job(JOB_ID, Job.JobState.ERROR);
        when(jobManager.getJobById(JOB_ID)).thenReturn(failed);
        when(settings.allowRetry()).thenReturn(false);

        ApiException failure = assertThrows(ApiException.class, () -> service.execute(
                request("RETRY", List.of(JOB_ID)), admin(), context()));

        assertEquals(403, failure.status());
        assertEquals(JobActionPolicy.ACTION_DISABLED, failure.code());
        assertEquals(1, events.size(), "the refusal is audited before it is thrown");
        verify(jobManager, never()).retryJobById(anyString());
    }

    @Test
    void aStopThatThePolicyRefusesIsNeverIssuedAndIsReportedPerItem() {
        Job succeeded = job(JOB_ID, Job.JobState.SUCCEEDED);
        when(jobManager.getJobById(JOB_ID)).thenReturn(succeeded);

        JobDtos.ActionOutcome outcome = service.execute(
                request("STOP", List.of(JOB_ID)), admin(), context()).results().get(0);

        assertEquals("CONFLICT", outcome.outcome());
        verify(jobManager, never()).stopJobById(anyString());
    }

    @Test
    void aQueueInspectorThatIsAbsentOrThrowsMeansNotSuspended() throws Exception {
        Job failed = job(JOB_ID, Job.JobState.ERROR);
        when(jobManager.getJobById(JOB_ID)).thenReturn(failed);

        set("queueInspector", null);
        assertEquals("REQUEUED", requeueWithBuilder().results().get(0).outcome(),
                "an absent inspector must not block a requeue");

        setUpQueueInspectorThatThrows();
        assertEquals("REQUEUED", requeueWithBuilder().results().get(0).outcome(),
                "an unreadable queue must not block a requeue");
    }

    // --- the requeue payload ---------------------------------------------------------------------

    @Test
    void aRequeueCarriesThePayloadButNeverThePlatformKeysOrTheSourceLineage() {
        Job failed = job(JOB_ID, Job.JobState.ERROR);
        Set<String> names = new LinkedHashSet<>();
        names.add("event.job.id");
        names.add("slingevent:created");
        names.add("jcr:path");
        names.add("rep:user");
        names.add(JobLineage.REQUEUED_FROM);
        names.add(JobLineage.ROOT_JOB_ID);
        names.add("payload");
        names.add("nothing");
        names.add(null);
        when(failed.getPropertyNames()).thenReturn(names);
        when(failed.getProperty("payload")).thenReturn("value");
        when(failed.getProperty("nothing")).thenReturn(null);
        when(failed.getProperty(JobLineage.ROOT_JOB_ID)).thenReturn("root-9");
        when(jobManager.getJobById(JOB_ID)).thenReturn(failed);
        JobBuilder builder = mock(JobBuilder.class);
        when(jobManager.createJob(TOPIC)).thenReturn(builder);
        when(builder.properties(any())).thenReturn(builder);
        Job created = job("clone-1", Job.JobState.QUEUED);
        when(builder.add()).thenReturn(created);

        JobDtos.ActionOutcome outcome = service.execute(
                request("REQUEUE", List.of(JOB_ID)), admin(), context()).results().get(0);

        assertEquals("REQUEUED", outcome.outcome());
        assertEquals("clone-1", outcome.newJobId());
        assertEquals("root-9", events.get(events.size() - 1).metadata().get("rootJobId"),
                "a clone of a clone roots at the original");
        Map<String, Object> carried = propertiesOf(builder);
        assertEquals("value", carried.get("payload"));
        assertFalse(carried.containsKey("event.job.id"));
        assertFalse(carried.containsKey("slingevent:created"));
        assertFalse(carried.containsKey("jcr:path"));
        assertFalse(carried.containsKey("rep:user"));
        assertFalse(carried.containsKey("nothing"));
        assertEquals(JOB_ID, carried.get(JobLineage.REQUEUED_FROM));
        assertEquals("root-9", carried.get(JobLineage.ROOT_JOB_ID));
        assertNotNull(carried.get(JobLineage.REQUEUED_AT));
    }

    @Test
    void aRootJobIdThatCannotBeReadIsTheJobItselfRatherThanAFailure() {
        Job failed = job(JOB_ID, Job.JobState.ERROR);
        when(failed.getProperty(JobLineage.ROOT_JOB_ID)).thenThrow(new IllegalStateException("gone"));
        when(jobManager.getJobById(JOB_ID)).thenReturn(failed);
        JobBuilder builder = mock(JobBuilder.class);
        when(jobManager.createJob(TOPIC)).thenReturn(builder);
        when(builder.properties(any())).thenReturn(builder);
        Job clone = job("clone-1", Job.JobState.QUEUED);
        when(builder.add()).thenReturn(clone);

        JobDtos.ActionOutcome outcome = service.execute(
                request("REQUEUE", List.of(JOB_ID)), admin(), context()).results().get(0);

        assertEquals("REQUEUED", outcome.outcome());
        assertEquals(JOB_ID, events.get(events.size() - 1).metadata().get("rootJobId"));
    }

    // --- stop observation -----------------------------------------------------------------------

    @Test
    void anInterruptedStopPollReportsTheStopAsStillRequestedInsteadOfHanging() {
        when(jobManager.getJobById(anyString())).thenAnswer(invocation ->
                job(invocation.getArgument(0), Job.JobState.ACTIVE));

        Thread.currentThread().interrupt();
        JobDtos.ActionResponse response;
        try {
            response = service.execute(request("STOP", List.of(JOB_ID, "job-2")), admin(), context());
        } finally {
            Thread.interrupted();
        }

        assertEquals(2, response.results().size());
        assertTrue(response.results().stream().allMatch(JobDtos.ActionOutcome::pending));
        assertTrue(response.results().stream()
                .allMatch(outcome -> "STOP_REQUESTED".equals(outcome.outcome())));
    }

    // --- elevation -------------------------------------------------------------------------------

    @Test
    void aLiveElevationIsStampedOnTheIntentAndOutcomeRows() throws Exception {
        ElevationService elevation = mock(ElevationService.class);
        when(elevation.active(any())).thenReturn(new ElevationService.State("17", "incident-bot",
                "incident", "INC-1", Instant.now().minusSeconds(60),
                Instant.now().plusSeconds(600)));
        set("elevation", elevation);
        Job failed = job(JOB_ID, Job.JobState.ERROR);
        when(jobManager.getJobById(JOB_ID)).thenReturn(failed);
        Job clone = job("job-2", Job.JobState.QUEUED);
        when(jobManager.retryJobById(JOB_ID)).thenReturn(clone);

        service.execute(request("RETRY", List.of(JOB_ID)), admin(), context());

        assertEquals(2, events.size(), "one INTENT row and one outcome row");
        for (AuditEvent event : events) {
            assertEquals("17", event.metadata().get("elevation"));
            assertEquals("incident-bot", event.metadata().get("elevationActor"));
        }
    }

    @Test
    void aGrantWithoutAnIdOrActorStampsNothingRatherThanBlanks() throws Exception {
        ElevationService elevation = mock(ElevationService.class);
        when(elevation.active(any())).thenReturn(new ElevationService.State("  ", " ", "incident",
                "INC-1", Instant.now(), Instant.now().plusSeconds(60)));
        set("elevation", elevation);
        Job failed = job(JOB_ID, Job.JobState.ERROR);
        when(jobManager.getJobById(JOB_ID)).thenReturn(failed);
        Job clone = job("job-2", Job.JobState.QUEUED);
        when(jobManager.retryJobById(JOB_ID)).thenReturn(clone);

        service.execute(request("RETRY", List.of(JOB_ID)), admin(), context());

        for (AuditEvent event : events) {
            assertFalse(event.metadata().containsKey("elevation"));
            assertFalse(event.metadata().containsKey("elevationActor"));
        }
    }

    @Test
    void anInactiveElevationAddsNothingToTheRows() throws Exception {
        ElevationService elevation = mock(ElevationService.class);
        when(elevation.active(any())).thenReturn(null);
        set("elevation", elevation);
        Job failed = job(JOB_ID, Job.JobState.ERROR);
        when(jobManager.getJobById(JOB_ID)).thenReturn(failed);
        Job clone = job("job-2", Job.JobState.QUEUED);
        when(jobManager.retryJobById(JOB_ID)).thenReturn(clone);

        service.execute(request("RETRY", List.of(JOB_ID)), admin(), context());

        for (AuditEvent event : events) {
            assertFalse(event.metadata().containsKey("elevation"));
            assertFalse(event.metadata().containsKey("elevationActor"));
        }
    }

    // --- request validation ----------------------------------------------------------------------

    @Test
    void aScheduleWithAWhitespaceOnlyTimestampIsABadRequest() {
        ApiException failure = assertThrows(ApiException.class, () -> service.execute(
                new JobDtos.ActionRequest("SCHEDULE", List.of(JOB_ID), "a reason", false, null, "   "),
                admin(), context()));

        assertEquals("BAD_REQUEST", failure.code());
        assertTrue(failure.getMessage().contains("at"), failure.getMessage());
    }

    @Test
    void anItemAnEarlierAttemptAppliedIsReportedAsAppliedWithoutExecutingItAgain() {
        store.applied.add(JOB_ID);
        Job failed = job(JOB_ID, Job.JobState.ERROR);
        when(jobManager.getJobById(JOB_ID)).thenReturn(failed);

        JobDtos.ActionResponse response = service.execute(
                request("RETRY", List.of(JOB_ID), UUID), admin(), context());

        assertEquals("ALREADY_APPLIED", response.results().get(0).outcome());
        assertTrue(response.success(), "a deduped retry is a success, not a skip");
        verify(jobManager, never()).retryJobById(anyString());
    }

    // --- fixtures ---------------------------------------------------------------------------------

    private JobDtos.ActionResponse requeueWithBuilder() {
        JobBuilder builder = mock(JobBuilder.class);
        when(jobManager.createJob(TOPIC)).thenReturn(builder);
        when(builder.properties(any())).thenReturn(builder);
        Job clone = job("clone-1", Job.JobState.QUEUED);
        when(builder.add()).thenReturn(clone);
        return service.execute(request("REQUEUE", List.of(JOB_ID)), admin(), context());
    }

    private void setUpQueueInspectorThatThrows() throws Exception {
        QueueInspector broken = mock(QueueInspector.class);
        when(broken.isSuspended(any())).thenThrow(new IllegalStateException("queue unreadable"));
        set("queueInspector", broken);
        Job failed = job(JOB_ID, Job.JobState.ERROR);
        when(jobManager.getJobById(JOB_ID)).thenReturn(failed);
        when(lineage.cloneOf(any())).thenReturn(null);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> propertiesOf(JobBuilder builder) {
        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        verify(builder).properties(captor.capture());
        return captor.getValue();
    }

    private static JobDtos.ActionRequest request(String action, List<String> ids) {
        return new JobDtos.ActionRequest(action, ids, "a reason", false, null, null);
    }

    private static JobDtos.ActionRequest request(String action, List<String> ids, String requestId) {
        return new JobDtos.ActionRequest(action, ids, "a reason", false, requestId, null);
    }

    private static JobControlService.AuditContext context() {
        return new JobControlService.AuditContext("admin", "admin", "127.0.0.1", "junit",
                "corr-1", null);
    }

    private static JobDtos.Capabilities admin() {
        return new JobDtos.Capabilities("admin", true, true, true, true, true, true, true, false, true);
    }

    private static Job job(String id, Job.JobState state) {
        Job job = mock(Job.class);
        when(job.getId()).thenReturn(id);
        when(job.getTopic()).thenReturn(TOPIC);
        when(job.getQueueName()).thenReturn("queue");
        when(job.getJobState()).thenReturn(state);
        when(job.getRetryCount()).thenReturn(0);
        when(job.getNumberOfRetries()).thenReturn(3);
        when(job.getResultMessage()).thenReturn("boom");
        when(job.getPropertyNames()).thenReturn(Set.of());
        return job;
    }

    private void set(String field, Object value) throws Exception {
        Field declared = JobControlServiceImpl.class.getDeclaredField(field);
        declared.setAccessible(true);
        declared.set(service, value);
    }

    /** An in-memory request store that grants the claim and can carry pre-applied markers. */
    private static final class Store implements ActionRequestStore {
        private final Set<String> applied = new LinkedHashSet<>();
        private Entry entry;

        @Override
        public Entry find(String requestId) {
            return entry;
        }

        @Override
        public boolean claim(String requestId, String fingerprint, String action, String actor,
                             int jobCount) {
            return true;
        }

        @Override
        public Set<String> applied(String requestId) {
            return applied;
        }

        @Override
        public boolean markApplied(String requestId, String jobId) {
            applied.add(jobId);
            return true;
        }

        @Override
        public boolean complete(String requestId, JobDtos.ActionResponse response) {
            return true;
        }

        @Override
        public boolean markIncomplete(String requestId) {
            return true;
        }

        @Override
        public void abandon(String requestId) {
            // no state
        }

        /** Retention is the sweeper's concern; this double has nothing to expire. */
        @Override
        public int purgeOlderThan(long maxAgeMillis) {
            return 0;
        }
    }
}

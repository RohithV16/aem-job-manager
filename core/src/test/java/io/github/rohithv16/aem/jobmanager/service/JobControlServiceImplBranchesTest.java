package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.service.impl.JobControlServiceImpl;
import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.api.support.JobActionPolicy;
import io.github.rohithv16.aem.jobmanager.audit.AuditEvent;
import io.github.rohithv16.aem.jobmanager.audit.AuditService;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import org.apache.sling.event.jobs.Job;
import org.apache.sling.event.jobs.JobBuilder;
import org.apache.sling.event.jobs.JobManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The refusal and failure half of the write path: every guard the endpoint relies on, every
 * refusable request, and every way an action can end without having changed anything.
 *
 * <p>The apply path is the one place where "the call returned" must never be mistaken for "the
 * job changed", so each outcome is asserted against what the audit row and the response say.</p>
 */
@SuppressWarnings("java:S5778")
class JobControlServiceImplBranchesTest {

    private JobControlServiceImpl service;
    private JobManager jobManager;
    private JobManagerSettings settings;
    private TopicCatalog catalog;
    private AuditService audit;
    private Store store;
    private QueueInspector queues;
    private JobLineage lineage;
    private final List<AuditEvent> events = new ArrayList<>();

    private static final String TOPIC = "com/acme/import";
    private static final String JOB_ID = "job-1";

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
        when(settings.allowOotbOperations()).thenReturn(true);
        when(settings.allowRerun()).thenReturn(true);
        when(settings.requireReason()).thenReturn(false);
        when(settings.minReasonLength()).thenReturn(3);

        when(catalog.isHidden(any())).thenReturn(false);
        when(catalog.isCustom(anyString())).thenReturn(true);
        when(catalog.label(any())).thenReturn("Import");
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

    // --- plan -----------------------------------------------------------------------------------

    @Test
    void aPlanRefusesAMissingActionAnUnknownActionAndAnEmptyIdList() {
        assertEquals("BAD_REQUEST", assertThrows(ApiException.class,
                () -> service.plan(null, admin())).code());
        assertEquals("BAD_REQUEST", assertThrows(ApiException.class,
                () -> service.plan(request("EXPLODE", List.of(JOB_ID), null), admin())).code());
        assertEquals("BULK_NOT_SUPPORTED", assertThrows(ApiException.class,
                () -> service.plan(request("STOP", List.of(), null), admin())).code());
        assertEquals("BULK_NOT_SUPPORTED", assertThrows(ApiException.class,
                () -> service.plan(request("STOP", List.of(" ", "\t"), null), admin())).code(),
                "blank ids are not ids");
    }

    @Test
    void aPlanRefusesMoreThanOneJobId() {
        ApiException failure = assertThrows(ApiException.class, () -> service.plan(
                request("STOP", List.of("a", "b"), null), admin()));

        assertEquals("BULK_NOT_SUPPORTED", failure.code());
        assertTrue(failure.getMessage().contains("One job per action request"), failure.getMessage());
    }

    @Test
    void aPlanReportsAHiddenJobAsNotFoundWithoutWritingAnything() {
        Job hidden = job(JOB_ID, Job.JobState.ERROR);
        when(jobManager.getJobById(JOB_ID)).thenReturn(hidden);
        when(catalog.isHidden(TOPIC)).thenReturn(true);

        JobDtos.ActionPlan plan = service.plan(
                request("RETRY", List.of(JOB_ID), null), admin());

        assertEquals(1, plan.items().size());
        assertEquals(0, plan.allowed());
        assertEquals(1, plan.blocked());
        assertEquals(JobActionPolicy.NOT_FOUND, plan.items().get(0).reason(),
                "a hidden topic is reported as not found, not as a policy denial");
        assertTrue(events.isEmpty(), "a plan writes no audit row");
    }

    @Test
    void aScopedPlanReportsAnOutOfScopeJobAsNotFoundWithNoState() {
        Job job = job(JOB_ID, Job.JobState.ERROR);
        when(jobManager.getJobById(JOB_ID)).thenReturn(job);
        when(catalog.isHidden(any())).thenReturn(false);
        JobDtos.Capabilities scoped = new JobDtos.Capabilities("operator", true, true, true,
                false, true, false, false, true, List.of("com/payments/"));

        JobDtos.ActionPlan plan = service.plan(request("RETRY", List.of(JOB_ID), null), scoped);

        JobDtos.ActionPlanItem item = plan.items().get(0);
        assertFalse(item.allowed());
        assertEquals(JobActionPolicy.NOT_FOUND, item.reason(),
                "a scoped caller must not be able to probe another team's job");
        assertEquals(null, item.previousState(), "the job's state is not leaked");
        assertEquals(null, item.slingState(), "the raw state is not leaked");
        assertTrue(events.isEmpty(), "a plan writes no audit row");
    }

    @Test
    void aPolicyRefusalIsCarriedIntoThePlanItemWithItsReasonCode() {
        Job active = job(JOB_ID, Job.JobState.ACTIVE);
        when(jobManager.getJobById(JOB_ID)).thenReturn(active);

        JobDtos.ActionPlan plan = service.plan(request("RETRY", List.of(JOB_ID), null), admin());

        JobDtos.ActionPlanItem item = plan.items().get(0);
        assertFalse(item.allowed());
        assertEquals(JobActionPolicy.STATE_NOT_STOPPABLE, item.reason());
        assertEquals("ACTIVE", item.previousState());
        assertEquals("ACTIVE", item.slingState());
    }

    // --- execute: request-level guards ----------------------------------------------------------

    @Test
    void aDryRunIsPlannedNotApplied() {
        ApiException failure = assertThrows(ApiException.class, () -> service.execute(
                new JobDtos.ActionRequest("STOP", List.of(JOB_ID), "a reason", true, null),
                admin(), context()));

        assertEquals("BAD_REQUEST", failure.code());
        assertTrue(events.isEmpty());
    }

    @Test
    void aFrozenConsoleRefusesWithItsOwnCodeAndAuditsTheRefusal() {
        ApiException failure = assertThrows(ApiException.class, () -> service.execute(
                request("STOP", List.of(JOB_ID), "a reason"), frozen(), context()));

        assertEquals(403, failure.status());
        assertEquals(JobActionPolicy.READ_ONLY, failure.code());
        assertEquals(1, events.size());
        assertEquals("FORBIDDEN", events.get(0).outcome());
        assertEquals(JobActionPolicy.READ_ONLY, events.get(0).metadata().get("policyReason"));
    }

    @Test
    void aReasonIsRequiredWhenTheConsoleAsksForOne() {
        when(settings.requireReason()).thenReturn(true);

        ApiException failure = assertThrows(ApiException.class, () -> service.execute(
                new JobDtos.ActionRequest("STOP", List.of(JOB_ID), "x", false, null),
                admin(), context()));

        assertEquals("BAD_REQUEST", failure.code());
        assertTrue(failure.getMessage().contains("at least 3"), failure.getMessage());
    }

    @Test
    void aRequestIdThatIsNotAUuidIsRefusedBeforeItBecomesANodeName() {
        Job failed = job(JOB_ID, Job.JobState.ERROR);
        when(jobManager.getJobById(JOB_ID)).thenReturn(failed);

        ApiException failure = assertThrows(ApiException.class, () -> service.execute(
                new JobDtos.ActionRequest("RETRY", List.of(JOB_ID), "a reason", false,
                        "../../etc/passwd"), admin(), context()));

        assertEquals("BAD_REQUEST", failure.code());
        assertTrue(failure.getMessage().contains("UUID"), failure.getMessage());
    }

    // --- execute: the request store ------------------------------------------------------------

    @Test
    void anUnavailableStoreRefusesTheBatchRatherThanRiskADoubleExecution() {
        Job job = job(JOB_ID, Job.JobState.ERROR);
        when(jobManager.getJobById(JOB_ID)).thenReturn(job);
        store.claimFails = true;

        ApiException failure = assertThrows(ApiException.class, () -> service.execute(
                request("RETRY", List.of(JOB_ID), "a reason", UUID), admin(), context()));

        assertEquals(503, failure.status());
        assertEquals("REQUEST_STORE_UNAVAILABLE", failure.code());
    }

    @Test
    void aClaimThatReturnedFalseWithoutARecordIsAnOutageNotAConflict() {
        store.claimGranted = false;
        store.entry = null;

        ApiException failure = assertThrows(ApiException.class, () -> service.execute(
                request("RETRY", List.of(JOB_ID), "a reason", UUID), admin(), context()));

        assertEquals(503, failure.status());
    }

    @Test
    void aReusedRequestIdForAnotherBatchIsA409() {
        store.claimGranted = false;
        store.entry = new ActionRequestStore.Entry("COMPLETED", "a-different-fingerprint", 0L, null);

        ApiException failure = assertThrows(ApiException.class, () -> service.execute(
                request("RETRY", List.of(JOB_ID), "a reason", UUID), admin(), context()));

        assertEquals(409, failure.status());
        assertEquals("REQUEST_ID_REUSED", failure.code());
    }

    @Test
    void aRequestFingerprintIsBoundToTheUserAndTopicScope() {
        Job failed = job(JOB_ID, Job.JobState.ERROR);
        Job retried = job("job-2", Job.JobState.QUEUED);
        when(jobManager.getJobById(JOB_ID)).thenReturn(failed);
        when(jobManager.retryJobById(JOB_ID)).thenReturn(retried);
        JobDtos.Capabilities payments = new JobDtos.Capabilities("operator", true, true, true,
                false, true, false, false, true, List.of("com/payments/"));

        service.execute(request("RETRY", List.of(JOB_ID), "a reason", UUID), admin(),
                new JobControlService.AuditContext("alice", "admin", "127.0.0.1", "junit",
                        "corr-1", UUID, java.util.Map.of()));
        String aliceAdmin = store.lastFingerprint;

        service.execute(request("RETRY", List.of(JOB_ID), "a reason", UUID), admin(),
                new JobControlService.AuditContext("bob", "admin", "127.0.0.1", "junit",
                        "corr-1", UUID, java.util.Map.of()));
        String bobAdmin = store.lastFingerprint;
        assertNotEquals(aliceAdmin, bobAdmin, "a different user must not replay the same requestId");

        service.execute(request("RETRY", List.of(JOB_ID), "a reason", UUID), payments,
                new JobControlService.AuditContext("alice", "operator", "127.0.0.1", "junit",
                        "corr-1", UUID, java.util.Map.of()));
        String alicePayments = store.lastFingerprint;
        assertNotEquals(aliceAdmin, alicePayments,
                "a differently scoped caller must not replay the same requestId");

        store.claimGranted = false;
        store.entry = new ActionRequestStore.Entry("COMPLETED", aliceAdmin, 0L, null);
        ApiException reused = assertThrows(ApiException.class, () -> service.execute(
                request("RETRY", List.of(JOB_ID), "a reason", UUID), admin(),
                new JobControlService.AuditContext("bob", "admin", "127.0.0.1", "junit",
                        "corr-1", UUID, java.util.Map.of())));
        assertEquals("REQUEST_ID_REUSED", reused.code(),
                "another operator's requestId must be refused rather than replayed");
    }

    @Test
    void aCompletedClaimIsReplayedAndFlaggedAsSuch() {
        store.claimGranted = false;
        store.entry = new ActionRequestStore.Entry("COMPLETED", null, 0L,
                new JobDtos.ActionResponse(List.of(), true, "1 job updated.",
                        new JobDtos.ActionSummary(1, 0, 0), false));

        JobDtos.ActionResponse response = service.execute(
                request("RETRY", List.of(JOB_ID), "a reason", UUID), admin(), context());

        assertTrue(response.replayed(), "a replayed answer must say so");
        assertEquals("1 job updated.", response.message());
    }

    @Test
    void aClaimStillInProgressIsA409NotASecondRun() {
        store.claimGranted = false;
        store.entry = new ActionRequestStore.Entry("IN_PROGRESS", null, 0L, null);

        ApiException failure = assertThrows(ApiException.class, () -> service.execute(
                request("RETRY", List.of(JOB_ID), "a reason", UUID), admin(), context()));

        assertEquals(409, failure.status());
        assertEquals("REQUEST_IN_PROGRESS", failure.code());
    }

    @Test
    void aMarkerReadFailureOnAFreshClaimReleasesTheClaimWithoutExecuting() {
        store.appliedFails = true;

        ApiException failure = assertThrows(ApiException.class, () -> service.execute(
                request("RETRY", List.of(JOB_ID), "a reason", UUID), admin(), context()));

        assertEquals(503, failure.status());
        assertEquals("REQUEST_STORE_UNAVAILABLE", failure.code());
        assertTrue(store.abandoned, "a fresh claim with no executed work must not block the retry");
        assertFalse(store.markedIncomplete);
        verify(jobManager, never()).retryJobById(anyString());
    }

    @Test
    void aMarkerReadFailureOnAReclaimedClaimKeepsTheEvidenceAndFailsClosed() {
        store.entry = new ActionRequestStore.Entry(ActionRequestStore.STATUS_IN_PROGRESS, "fp", 1L,
                null);
        store.appliedFails = true;

        ApiException failure = assertThrows(ApiException.class, () -> service.execute(
                request("RETRY", List.of(JOB_ID), "a reason", UUID), admin(), context()));

        assertEquals(503, failure.status());
        assertEquals("REQUEST_STORE_UNAVAILABLE", failure.code());
        assertTrue(store.markedIncomplete, "a reclaimed claim may hold markers; never abandon it");
        assertFalse(store.abandoned);
        verify(jobManager, never()).retryJobById(anyString());
    }

    @Test
    void aResultThatCannotBeStoredIsRefusedAndTheClaimIsKeptForADedupedRetry() {
        Job job = job(JOB_ID, Job.JobState.ERROR);
        Job retried = job("job-2", Job.JobState.QUEUED);
        when(jobManager.getJobById(JOB_ID)).thenReturn(job);
        stubCreateJob(retried);
        store.claimGranted = true;
        store.completeOk = false;

        ApiException failure = assertThrows(ApiException.class, () -> service.execute(
                request("RETRY", List.of(JOB_ID), "a reason", UUID), admin(), context()));

        assertEquals(503, failure.status());
        assertTrue(store.markedIncomplete, "the claim is kept, not abandoned");
        assertFalse(store.abandoned);
    }

    // --- execute: per-action outcomes ----------------------------------------------------------

    @Test
    void retryReportsWhenTheJobManagerRefusesToQueueTheJob() {
        Job failed = job(JOB_ID, Job.JobState.ERROR);
        when(jobManager.getJobById(JOB_ID)).thenReturn(failed);
        JobBuilder builder = mock(JobBuilder.class);
        when(jobManager.createJob(TOPIC)).thenReturn(builder);
        when(builder.properties(any())).thenReturn(builder);
        when(builder.add()).thenReturn(null);

        JobDtos.ActionResponse response = service.execute(
                request("RETRY", List.of(JOB_ID), "a reason"), admin(), context());

        assertEquals("ERROR", response.results().get(0).outcome());
        assertFalse(response.success());
        assertEquals("0 of 1 job updated, 1 failed.", response.message());
    }

    @Test
    void aRemovalThatLeftTheEntryBehindIsNotReportedAsRemoved() {
        Job failed = job(JOB_ID, Job.JobState.ERROR);
        when(jobManager.getJobById(JOB_ID)).thenReturn(failed);
        when(jobManager.removeJobById(JOB_ID)).thenReturn(false);

        JobDtos.ActionOutcome outcome = service.execute(
                request("REMOVE", List.of(JOB_ID), "a reason"), admin(), context()).results().get(0);

        assertEquals("NOT_REMOVED", outcome.outcome());
        assertFalse(outcome.verified());
        assertEquals("ERROR", outcome.observedState(),
                "the raw state is reported as Sling names it, not as the console bucket");
    }

    @Test
    void aFailedAppliedMarkerStopsTheBatchAndFailsClosed() {
        Job failed = job(JOB_ID, Job.JobState.ERROR);
        when(jobManager.getJobById(JOB_ID)).thenReturn(failed);
        when(jobManager.removeJobById(JOB_ID)).thenReturn(true);
        store.markAppliedOk = false;

        ApiException failure = assertThrows(ApiException.class, () -> service.execute(
                new JobDtos.ActionRequest("REMOVE", List.of(JOB_ID), "a reason", false,
                        "6f1e0c64-2f3e-4c62-9d6a-8a1f0f0e1234"),
                admin(), context()));

        assertEquals("REQUEST_STORE_UNAVAILABLE", failure.code());
        assertTrue(store.markedIncomplete, "the claim is kept with its markers for a retry");
        verify(jobManager).removeJobById(JOB_ID);
    }

    @Test
    void aRequeueWhoseCloneLookupHitsTheScanCapRefusesWithoutCreatingAClone() {
        Job failed = job(JOB_ID, Job.JobState.ERROR);
        when(jobManager.getJobById(JOB_ID)).thenReturn(failed);
        when(lineage.cloneOfFresh(failed))
                .thenThrow(new JobLineage.LookupIncompleteException(JOB_ID));

        JobDtos.ActionResponse response = service.execute(
                request("REQUEUE", List.of(JOB_ID), "a reason"), admin(), context());

        assertEquals("ERROR", response.results().get(0).outcome());
        assertFalse(response.results().get(0).verified());
        verify(jobManager, never()).createJob(anyString());
    }

    @Test
    void aRetryAfterAFailedAppliedMarkerIsRefusedWithoutExecutingAgain() {
        Job failed = job(JOB_ID, Job.JobState.ERROR);
        Job retried = job("job-2", Job.JobState.QUEUED);
        when(jobManager.getJobById(JOB_ID)).thenReturn(failed);
        stubCreateJob(retried);
        store.markAppliedOk = false;
        String requestId = "6f1e0c64-2f3e-4c62-9d6a-8a1f0f0e1235";
        JobDtos.ActionRequest request = new JobDtos.ActionRequest("RETRY", List.of(JOB_ID),
                "a reason", false, requestId);
        assertThrows(ApiException.class, () -> service.execute(request, admin(), context()));
        verify(jobManager, times(1)).createJob(TOPIC);

        store.claimGranted = false;
        store.entry = new ActionRequestStore.Entry(ActionRequestStore.STATUS_INCOMPLETE,
                store.lastFingerprint, 0L, null);
        ApiException retry = assertThrows(ApiException.class,
                () -> service.execute(request, admin(), context()));

        assertEquals(409, retry.status());
        assertEquals("REQUEST_APPLIED_UNRECORDED", retry.code());
        verify(jobManager, times(1)).createJob(TOPIC);
    }

    @Test
    void aRequeueReusesTheExistingCloneInsteadOfCreatingASecondOne() {
        Job failed = job(JOB_ID, Job.JobState.ERROR);
        Job clone = job("clone-1", Job.JobState.QUEUED);
        when(jobManager.getJobById(JOB_ID)).thenReturn(failed);
        when(lineage.cloneOfFresh(failed)).thenReturn(clone);

        JobDtos.ActionOutcome outcome = service.execute(
                request("REQUEUE", List.of(JOB_ID), "a reason"), admin(), context()).results().get(0);

        assertEquals("ALREADY_REQUEUED", outcome.outcome());
        assertEquals("clone-1", outcome.newJobId());
        assertEquals("true", events.get(events.size() - 1).metadata().get("reused"));
    }

    @Test
    void aRequeueThatTheJobManagerDoesNotCreateIsAnError() {
        Job failed = job(JOB_ID, Job.JobState.ERROR);
        when(jobManager.getJobById(JOB_ID)).thenReturn(failed);
        JobBuilder builder = mock(JobBuilder.class);
        when(jobManager.createJob(TOPIC)).thenReturn(builder);
        when(builder.properties(any())).thenReturn(builder);
        when(builder.add()).thenReturn(null);

        JobDtos.ActionOutcome outcome = service.execute(
                request("REQUEUE", List.of(JOB_ID), "a reason"), admin(), context()).results().get(0);

        assertEquals("ERROR", outcome.outcome());
        assertTrue(outcome.message().contains("did not create"), outcome.message());
    }

    @Test
    void anAuditStoreThatCannotRecordTheIntentStopsTheWrite() {
        Job failed = job(JOB_ID, Job.JobState.ERROR);
        when(jobManager.getJobById(JOB_ID)).thenReturn(failed);
        when(audit.append(any())).thenReturn(false);

        JobDtos.ActionOutcome outcome = service.execute(
                request("RETRY", List.of(JOB_ID), "a reason"), admin(), context()).results().get(0);

        assertEquals("ERROR", outcome.outcome());
        assertTrue(outcome.message().contains("audit store is unavailable"), outcome.message());
        assertFalse(outcome.auditRecorded());
    }

    @Test
    void anUnexpectedFailureBecomesAFixedSentenceThatLeaksNothing() {
        Job failed = job(JOB_ID, Job.JobState.ERROR);
        when(jobManager.getJobById(JOB_ID)).thenReturn(failed);
        when(jobManager.createJob(TOPIC)).thenThrow(new IllegalStateException("repo path /x/y"));

        JobDtos.ActionOutcome outcome = service.execute(
                request("RETRY", List.of(JOB_ID), "a reason"), admin(), context()).results().get(0);

        assertEquals("ERROR", outcome.outcome());
        assertTrue(outcome.message().contains("check the AEM error log"), outcome.message());
        assertFalse(outcome.message().contains("/x/y"),
                "the exception text can name repository paths a viewer must not see");
    }

    // --- stops ----------------------------------------------------------------------------------

    @Test
    void aStopThatVanishesIsNeverReportedAsStopped() {
        Job active = job(JOB_ID, Job.JobState.ACTIVE);
        when(jobManager.getJobById(JOB_ID)).thenReturn(active, (Job) null);

        JobDtos.ActionOutcome outcome = service.execute(
                request("STOP", List.of(JOB_ID), "a reason"), admin(), context()).results().get(0);

        assertEquals("VANISHED", outcome.outcome());
        assertFalse(outcome.verified());
    }

    @Test
    void aTransientMissWhileTheJobMovesToHistoryStillReportsStopped() {
        Job active = job(JOB_ID, Job.JobState.ACTIVE);
        Job stopped = job(JOB_ID, Job.JobState.STOPPED);
        when(jobManager.getJobById(JOB_ID)).thenReturn(active, (Job) null, stopped);

        JobDtos.ActionOutcome outcome = service.execute(
                request("STOP", List.of(JOB_ID), "a reason"), admin(), context()).results().get(0);

        assertEquals("STOPPED", outcome.outcome());
        assertTrue(outcome.verified());
    }

    @Test
    void aStopThatTheJobFinishedAnotherWayIsCancelledOtherAndNamesTheState() {
        Job active = job(JOB_ID, Job.JobState.ACTIVE);
        Job finished = job(JOB_ID, Job.JobState.SUCCEEDED);
        when(jobManager.getJobById(JOB_ID)).thenReturn(active, finished);

        JobDtos.ActionOutcome outcome = service.execute(
                request("STOP", List.of(JOB_ID), "a reason"), admin(), context()).results().get(0);

        assertEquals("CANCELLED_OTHER", outcome.outcome());
        assertEquals("SUCCEEDED", outcome.observedState());
        assertTrue(outcome.message().contains("SUCCEEDED"), outcome.message());
    }

    @Test
    void aStopTheConsumerHasNotAcknowledgedIsPendingRatherThanDone() {
        Job active = job(JOB_ID, Job.JobState.ACTIVE);
        when(jobManager.getJobById(JOB_ID)).thenReturn(active);

        JobDtos.ActionResponse response = service.execute(
                request("STOP", List.of(JOB_ID), "a reason"), admin(), context());

        assertEquals("STOP_REQUESTED", response.results().get(0).outcome());
        assertTrue(response.results().get(0).pending());
        assertTrue(response.message().contains("still pending"), response.message());
    }

    @Test
    void aStopThatThrowsWhileBeingIssuedIsReportedAsAnError() {
        Job active = job(JOB_ID, Job.JobState.ACTIVE);
        when(jobManager.getJobById(JOB_ID)).thenReturn(active);
        doThrow(new IllegalStateException("stop failed"))
                .when(jobManager).stopJobById(JOB_ID);

        JobDtos.ActionResponse response = service.execute(
                request("STOP", List.of(JOB_ID), "a reason"), admin(), context());

        assertEquals(1, response.results().size());
        assertEquals("ERROR", response.results().get(0).outcome());
        assertEquals("0 of 1 job updated, 1 failed.", response.message());
    }

    // --- fixtures -------------------------------------------------------------------------------

    private static final String UUID = "8f14e45f-ea2f-4c1b-9c1a-2b3c4d5e6f70";

    private static JobDtos.ActionRequest request(String action, List<String> ids, String at) {
        return new JobDtos.ActionRequest(action, ids, "a reason", false, null);
    }

    private static JobDtos.ActionRequest request(String action, List<String> ids, String reason,
                                                 String requestId) {
        return new JobDtos.ActionRequest(action, ids, reason, false, requestId);
    }

    private static JobControlService.AuditContext context() {
        return new JobControlService.AuditContext("admin", "admin", "127.0.0.1", "junit",
                "corr-1", UUID, java.util.Map.of());
    }

    private static JobDtos.Capabilities admin() {
        return new JobDtos.Capabilities("admin", true, true, true, true, true, true, false, true, null);
    }

    private static JobDtos.Capabilities frozen() {
        return new JobDtos.Capabilities("admin", true, false, false, false, false, true,
                true, false, null);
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

    @Test
    void anUnexpectedExceptionDuringApplyAbandonsAFreshClaim() {
        Job job = job(JOB_ID, Job.JobState.ACTIVE);
        when(jobManager.getJobById(JOB_ID)).thenReturn(job);
        when(audit.append(any())).thenThrow(new IllegalStateException("audit boom"));

        assertThrows(IllegalStateException.class, () -> service.execute(
                request("STOP", List.of(JOB_ID), "incident", UUID), admin(), context()));

        assertTrue(store.abandoned);
        assertFalse(store.markedIncomplete);
    }

    @Test
    void anUnexpectedExceptionDuringApplyMarksAReclaimedRequestIncomplete() {
        store.applied.add("other-job");
        Job job = job(JOB_ID, Job.JobState.ACTIVE);
        when(jobManager.getJobById(JOB_ID)).thenReturn(job);
        when(audit.append(any())).thenThrow(new IllegalStateException("audit boom"));

        assertThrows(IllegalStateException.class, () -> service.execute(
                request("STOP", List.of(JOB_ID), "incident", UUID), admin(), context()));

        assertTrue(store.markedIncomplete);
        assertFalse(store.abandoned);
    }

    @Test
    void aMarkerFailureAfterAppliedOutcomeKeepsTheClaimIncomplete() {
        Job job = job(JOB_ID, Job.JobState.ERROR);
        when(jobManager.getJobById(JOB_ID)).thenReturn(job);
        Job created = mock(Job.class);
        when(created.getId()).thenReturn("job-2");
        stubCreateJob(created);
        store.markAppliedOk = false;

        ApiException error = assertThrows(ApiException.class, () -> service.execute(
                request("RETRY", List.of(JOB_ID), "incident", UUID), admin(), context()));

        assertEquals(503, error.status());
        assertTrue(store.markedIncomplete, "the applied action must stay marked incomplete");
        assertFalse(store.abandoned, "an applied action must never delete its claim");
    }

    @Test
    void aStopMarkerFailureAfterAppliedOutcomeKeepsTheClaimIncomplete() {
        Job active = job(JOB_ID, Job.JobState.ACTIVE);
        Job stopped = job(JOB_ID, Job.JobState.STOPPED);
        when(jobManager.getJobById(JOB_ID)).thenReturn(active, stopped);
        store.markAppliedOk = false;

        ApiException error = assertThrows(ApiException.class, () -> service.execute(
                request("STOP", List.of(JOB_ID), "incident", UUID), admin(), context()));

        assertEquals(503, error.status());
        assertTrue(store.markedIncomplete);
        assertFalse(store.abandoned);
    }

    @Test
    void aFailureStateWriteProblemDoesNotMaskTheOriginalActionError() {
        store.failFailureUpdate = true;
        Job job = job(JOB_ID, Job.JobState.ACTIVE);
        when(jobManager.getJobById(JOB_ID)).thenReturn(job);
        when(audit.append(any())).thenThrow(new IllegalStateException("audit boom"));

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> service.execute(request("STOP", List.of(JOB_ID), "incident", UUID),
                        admin(), context()));

        assertEquals("audit boom", error.getMessage());
        assertEquals(1, error.getSuppressed().length);
    }

    private void stubCreateJob(Job created) {
        JobBuilder builder = mock(JobBuilder.class);
        when(jobManager.createJob(TOPIC)).thenReturn(builder);
        when(builder.properties(any())).thenReturn(builder);
        when(builder.add()).thenReturn(created);
    }

    private void set(String field, Object value) throws Exception {
        Field declared = JobControlServiceImpl.class.getDeclaredField(field);
        declared.setAccessible(true);
        declared.set(service, value);
    }

    /** An in-memory request store with the failure modes the executor must survive. */
    private static final class Store implements ActionRequestStore {
        private boolean claimGranted = true;
        private boolean claimFails;
        private boolean appliedFails;
        private boolean failFailureUpdate;
        private boolean completeOk = true;
        private boolean markAppliedOk = true;
        private boolean markedIncomplete;
        private boolean abandoned;
        private Entry entry;
        private String lastFingerprint;
        private final Set<String> applied = new java.util.LinkedHashSet<>();

        @Override
        public Entry find(String requestId) {
            return entry;
        }

        @Override
        public boolean claim(String requestId, String fingerprint, String action, String user,
                             int jobCount) {
            if (claimFails) {
                throw new IllegalStateException("store down");
            }
            this.lastFingerprint = fingerprint;
            return claimGranted;
        }

        @Override
        public Set<String> applied(String requestId) {
            if (appliedFails) {
                throw new IllegalStateException("marker read failed");
            }
            return applied;
        }

        @Override
        public boolean markApplied(String requestId, String jobId) {
            if (!markAppliedOk) {
                return false;
            }
            applied.add(jobId);
            return true;
        }

        @Override
        public boolean complete(String requestId, JobDtos.ActionResponse response) {
            return completeOk;
        }

        @Override
        public boolean markIncomplete(String requestId) {
            if (failFailureUpdate) {
                throw new IllegalStateException("failure update failed");
            }
            markedIncomplete = true;
            return true;
        }

        @Override
        public void abandon(String requestId) {
            if (failFailureUpdate) {
                throw new IllegalStateException("failure update failed");
            }
            abandoned = true;
        }

        /** Retention is the sweeper's concern; this double has nothing to expire. */
        @Override
        public int purgeOlderThan(long maxAgeMillis) {
            return 0;
        }
    }
}

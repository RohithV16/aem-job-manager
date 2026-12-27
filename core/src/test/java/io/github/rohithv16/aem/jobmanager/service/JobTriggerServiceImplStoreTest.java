package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.service.impl.ActionRequestStoreImpl;
import io.github.rohithv16.aem.jobmanager.service.impl.JobTriggerServiceImpl;
import io.wcm.testing.mock.aem.junit5.AemContext;
import io.wcm.testing.mock.aem.junit5.AemContextExtension;
import org.apache.sling.api.resource.ModifiableValueMap;
import org.apache.sling.api.resource.Resource;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.apache.sling.event.jobs.Job;
import org.apache.sling.event.jobs.JobBuilder;
import org.apache.sling.event.jobs.JobManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Exercises the trigger service against the real action request store: owner-checked markers,
 * completion, real-store replay, stale reclaim recovery and fail-closed error paths.
 */
@ExtendWith(AemContextExtension.class)
@SuppressWarnings("unchecked")
class JobTriggerServiceImplStoreTest {

    private static final String TOPIC = "com/acme/import";
    private static final String REQUEST_ID = "00000000-0000-4000-8000-000000000101";
    private static final String KEY_TRIGGER_REQUEST_ID = "ajm:triggerRequestId";
    private static final String KEY_TRIGGER_FINGERPRINT = "ajm:triggerFingerprint";

    private final AemContext context = new AemContext();
    private JobTriggerServiceImpl service;
    private JobManager jobManager;
    private TopicCatalog catalog;
    private TestStore store;
    private ResourceResolver resolver;

    @BeforeEach
    void setUp() throws Exception {
        context.create().resource("/var", "jcr:primaryType", "sling:Folder");
        context.create().resource("/var/aem-job-manager", "jcr:primaryType", "sling:Folder");
        context.create().resource(ActionRequestStore.BASE_PATH, "jcr:primaryType", "sling:Folder");
        resolver = context.resourceResolver();

        ResourceResolverFactory factory = mock(ResourceResolverFactory.class);
        when(factory.getServiceResourceResolver(any())).thenReturn(resolver);
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.writeSubservice()).thenReturn("write");
        when(settings.redactPropertyPatterns()).thenReturn(List.of());

        store = new TestStore();
        set(store, ActionRequestStoreImpl.class, "resolverFactory", factory);
        set(store, ActionRequestStoreImpl.class, "settings", settings);

        jobManager = mock(JobManager.class);
        catalog = mock(TopicCatalog.class);
        when(catalog.topics()).thenReturn(List.of(new JobDtos.Topic(TOPIC, "Import")));

        service = new JobTriggerServiceImpl();
        set(service, JobTriggerServiceImpl.class, "jobManager", jobManager);
        set(service, JobTriggerServiceImpl.class, "catalog", catalog);
        set(service, JobTriggerServiceImpl.class, "requestStore", store);
        set(service, JobTriggerServiceImpl.class, "queryService", mock(JobQueryService.class));
        set(service, JobTriggerServiceImpl.class, "settings", settings);
    }

    @Test
    void freshTriggerWithRealStorePersistsAppliedMarkerAndCompletedResult() {
        stubCreate("job-fresh");

        JobTriggerService.TriggerResult result = service.trigger(command(REQUEST_ID));

        assertEquals("job-fresh", result.jobId());
        assertFalse(result.replayed());
        Resource record = resolver.getResource(ActionRequestStore.BASE_PATH + "/" + REQUEST_ID);
        assertNotNull(record);
        assertEquals(ActionRequestStore.STATUS_COMPLETED,
                record.getValueMap().get("status", String.class));
        assertEquals(Set.of("job-fresh"), Set.of(record.getValueMap().get(
                ActionRequestStoreImpl.APPLIED_PROPERTY, String[].class)));
        verify(jobManager, times(1)).createJob(TOPIC);
    }

    @Test
    void completedRequestReplaysTheStoredJobFromTheRealStore() {
        stubCreate("job-replay");
        service.trigger(command(REQUEST_ID));

        JobTriggerService.TriggerResult replay = service.trigger(command(REQUEST_ID));

        assertEquals("job-replay", replay.jobId());
        assertTrue(replay.replayed());
        verify(jobManager, times(1)).createJob(TOPIC);
    }

    @Test
    void reclaimedClaimWithAnAppliedMarkerCompletesAndReplays() throws Exception {
        stubCreate("job-marker");
        service.trigger(command(REQUEST_ID));
        Resource record = resolver.getResource(ActionRequestStore.BASE_PATH + "/" + REQUEST_ID);
        ModifiableValueMap values = record.adaptTo(ModifiableValueMap.class);
        values.put("status", ActionRequestStore.STATUS_IN_PROGRESS);
        values.put("claimLease", System.currentTimeMillis()
                - ActionRequestStoreImpl.STALE_CLAIM_MS - 1_000L);
        resolver.commit();

        JobTriggerService.TriggerResult replay = service.trigger(command(REQUEST_ID));

        assertEquals("job-marker", replay.jobId());
        assertTrue(replay.replayed());
        assertEquals(ActionRequestStore.STATUS_COMPLETED,
                resolver.getResource(record.getPath()).getValueMap().get("status", String.class));
        verify(jobManager, times(1)).createJob(TOPIC);
    }

    @Test
    void reclaimedClaimWithoutMarkerRecoversByTemplateLookup() throws Exception {
        stubCreate("job-first");
        service.trigger(command(REQUEST_ID));
        Resource record = resolver.getResource(ActionRequestStore.BASE_PATH + "/" + REQUEST_ID);
        String fingerprint = record.getValueMap().get("fingerprint", String.class);
        ModifiableValueMap values = record.adaptTo(ModifiableValueMap.class);
        values.put("status", ActionRequestStore.STATUS_IN_PROGRESS);
        values.put("claimLease", System.currentTimeMillis()
                - ActionRequestStoreImpl.STALE_CLAIM_MS - 1_000L);
        values.remove(ActionRequestStoreImpl.APPLIED_PROPERTY);
        resolver.commit();

        Job recovered = mock(Job.class);
        when(recovered.getId()).thenReturn("job-recovered");
        when(recovered.getProperty(KEY_TRIGGER_REQUEST_ID)).thenReturn(REQUEST_ID);
        when(recovered.getProperty(KEY_TRIGGER_FINGERPRINT)).thenReturn(fingerprint);
        when(jobManager.getJob(TOPIC, Map.of(
                KEY_TRIGGER_REQUEST_ID, REQUEST_ID,
                KEY_TRIGGER_FINGERPRINT, fingerprint))).thenReturn(recovered);

        JobTriggerService.TriggerResult replay = service.trigger(command(REQUEST_ID));

        assertEquals("job-recovered", replay.jobId());
        assertTrue(replay.replayed());
        verify(jobManager, times(1)).createJob(TOPIC);
    }

    @Test
    void reclaimedClaimFallsBackToHistoryScanWhenTemplateLookupFails() throws Exception {
        stubCreate("job-first");
        service.trigger(command(REQUEST_ID));
        Resource record = resolver.getResource(ActionRequestStore.BASE_PATH + "/" + REQUEST_ID);
        String fingerprint = record.getValueMap().get("fingerprint", String.class);
        ModifiableValueMap values = record.adaptTo(ModifiableValueMap.class);
        values.put("status", ActionRequestStore.STATUS_IN_PROGRESS);
        values.put("claimLease", System.currentTimeMillis()
                - ActionRequestStoreImpl.STALE_CLAIM_MS - 1_000L);
        values.remove(ActionRequestStoreImpl.APPLIED_PROPERTY);
        resolver.commit();

        Job candidate = mock(Job.class);
        when(candidate.getId()).thenReturn("job-scan");
        when(candidate.getProperty(KEY_TRIGGER_REQUEST_ID)).thenReturn(REQUEST_ID);
        when(candidate.getProperty(KEY_TRIGGER_FINGERPRINT)).thenReturn(fingerprint);
        when(jobManager.getJob(eq(TOPIC), any())).thenThrow(new IllegalStateException("no index"));
        when(jobManager.findJobs(eq(JobManager.QueryType.ALL), eq(TOPIC), anyLong(), any()))
                .thenReturn(null);
        when(jobManager.findJobs(eq(JobManager.QueryType.HISTORY), eq(TOPIC), anyLong(), any()))
                .thenReturn(List.of(candidate));

        JobTriggerService.TriggerResult replay = service.trigger(command(REQUEST_ID));

        assertEquals("job-scan", replay.jobId());
        assertTrue(replay.replayed());
        verify(jobManager, times(1)).createJob(TOPIC);
        verify(jobManager).findJobs(eq(JobManager.QueryType.ALL), eq(TOPIC), anyLong(), any());
        verify(jobManager).findJobs(eq(JobManager.QueryType.HISTORY), eq(TOPIC), anyLong(), any());
    }

    @Test
    void cappedPrimaryScansFallBackToPerStateWindows() throws Exception {
        stubCreate("job-first");
        service.trigger(command(REQUEST_ID));
        Resource record = resolver.getResource(ActionRequestStore.BASE_PATH + "/" + REQUEST_ID);
        String fingerprint = record.getValueMap().get("fingerprint", String.class);
        ModifiableValueMap values = record.adaptTo(ModifiableValueMap.class);
        values.put("status", ActionRequestStore.STATUS_IN_PROGRESS);
        values.put("claimLease", System.currentTimeMillis()
                - ActionRequestStoreImpl.STALE_CLAIM_MS - 1_000L);
        values.remove(ActionRequestStoreImpl.APPLIED_PROPERTY);
        resolver.commit();

        Job unrelated = mock(Job.class);
        when(unrelated.getId()).thenReturn("other-job");
        List<Job> capped = java.util.Collections.nCopies(1000, unrelated);
        Job recovered = mock(Job.class);
        when(recovered.getId()).thenReturn("job-state");
        when(recovered.getProperty(KEY_TRIGGER_REQUEST_ID)).thenReturn(REQUEST_ID);
        when(recovered.getProperty(KEY_TRIGGER_FINGERPRINT)).thenReturn(fingerprint);
        when(jobManager.getJob(eq(TOPIC), any())).thenReturn(null);
        when(jobManager.findJobs(eq(JobManager.QueryType.ALL), eq(TOPIC), anyLong(), any()))
                .thenReturn(capped);
        when(jobManager.findJobs(eq(JobManager.QueryType.HISTORY), eq(TOPIC), anyLong(), any()))
                .thenReturn(capped);
        when(jobManager.findJobs(eq(JobManager.QueryType.ERROR), eq(TOPIC), anyLong(), any()))
                .thenReturn(List.of(recovered));

        JobTriggerService.TriggerResult replay = service.trigger(command(REQUEST_ID));

        assertEquals("job-state", replay.jobId());
        assertTrue(replay.replayed());
        verify(jobManager, times(1)).createJob(TOPIC);
        verify(jobManager).findJobs(eq(JobManager.QueryType.ERROR), eq(TOPIC), anyLong(), any());
    }

    @Test
    void cappedPrimaryScansWithCleanStateFallbackCanConcludeAbsence() throws Exception {
        stubCreate("job-first");
        service.trigger(command(REQUEST_ID));
        Resource record = resolver.getResource(ActionRequestStore.BASE_PATH + "/" + REQUEST_ID);
        ModifiableValueMap values = record.adaptTo(ModifiableValueMap.class);
        values.put("status", ActionRequestStore.STATUS_IN_PROGRESS);
        values.put("claimLease", System.currentTimeMillis()
                - ActionRequestStoreImpl.STALE_CLAIM_MS - 1_000L);
        values.remove(ActionRequestStoreImpl.APPLIED_PROPERTY);
        resolver.commit();
        stubCreate("job-second");
        Job unrelated = mock(Job.class);
        when(unrelated.getId()).thenReturn("other-job");
        List<Job> capped = java.util.Collections.nCopies(1000, unrelated);
        when(jobManager.getJob(eq(TOPIC), any())).thenReturn(null);
        when(jobManager.findJobs(any(JobManager.QueryType.class), eq(TOPIC), anyLong(), any()))
                .thenAnswer(invocation -> {
                    JobManager.QueryType type = invocation.getArgument(0);
                    return type == JobManager.QueryType.ALL
                            || type == JobManager.QueryType.HISTORY ? capped : List.of();
                });

        JobTriggerService.TriggerResult result = service.trigger(command(REQUEST_ID));

        assertEquals("job-second", result.jobId());
        assertFalse(result.replayed());
        verify(jobManager, times(2)).createJob(TOPIC);
        verify(jobManager).findJobs(eq(JobManager.QueryType.ERROR), eq(TOPIC), anyLong(), any());
    }

    @Test
    void aCompletionFailureDuringLineageRecoveryKeepsTheMarkerSoRetryRecovers() throws Exception {
        stubCreate("job-first");
        service.trigger(command(REQUEST_ID));
        Resource record = resolver.getResource(ActionRequestStore.BASE_PATH + "/" + REQUEST_ID);
        String fingerprint = record.getValueMap().get("fingerprint", String.class);
        ModifiableValueMap values = record.adaptTo(ModifiableValueMap.class);
        values.put("status", ActionRequestStore.STATUS_IN_PROGRESS);
        values.put("claimLease", System.currentTimeMillis()
                - ActionRequestStoreImpl.STALE_CLAIM_MS - 1_000L);
        values.remove(ActionRequestStoreImpl.APPLIED_PROPERTY);
        resolver.commit();
        Job recovered = mock(Job.class);
        when(recovered.getId()).thenReturn("job-recovered");
        when(recovered.getProperty(KEY_TRIGGER_REQUEST_ID)).thenReturn(REQUEST_ID);
        when(recovered.getProperty(KEY_TRIGGER_FINGERPRINT)).thenReturn(fingerprint);
        when(jobManager.getJob(eq(TOPIC), any())).thenReturn(recovered);
        store.completeFailure = new IllegalStateException("commit failed");

        ApiException failure = assertThrows(ApiException.class,
                () -> service.trigger(command(REQUEST_ID)));

        assertEquals(503, failure.status());
        Resource incomplete = resolver.getResource(ActionRequestStore.BASE_PATH + "/" + REQUEST_ID);
        assertEquals(ActionRequestStore.STATUS_INCOMPLETE,
                incomplete.getValueMap().get("status", String.class));
        assertEquals(Set.of("job-recovered"), Set.of(incomplete.getValueMap().get(
                ActionRequestStoreImpl.APPLIED_PROPERTY, String[].class)));

        store.completeFailure = null;
        JobTriggerService.TriggerResult replay = service.trigger(command(REQUEST_ID));

        assertEquals("job-recovered", replay.jobId());
        assertTrue(replay.replayed());
        verify(jobManager, times(1)).createJob(TOPIC);
    }

    @Test
    void aThrowingRecoveryScanFailsClosedWithoutCreating() throws Exception {
        stubCreate("job-first");
        service.trigger(command(REQUEST_ID));
        Resource record = resolver.getResource(ActionRequestStore.BASE_PATH + "/" + REQUEST_ID);
        ModifiableValueMap values = record.adaptTo(ModifiableValueMap.class);
        values.put("status", ActionRequestStore.STATUS_IN_PROGRESS);
        values.put("claimLease", System.currentTimeMillis()
                - ActionRequestStoreImpl.STALE_CLAIM_MS - 1_000L);
        values.remove(ActionRequestStoreImpl.APPLIED_PROPERTY);
        resolver.commit();
        when(jobManager.getJob(eq(TOPIC), any())).thenReturn(null);
        when(jobManager.findJobs(any(JobManager.QueryType.class), eq(TOPIC), anyLong(), any()))
                .thenThrow(new IllegalStateException("repository unavailable"));

        ApiException error = assertThrows(ApiException.class,
                () -> service.trigger(command(REQUEST_ID)));

        assertEquals(503, error.status());
        assertEquals("REQUEST_RECOVERY_INCOMPLETE", error.code());
        verify(jobManager, times(1)).createJob(TOPIC);
    }

    @Test
    void aCappedFallbackRecoveryScanFailsClosedWithoutCreating() throws Exception {
        stubCreate("job-first");
        service.trigger(command(REQUEST_ID));
        Resource record = resolver.getResource(ActionRequestStore.BASE_PATH + "/" + REQUEST_ID);
        ModifiableValueMap values = record.adaptTo(ModifiableValueMap.class);
        values.put("status", ActionRequestStore.STATUS_IN_PROGRESS);
        values.put("claimLease", System.currentTimeMillis()
                - ActionRequestStoreImpl.STALE_CLAIM_MS - 1_000L);
        values.remove(ActionRequestStoreImpl.APPLIED_PROPERTY);
        resolver.commit();
        Job unrelated = mock(Job.class);
        when(unrelated.getId()).thenReturn("other-job");
        List<Job> capped = java.util.Collections.nCopies(1000, unrelated);
        when(jobManager.getJob(eq(TOPIC), any())).thenReturn(null);
        when(jobManager.findJobs(any(JobManager.QueryType.class), eq(TOPIC), anyLong(), any()))
                .thenAnswer(invocation -> {
                    JobManager.QueryType type = invocation.getArgument(0);
                    return type == JobManager.QueryType.ALL
                            || type == JobManager.QueryType.HISTORY
                            || type == JobManager.QueryType.ERROR ? capped : List.of();
                });

        ApiException error = assertThrows(ApiException.class,
                () -> service.trigger(command(REQUEST_ID)));

        assertEquals(503, error.status());
        assertEquals("REQUEST_RECOVERY_INCOMPLETE", error.code());
        verify(jobManager, times(1)).createJob(TOPIC);
    }

    @Test
    void aClaimFailureFromTheRealStoreIsUnavailableAndNeverCreates() {
        store.claimFailure = new IllegalStateException("cluster offline");

        ApiException error = assertThrows(ApiException.class,
                () -> service.trigger(command(REQUEST_ID)));

        assertEquals(503, error.status());
        assertEquals("REQUEST_STORE_UNAVAILABLE", error.code());
        verify(jobManager, never()).createJob(any());
    }

    @Test
    void aMarkerFailureMarksTheOwnedRequestIncomplete() {
        stubCreate("job-marker-fail");
        store.markAppliedResult = false;

        ApiException error = assertThrows(ApiException.class,
                () -> service.trigger(command(REQUEST_ID)));

        assertEquals(503, error.status());
        assertEquals("REQUEST_STORE_UNAVAILABLE", error.code());
        assertTrue(error.getMessage().contains("use a new requestId"));
        assertEquals(ActionRequestStore.STATUS_INCOMPLETE,
                resolver.getResource(ActionRequestStore.BASE_PATH + "/" + REQUEST_ID)
                        .getValueMap().get("status", String.class));
        verify(jobManager, times(1)).createJob(TOPIC);
    }

    @Test
    void aMarkerFailurePreservesItsCauseWhenTheFailureUpdateAlsoThrows() {
        stubCreate("job-marker-fail");
        store.markAppliedResult = false;
        store.markIncompleteFailure = new IllegalStateException("update failed");

        ApiException error = assertThrows(ApiException.class,
                () -> service.trigger(command(REQUEST_ID)));

        assertEquals(503, error.status());
        assertEquals("REQUEST_STORE_UNAVAILABLE", error.code());
        assertEquals(1, error.getSuppressed().length);
        assertEquals("update failed", error.getSuppressed()[0].getMessage());
    }

    @Test
    void aCompletionExceptionIsPreservedAndMarksTheRequestIncomplete() {
        stubCreate("job-complete-fail");
        IllegalStateException failure = new IllegalStateException("commit failed");
        store.completeFailure = failure;

        ApiException error = assertThrows(ApiException.class,
                () -> service.trigger(command(REQUEST_ID)));

        assertEquals(503, error.status());
        assertEquals("REQUEST_STORE_UNAVAILABLE", error.code());
        assertEquals(1, error.getSuppressed().length);
        assertEquals(failure, error.getSuppressed()[0]);
        assertEquals(ActionRequestStore.STATUS_INCOMPLETE,
                resolver.getResource(ActionRequestStore.BASE_PATH + "/" + REQUEST_ID)
                        .getValueMap().get("status", String.class));
    }

    @Test
    void aCompletionReturningFalseMarksTheRequestIncompleteAndFailsClosed() {
        stubCreate("job-complete-false");
        store.completeResult = false;

        ApiException error = assertThrows(ApiException.class,
                () -> service.trigger(command(REQUEST_ID)));

        assertEquals(503, error.status());
        assertEquals("REQUEST_STORE_UNAVAILABLE", error.code());
        assertEquals(ActionRequestStore.STATUS_INCOMPLETE,
                resolver.getResource(ActionRequestStore.BASE_PATH + "/" + REQUEST_ID)
                        .getValueMap().get("status", String.class));
    }

    @Test
    void anAbandonFailureDoesNotMaskTheJobCreationFailure() {
        when(jobManager.createJob(TOPIC)).thenThrow(new IllegalStateException("suspended"));
        store.abandonFailure = new IllegalStateException("release failed");

        ApiException error = assertThrows(ApiException.class,
                () -> service.trigger(command(REQUEST_ID)));

        assertEquals(503, error.status());
        assertEquals("JOB_CREATE_FAILED", error.code());
    }

    private void stubCreate(String jobId) {
        JobBuilder builder = mock(JobBuilder.class);
        Job created = mock(Job.class);
        when(created.getId()).thenReturn(jobId);
        when(jobManager.createJob(TOPIC)).thenReturn(builder);
        when(builder.properties(anyMap())).thenReturn(builder);
        when(builder.add()).thenReturn(created);
    }

    private static JobTriggerService.TriggerCommand command(String requestId) {
        return new JobTriggerService.TriggerCommand(TOPIC, Map.of("path", "/content/x"),
                List.of(), null, "manual", requestId, "admin", new JobDtos.Capabilities(
                "operator", true, true, true, false, true, false, false, true, null));
    }

    private static void set(Object target, Class<?> owner, String field, Object value) throws Exception {
        Field declared = owner.getDeclaredField(field);
        declared.setAccessible(true);
        declared.set(target, value);
    }

    /** A real store whose write/claim calls can be failed deterministically. */
    private static final class TestStore extends ActionRequestStoreImpl {
        RuntimeException claimFailure;
        RuntimeException completeFailure;
        RuntimeException markIncompleteFailure;
        RuntimeException abandonFailure;
        Boolean markAppliedResult;
        Boolean completeResult;

        @Override
        public ClaimAttempt claimAndReadApplied(String requestId, String fingerprint, String action,
                                                String user, int jobCount) {
            if (claimFailure != null) {
                throw claimFailure;
            }
            return super.claimAndReadApplied(requestId, fingerprint, action, user, jobCount);
        }

        @Override
        public boolean markAppliedOwned(String requestId, String jobId, String owner) {
            if (markAppliedResult != null) {
                return markAppliedResult;
            }
            return super.markAppliedOwned(requestId, jobId, owner);
        }

        @Override
        public boolean completeWithMarker(String requestId, String owner, String jobId,
                                          JobDtos.ActionResponse response) {
            if (completeFailure != null) {
                throw completeFailure;
            }
            if (completeResult != null) {
                return completeResult;
            }
            return super.completeWithMarker(requestId, owner, jobId, response);
        }

        @Override
        public boolean markIncompleteOwned(String requestId, String owner) {
            if (markIncompleteFailure != null) {
                throw markIncompleteFailure;
            }
            return super.markIncompleteOwned(requestId, owner);
        }

        @Override
        public void abandonOwned(String requestId, String owner) {
            if (abandonFailure != null) {
                throw abandonFailure;
            }
            super.abandonOwned(requestId, owner);
        }
    }
}

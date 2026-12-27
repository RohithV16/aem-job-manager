package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.audit.AuditService;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.service.impl.ActionRequestStoreImpl;
import io.github.rohithv16.aem.jobmanager.service.impl.JobControlServiceImpl;
import io.wcm.testing.mock.aem.junit5.AemContext;
import io.wcm.testing.mock.aem.junit5.AemContextExtension;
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
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Exercises the executor's owner-checked completion, marker, failure-state and abandon paths
 * against the real JCR request store.
 */
@ExtendWith(AemContextExtension.class)
@SuppressWarnings("unchecked")
class JobControlServiceImplStoreTest {

    private static final String TOPIC = "com/acme/import";
    private static final String JOB_ID = "job-1";
    private static final String REQUEST_ID = "8f14e45f-ea2f-4c1b-9c1a-2b3c4d5e6f70";
    private static final String RECORD_PATH = ActionRequestStore.BASE_PATH + "/" + REQUEST_ID;

    private final AemContext context = new AemContext();
    private JobControlServiceImpl service;
    private JobManager jobManager;
    private AuditService audit;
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
        JobManagerSettings storeSettings = mock(JobManagerSettings.class);
        when(storeSettings.writeSubservice()).thenReturn("write");
        store = new TestStore();
        set(store, ActionRequestStoreImpl.class, "resolverFactory", factory);
        set(store, ActionRequestStoreImpl.class, "settings", storeSettings);

        jobManager = mock(JobManager.class);
        audit = mock(AuditService.class);
        TopicCatalog catalog = mock(TopicCatalog.class);
        QueueInspector queues = mock(QueueInspector.class);
        JobManagerSettings settings = mock(JobManagerSettings.class);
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
        when(queues.isSuspended(any())).thenReturn(false);
        when(audit.append(any())).thenReturn(true);

        service = new JobControlServiceImpl();
        set(service, JobControlServiceImpl.class, "jobManager", jobManager);
        set(service, JobControlServiceImpl.class, "settings", settings);
        set(service, JobControlServiceImpl.class, "catalog", catalog);
        set(service, JobControlServiceImpl.class, "audit", audit);
        set(service, JobControlServiceImpl.class, "requestStore", store);
        set(service, JobControlServiceImpl.class, "queueInspector", queues);
        set(service, JobControlServiceImpl.class, "lineage", mock(JobLineage.class));
    }

    @Test
    void stopWithTheRealStorePersistsAppliedMarkerAndCompletedResult() {
        Job active = job(JOB_ID, Job.JobState.ACTIVE);
        Job stopped = job(JOB_ID, Job.JobState.STOPPED);
        when(jobManager.getJobById(JOB_ID)).thenReturn(active, stopped);

        JobDtos.ActionResponse response = service.execute(
                request("STOP", REQUEST_ID), admin(), context());

        assertEquals("STOPPED", response.results().get(0).outcome());
        Resource record = resolver.getResource(RECORD_PATH);
        assertNotNull(record);
        assertEquals(ActionRequestStore.STATUS_COMPLETED,
                record.getValueMap().get("status", String.class));
        assertEquals(Set.of(JOB_ID), Set.of(record.getValueMap().get(
                ActionRequestStoreImpl.APPLIED_PROPERTY, String[].class)));
    }

    @Test
    void stopCompletionFailureMarksTheOwnedRequestIncompleteAndPreservesTheCause() {
        Job active = job(JOB_ID, Job.JobState.ACTIVE);
        Job stopped = job(JOB_ID, Job.JobState.STOPPED);
        when(jobManager.getJobById(JOB_ID)).thenReturn(active, stopped);
        IllegalStateException failure = new IllegalStateException("commit failed");
        store.completeFailure = failure;

        ApiException error = assertThrows(ApiException.class, () -> service.execute(
                request("STOP", REQUEST_ID), admin(), context()));

        assertEquals(503, error.status());
        assertEquals("REQUEST_STORE_UNAVAILABLE", error.code());
        assertSame(failure, error.getSuppressed()[0]);
        assertEquals(ActionRequestStore.STATUS_INCOMPLETE,
                resolver.getResource(RECORD_PATH).getValueMap().get("status", String.class));
    }

    @Test
    void stopCompletionReturningFalseMarksTheRequestIncomplete() {
        Job active = job(JOB_ID, Job.JobState.ACTIVE);
        Job stopped = job(JOB_ID, Job.JobState.STOPPED);
        when(jobManager.getJobById(JOB_ID)).thenReturn(active, stopped);
        store.completeResult = false;

        ApiException error = assertThrows(ApiException.class, () -> service.execute(
                request("STOP", REQUEST_ID), admin(), context()));

        assertEquals(503, error.status());
        assertEquals(ActionRequestStore.STATUS_INCOMPLETE,
                resolver.getResource(RECORD_PATH).getValueMap().get("status", String.class));
    }

    @Test
    void retryCompletionFailureUsesTheOwnerCheckedCommitAndMarksIncomplete() {
        Job retryJob = job(JOB_ID, Job.JobState.ERROR);
        when(jobManager.getJobById(JOB_ID)).thenReturn(retryJob);
        JobBuilder builder = mock(JobBuilder.class);
        Job created = mock(Job.class);
        when(created.getId()).thenReturn("job-2");
        when(jobManager.createJob(TOPIC)).thenReturn(builder);
        when(builder.properties(any())).thenReturn(builder);
        when(builder.add()).thenReturn(created);
        store.completeResult = false;

        ApiException error = assertThrows(ApiException.class, () -> service.execute(
                request("RETRY", REQUEST_ID), admin(), context()));

        assertEquals(503, error.status());
        assertEquals(ActionRequestStore.STATUS_INCOMPLETE,
                resolver.getResource(RECORD_PATH).getValueMap().get("status", String.class));
        assertEquals(1, store.markIncompleteCalls, "the applied failure is recorded only once");
    }

    @Test
    void stopMarkerFailureMarksTheRequestIncomplete() {
        Job active = job(JOB_ID, Job.JobState.ACTIVE);
        Job stopped = job(JOB_ID, Job.JobState.STOPPED);
        when(jobManager.getJobById(JOB_ID)).thenReturn(active, stopped);
        store.markAppliedResult = false;

        ApiException error = assertThrows(ApiException.class, () -> service.execute(
                request("STOP", REQUEST_ID), admin(), context()));

        assertEquals(503, error.status());
        assertEquals(ActionRequestStore.STATUS_INCOMPLETE,
                resolver.getResource(RECORD_PATH).getValueMap().get("status", String.class));
        assertEquals(1, store.markIncompleteCalls, "the applied failure is recorded only once");
    }

    @Test
    void anUnexpectedFailureBeforeMutationAbandonsTheOwnedClaim() {
        Job active = job(JOB_ID, Job.JobState.ACTIVE);
        when(jobManager.getJobById(JOB_ID)).thenReturn(active);
        when(audit.append(any())).thenThrow(new IllegalStateException("audit boom"));

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> service.execute(request("STOP", REQUEST_ID), admin(), context()));

        assertEquals("audit boom", error.getMessage());
        assertNull(resolver.getResource(RECORD_PATH));
    }

    @Test
    void anAbandonFailureDoesNotMaskTheOriginalFailure() {
        Job active = job(JOB_ID, Job.JobState.ACTIVE);
        when(jobManager.getJobById(JOB_ID)).thenReturn(active);
        when(audit.append(any())).thenThrow(new IllegalStateException("audit boom"));
        store.abandonFailure = new IllegalStateException("release failed");

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> service.execute(request("STOP", REQUEST_ID), admin(), context()));

        assertEquals("audit boom", error.getMessage());
        assertEquals(1, error.getSuppressed().length);
        assertEquals("release failed", error.getSuppressed()[0].getMessage());
        assertNotNull(resolver.getResource(RECORD_PATH));
    }

    private static JobDtos.ActionRequest request(String action, String requestId) {
        return new JobDtos.ActionRequest(action, List.of(JOB_ID), "incident", false, requestId);
    }

    private static JobControlService.AuditContext context() {
        return new JobControlService.AuditContext("admin", "admin", "127.0.0.1", "junit",
                "corr-1", REQUEST_ID, java.util.Map.of());
    }

    private static JobDtos.Capabilities admin() {
        return new JobDtos.Capabilities("admin", true, true, true, true, true, true, false,
                true, null);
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

    private static void set(Object target, Class<?> owner, String field, Object value) throws Exception {
        Field declared = owner.getDeclaredField(field);
        declared.setAccessible(true);
        declared.set(target, value);
    }

    /** A real store whose owner-checked writes can be failed deterministically. */
    private static final class TestStore extends ActionRequestStoreImpl {
        RuntimeException completeFailure;
        RuntimeException abandonFailure;
        Boolean markAppliedResult;
        Boolean completeResult;
        int markIncompleteCalls;

        @Override
        public boolean markIncompleteOwned(String requestId, String owner) {
            markIncompleteCalls++;
            return super.markIncompleteOwned(requestId, owner);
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
        public void abandonOwned(String requestId, String owner) {
            if (abandonFailure != null) {
                throw abandonFailure;
            }
            super.abandonOwned(requestId, owner);
        }
    }
}

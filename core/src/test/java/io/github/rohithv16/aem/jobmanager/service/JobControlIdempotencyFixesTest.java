package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.audit.AuditEvent;
import io.github.rohithv16.aem.jobmanager.audit.AuditService;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.service.impl.AjmProperties;
import io.github.rohithv16.aem.jobmanager.service.impl.JobControlServiceImpl;
import io.wcm.testing.mock.aem.junit5.AemContext;
import io.wcm.testing.mock.aem.junit5.AemContextExtension;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.apache.sling.event.jobs.Job;
import org.apache.sling.event.jobs.JobBuilder;
import org.apache.sling.event.jobs.JobManager;
import org.apache.sling.settings.SlingSettingsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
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
 * Cluster-safe requeue claims, retryable STOP_REQUESTED, local-only STOP warning, canonical
 * fingerprints and job-id validation (/05, /08/09/15/21).
 */
@ExtendWith(AemContextExtension.class)
@SuppressWarnings("unchecked")
class JobControlIdempotencyFixesTest {

    private static final String TOPIC = "com/acme/import";
    private static final String JOB_ID = "job-1";
    private static final String REQUEST_ID = "8f14e45f-ea2f-4c1b-9c1a-2b3c4d5e6f70";

    private final AemContext context = new AemContext();
    private JobControlServiceImpl service;
    private JobManager jobManager;
    private JobManagerSettings settings;
    private TopicCatalog catalog;
    private AuditService audit;
    private QueueInspector queues;
    private JobLineage lineage;
    private MemoryStore store;
    private final List<AuditEvent> events = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        context.create().resource("/var", "jcr:primaryType", "sling:Folder");
        context.create().resource("/var/aem-job-manager", "jcr:primaryType", "sling:Folder");
        context.create().resource(ActionRequestStore.BASE_PATH, "jcr:primaryType", "sling:Folder");

        jobManager = mock(JobManager.class);
        settings = mock(JobManagerSettings.class);
        catalog = mock(TopicCatalog.class);
        audit = mock(AuditService.class);
        queues = mock(QueueInspector.class);
        lineage = mock(JobLineage.class);
        store = new MemoryStore();

        when(settings.allowStop()).thenReturn(true);
        when(settings.allowRetry()).thenReturn(true);
        when(settings.allowRemove()).thenReturn(true);
        when(settings.allowRequeue()).thenReturn(true);
        when(settings.allowOotbOperations()).thenReturn(true);
        when(settings.requireReason()).thenReturn(false);
        when(settings.minReasonLength()).thenReturn(3);
        when(settings.writeSubservice()).thenReturn("write");
        when(catalog.isHidden(anyString())).thenReturn(false);
        when(catalog.isCustom(anyString())).thenReturn(true);
        when(queues.isSuspended(any())).thenReturn(false);
        when(audit.append(any())).thenAnswer(invocation -> {
            events.add(invocation.getArgument(0));
            return true;
        });
        ResourceResolverFactory factory = mock(ResourceResolverFactory.class);
        when(factory.getServiceResourceResolver(any())).thenReturn(context.resourceResolver());

        service = new JobControlServiceImpl();
        set("jobManager", jobManager);
        set("settings", settings);
        set("catalog", catalog);
        set("audit", audit);
        set("requestStore", store);
        set("queueInspector", queues);
        set("lineage", lineage);
        set("resolverFactory", factory);
    }

    @Test
    void stopRequestedIsPendingAndNotAnAppliedMarkerSoTheActionStaysRetryable() {
        Job active = job(JOB_ID, Job.JobState.ACTIVE);
        when(jobManager.getJobById(JOB_ID)).thenReturn(active);

        JobDtos.ActionResponse response = service.execute(
                request("STOP", List.of(JOB_ID), REQUEST_ID), admin(), context());

        assertEquals("STOP_REQUESTED", response.results().get(0).outcome());
        assertFalse(response.success(), "an unacknowledged stop is not proven applied");
        assertTrue(response.results().get(0).pending());
        assertTrue(response.message().contains("still pending"), response.message());
        assertTrue(store.applied.isEmpty(), "STOP_REQUESTED must not write an applied marker");
        assertTrue(events.stream().anyMatch(event -> "STOP_REQUESTED".equals(event.outcome())));
    }

    @Test
    void stopOnAJobPinnedToAnotherInstanceAuditsALocalOnlyWarningWithoutFakingStopped()
            throws Exception {
        SlingSettingsService sling = mock(SlingSettingsService.class);
        when(sling.getSlingId()).thenReturn("pod-a");
        set("slingSettings", sling);
        Job remote = job(JOB_ID, Job.JobState.ACTIVE);
        when(remote.getTargetInstance()).thenReturn("pod-b");
        when(jobManager.getJobById(JOB_ID)).thenReturn(remote);

        JobDtos.ActionResponse response = service.execute(
                request("STOP", List.of(JOB_ID), REQUEST_ID), admin(), context());

        assertEquals("STOP_REQUESTED", response.results().get(0).outcome());
        assertTrue(response.message().contains("pod-b"), response.message());
        assertTrue(response.message().contains("cooperative"), response.message());
        assertTrue(store.applied.isEmpty());
        verify(jobManager, never()).stopJobById(anyString());
        assertTrue(events.stream().anyMatch(event ->
                "LOCAL_ONLY".equals(event.metadata().get("stopScope"))
                        && "pod-b".equals(event.metadata().get("targetInstance"))));
    }

    @Test
    void invalidJobIdsAreRefusedBeforeReachingTheJobManager() {
        for (String bad : List.of("job' or '1'='1", "a[b]", "a|b", "a\nb")) {
            assertEquals("INVALID_JOB_ID", assertThrows(ApiException.class,
                    () -> service.plan(request("STOP", List.of(bad), null), admin())).code(), bad);
            assertEquals("INVALID_JOB_ID", assertThrows(ApiException.class,
                    () -> service.execute(request("STOP", List.of(bad), null), admin(), context()))
                    .code(), bad);
        }
        verify(jobManager, never()).getJobById(anyString());
    }

    @Test
    void fingerprintsAreInjectiveAcrossDelimiterAmbiguousReasonsAndActors() throws Exception {
        Method fingerprint = JobControlServiceImpl.class.getDeclaredMethod("fingerprint",
                io.github.rohithv16.aem.jobmanager.api.support.JobActionPolicy.Action.class,
                List.class, String.class, String.class, JobDtos.Capabilities.class);
        fingerprint.setAccessible(true);
        String a = (String) fingerprint.invoke(null,
                io.github.rohithv16.aem.jobmanager.api.support.JobActionPolicy.Action.STOP,
                List.of(JOB_ID), "a|b", "admin", admin());
        String b = (String) fingerprint.invoke(null,
                io.github.rohithv16.aem.jobmanager.api.support.JobActionPolicy.Action.STOP,
                List.of(JOB_ID), "a", "b|admin", admin());
        assertNotEquals(a, b, "escaped canonical JSON must not let delimiters shift fields");
    }

    @Test
    void retryCreatesANewJobWithoutCallingDestructiveRetryJobById() {
        Job failed = job(JOB_ID, Job.JobState.ERROR);
        Job retried = job("job-2", Job.JobState.QUEUED);
        when(jobManager.getJobById(JOB_ID)).thenReturn(failed);
        JobBuilder builder = mock(JobBuilder.class);
        when(jobManager.createJob(TOPIC)).thenReturn(builder);
        when(builder.properties(any())).thenReturn(builder);
        when(builder.add()).thenReturn(retried);

        JobDtos.ActionOutcome outcome = service.execute(
                request("RETRY", List.of(JOB_ID), null), admin(), context()).results().get(0);

        assertEquals("RETRIED", outcome.outcome());
        assertEquals("job-2", outcome.newJobId());
        verify(jobManager, never()).retryJobById(anyString());
    }

    @Test
    void requeueUsesADistributedClaimAndStripsEveryConsoleInternalStamp() {
        Job failed = job(JOB_ID, Job.JobState.ERROR);
        Set<String> names = new LinkedHashSet<>(List.of("payload",
                AjmProperties.KEY_TRIGGER_REQUEST_ID, AjmProperties.KEY_REDRIVE_REQUEST_ID,
                AjmProperties.KEY_REQUEUE_CLAIM, JobLineage.ROOT_JOB_ID));
        when(failed.getPropertyNames()).thenReturn(names);
        when(failed.getProperty("payload")).thenReturn("value");
        when(failed.getProperty(AjmProperties.KEY_TRIGGER_REQUEST_ID)).thenReturn("old-trigger");
        when(failed.getProperty(AjmProperties.KEY_REDRIVE_REQUEST_ID)).thenReturn("old-redrive");
        when(failed.getProperty(AjmProperties.KEY_REQUEUE_CLAIM)).thenReturn("old-claim");
        when(failed.getProperty(JobLineage.ROOT_JOB_ID)).thenReturn("root-9");
        when(jobManager.getJobById(JOB_ID)).thenReturn(failed);
        JobBuilder builder = mock(JobBuilder.class);
        when(jobManager.createJob(TOPIC)).thenReturn(builder);
        when(builder.properties(any())).thenReturn(builder);
        Job clone = job("clone-1", Job.JobState.QUEUED);
        when(builder.add()).thenReturn(clone);

        JobDtos.ActionOutcome outcome = service.execute(
                request("REQUEUE", List.of(JOB_ID), null), admin(), context()).results().get(0);

        assertEquals("REQUEUED", outcome.outcome());
        ArgumentCaptor<Map<String, Object>> properties = ArgumentCaptor.forClass(Map.class);
        verify(builder).properties(properties.capture());
        assertEquals("value", properties.getValue().get("payload"));
        assertEquals(AjmProperties.requeueClaimKey(JOB_ID),
                properties.getValue().get(AjmProperties.KEY_REQUEUE_CLAIM));
        assertFalse(properties.getValue().containsKey(AjmProperties.KEY_TRIGGER_REQUEST_ID));
        assertFalse(properties.getValue().containsKey(AjmProperties.KEY_REDRIVE_REQUEST_ID));
        assertNull(context.resourceResolver().getResource(ActionRequestStore.BASE_PATH + "/"
                + AjmProperties.requeueClaimKey(JOB_ID)),
                "the cluster claim is released once the clone is created");
    }

    @Test
    void aSecondRequeueBlockedByTheLiveDistributedClaimDoesNotCreateASecondClone() throws Exception {
        Job failed = job(JOB_ID, Job.JobState.ERROR);
        when(jobManager.getJobById(JOB_ID)).thenReturn(failed);
        JobBuilder builder = mock(JobBuilder.class);
        when(jobManager.createJob(TOPIC)).thenReturn(builder);
        when(builder.properties(any())).thenReturn(builder);
        Job clone = job("clone-1", Job.JobState.QUEUED);
        when(builder.add()).thenReturn(clone);

        // Simulate a peer pod holding the claim (release commit refuses to delete the node).
        ResourceResolver held = org.mockito.Mockito.spy(context.resourceResolver());
        doThrow(new org.apache.sling.api.resource.PersistenceException("held by peer"))
                .when(held).delete(any());
        ResourceResolverFactory factory = mock(ResourceResolverFactory.class);
        when(factory.getServiceResourceResolver(any())).thenReturn(held);
        set("resolverFactory", factory);

        assertEquals("REQUEUED", service.execute(
                request("REQUEUE", List.of(JOB_ID), null), admin(), context())
                .results().get(0).outcome());
        assertEquals("CONFLICT", service.execute(
                request("REQUEUE", List.of(JOB_ID), null), admin(), context())
                .results().get(0).outcome());
        verify(jobManager, times(1)).createJob(TOPIC);
    }

    // fixtures -------------------------------------------------------------------------------

    private JobDtos.ActionRequest request(String action, List<String> ids, String requestId) {
        return new JobDtos.ActionRequest(action, ids, "a reason", false, requestId);
    }

    private static JobControlService.AuditContext context() {
        return new JobControlService.AuditContext("admin", "admin", "127.0.0.1", "junit",
                "corr-1", REQUEST_ID, Map.of());
    }

    private static JobDtos.Capabilities admin() {
        return new JobDtos.Capabilities("admin", true, true, true, true, true, true, false, true, null);
    }

    private static Job job(String id, Job.JobState state) {
        Job job = mock(Job.class);
        when(job.getId()).thenReturn(id);
        when(job.getTopic()).thenReturn(TOPIC);
        when(job.getQueueName()).thenReturn("queue");
        when(job.getJobState()).thenReturn(state);
        when(job.getRetryCount()).thenReturn(0);
        when(job.getNumberOfRetries()).thenReturn(3);
        when(job.getPropertyNames()).thenReturn(Set.of());
        return job;
    }

    private void set(String field, Object value) throws Exception {
        Field declared = JobControlServiceImpl.class.getDeclaredField(field);
        declared.setAccessible(true);
        declared.set(service, value);
    }

    private static final class MemoryStore implements ActionRequestStore {
        private final Set<String> applied = new LinkedHashSet<>();

        @Override
        public Entry find(String requestId) {
            return null;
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
        }

        @Override
        public int purgeOlderThan(long maxAgeMillis) {
            return 0;
        }
    }
}

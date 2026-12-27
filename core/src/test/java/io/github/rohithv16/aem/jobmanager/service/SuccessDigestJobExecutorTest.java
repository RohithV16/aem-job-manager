package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.api.support.ChatOpsRelay;
import io.github.rohithv16.aem.jobmanager.audit.AuditRetentionJobExecutor;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.wcm.testing.mock.aem.junit5.AemContext;
import io.wcm.testing.mock.aem.junit5.AemContextExtension;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.apache.sling.event.jobs.Job;
import org.apache.sling.event.jobs.JobManager;
import org.apache.sling.event.jobs.consumer.JobExecutionResult;
import org.apache.sling.event.jobs.consumer.JobExecutionContext;
import org.apache.sling.api.resource.PersistenceException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.AdditionalAnswers;
import org.mockito.ArgumentCaptor;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The JobExecutor runs one digest pass when Sling dispatches the scheduled job: one grouped
 * notification per pass, cursor persistence, and retry behaviour when the relay refuses a batch.
 */
@ExtendWith(AemContextExtension.class)
class SuccessDigestJobExecutorTest {

    private final AemContext context = new AemContext();

    @Test
    void aDigestRunSendsOneGroupedBatchAndDoesNotRepeatTheSameJobs() throws Exception {
        SuccessDigestJobExecutor executor = new SuccessDigestJobExecutor();
        JobManagerSettings settings = settings();
        when(settings.environmentAuthorDomain()).thenReturn("https://console.example/dashboard.html");
        JobManager jobManager = mock(JobManager.class);
        stubSucceeded(jobManager, job("job-1"));
        ChatOpsRelay relay = mock(ChatOpsRelay.class);
        when(relay.afterSuccessDigest(any(), any()))
                .thenReturn(new ChatOpsRelay.Delivery(ChatOpsRelay.Outcome.QUEUED, "queued", 29));
        inject(executor, "jobManager", jobManager);
        inject(executor, "settings", settings);
        inject(executor, "relay", relay);

        assertTrue(executor.process(mock(Job.class), jobContext()).succeeded());
        ArgumentCaptor<List<ChatOpsRelay.Item>> items = ArgumentCaptor.captor();
        verify(relay, times(1)).afterSuccessDigest(items.capture(),
                eq("https://console.example/dashboard.html"));
        assertEquals(1, items.getValue().size());
        assertEquals("job-1", items.getValue().get(0).jobId());
        assertEquals("SUCCEEDED", items.getValue().get(0).outcome());

        assertTrue(executor.process(mock(Job.class), jobContext()).succeeded());
        verify(relay, times(1)).afterSuccessDigest(any(), any());
    }

    @Test
    void hiddenAndOutOfScopeSucceededJobsAreNotIncluded() throws Exception {
        SuccessDigestJobExecutor executor = new SuccessDigestJobExecutor();
        JobManagerSettings settings = settings();
        when(settings.hiddenTopics()).thenReturn(java.util.Set.of("com/acme/hidden"));
        when(settings.topicMappings()).thenReturn(new String[] {"com/mapped/job|Mapped"});
        JobManager jobManager = mock(JobManager.class);
        stubSucceeded(jobManager,
                job("job-in", "com/acme/import"),
                job("job-hidden", "com/acme/hidden"),
                job("job-other", "com/other/import"),
                job("job-mapped", "com/mapped/job"));
        ChatOpsRelay relay = mock(ChatOpsRelay.class);
        when(relay.afterSuccessDigest(any(), any()))
                .thenReturn(new ChatOpsRelay.Delivery(ChatOpsRelay.Outcome.QUEUED, "queued", 29));
        inject(executor, "jobManager", jobManager);
        inject(executor, "settings", settings);
        inject(executor, "relay", relay);

        executor.process(mock(Job.class), jobContext());

        ArgumentCaptor<List<ChatOpsRelay.Item>> items = ArgumentCaptor.captor();
        verify(relay).afterSuccessDigest(items.capture(), any());
        assertEquals(List.of("job-in", "job-mapped"),
                items.getValue().stream().map(ChatOpsRelay.Item::jobId).sorted().toList());
    }

    @Test
    void blankCronOrDisabledSwitchRunsNothing() throws Exception {
        SuccessDigestJobExecutor executor = new SuccessDigestJobExecutor();
        JobManagerSettings settings = settings();
        when(settings.relaySuccessCron()).thenReturn("");
        ChatOpsRelay relay = mock(ChatOpsRelay.class);
        inject(executor, "settings", settings);
        inject(executor, "relay", relay);
        assertTrue(executor.process(mock(Job.class), jobContext()).succeeded());
        verify(relay, never()).afterSuccessDigest(any(), any());

        when(settings.relaySuccessCron()).thenReturn("0 0 8 * * ?");
        when(settings.relayNotifySuccesses()).thenReturn(false);
        assertTrue(executor.process(mock(Job.class), jobContext()).succeeded());
        verify(relay, never()).afterSuccessDigest(any(), any());
    }

    @Test
    void theCursorIsPersistedUnderVarAndReadByTheNextRun() throws Exception {
        ResourceResolverFactory factory = cursorFactory();
        JobManagerSettings settings = settings();
        JobManager jobManager = mock(JobManager.class);
        Job succeeded = job("job-1");
        stubSucceeded(jobManager, succeeded);
        ChatOpsRelay relay = mock(ChatOpsRelay.class);
        when(relay.afterSuccessDigest(any(), any()))
                .thenReturn(new ChatOpsRelay.Delivery(ChatOpsRelay.Outcome.QUEUED, "queued", 29));

        SuccessDigestJobExecutor first = new SuccessDigestJobExecutor();
        inject(first, "jobManager", jobManager);
        inject(first, "settings", settings);
        inject(first, "relay", relay);
        inject(first, "resolverFactory", factory);
        first.process(mock(Job.class), jobContext());

        verify(relay, times(1)).afterSuccessDigest(any(), any());
        org.apache.sling.api.resource.Resource cursorNode =
                context.resourceResolver().getResource("/var/aem-job-manager/notify/success-cursor");
        assertNotNull(cursorNode, "the cursor node is created under /var/aem-job-manager/notify");
        Long stored = cursorNode.getValueMap().get("lastRun", Long.class);
        assertNotNull(stored);
        assertTrue(stored > succeeded.getFinishedDate().getTimeInMillis());

        SuccessDigestJobExecutor second = new SuccessDigestJobExecutor();
        ChatOpsRelay relay2 = mock(ChatOpsRelay.class);
        inject(second, "jobManager", jobManager);
        inject(second, "settings", settings);
        inject(second, "relay", relay2);
        inject(second, "resolverFactory", factory);
        second.process(mock(Job.class), jobContext());
        verify(relay2, never()).afterSuccessDigest(any(), any());
    }

    @Test
    void aFailedQueueKeepsTheCursorSoTheBatchIsRetried() throws Exception {
        SuccessDigestJobExecutor executor = new SuccessDigestJobExecutor();
        JobManagerSettings settings = settings();
        JobManager jobManager = mock(JobManager.class);
        stubSucceeded(jobManager, job("job-1"));
        ChatOpsRelay relay = mock(ChatOpsRelay.class);
        when(relay.afterSuccessDigest(any(), any()))
                .thenReturn(new ChatOpsRelay.Delivery(ChatOpsRelay.Outcome.CAP_REACHED, "cap", 0));
        inject(executor, "jobManager", jobManager);
        inject(executor, "settings", settings);
        inject(executor, "relay", relay);

        executor.process(mock(Job.class), jobContext());
        executor.process(mock(Job.class), jobContext());

        verify(relay, times(2)).afterSuccessDigest(any(), any());
    }

    @Test
    void aFailureInTheJobHistoryReturnsFailed() throws Exception {
        SuccessDigestJobExecutor executor = new SuccessDigestJobExecutor();
        JobManagerSettings settings = settings();
        JobManager jobManager = mock(JobManager.class);
        when(jobManager.findJobs(eq(JobManager.QueryType.SUCCEEDED), eq((String) null), anyLong(),
                any())).thenThrow(new IllegalStateException("job history unavailable"));
        ChatOpsRelay relay = mock(ChatOpsRelay.class);
        inject(executor, "jobManager", jobManager);
        inject(executor, "settings", settings);
        inject(executor, "relay", relay);

        assertTrue(executor.process(mock(Job.class), jobContext()).failed());
    }

    @Test
    void moreThanOneHundredJobsAreScannedWithoutDroppingBeyondTheOldLimit() throws Exception {
        ResourceResolverFactory factory = cursorFactory();
        JobManagerSettings settings = settings();
        List<Job> jobs = new ArrayList<>();
        long base = System.currentTimeMillis() - 5000L;
        for (int index = 0; index < 150; index++) {
            Job job = mock(Job.class);
            when(job.getId()).thenReturn("job-" + index);
            when(job.getTopic()).thenReturn("com/acme/import");
            when(job.getResultMessage()).thenReturn("done");
            Calendar finished = Calendar.getInstance();
            finished.setTimeInMillis(base + index);
            when(job.getFinishedDate()).thenReturn(finished);
            jobs.add(job);
        }
        JobManager jobManager = mock(JobManager.class);
        when(jobManager.findJobs(eq(JobManager.QueryType.SUCCEEDED), eq((String) null), anyLong(), any()))
                .thenAnswer(invocation -> {
                    long limit = invocation.getArgument(2);
                    return new ArrayList<>(jobs.subList(0, (int) Math.min(limit, jobs.size())));
                });
        ChatOpsRelay relay = mock(ChatOpsRelay.class);
        when(relay.afterSuccessDigest(any(), any()))
                .thenReturn(new ChatOpsRelay.Delivery(ChatOpsRelay.Outcome.QUEUED, "queued", 29));
        SuccessDigestJobExecutor executor = new SuccessDigestJobExecutor();
        inject(executor, "jobManager", jobManager);
        inject(executor, "settings", settings);
        inject(executor, "relay", relay);
        inject(executor, "resolverFactory", factory);

        executor.process(mock(Job.class), jobContext());

        ArgumentCaptor<List<ChatOpsRelay.Item>> items = ArgumentCaptor.captor();
        verify(relay, times(1)).afterSuccessDigest(items.capture(), any());
        assertEquals(150, items.getValue().size());
    }

    @Test
    void theDigestsOwnAndRetentionScheduledJobsAreNotReportedAsSuccesses() throws Exception {
        SuccessDigestJobExecutor executor = new SuccessDigestJobExecutor();
        JobManagerSettings settings = settings();
        JobManager jobManager = mock(JobManager.class);
        stubSucceeded(jobManager, job("job-1"),
                job("digest-1", SuccessDigestJobExecutor.JOB_TOPIC),
                job("retention-1", AuditRetentionJobExecutor.JOB_TOPIC));
        ChatOpsRelay relay = mock(ChatOpsRelay.class);
        when(relay.afterSuccessDigest(any(), any()))
                .thenReturn(new ChatOpsRelay.Delivery(ChatOpsRelay.Outcome.QUEUED, "queued", 29));
        inject(executor, "jobManager", jobManager);
        inject(executor, "settings", settings);
        inject(executor, "relay", relay);

        executor.process(mock(Job.class), jobContext());

        ArgumentCaptor<List<ChatOpsRelay.Item>> items = ArgumentCaptor.captor();
        verify(relay, times(1)).afterSuccessDigest(items.capture(), any());
        assertEquals(1, items.getValue().size());
        assertEquals("job-1", items.getValue().get(0).jobId());
    }

    @Test
    void exactlyTheCeilingReportsEveryJobAndDoesNotRepeat() throws Exception {
        ResourceResolverFactory factory = cursorFactory();
        JobManagerSettings settings = settings();
        List<Job> jobs = stubJobs(5000);
        JobManager jobManager = mock(JobManager.class);
        stubLimited(jobManager, jobs);
        ChatOpsRelay relay = mock(ChatOpsRelay.class);
        when(relay.afterSuccessDigest(any(), any()))
                .thenReturn(new ChatOpsRelay.Delivery(ChatOpsRelay.Outcome.QUEUED, "queued", 29));
        SuccessDigestJobExecutor first = new SuccessDigestJobExecutor();
        inject(first, "jobManager", jobManager);
        inject(first, "settings", settings);
        inject(first, "relay", relay);
        inject(first, "resolverFactory", factory);

        first.process(mock(Job.class), jobContext());

        ArgumentCaptor<List<ChatOpsRelay.Item>> items = ArgumentCaptor.captor();
        verify(relay, times(1)).afterSuccessDigest(items.capture(), any());
        assertEquals(5000, items.getValue().size(),
                "exactly 5,000 jobs must not be treated as a truncated scan");

        SuccessDigestJobExecutor second = new SuccessDigestJobExecutor();
        ChatOpsRelay relay2 = mock(ChatOpsRelay.class);
        inject(second, "jobManager", jobManager);
        inject(second, "settings", settings);
        inject(second, "relay", relay2);
        inject(second, "resolverFactory", factory);
        second.process(mock(Job.class), jobContext());
        verify(relay2, never()).afterSuccessDigest(any(), any());
    }

    @Test
    void aboveTheCeilingKeepsTheNewestBatchAndAdvancesTheCursor() throws Exception {
        ResourceResolverFactory factory = cursorFactory();
        JobManagerSettings settings = settings();
        List<Job> jobs = stubJobs(5001);
        JobManager jobManager = mock(JobManager.class);
        stubLimited(jobManager, jobs);
        ChatOpsRelay relay = mock(ChatOpsRelay.class);
        when(relay.afterSuccessDigest(any(), any()))
                .thenReturn(new ChatOpsRelay.Delivery(ChatOpsRelay.Outcome.QUEUED, "queued", 29));
        SuccessDigestJobExecutor first = new SuccessDigestJobExecutor();
        inject(first, "jobManager", jobManager);
        inject(first, "settings", settings);
        inject(first, "relay", relay);
        inject(first, "resolverFactory", factory);

        first.process(mock(Job.class), jobContext());

        ArgumentCaptor<List<ChatOpsRelay.Item>> items = ArgumentCaptor.captor();
        verify(relay, times(1)).afterSuccessDigest(items.capture(), any());
        assertEquals(5000, items.getValue().size(), "the digest is capped at 5,000 jobs per run");
        assertEquals("job-1", items.getValue().get(0).jobId(),
                "the oldest job beyond the ceiling is the one omitted");
        assertEquals("job-5000", items.getValue().get(4999).jobId());

        SuccessDigestJobExecutor second = new SuccessDigestJobExecutor();
        ChatOpsRelay relay2 = mock(ChatOpsRelay.class);
        inject(second, "jobManager", jobManager);
        inject(second, "settings", settings);
        inject(second, "relay", relay2);
        inject(second, "resolverFactory", factory);
        second.process(mock(Job.class), jobContext());
        verify(relay2, never()).afterSuccessDigest(any(), any());
    }

    @Test
    void nullSettingsOrBlankResultStillRunsSafely() throws Exception {
        SuccessDigestJobExecutor noSettings = new SuccessDigestJobExecutor();
        noSettings.process(mock(Job.class), jobContext());

        SuccessDigestJobExecutor executor = new SuccessDigestJobExecutor();
        JobManagerSettings settings = settings();
        JobManager jobManager = mock(JobManager.class);
        List<Job> jobs = new ArrayList<>();
        jobs.add(null);
        Job noId = mock(Job.class);
        when(noId.getId()).thenReturn(null);
        jobs.add(noId);
        Job digestJob = job("digest-1", SuccessDigestJobExecutor.JOB_TOPIC);
        jobs.add(digestJob);
        Job blankResult = mock(Job.class);
        when(blankResult.getId()).thenReturn("job-blank");
        when(blankResult.getTopic()).thenReturn("com/acme/import");
        when(blankResult.getResultMessage()).thenReturn("   ");
        Calendar finished = Calendar.getInstance();
        finished.setTimeInMillis(System.currentTimeMillis() - 500L);
        when(blankResult.getFinishedDate()).thenReturn(finished);
        jobs.add(blankResult);
        when(jobManager.findJobs(eq(JobManager.QueryType.SUCCEEDED), eq((String) null), anyLong(), any()))
                .thenReturn(jobs);
        ChatOpsRelay relay = mock(ChatOpsRelay.class);
        when(relay.afterSuccessDigest(any(), any()))
                .thenReturn(new ChatOpsRelay.Delivery(ChatOpsRelay.Outcome.QUEUED, "queued", 29));
        inject(executor, "jobManager", jobManager);
        inject(executor, "settings", settings);
        inject(executor, "relay", relay);

        assertTrue(executor.process(mock(Job.class), jobContext()).succeeded());
        ArgumentCaptor<List<ChatOpsRelay.Item>> items = ArgumentCaptor.captor();
        verify(relay, times(1)).afterSuccessDigest(items.capture(), any());
        assertEquals(1, items.getValue().size());
        assertTrue(items.getValue().get(0).message().startsWith("finished "),
                items.getValue().get(0).message());
    }

    @Test
    void digestMessageHandlesMissingFinishedDate() throws Exception {
        java.lang.reflect.Method method = SuccessDigestJobExecutor.class.getDeclaredMethod(
                "digestMessage", Job.class);
        method.setAccessible(true);
        Job job = mock(Job.class);
        when(job.getFinishedDate()).thenReturn(null);
        when(job.getResultMessage()).thenReturn("done");

        assertEquals("done", method.invoke(null, job));

        when(job.getResultMessage()).thenReturn(null);
        assertEquals("", method.invoke(null, job));
    }

    @Test
    void cursorNodeWithoutLastRunFallsBackToTheInitialWindow() throws Exception {
        ResourceResolverFactory factory = cursorFactory();
        context.create().resource("/var/aem-job-manager/notify/success-cursor",
                "jcr:primaryType", "nt:unstructured");
        JobManagerSettings settings = settings();
        JobManager jobManager = mock(JobManager.class);
        when(jobManager.findJobs(eq(JobManager.QueryType.SUCCEEDED), eq((String) null), anyLong(), any()))
                .thenReturn(List.of());
        ChatOpsRelay relay = mock(ChatOpsRelay.class);
        SuccessDigestJobExecutor executor = new SuccessDigestJobExecutor();
        inject(executor, "jobManager", jobManager);
        inject(executor, "settings", settings);
        inject(executor, "relay", relay);
        inject(executor, "resolverFactory", factory);

        assertTrue(executor.process(mock(Job.class), jobContext()).succeeded());
        verify(relay, never()).afterSuccessDigest(any(), any());
    }

    @Test
    void cursorReadAndPersistExceptionsAreContained() throws Exception {
        context.create().resource("/var", "jcr:primaryType", "sling:Folder");
        context.create().resource("/var/aem-job-manager", "jcr:primaryType", "sling:Folder");
        ResourceResolver delegate = context.resourceResolver();
        ResourceResolver wrapper = mock(ResourceResolver.class, AdditionalAnswers.delegatesTo(delegate));
        doNothing().when(wrapper).close();
        when(wrapper.getResource(any(String.class)))
                .thenThrow(new IllegalStateException("read failed"));
        ResourceResolverFactory factory = mock(ResourceResolverFactory.class);
        when(factory.getServiceResourceResolver(any())).thenReturn(wrapper);
        JobManagerSettings settings = settings();
        JobManager jobManager = mock(JobManager.class);
        when(jobManager.findJobs(eq(JobManager.QueryType.SUCCEEDED), eq((String) null), anyLong(), any()))
                .thenReturn(List.of());
        SuccessDigestJobExecutor executor = new SuccessDigestJobExecutor();
        inject(executor, "jobManager", jobManager);
        inject(executor, "settings", settings);
        inject(executor, "relay", mock(ChatOpsRelay.class));
        inject(executor, "resolverFactory", factory);

        assertTrue(executor.process(mock(Job.class), jobContext()).succeeded());
        verify(wrapper).revert();
    }

    @Test
    void cursorCommitFailureIsCaughtAndReverted() throws Exception {
        ResourceResolverFactory factory = cursorFactory();
        ResourceResolver wrapper = factory.getServiceResourceResolver(null);
        doThrow(new PersistenceException("disk full"))
                .when(wrapper).commit();
        JobManagerSettings settings = settings();
        JobManager jobManager = mock(JobManager.class);
        stubSucceeded(jobManager, job("job-1"));
        ChatOpsRelay relay = mock(ChatOpsRelay.class);
        when(relay.afterSuccessDigest(any(), any()))
                .thenReturn(new ChatOpsRelay.Delivery(ChatOpsRelay.Outcome.QUEUED, "queued", 29));
        SuccessDigestJobExecutor executor = new SuccessDigestJobExecutor();
        inject(executor, "jobManager", jobManager);
        inject(executor, "settings", settings);
        inject(executor, "relay", relay);
        inject(executor, "resolverFactory", factory);

        assertTrue(executor.process(mock(Job.class), jobContext()).succeeded());
        verify(wrapper).revert();
    }

    @Test
    void cursorPathCreationConflictIsCaught() throws Exception {
        context.create().resource("/var", "jcr:primaryType", "sling:Folder");
        context.create().resource("/var/aem-job-manager", "jcr:primaryType", "sling:Folder");
        ResourceResolver delegate = context.resourceResolver();
        ResourceResolver wrapper = mock(ResourceResolver.class, AdditionalAnswers.delegatesTo(delegate));
        doNothing().when(wrapper).close();
        doThrow(new PersistenceException("conflict"))
                .when(wrapper).create(any(), anyString(), any());
        ResourceResolverFactory factory = mock(ResourceResolverFactory.class);
        when(factory.getServiceResourceResolver(any())).thenReturn(wrapper);
        JobManagerSettings settings = settings();
        JobManager jobManager = mock(JobManager.class);
        when(jobManager.findJobs(eq(JobManager.QueryType.SUCCEEDED), eq((String) null), anyLong(), any()))
                .thenReturn(List.of());
        SuccessDigestJobExecutor executor = new SuccessDigestJobExecutor();
        inject(executor, "jobManager", jobManager);
        inject(executor, "settings", settings);
        inject(executor, "relay", mock(ChatOpsRelay.class));
        inject(executor, "resolverFactory", factory);

        assertTrue(executor.process(mock(Job.class), jobContext()).succeeded());
        verify(wrapper).revert();
    }

    @Test
    void cursorPathCreationConflictReusesAConcurrentlyCreatedNode() throws Exception {
        context.create().resource("/var", "jcr:primaryType", "sling:Folder");
        context.create().resource("/var/aem-job-manager", "jcr:primaryType", "sling:Folder");
        context.create().resource(
                "/var/aem-job-manager/notify", "jcr:primaryType", "sling:Folder");
        org.apache.sling.api.resource.Resource existing = context.create().resource(
                "/var/aem-job-manager/notify/success-cursor",
                "jcr:primaryType", "nt:unstructured");
        ResourceResolver delegate = context.resourceResolver();
        ResourceResolver wrapper = mock(ResourceResolver.class, AdditionalAnswers.delegatesTo(delegate));
        doNothing().when(wrapper).close();
        when(wrapper.getResource("/var/aem-job-manager/notify/success-cursor"))
                .thenReturn(null, null, existing);
        doThrow(new PersistenceException("conflict"))
                .when(wrapper).create(any(), anyString(), any());
        ResourceResolverFactory factory = mock(ResourceResolverFactory.class);
        when(factory.getServiceResourceResolver(any())).thenReturn(wrapper);
        JobManagerSettings settings = settings();
        JobManager jobManager = mock(JobManager.class);
        when(jobManager.findJobs(eq(JobManager.QueryType.SUCCEEDED), eq((String) null), anyLong(), any()))
                .thenReturn(List.of());
        SuccessDigestJobExecutor executor = new SuccessDigestJobExecutor();
        inject(executor, "jobManager", jobManager);
        inject(executor, "settings", settings);
        inject(executor, "relay", mock(ChatOpsRelay.class));
        inject(executor, "resolverFactory", factory);

        assertTrue(executor.process(mock(Job.class), jobContext()).succeeded());
        Long stored = existing.getValueMap().get("lastRun", Long.class);
        assertNotNull(stored);
    }

    private static List<Job> stubJobs(int count) {
        List<Job> jobs = new ArrayList<>();
        long base = System.currentTimeMillis() - 100_000L;
        for (int index = 0; index < count; index++) {
            jobs.add(new StubJob("job-" + index, "com/acme/import", base + index));
        }
        return jobs;
    }

    private static void stubLimited(JobManager jobManager, List<Job> jobs) {
        when(jobManager.findJobs(eq(JobManager.QueryType.SUCCEEDED), eq((String) null), anyLong(), any()))
                .thenAnswer(invocation -> {
                    long limit = invocation.getArgument(2);
                    return new ArrayList<>(jobs.subList(0, (int) Math.min(limit, jobs.size())));
                });
    }

    private JobManagerSettings settings() {
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.relayEnabled()).thenReturn(true);
        when(settings.relayNotifySuccesses()).thenReturn(true);
        when(settings.relaySuccessCron()).thenReturn("0 0 8 * * ?");
        when(settings.writeSubservice()).thenReturn("write");
        when(settings.topicPrefixes()).thenReturn(java.util.Set.of("com/acme/"));
        when(settings.topicMappings()).thenReturn(new String[0]);
        when(settings.hiddenTopics()).thenReturn(java.util.Set.of());
        return settings;
    }

    private static Job job(String id) {
        return job(id, "com/acme/import");
    }

    private static Job job(String id, String topic) {
        Job job = mock(Job.class);
        when(job.getId()).thenReturn(id);
        when(job.getTopic()).thenReturn(topic);
        when(job.getResultMessage()).thenReturn("done");
        Calendar finished = Calendar.getInstance();
        finished.setTimeInMillis(System.currentTimeMillis() - 1000L);
        when(job.getFinishedDate()).thenReturn(finished);
        return job;
    }

    private static void stubSucceeded(JobManager jobManager, Job... jobs) {
        when(jobManager.findJobs(eq(JobManager.QueryType.SUCCEEDED), eq((String) null), anyLong(), any()))
                .thenReturn(List.of(jobs));
    }

    private ResourceResolverFactory cursorFactory() throws Exception {
        context.create().resource("/var", "jcr:primaryType", "sling:Folder");
        context.create().resource("/var/aem-job-manager", "jcr:primaryType", "sling:Folder");
        context.create().resource("/var/aem-job-manager/notify", "jcr:primaryType", "sling:Folder");
        ResourceResolver delegate = context.resourceResolver();
        ResourceResolver wrapper = mock(ResourceResolver.class, AdditionalAnswers.delegatesTo(delegate));
        doNothing().when(wrapper).close();
        ResourceResolverFactory factory = mock(ResourceResolverFactory.class);
        when(factory.getServiceResourceResolver(any())).thenReturn(wrapper);
        return factory;
    }

    private static JobExecutionContext jobContext() {
        JobExecutionContext context = mock(JobExecutionContext.class);
        JobExecutionContext.ResultBuilder results = mock(JobExecutionContext.ResultBuilder.class);
        JobExecutionResult succeeded = new Result(true, false, false);
        JobExecutionResult failed = new Result(false, false, true);
        when(context.result()).thenReturn(results);
        when(results.succeeded()).thenReturn(succeeded);
        when(results.failed()).thenReturn(failed);
        return context;
    }

    private record Result(boolean succeeded, boolean cancelled, boolean failed)
            implements JobExecutionResult {
        @Override public String getMessage() { return null; }
        @Override public Long getRetryDelayInMs() { return null; }
    }

    private static void inject(Object target, String field, Object value) throws Exception {
        Field declared = target.getClass().getDeclaredField(field);
        declared.setAccessible(true);
        declared.set(target, value);
    }

    /** Lightweight Job for tests that need thousands of history entries. */
    private static final class StubJob implements Job {
        private final String id;
        private final String topic;
        private final Calendar finishedDate;
        private final Calendar created;

        StubJob(String id, String topic, long finished) {
            this.id = id;
            this.topic = topic;
            Calendar finishedDateValue = Calendar.getInstance();
            finishedDateValue.setTimeInMillis(finished);
            this.finishedDate = finishedDateValue;
            Calendar createdValue = Calendar.getInstance();
            createdValue.setTimeInMillis(finished - 10L);
            this.created = createdValue;
        }

        @Override public String getTopic() { return topic; }
        @Override public String getId() { return id; }
        @Override public Object getProperty(String name) { return null; }
        @Override public <T> T getProperty(String name, Class<T> type) { return null; }
        @Override public <T> T getProperty(String name, T defaultValue) { return defaultValue; }
        @Override public java.util.Set<String> getPropertyNames() { return java.util.Set.of(); }
        @Override public int getRetryCount() { return 0; }
        @Override public int getNumberOfRetries() { return 0; }
        @Override public String getQueueName() { return "default"; }
        @Override public String getTargetInstance() { return null; }
        @Override public Calendar getProcessingStarted() { return null; }
        @Override public Calendar getCreated() { return created; }
        @Override public String getCreatedInstance() { return "author"; }
        @Override public JobState getJobState() { return JobState.SUCCEEDED; }
        @Override public Calendar getFinishedDate() { return finishedDate; }
        @Override public String getResultMessage() { return "done"; }
        @Override public String[] getProgressLog() { return new String[0]; }
        @Override public int getProgressStepCount() { return 0; }
        @Override public int getFinishedProgressStep() { return 0; }
        @Override public Calendar getProgressETA() { return null; }
    }
}

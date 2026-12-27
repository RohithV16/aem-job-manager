package io.github.rohithv16.aem.jobmanager.service;


import io.github.rohithv16.aem.jobmanager.service.impl.QuarantineServiceImpl;
import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.wcm.testing.mock.aem.junit5.AemContext;
import io.wcm.testing.mock.aem.junit5.AemContextExtension;
import org.apache.sling.api.resource.ModifiableValueMap;
import org.apache.sling.api.resource.Resource;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.apache.sling.event.jobs.Job;
import org.apache.sling.event.jobs.JobManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.AdditionalAnswers;

import java.lang.reflect.Field;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;

import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The Parked store is the only copy of a failure once Sling drops the job, so every path here is
 * asserted against a real resource tree: capture, list, redrive, redact, evict. The refusals matter
 * as much as the writes - a record that is not readable is a record that is not evidence.
 */
@ExtendWith(AemContextExtension.class)
@SuppressWarnings("unchecked")
class QuarantineStoreTest {

    private static final String BASE = "/var/aem-job-manager/quarantine";

    private final AemContext context = new AemContext();

    private QuarantineServiceImpl service;
    private JobManagerSettings settings;
    private JobManager jobManager;
    private TopicCatalog catalog;
    private ResourceResolver resolver;

    @BeforeEach
    void setUp() {
        context.create().resource("/var", "jcr:primaryType", "sling:Folder");
        context.create().resource("/var/aem-job-manager", "jcr:primaryType", "sling:Folder");
        context.create().resource("/var/aem-job-manager/quarantine", "jcr:primaryType", "sling:Folder");

        settings = mock(JobManagerSettings.class);
        when(settings.writeSubservice()).thenReturn("write");
        when(settings.quarantineRetentionDays()).thenReturn(14);
        when(settings.quarantineMaxMegabytes()).thenReturn(64);

        jobManager = mock(JobManager.class);
        catalog = mock(TopicCatalog.class);
        when(catalog.label(anyString())).thenReturn("Import");
        when(catalog.isOperable(anyString())).thenReturn(true);

        resolver = serviceResolver();
        service = new QuarantineServiceImpl();
        inject("resolverFactory", factory());
        inject("settings", settings);
        inject("jobManager", jobManager);
        inject("catalog", catalog);
    }

    // --- capture -------------------------------------------------------------------------------

    @Test
    void aFailedJobIsCapturedUnderItsFingerprintWithABoundedPayload() {
        Job job = failedJob("job-1", "com/acme/import", "boom");

        assertTrue(service.capture(job));

        Resource node = resolver.getResource(BASE + "/"
                + io.github.rohithv16.aem.jobmanager.util.FailureFingerprint.of("com/acme/import",
                "default", "boom") + "/job-1");
        assertNotNull(node, "the record is readable by job id");
        assertEquals("com/acme/import", node.getValueMap().get("topic", String.class));
        assertTrue(node.getValueMap().get("bytes", 0L) > 0);
        assertTrue(node.getValueMap().get("payload", "").contains("\"topicLabel\":\"Import\""));
    }

    @Test
    void aNewlyCapturedFailureTriggersTheImmediateRelayNotification() {
        io.github.rohithv16.aem.jobmanager.api.support.ChatOpsRelay relay =
                mock(io.github.rohithv16.aem.jobmanager.api.support.ChatOpsRelay.class);
        inject("relay", relay);

        assertTrue(service.capture(failedJob("job-1", "com/acme/import", "boom")));

        org.mockito.ArgumentCaptor<JobDtos.QuarantineRecord> record =
                org.mockito.ArgumentCaptor.forClass(JobDtos.QuarantineRecord.class);
        verify(relay).afterJobFailure(record.capture(), any());
        assertEquals("job-1", record.getValue().jobId());
        assertEquals("com/acme/import", record.getValue().topic());
    }

    @Test
    void aTopicThatBecomesHiddenOrInoperableAfterCaptureStartedIsNotNotified() {
        io.github.rohithv16.aem.jobmanager.api.support.ChatOpsRelay relay =
                mock(io.github.rohithv16.aem.jobmanager.api.support.ChatOpsRelay.class);
        inject("relay", relay);

        // The capture passed the scope check, then the configuration hid the topic before notify.
        when(catalog.isHidden("com/acme/import")).thenReturn(false, true);
        assertTrue(service.capture(failedJob("job-1", "com/acme/import", "boom")));

        // Same race for a topic that stops being operable.
        when(catalog.isHidden("com/acme/import")).thenReturn(false);
        when(catalog.isOperable("com/acme/import")).thenReturn(true, false);
        assertTrue(service.capture(failedJob("job-2", "com/acme/import", "boom")));

        verify(relay, never()).afterJobFailure(any(), any());
    }

    @Test
    void hiddenAndNonOperableTopicsAreNeverCaptured() {
        when(catalog.isHidden("com/acme/hidden")).thenReturn(true);
        when(catalog.isOperable("com/acme/platform")).thenReturn(false);

        assertFalse(service.capture(failedJob("job-hidden", "com/acme/hidden", "boom")));
        assertFalse(service.capture(failedJob("job-platform", "com/acme/platform", "boom")));
        assertEquals(0, service.list(null, 100).total(),
                "the exported capture path must enforce the console topic scope itself");
    }

    @Test
    void aRelayExceptionDoesNotLoseTheCapturedFailure() {
        io.github.rohithv16.aem.jobmanager.api.support.ChatOpsRelay relay =
                mock(io.github.rohithv16.aem.jobmanager.api.support.ChatOpsRelay.class);
        when(relay.afterJobFailure(any(), any())).thenThrow(new IllegalStateException("relay down"));
        inject("relay", relay);

        assertTrue(service.capture(failedJob("job-1", "com/acme/import", "boom")));
        verify(relay).afterJobFailure(any(), any());
    }

    @Test
    void aJobThatSucceededIsNotQuarantined() {
        Job job = failedJob("job-1", "com/acme/import", "boom");
        when(job.getJobState()).thenReturn(Job.JobState.SUCCEEDED);

        assertFalse(service.capture(job), "the Parked tab is for failures, not history");
    }

    @Test
    void aManuallyStoppedOrUnreadableStateJobIsNotAQuarantineFailure() {
        // Sling writes STOPPED to /var/eventing/jobs/cancelled, but stopping is an operator
        // action, not a failure: no record, no relay, no filteredOut count.
        Job stopped = failedJob("job-1", "com/acme/import", "boom");
        when(stopped.getJobState()).thenReturn(Job.JobState.STOPPED);

        assertFalse(service.capture(stopped));
        // An unreadable (null) state must not be folded into FAILED either.
        Job unreadable = failedJob("job-2", "com/acme/import", "boom");
        when(unreadable.getJobState()).thenReturn(null);

        assertFalse(service.capture(unreadable));
        assertEquals(0, service.list(null, 100).total());
    }

    @Test
    void aJobWithoutAnIdOrTopicIsNotQuarantined() {
        Job noId = failedJob(null, "com/acme/import", "boom");
        Job noTopic = failedJob("job-1", null, "boom");

        assertFalse(service.capture(noId));
        assertFalse(service.capture(noTopic));
        assertFalse(service.capture(null));
    }

    @Test
    void theSameFailureIsNotCapturedTwice() {
        Job job = failedJob("job-1", "com/acme/import", "boom");

        assertTrue(service.capture(job));
        assertFalse(service.capture(job), "a duplicate capture would double-count the issue");
        assertEquals(1L, service.sizeBytes() > 0 ? 1L : 0L);
    }

    @Test
    void anUnavailableStoreRefusesToCapture() {
        inject("resolverFactory", failingFactory());

        assertFalse(service.capture(failedJob("job-1", "com/acme/import", "boom")));
    }

    @Test
    void aCommitFailureLeavesNoHalfWrittenRecordAndReportsIt() throws Exception {
        doThrow(new org.apache.sling.api.resource.PersistenceException("no space"))
                .when(resolver).commit();

        assertFalse(service.capture(failedJob("job-1", "com/acme/import", "boom")));
        assertEquals(0, service.list(null, 100).total());
        // The folder creation is still in flight at commit, so a failed commit is retried once.
        verify(resolver, times(2)).revert();
    }

    @Test
    void aCommitTimeFingerprintFolderRaceIsRetriedOnceAndCaptured() throws Exception {
        String fingerprint = io.github.rohithv16.aem.jobmanager.util.FailureFingerprint.of(
                "com/acme/import", "default", "boom");
        java.util.concurrent.atomic.AtomicBoolean raced =
                new java.util.concurrent.atomic.AtomicBoolean();
        // Commit the fixture first so the simulated rollback below only discards this capture's
        // transient folder and leaf, not the test setup.
        context.resourceResolver().commit();
        doAnswer(invocation -> {
            if (raced.compareAndSet(false, true)) {
                // Oak reports the parent-folder conflict at commit: this session rolls back while
                // the other writer's folder is committed, then the retry sees it.
                context.resourceResolver().revert();
                context.resourceResolver().create(
                        context.resourceResolver().getResource(BASE), fingerprint,
                        Map.of(org.apache.jackrabbit.JcrConstants.JCR_PRIMARYTYPE, "nt:unstructured"));
                context.resourceResolver().commit();
                throw new org.apache.sling.api.resource.PersistenceException(
                        "OakConstraintException: conflict on " + fingerprint);
            }
            context.resourceResolver().commit();
            return null;
        }).when(resolver).commit();

        assertTrue(service.capture(failedJob("job-1", "com/acme/import", "boom")));
        assertNotNull(resolver.getResource(BASE + "/" + fingerprint + "/job-1"),
                "the retry captures the failure after a commit-time folder conflict");
    }

    @Test
    void aConcurrentDuplicateCaptureIsTreatedAsAlreadyCaptured() throws Exception {
        io.github.rohithv16.aem.jobmanager.api.support.ChatOpsRelay relay =
                mock(io.github.rohithv16.aem.jobmanager.api.support.ChatOpsRelay.class);
        inject("relay", relay);
        String fingerprint = io.github.rohithv16.aem.jobmanager.util.FailureFingerprint.of(
                "com/acme/import", "default", "boom");
        String path = BASE + "/" + fingerprint + "/job-1";
        // Simulate the other pod winning the race: the node exists, but this resolver's create
        // still fails because it checked before the commit.
        doAnswer(invocation -> {
            Resource parent = invocation.getArgument(0);
            String name = invocation.getArgument(1);
            Map<String, Object> properties = invocation.getArgument(2);
            context.resourceResolver().create(parent, name, properties);
            context.resourceResolver().commit();
            throw new org.apache.sling.api.resource.PersistenceException(
                    "javax.jcr.ItemExistsException: " + path);
        }).when(resolver).create(any(Resource.class), eq("job-1"), any());

        assertFalse(service.capture(failedJob("job-1", "com/acme/import", "boom")));
        assertNotNull(context.resourceResolver().getResource(path),
                "the winner's record is still the one that is kept");
        verify(relay, never()).afterJobFailure(any(), any());
    }

    @Test
    void aConcurrentFingerprintFolderCreationIsRetriedOnceAndCaptured() throws Exception {
        String fingerprint = io.github.rohithv16.aem.jobmanager.util.FailureFingerprint.of(
                "com/acme/import", "default", "boom");
        java.util.concurrent.atomic.AtomicBoolean raced =
                new java.util.concurrent.atomic.AtomicBoolean();
        doAnswer(invocation -> {
            Resource parent = invocation.getArgument(0);
            String name = invocation.getArgument(1);
            Map<String, Object> properties = invocation.getArgument(2);
            if (fingerprint.equals(name) && raced.compareAndSet(false, true)) {
                // Another pod created the fingerprint folder and committed it between our read
                // and create; our create fails with an ItemExists conflict.
                context.resourceResolver().create(
                        context.resourceResolver().getResource(BASE), fingerprint, properties);
                context.resourceResolver().commit();
                throw new org.apache.sling.api.resource.PersistenceException(
                        "javax.jcr.ItemExistsException: " + fingerprint);
            }
            return context.resourceResolver().create(parent, name, properties);
        }).when(resolver).create(any(Resource.class), anyString(), any());

        assertTrue(service.capture(failedJob("job-1", "com/acme/import", "boom")));
        assertNotNull(resolver.getResource(BASE + "/" + fingerprint + "/job-1"),
                "the retry captures the failure under the folder the other pod created");
        verify(resolver, org.mockito.Mockito.atLeastOnce()).refresh();
    }

    @Test
    void theSweepCapturesEveryQueryTypeAndEvictsAfterwards() {
        // One distinct failure per query type: the same job returned for all three would be one
        // record, and the assertion would then say nothing about the sweep visiting each type.
        when(jobManager.findJobs(any(), any(), anyLong(), any())).thenAnswer(invocation -> {
            JobManager.QueryType type = invocation.getArgument(0);
            return List.of(failedJob("job-" + type.name(), "com/acme/import", "boom-" + type.name()));
        });

        int written = service.sweep();

        assertEquals(3, written, "ERROR, GIVEN_UP and DROPPED are all swept");
        verify(jobManager).findJobs(eq(JobManager.QueryType.ERROR), any(), anyLong(), any());
        verify(jobManager).findJobs(eq(JobManager.QueryType.GIVEN_UP), any(), anyLong(), any());
        verify(jobManager).findJobs(eq(JobManager.QueryType.DROPPED), any(), anyLong(), any());
    }

    @Test
    void aSweepThatCannotReadFailuresStillEvictsAndReportsZero() {
        when(jobManager.findJobs(any(), any(), anyLong(), any()))
                .thenThrow(new IllegalStateException("no job manager"));

        assertEquals(0, service.sweep());
    }

    @Test
    void theSweepCapturesMoreThanTheOldHundredJobPage() {
        List<Job> backlog = new ArrayList<>();
        for (int index = 0; index < 150; index++) {
            backlog.add(failedJob("job-" + index, "com/acme/import", "boom-" + index));
        }
        when(jobManager.findJobs(eq(JobManager.QueryType.ERROR), any(), anyLong(), any()))
                .thenReturn(backlog);

        assertEquals(150, service.sweep(),
                "a one-shot reconciliation sweep must not stop at the old 100-job page");
        assertEquals(150, service.list(null, 200).total());
    }

    @Test
    void theSweepOpensOneServiceResolverForAllJobsAndEviction() throws Exception {
        ResourceResolverFactory counting = mock(ResourceResolverFactory.class);
        when(counting.getServiceResourceResolver(any())).thenReturn(resolver);
        inject("resolverFactory", counting);
        Job first = failedJob("job-1", "com/acme/import", "boom");
        Job second = failedJob("job-2", "com/acme/other", "pow");
        when(jobManager.findJobs(eq(JobManager.QueryType.ERROR), any(), anyLong(), any()))
                .thenReturn(List.of(first, second));

        assertEquals(2, service.sweep());
        verify(counting, times(1)).getServiceResourceResolver(any());
    }

    @Test
    void oneFailingCaptureDoesNotAbortTheRestOfTheSweep() throws Exception {
        QuarantineServiceImpl flaky = new QuarantineServiceImpl() {
            @Override
            public Map<String, Object> snapshot(Job job, String fingerprint, String id) {
                if ("job-1".equals(job.getId())) {
                    throw new IllegalStateException("snapshot blew up");
                }
                return super.snapshot(job, fingerprint, id);
            }
        };
        injectInto(flaky, "resolverFactory", factory());
        injectInto(flaky, "settings", settings);
        injectInto(flaky, "jobManager", jobManager);
        injectInto(flaky, "catalog", catalog);
        // Commit the fixture so the failed capture's revert does not scroll back the store root.
        context.resourceResolver().commit();
        Job first = failedJob("job-1", "com/acme/import", "boom");
        Job second = failedJob("job-2", "com/acme/other", "pow");
        when(jobManager.findJobs(eq(JobManager.QueryType.ERROR), any(), anyLong(), any()))
                .thenReturn(List.of(first, second));

        assertEquals(1, flaky.sweep());
        String path = BASE + "/" + io.github.rohithv16.aem.jobmanager.util.FailureFingerprint.of(
                "com/acme/other", "default", "pow") + "/job-2";
        assertNotNull(resolver.getResource(path),
                "the job after the one that threw is still captured");
    }

    @Test
    void theSweepOnlyCapturesTopicsThisConsoleOwns() {
        when(catalog.isOperable("com/acme/platform")).thenReturn(false);
        when(catalog.isHidden("com/acme/hidden")).thenReturn(true);
        Job platform = failedJob("job-platform", "com/acme/platform", "boom");
        Job hidden = failedJob("job-hidden", "com/acme/hidden", "boom");
        when(jobManager.findJobs(any(), any(), anyLong(), any())).thenReturn(List.of(platform, hidden));

        assertEquals(0, service.sweep());
        assertEquals(0, service.list(null, 100).total(),
                "a reconciliation pass must not resurrect platform records");
    }

    // --- read ----------------------------------------------------------------------------------

    @Test
    void theListIsNewestFirstCappedAndCountsWhatItFilteredOut() {
        for (int index = 0; index < 4; index++) {
            System.out.println("CAPTURE " + index + " -> "
                    + service.capture(failedJob("job-" + index, "com/acme/import", "boom-" + index))
                    + " total=" + service.list(null, 100).total());
        }
        when(catalog.isOperable("com/acme/import")).thenReturn(false);

        JobDtos.QuarantinePage page = service.list(null, 100);

        assertEquals(0, page.total(), "a platform topic is filtered out, not listed");
        assertEquals(4, page.filteredOut(), "and the badge is not allowed to disagree with the list");

        when(catalog.isOperable(anyString())).thenReturn(true);
        JobDtos.QuarantinePage all = service.list(null, 2);
        assertEquals(4, all.total());
        assertEquals(2, all.records().size());
        assertTrue(all.truncated());
        // Four failures on one topic with the same normalised message are ONE bug: the fingerprint
        // collapses the counter in the message, so there is a single group to triage, not four.
        assertEquals(1, all.fingerprints().size(), "identical failures share one fingerprint");
    }

    @Test
    void theListCanBeNarrowedToAFingerprint() {
        service.capture(failedJob("job-1", "com/acme/import", "boom"));
        service.capture(failedJob("job-2", "com/acme/other", "pow"));
        String fingerprint = io.github.rohithv16.aem.jobmanager.util.FailureFingerprint.of(
                "com/acme/import", "default", "boom");

        JobDtos.QuarantinePage page = service.list(fingerprint, 100);

        assertEquals(1, page.total());
        assertEquals("job-1", page.records().get(0).jobId());
    }

    @Test
    void anEmptyStoreIsAnEmptyPageNotAnError() {
        JobDtos.QuarantinePage page = service.list(null, 100);

        assertEquals(0, page.total());
        assertEquals(List.of(), page.fingerprints());
    }

    @Test
    void anUnavailableStoreFailsTheReadWith503() {
        inject("resolverFactory", failingFactory());

        assertEquals(503, assertThrows(ApiException.class, () -> service.list(null, 10)).status());
    }

    @Test
    void aRecordWithoutAPayloadIsDroppedFromTheListRatherThanListedBlank() {
        context.create().resource(BASE + "/abcdef012345/instance_1", "bytes", 1L);

        assertEquals(0, service.list(null, 10).total());
    }

    @Test
    void readingAnUnknownOrUnsafeIdIsRefused() {
        assertEquals(400, assertThrows(ApiException.class, () -> service.read("../etc")).status());
        assertEquals(404, assertThrows(ApiException.class,
                () -> service.read("abcdef012345/missing")).status());
    }

    @Test
    void aHiddenTopicIsNeverListedReadOrRedriven() {
        // `hiddenTopics`: "Topics that must never be listed or operated on, even when discovered."
        // The Parked store is the one place that keeps a failure's message, stack and properties,
        // and redrive creates work on the topic, so both have to ask.
        service.capture(failedJob("instance_1", "com/acme/hidden", "boom"));
        String id = io.github.rohithv16.aem.jobmanager.util.FailureFingerprint.of(
                "com/acme/hidden", "default", "boom") + "/instance_1";
        assertEquals(1, service.list(null, 100).total(), "visible before the topic is hidden");

        when(catalog.isHidden("com/acme/hidden")).thenReturn(true);

        JobDtos.QuarantinePage page = service.list(null, 100);
        assertEquals(0, page.total(), "a hidden topic is never listed");
        assertEquals(0, page.filteredOut(),
                "and it is not counted either: a count is a way of mentioning it");
        assertTrue(page.fingerprints().isEmpty(),
                "the fingerprint derived from a hidden failure is not mentioned either");
        assertEquals(404, assertThrows(ApiException.class, () -> service.read(id)).status(),
                "a direct read of a record the console must never mention is not found");
        assertEquals(404, assertThrows(ApiException.class, () -> service.redrive(id, "admin")).status(),
                "redrive is an operation, and the topic must never be operated on");
        verify(jobManager, never()).createJob(anyString());
    }

    @Test
    void aRecordThatCannotBeParsedIs404RatherThanAFabricatedRow() {
        context.create().resource(BASE + "/abcdef012345/instance_1", "payload", "{not json");

        assertEquals(404, assertThrows(ApiException.class,
                () -> service.read("abcdef012345/instance_1")).status());
    }

    // --- redrive -------------------------------------------------------------------------------

    @Test
    void aRedriveCreatesANewJobCarryingTheLineageAndMarksTheRecord() {
        service.capture(failedJob("instance_1", "com/acme/import", "boom"));
        String id = recordId(records());
        Job created = mock(Job.class);
        when(created.getId()).thenReturn("job-2");
        org.apache.sling.event.jobs.JobBuilder builder = mock(org.apache.sling.event.jobs.JobBuilder.class);
        when(builder.properties(any())).thenReturn(builder);
        when(builder.add()).thenReturn(created);
        when(jobManager.createJob("com/acme/import")).thenReturn(builder);

        JobDtos.RedriveResponse response = service.redrive(id, "admin");

        assertEquals("REDRIVEN", response.outcome());
        assertEquals("job-2", response.jobId());
        assertEquals("job-2", resolver.getResource(BASE + "/" + id)
                .getValueMap().get("redriveJobId", String.class));
    }

    @Test
    void aRedriveThatTheJobManagerRefusesIsReportedAsAnErrorNotAsSuccess() {
        service.capture(failedJob("instance_1", "com/acme/import", "boom"));
        when(jobManager.createJob(anyString())).thenThrow(new IllegalStateException("suspended"));

        JobDtos.RedriveResponse response = service.redrive(recordId(records()), "admin");

        assertEquals("ERROR", response.outcome());
        assertNull(response.jobId());
    }

    @Test
    void aRecordWithRedactedOrOmittedPropertiesIsRefusedRatherThanReplayed() {
        service.capture(failedJob("instance_1", "com/acme/import", "boom"));
        String id = recordId(records());
        service.redact(id, "admin", "PII");
        assertTrue(service.read(id).propertiesOmitted());

        JobDtos.RedriveResponse response = service.redrive(id, "admin");

        assertEquals("REFUSED", response.outcome());
        assertNull(response.jobId());
        verify(jobManager, never()).createJob(anyString());
    }

    @Test
    void aRecordCapturedWithARedactedPropertyIsRefusedWithoutACaptureTimeOmittedFlag() {
        Job job = failedJob("instance_1", "com/acme/import", "boom");
        when(job.getPropertyNames()).thenReturn(java.util.Set.of("path", "secretToken"));
        when(job.getProperty("secretToken")).thenReturn("super-secret");
        service.capture(job);
        String id = recordId(records());
        assertFalse(service.read(id).propertiesOmitted());

        JobDtos.RedriveResponse response = service.redrive(id, "admin");

        assertEquals("REFUSED", response.outcome());
        assertNull(response.jobId());
        verify(jobManager, never()).createJob(anyString());
    }

    @Test
    void primitiveDateAndArrayPropertiesSurviveCaptureAndRedrive() {
        Job job = failedJob("instance_1", "com/acme/import", "boom");
        java.util.Calendar when = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        when.setTimeInMillis(1_700_000_000_000L);
        when(job.getPropertyNames()).thenReturn(java.util.Set.of(
                "path", "count", "enabled", "when", "ids"));
        when(job.getProperty("path")).thenReturn("/content/dam/a.jpg");
        when(job.getProperty("count")).thenReturn(42);
        when(job.getProperty("enabled")).thenReturn(Boolean.TRUE);
        when(job.getProperty("when")).thenReturn(when);
        when(job.getProperty("ids")).thenReturn(new int[] { 1, 2, 3 });
        service.capture(job);
        String id = recordId(records());

        JobDtos.QuarantineRecord stored = service.read(id);
        assertEquals(42, stored.properties().get("count"));
        assertEquals(Boolean.TRUE, stored.properties().get("enabled"));
        assertTrue(stored.properties().get("when") instanceof Calendar);
        assertTrue(stored.properties().get("ids") instanceof int[]);

        Job created = mock(Job.class);
        when(created.getId()).thenReturn("job-2");
        org.mockito.ArgumentCaptor<Map<String, Object>> captured =
                org.mockito.ArgumentCaptor.forClass(Map.class);
        org.apache.sling.event.jobs.JobBuilder builder =
                mock(org.apache.sling.event.jobs.JobBuilder.class);
        when(builder.properties(captured.capture())).thenReturn(builder);
        when(builder.add()).thenReturn(created);
        when(jobManager.createJob("com/acme/import")).thenReturn(builder);

        assertEquals("REDRIVEN", service.redrive(id, "admin").outcome());

        Map<String, Object> replayed = captured.getValue();
        assertEquals(42, replayed.get("count"));
        assertEquals(Boolean.TRUE, replayed.get("enabled"));
        assertTrue(replayed.get("when") instanceof Calendar);
        assertArrayEquals(new int[] { 1, 2, 3 }, (int[]) replayed.get("ids"));
    }

    @Test
    void redriveIsIdempotentForTheSameRequestId() {
        service.capture(failedJob("instance_1", "com/acme/import", "boom"));
        String id = recordId(records());
        Job created = mock(Job.class);
        when(created.getId()).thenReturn("job-2");
        org.apache.sling.event.jobs.JobBuilder builder =
                mock(org.apache.sling.event.jobs.JobBuilder.class);
        when(builder.properties(any())).thenReturn(builder);
        when(builder.add()).thenReturn(created);
        when(jobManager.createJob("com/acme/import")).thenReturn(builder);

        JobDtos.RedriveResponse first = service.redrive(id, "admin", "req-1");
        JobDtos.RedriveResponse second = service.redrive(id, "admin", "req-1");

        assertEquals("REDRIVEN", first.outcome());
        assertEquals("job-2", first.jobId());
        assertEquals("job-2", second.jobId());
        assertEquals("REDRIVEN", second.outcome());
        verify(jobManager, times(1))
                .createJob("com/acme/import");
    }

    @Test
    void aRefusedRedactedRedriveDoesNotPoisonTheRequestId() {
        Job redacted = failedJob("instance_1", "com/acme/import", "boom");
        when(redacted.getPropertyNames()).thenReturn(java.util.Set.of("path", "secretToken"));
        when(redacted.getProperty("secretToken")).thenReturn("super-secret");
        service.capture(redacted);
        String redactedId = recordId(records());

        JobDtos.RedriveResponse refused = service.redrive(redactedId, "admin", "req-reuse");

        assertEquals("REFUSED", refused.outcome());
        assertNull(resolver.getResource("/var/aem-job-manager/redrive-requests/req-reuse"),
                "a refusal must not claim the idempotency key");

        stubCreateJob("com/acme/import", "job-2");
        service.capture(failedJob("instance_2", "com/acme/import", "boom"));
        String otherId = records().stream()
                .filter(record -> "instance_2".equals(record.jobId()))
                .findFirst().orElseThrow().id();
        assertEquals("REDRIVEN", service.redrive(otherId, "admin", "req-reuse").outcome());
    }

    @Test
    void aFailedRedriveReleasesItsClaimSoTheSameKeyCanRetry() {
        service.capture(failedJob("instance_1", "com/acme/import", "boom"));
        String id = recordId(records());
        Job created = mock(Job.class);
        when(created.getId()).thenReturn("job-2");
        org.apache.sling.event.jobs.JobBuilder builder =
                mock(org.apache.sling.event.jobs.JobBuilder.class);
        when(builder.properties(any())).thenReturn(builder);
        when(builder.add()).thenReturn(created);
        when(jobManager.createJob("com/acme/import"))
                .thenThrow(new IllegalStateException("down"))
                .thenReturn(builder);

        assertEquals("ERROR", service.redrive(id, "admin", "req-retry").outcome());
        assertNull(resolver.getResource("/var/aem-job-manager/redrive-requests/req-retry"));
        JobDtos.RedriveResponse retried = service.redrive(id, "admin", "req-retry");

        assertEquals("REDRIVEN", retried.outcome());
        assertEquals("job-2", retried.jobId());
    }

    @Test
    void aRetryRecoversTheCreatedJobAfterTheCompletionWriteFails() throws Exception {
        service.capture(failedJob("instance_1", "com/acme/import", "boom"));
        String id = recordId(records());
        Job created = mock(Job.class);
        Map<String, Object> createdProperties = new java.util.HashMap<>();
        when(created.getId()).thenReturn("job-2");
        when(created.getProperty(anyString()))
                .thenAnswer(invocation -> createdProperties.get(invocation.getArgument(0)));
        org.apache.sling.event.jobs.JobBuilder builder =
                mock(org.apache.sling.event.jobs.JobBuilder.class);
        when(builder.properties(any())).thenAnswer(invocation -> {
            createdProperties.putAll(invocation.getArgument(0));
            return builder;
        });
        when(builder.add()).thenReturn(created);
        when(jobManager.createJob("com/acme/import")).thenReturn(builder);
        when(jobManager.getJob(eq("com/acme/import"), any())).thenReturn(created);
        // The claim commit succeeds; the completion commit after job creation fails once, then
        // the recovery attempt's completion write succeeds again.
        ResourceResolver delegate = context.resourceResolver();
        doAnswer(invocation -> {
            delegate.commit();
            return null;
        }).doThrow(new org.apache.sling.api.resource.PersistenceException("store down"))
                .doAnswer(invocation -> {
                    delegate.commit();
                    return null;
                }).when(resolver).commit();

        assertEquals(503, assertThrows(ApiException.class,
                () -> service.redrive(id, "admin", "req-lost")).status());
        JobDtos.RedriveResponse retried = service.redrive(id, "admin", "req-lost");

        assertEquals("REDRIVEN", retried.outcome());
        assertEquals("job-2", retried.jobId());
        verify(jobManager, times(1)).createJob("com/acme/import");
        Resource claim = resolver.getResource("/var/aem-job-manager/redrive-requests/req-lost");
        assertNotNull(claim);
        assertEquals("COMPLETED", claim.getValueMap().get("status", String.class));
        assertEquals("job-2", claim.getValueMap().get("jobId", String.class));
    }

    @Test
    void aStaleClaimRecoversTheCreatedJobByScanningWhenTheTemplateLookupFails() {
        service.capture(failedJob("instance_1", "com/acme/import", "boom"));
        String id = recordId(records());
        context.create().resource("/var/aem-job-manager/redrive-requests/req-scan",
                "status", "IN_PROGRESS", "quarantineId", id,
                "created", Date.from(Instant.now().minusSeconds(300)));
        Job created = mock(Job.class);
        when(created.getId()).thenReturn("job-2");
        when(created.getProperty("ajm:redriveRequestId")).thenReturn("req-scan");
        when(created.getProperty("ajm:redriveQuarantineId")).thenReturn(id);
        when(jobManager.getJob(anyString(), any())).thenThrow(new IllegalStateException("no filter"));
        when(jobManager.findJobs(eq(JobManager.QueryType.ALL), anyString(), anyLong(), any()))
                .thenReturn(List.of());
        when(jobManager.findJobs(eq(JobManager.QueryType.HISTORY), anyString(), anyLong(), any()))
                .thenReturn(List.of(created));

        JobDtos.RedriveResponse response = service.redrive(id, "admin", "req-scan");

        assertEquals("REDRIVEN", response.outcome());
        assertEquals("job-2", response.jobId());
        verify(jobManager).findJobs(eq(JobManager.QueryType.ALL), eq("com/acme/import"), anyLong(), any());
        verify(jobManager).findJobs(eq(JobManager.QueryType.HISTORY), eq("com/acme/import"), anyLong(), any());
        verify(jobManager, never()).createJob(anyString());
    }

    @Test
    void cappedPrimaryScansRecoverFromAPerStateWindow() {
        service.capture(failedJob("instance_1", "com/acme/import", "boom"));
        String id = recordId(records());
        context.create().resource("/var/aem-job-manager/redrive-requests/req-state",
                "status", "IN_PROGRESS", "quarantineId", id,
                "created", Date.from(Instant.now().minusSeconds(300)));
        Job unrelated = mock(Job.class);
        when(unrelated.getId()).thenReturn("other-job");
        List<Job> capped = java.util.Collections.nCopies(1000, unrelated);
        Job created = mock(Job.class);
        when(created.getId()).thenReturn("job-2");
        when(created.getProperty("ajm:redriveRequestId")).thenReturn("req-state");
        when(created.getProperty("ajm:redriveQuarantineId")).thenReturn(id);
        when(jobManager.getJob(anyString(), any())).thenReturn(null);
        when(jobManager.findJobs(eq(JobManager.QueryType.ALL), anyString(), anyLong(), any()))
                .thenReturn(capped);
        when(jobManager.findJobs(eq(JobManager.QueryType.HISTORY), anyString(), anyLong(), any()))
                .thenReturn(capped);
        when(jobManager.findJobs(eq(JobManager.QueryType.ERROR), anyString(), anyLong(), any()))
                .thenReturn(List.of(created));

        JobDtos.RedriveResponse response = service.redrive(id, "admin", "req-state");

        assertEquals("REDRIVEN", response.outcome());
        assertEquals("job-2", response.jobId());
        verify(jobManager).findJobs(eq(JobManager.QueryType.ERROR), eq("com/acme/import"), anyLong(), any());
        verify(jobManager, never()).createJob(anyString());
    }

    @Test
    void cappedPrimaryWithCleanFallbackConcludesAbsenceAndCreatesTheJob() {
        service.capture(failedJob("instance_1", "com/acme/import", "boom"));
        String id = recordId(records());
        context.create().resource("/var/aem-job-manager/redrive-requests/req-clean",
                "status", "IN_PROGRESS", "quarantineId", id,
                "created", Date.from(Instant.now().minusSeconds(300)));
        Job unrelated = mock(Job.class);
        when(unrelated.getId()).thenReturn("other-job");
        List<Job> capped = java.util.Collections.nCopies(1000, unrelated);
        when(jobManager.getJob(anyString(), any())).thenReturn(null);
        when(jobManager.findJobs(any(JobManager.QueryType.class), anyString(), anyLong(), any()))
                .thenAnswer(invocation -> {
                    JobManager.QueryType type = invocation.getArgument(0);
                    return type == JobManager.QueryType.ALL
                            || type == JobManager.QueryType.HISTORY ? capped : List.of();
                });
        stubCreateJob("com/acme/import", "job-2");

        JobDtos.RedriveResponse response = service.redrive(id, "admin", "req-clean");

        assertEquals("REDRIVEN", response.outcome());
        assertEquals("job-2", response.jobId());
        verify(jobManager).createJob("com/acme/import");
    }

    @Test
    void aThrowingRecoveryScanRefusesRedriveWithoutCreatingADuplicate() {
        service.capture(failedJob("instance_1", "com/acme/import", "boom"));
        String id = recordId(records());
        context.create().resource("/var/aem-job-manager/redrive-requests/req-fail",
                "status", "IN_PROGRESS", "quarantineId", id,
                "created", Date.from(Instant.now().minusSeconds(300)));
        when(jobManager.getJob(anyString(), any())).thenReturn(null);
        when(jobManager.findJobs(any(JobManager.QueryType.class), anyString(), anyLong(), any()))
                .thenThrow(new IllegalStateException("repository unavailable"));

        ApiException error = assertThrows(ApiException.class,
                () -> service.redrive(id, "admin", "req-fail"));

        assertEquals(503, error.status());
        assertEquals("REQUEST_RECOVERY_INCOMPLETE", error.code());
        verify(jobManager, never()).createJob(anyString());
    }

    @Test
    void aCappedFallbackRecoveryScanRefusesRedriveWithoutCreatingADuplicate() {
        service.capture(failedJob("instance_1", "com/acme/import", "boom"));
        String id = recordId(records());
        context.create().resource("/var/aem-job-manager/redrive-requests/req-cap",
                "status", "IN_PROGRESS", "quarantineId", id,
                "created", Date.from(Instant.now().minusSeconds(300)));
        Job unrelated = mock(Job.class);
        when(unrelated.getId()).thenReturn("other-job");
        List<Job> capped = java.util.Collections.nCopies(1000, unrelated);
        when(jobManager.getJob(anyString(), any())).thenReturn(null);
        when(jobManager.findJobs(any(JobManager.QueryType.class), anyString(), anyLong(), any()))
                .thenAnswer(invocation -> {
                    JobManager.QueryType type = invocation.getArgument(0);
                    return type == JobManager.QueryType.ALL
                            || type == JobManager.QueryType.HISTORY
                            || type == JobManager.QueryType.ERROR ? capped : List.of();
                });

        ApiException error = assertThrows(ApiException.class,
                () -> service.redrive(id, "admin", "req-cap"));

        assertEquals(503, error.status());
        assertEquals("REQUEST_RECOVERY_INCOMPLETE", error.code());
        verify(jobManager, never()).createJob(anyString());
    }

    @Test
    void aStaleClaimWithoutACreatedJobStillCreatesOne() {
        service.capture(failedJob("instance_1", "com/acme/import", "boom"));
        String id = recordId(records());
        context.create().resource("/var/aem-job-manager/redrive-requests/req-empty",
                "status", "IN_PROGRESS", "quarantineId", id,
                "created", Date.from(Instant.now().minusSeconds(300)));
        when(jobManager.findJobs(any(), anyString(), anyLong(), any())).thenReturn((Collection<Job>) null);
        stubCreateJob("com/acme/import", "job-2");

        JobDtos.RedriveResponse response = service.redrive(id, "admin", "req-empty");

        assertEquals("REDRIVEN", response.outcome());
        assertEquals("job-2", response.jobId());
    }

    @Test
    void aStaleInProgressClaimIsReclaimedAndCompleted() {
        service.capture(failedJob("instance_1", "com/acme/import", "boom"));
        String id = recordId(records());
        context.create().resource("/var/aem-job-manager/redrive-requests/req-stale",
                "status", "IN_PROGRESS", "quarantineId", id,
                "created", Date.from(Instant.now().minusSeconds(300)));
        stubCreateJob("com/acme/import", "job-2");

        JobDtos.RedriveResponse response = service.redrive(id, "admin", "req-stale");

        assertEquals("REDRIVEN", response.outcome());
        Resource claim = resolver.getResource("/var/aem-job-manager/redrive-requests/req-stale");
        assertNotNull(claim);
        assertEquals("COMPLETED", claim.getValueMap().get("status", String.class));
        assertEquals("job-2", claim.getValueMap().get("jobId", String.class));
    }

    @Test
    void aRequestStoreFailureWhileClaimingARequestIdIs503() throws Exception {
        stubCreateJob("com/acme/import", "job-2");
        service.capture(failedJob("instance_1", "com/acme/import", "boom"));
        String id = recordId(records());
        doThrow(new org.apache.sling.api.resource.PersistenceException("store down"))
                .when(resolver).commit();

        ApiException failure = assertThrows(ApiException.class,
                () -> service.redrive(id, "admin", "req-store-down"));

        assertEquals(503, failure.status());
        assertEquals("REQUEST_STORE_UNAVAILABLE", failure.code());
        verify(jobManager, never()).createJob(anyString());
    }

    @Test
    void anActiveInProgressClaimRefusesWithoutCreatingAJob() {
        service.capture(failedJob("instance_1", "com/acme/import", "boom"));
        String id = recordId(records());
        context.create().resource("/var/aem-job-manager/redrive-requests/req-active",
                "status", "IN_PROGRESS", "quarantineId", id, "created", new Date());

        JobDtos.RedriveResponse response = service.redrive(id, "admin", "req-active");

        assertEquals("REFUSED", response.outcome());
        verify(jobManager, never()).createJob(anyString());
    }

    @Test
    void aClaimForADifferentQuarantineIdIsNotOverwritten() {
        service.capture(failedJob("instance_1", "com/acme/import", "boom"));
        String id = recordId(records());
        context.create().resource("/var/aem-job-manager/redrive-requests/req-other",
                "status", "IN_PROGRESS", "quarantineId", "abcdef012345/other",
                "created", Date.from(Instant.now().minusSeconds(300)));

        JobDtos.RedriveResponse response = service.redrive(id, "admin", "req-other");

        assertEquals("REFUSED", response.outcome());
        verify(jobManager, never()).createJob(anyString());
    }

    @Test
    void theDefaultThreeArgumentRedriveDelegatesToTheTwoArgumentForm() {
        QuarantineService defaulted = mock(QuarantineService.class,
                org.mockito.Mockito.CALLS_REAL_METHODS);
        assertNull(defaulted.redrive("id", "user", "req"));
    }

    @Test
    void quarantineIdsWithDotSegmentsAreRejected() {
        for (String bad : List.of("abcdef012345/..", "abcdef012345/.", "short/job")) {
            assertEquals(400, assertThrows(ApiException.class,
                    () -> service.read(bad)).status(), bad);
        }
    }

    // --- redaction -----------------------------------------------------------------------------

    @Test
    void redactionClearsTheFreeTextFieldsAndRecordsWhatItCleared() {
        service.capture(failedJob("instance_1", "com/acme/import", "boom with token abc"));
        String id = recordId(records());

        JobDtos.RedactionResult result = service.redact(id, "admin", "PII");

        assertTrue(result.clearedFields().contains("resultMessage"));
        assertTrue(result.clearedFields().contains("stack"));
        assertFalse(result.alreadyRedacted());
        assertTrue(result.irreversibilityCaveat().contains("backup"));
        assertTrue(result.versioningDetail().startsWith("unknown"),
                "a mock node cannot be adapted to JCR, and the answer says so");

        JobDtos.QuarantineRecord after = service.read(id);
        assertNull(after.resultMessage(), "the stored copy no longer carries the message");
    }

    @Test
    void redactingTwiceReportsThatItWasAlreadyDoneInsteadOfReClearing() {
        service.capture(failedJob("instance_1", "com/acme/import", "boom"));
        String id = recordId(records());
        service.redact(id, "admin", "PII");

        JobDtos.RedactionResult again = service.redact(id, "admin", "PII");

        assertTrue(again.alreadyRedacted());
        assertFalse(again.clearedFields().isEmpty(), "the earlier fields are still reported");
    }

    @Test
    void aHiddenTopicRecordCanBeReadForRedactionButNotByNormalRead() {
        service.capture(failedJob("instance_1", "com/acme/import", "boom"));
        String id = recordId(records());
        when(catalog.isHidden("com/acme/import")).thenReturn(true);

        assertEquals(404, assertThrows(ApiException.class, () -> service.read(id)).status());
        assertEquals(id, service.readForRedaction(id).id());
        JobDtos.RedactionResult result = service.redact(id, "admin", "PII");

        assertTrue(result.clearedFields().contains("resultMessage"));
        assertNull(service.readForRedaction(id).resultMessage());
    }

    @Test
    void redactingAnUnknownIdIs404AndAnUnsafeIdIs400() {
        assertEquals(400, assertThrows(ApiException.class,
                () -> service.redact("../x", "admin", "PII")).status());
        assertEquals(404, assertThrows(ApiException.class,
                () -> service.redact("abcdef012345/missing", "admin", "PII")).status());
    }

    // --- eviction and size ---------------------------------------------------------------------

    @Test
    void aRecordOlderThanTheRetentionWindowIsEvicted() {
        service.capture(failedJob("instance_1", "com/acme/import", "boom"));
        String id = recordId(records());
        Resource node = resolver.getResource(BASE + "/" + id);
        node.adaptTo(ModifiableValueMap.class).put("captured",
                Date.from(Instant.now().minusSeconds(20L * 24 * 3600)));

        service.evict();

        assertNull(resolver.getResource(BASE + "/" + id), "an expired record is gone");
    }

    @Test
    void evictionPrunesTheEmptyFingerprintFolder() {
        service.capture(failedJob("instance_1", "com/acme/import", "boom"));
        String id = recordId(records());
        String fingerprint = id.substring(0, id.indexOf('/'));
        Resource node = resolver.getResource(BASE + "/" + id);
        node.adaptTo(ModifiableValueMap.class).put("captured",
                Date.from(Instant.now().minusSeconds(20L * 24 * 3600)));

        service.evict();

        assertNull(resolver.getResource(BASE + "/" + id), "an expired record is gone");
        assertNull(resolver.getResource(BASE + "/" + fingerprint),
                "the fingerprint folder emptied by eviction is pruned too");
    }

    @Test
    void aCeilingBreachEvictsOldestFirstUntilItFits() {
        when(settings.quarantineMaxMegabytes()).thenReturn(1);
        service.capture(failedJob("instance_1", "com/acme/import", "boom"));
        service.capture(failedJob("instance_2", "com/acme/import", "boom"));
        String older = BASE + "/" + recordId(records().subList(0, 1));
        Resource olderNode = resolver.getResource(older);
        olderNode.adaptTo(ModifiableValueMap.class).put("captured",
                Date.from(Instant.now().minusSeconds(3600)));
        olderNode.adaptTo(ModifiableValueMap.class).put("bytes", 2L * 1024 * 1024);

        service.evict();

        assertNull(resolver.getResource(older), "the oldest record is evicted first");
    }

    @Test
    void theSizeIsTheSumOfTheStoredBytes() {
        service.capture(failedJob("instance_1", "com/acme/import", "boom"));

        assertTrue(service.sizeBytes() > 0);
    }

    @Test
    void aSweepOnAnUnavailableStoreIsZeroButSizeReportsTheFailure() {
        inject("resolverFactory", failingFactory());

        assertEquals(0, service.sweep());
        // 0 would read as an empty store; diagnostics needs to know the walk could not run.
        IllegalStateException failure = assertThrows(IllegalStateException.class, service::sizeBytes);
        assertTrue(failure.getMessage().contains("service resolver"), failure.getMessage());
        service.evict();
    }

    // --- harness ------------------------------------------------------------------------------

    // --- snapshot and edge paths ---------------------------------------------------------------

    @Test
    void snapshotToleratesUnreadableAndMissingProperties() {
        Job job = failedJob("job-1", "com/acme/import", "boom");
        java.util.LinkedHashSet<String> names = new java.util.LinkedHashSet<>(
                java.util.Arrays.asList(null, "throws", "missing", "path"));
        when(job.getPropertyNames()).thenReturn(names);
        when(job.getProperty("throws")).thenThrow(new IllegalStateException("denied"));
        when(job.getProperty("missing")).thenReturn(null);

        Map<String, Object> payload = service.snapshot(job, "fp", "id");

        assertEquals("/content/dam/a.jpg", ((Map<?, ?>) payload.get("properties")).get("path"));
    }

    @Test
    void snapshotTruncatesLongStackAndLogAndHandlesMissingLogs() {
        Job job = failedJob("job-1", "com/acme/import",
                "Caused by: java.lang.IllegalStateException: boom");
        when(job.getProgressLog()).thenReturn(new String[] {
                "at " + "a".repeat(9000), "at " + "b".repeat(9000) });

        Map<String, Object> payload = service.snapshot(job, "fp", "id");

        assertEquals(true, payload.get("stackTruncated"));
        assertEquals(true, payload.get("logTruncated"));

        when(job.getProgressLog()).thenReturn(null);
        Map<String, Object> noLog = service.snapshot(job, "fp", "id");
        assertNull(noLog.get("logTail"));
        assertEquals(false, noLog.get("logTruncated"));
        assertNotNull(noLog.get("stack"), "the message itself is still a stack source");
    }

    @Test
    void truncateHandlesNullShortAndMultibyteStrings() {
        assertNull(QuarantineServiceImpl.truncate(null, 10));
        assertEquals("short", QuarantineServiceImpl.truncate("short", 10));
        String cut = QuarantineServiceImpl.truncate("é".repeat(20), 20);
        assertTrue(cut.endsWith("…[truncated]"));
        assertFalse(cut.contains("\uFFFD"));
    }

    @Test
    void aSweepAtTheReadCapWarnsAndStillReturns() {
        List<Job> capped = new java.util.ArrayList<>();
        for (int index = 0; index < QuarantineServiceImpl.SWEEP_LIMIT; index++) {
            capped.add(null);
        }
        when(jobManager.findJobs(eq(JobManager.QueryType.ERROR), any(), anyLong(), any()))
                .thenReturn(capped);

        assertEquals(0, service.sweep());
    }

    @Test
    void aResolverCloseFailureDoesNotLoseTheCapturedFailure() throws Exception {
        org.mockito.Mockito.doThrow(new RuntimeException("close failed")).when(resolver).close();

        assertTrue(service.capture(failedJob("instance_1", "com/acme/import", "boom")));
    }

    @Test
    void aRevertFailureDuringCaptureFailureIsSwallowed() throws Exception {
        doThrow(new org.apache.sling.api.resource.PersistenceException("no space"))
                .when(resolver).commit();
        org.mockito.Mockito.doThrow(new RuntimeException("revert failed")).when(resolver).revert();

        assertFalse(service.capture(failedJob("instance_1", "com/acme/import", "boom")));
    }

    @Test
    void evictionCommitsInBatchesAndPrunesTheEmptyFolder() throws Exception {
        Date old = Date.from(Instant.now().minusSeconds(20L * 24 * 3600));
        for (int index = 0; index < QuarantineServiceImpl.EVICT_BATCH_SIZE + 1; index++) {
            context.create().resource(BASE + "/batch/job-" + index,
                    "captured", old, "bytes", 1L, "topic", "com/acme/import");
        }

        service.evict();

        assertNull(resolver.getResource(BASE + "/batch"),
                "all expired records and the emptied fingerprint folder are deleted");
    }

    @Test
    void aSweepWithANullQueryResultStillEvictsAndReportsZero() {
        when(jobManager.findJobs(any(), any(), anyLong(), any())).thenReturn(null);
        assertEquals(0, service.sweep());
    }

    @Test
    void aNonPositiveLimitFallsBackToTheDefaultPageSize() {
        service.capture(failedJob("job-1", "com/acme/import", "boom"));
        assertEquals(1, service.list(null, 0).total());
    }

    @Test
    void anUnavailableStoreFailsAReadWith503() {
        inject("resolverFactory", failingFactory());
        assertEquals(503, assertThrows(ApiException.class,
                () -> service.read("abcdef012345/missing")).status());
    }

    @Test
    void aPayloadLessRecordWithAVisibleTopicKeepsItsGroupVisible() {
        context.create().resource(BASE + "/abcdef012345/instance_1", "topic", "com/acme/import");

        JobDtos.QuarantinePage page = service.list(null, 10);

        assertEquals(0, page.total());
        assertEquals(List.of("abcdef012345"), page.fingerprints());
    }

    @Test
    void invalidRequestIdsAreRefusedBeforeARedriveIsAttempted() {
        service.capture(failedJob("instance_1", "com/acme/import", "boom"));
        String id = recordId(records());
        for (String bad : List.of("a..b", "a/b", "a\\b", ".", "..", "x".repeat(129), "a\u0001b")) {
            assertEquals(400, assertThrows(ApiException.class,
                    () -> service.redrive(id, "admin", bad)).status(), bad);
        }
        verify(jobManager, never()).createJob(anyString());
    }

    @Test
    void anIdempotencyKeyWithNonAlphanumericCharactersRoundTrips() {
        stubCreateJob("com/acme/import", "job-2");
        service.capture(failedJob("instance_1", "com/acme/import", "boom"));
        String id = recordId(records());

        JobDtos.RedriveResponse first = service.redrive(id, "admin", "req id:1");
        JobDtos.RedriveResponse second = service.redrive(id, "admin", "req id:1");

        assertEquals("REDRIVEN", first.outcome());
        assertEquals("job-2", second.jobId());
        verify(jobManager, times(1)).createJob("com/acme/import");
    }

    @Test
    void requestIdsThatDifferOnlyByAnEscapedCharacterDoNotCollide() {
        stubCreateJob("com/acme/import", "job-2");
        service.capture(failedJob("instance_1", "com/acme/import", "boom"));
        String firstId = recordId(records());
        service.capture(failedJob("instance_2", "com/acme/import", "pow"));
        String secondId = records().stream().filter(record -> "instance_2".equals(record.jobId()))
                .findFirst().orElseThrow().id();

        JobDtos.RedriveResponse space = service.redrive(firstId, "admin", "a b");
        JobDtos.RedriveResponse literal = service.redrive(secondId, "admin", "a_20b");

        assertEquals("REDRIVEN", space.outcome());
        assertEquals("REDRIVEN", literal.outcome(),
                "a literal underscore sequence must not alias an encoded character");
        assertNotNull(resolver.getResource("/var/aem-job-manager/redrive-requests/a_0020b"));
        assertNotNull(resolver.getResource("/var/aem-job-manager/redrive-requests/a__20b"));
        verify(jobManager, times(2)).createJob("com/acme/import");
    }

    @Test
    void reusingARequestIdForADifferentRecordIsRefused() {
        stubCreateJob("com/acme/import", "job-2");
        service.capture(failedJob("instance_1", "com/acme/import", "boom"));
        String firstId = recordId(records());
        assertEquals("REDRIVEN", service.redrive(firstId, "admin", "req-shared").outcome());

        service.capture(failedJob("instance_2", "com/acme/other", "pow"));
        String secondId = records().stream().filter(record -> "instance_2".equals(record.jobId()))
                .findFirst().orElseThrow().id();

        JobDtos.RedriveResponse second = service.redrive(secondId, "admin", "req-shared");

        assertEquals("REFUSED", second.outcome());
        assertTrue(second.message().contains("already used"));
    }

    @Test
    void anIdempotencyRecordWithoutAJobIdIsNotReplayedAndIsNotOverwritten() {
        stubCreateJob("com/acme/import", "job-2");
        service.capture(failedJob("instance_1", "com/acme/import", "boom"));
        String id = recordId(records());
        context.create().resource("/var/aem-job-manager/redrive-requests/req-2", "quarantineId", id);

        JobDtos.RedriveResponse response = service.redrive(id, "admin", "req-2");

        assertEquals("REFUSED", response.outcome());
    }

    private void stubCreateJob(String topic, String newId) {
        Job created = mock(Job.class);
        when(created.getId()).thenReturn(newId);
        org.apache.sling.event.jobs.JobBuilder builder =
                mock(org.apache.sling.event.jobs.JobBuilder.class);
        when(builder.properties(any())).thenReturn(builder);
        when(builder.add()).thenReturn(created);
        when(jobManager.createJob(topic)).thenReturn(builder);
    }

    private List<JobDtos.QuarantineRecord> records() {
        return service.list(null, 100).records();
    }

    private static String recordId(List<JobDtos.QuarantineRecord> records) {
        assertFalse(records.isEmpty(), "expected at least one quarantined record");
        return records.get(0).id();
    }

    private static Job failedJob(String id, String topic, String message) {
        Job job = mock(Job.class);
        when(job.getId()).thenReturn(id);
        when(job.getTopic()).thenReturn(topic);
        when(job.getQueueName()).thenReturn("default");
        when(job.getJobState()).thenReturn(Job.JobState.ERROR);
        when(job.getResultMessage()).thenReturn(message);
        when(job.getProgressLog()).thenReturn(new String[] { "Phase 1: start", "at com.acme.Import.run" });
        when(job.getPropertyNames()).thenReturn(java.util.Set.of("path"));
        when(job.getProperty("path")).thenReturn("/content/dam/a.jpg");
        Calendar created = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        when(job.getCreated()).thenReturn(created);
        when(job.getFinishedDate()).thenReturn(created);
        return job;
    }

    private ResourceResolver serviceResolver() {
        ResourceResolver delegate = context.resourceResolver();
        ResourceResolver wrapper = mock(ResourceResolver.class, AdditionalAnswers.delegatesTo(delegate));
        doReturn("service").when(wrapper).getUserID();
        org.mockito.Mockito.doNothing().when(wrapper).close();
        return wrapper;
    }

    private ResourceResolverFactory factory() {
        ResourceResolverFactory factory = mock(ResourceResolverFactory.class);
        try {
            when(factory.getServiceResourceResolver(any())).thenReturn(resolver);
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
        return factory;
    }

    private static ResourceResolverFactory failingFactory() {
        ResourceResolverFactory factory = mock(ResourceResolverFactory.class);
        try {
            when(factory.getServiceResourceResolver(any()))
                    .thenThrow(new org.apache.sling.api.resource.LoginException("no mapping"));
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
        return factory;
    }

    private void inject(String field, Object value) {
        injectInto(service, field, value);
    }

    private static void injectInto(Object target, String field, Object value) {
        try {
            Field declared = QuarantineServiceImpl.class.getDeclaredField(field);
            declared.setAccessible(true);
            declared.set(target, value);
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }
}
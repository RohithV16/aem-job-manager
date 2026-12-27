package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.service.impl.ClaimService;
import io.github.rohithv16.aem.jobmanager.service.impl.QuarantineServiceImpl;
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

import java.lang.reflect.Field;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;


/**
 * Quarantine hardening: scoped reads, redaction byte recompute, cancellation
 * , bounded log materialization and CAS claim ownership.
 */
@ExtendWith(AemContextExtension.class)
@SuppressWarnings("unchecked")
class QuarantineFixesTest {

    private static final String BASE = "/var/aem-job-manager/quarantine";

    private final AemContext context = new AemContext();
    private QuarantineServiceImpl service;
    private JobManager jobManager;
    private ResourceResolver resolver;

    @BeforeEach
    void setUp() throws Exception {
        context.create().resource("/var", "jcr:primaryType", "sling:Folder");
        context.create().resource("/var/aem-job-manager", "jcr:primaryType", "sling:Folder");
        context.create().resource(BASE, "jcr:primaryType", "sling:Folder");
        context.create().resource("/var/aem-job-manager/redrive-requests",
                "jcr:primaryType", "sling:Folder");
        resolver = context.resourceResolver();

        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.writeSubservice()).thenReturn("write");
        when(settings.quarantineRetentionDays()).thenReturn(14);
        when(settings.quarantineMaxMegabytes()).thenReturn(64);
        jobManager = mock(JobManager.class);
        TopicCatalog catalog = mock(TopicCatalog.class);
        when(catalog.isOperable(anyString())).thenReturn(true);
        when(catalog.label(anyString())).thenReturn("Import");

        ResourceResolverFactory factory = mock(ResourceResolverFactory.class);
        when(factory.getServiceResourceResolver(any())).thenReturn(resolver);

        service = new QuarantineServiceImpl();
        set("resolverFactory", factory);
        set("settings", settings);
        set("jobManager", jobManager);
        set("catalog", catalog);
    }

    @Test
    void scopedReadReturns404ForAnOutOfScopeRecordIdenticalToAnAbsentOne() throws Exception {
        assertTrue(service.capture(failedJob("instance_1", "com/acme/import", "boom with secret")));
        String id = service.list(null, 10).records().get(0).id();
        JobDtos.Capabilities scoped = new JobDtos.Capabilities("operator", true, true, true, false,
                true, false, false, true, List.of("com/payments/"));
        JobDtos.Capabilities allowed = new JobDtos.Capabilities("operator", true, true, true, false,
                true, false, false, true, List.of("com/acme/"));

        ApiException outOfScope = assertThrows(ApiException.class,
                () -> service.read(id, scoped));
        ApiException absent = assertThrows(ApiException.class,
                () -> service.read("abcdef012345/missing", scoped));

        assertEquals(404, outOfScope.status());
        assertEquals("NOT_FOUND", outOfScope.code());
        assertEquals(absent.code(), outOfScope.code());
        assertEquals(absent.getMessage(), outOfScope.getMessage());
        assertEquals(id, service.read(id, allowed).id());
    }

    @Test
    void redactionRecomputesTheStoredByteSize() throws Exception {
        assertTrue(service.capture(failedJob("instance_1", "com/acme/import",
                "boom " + "x".repeat(500))));
        String id = service.list(null, 10).records().get(0).id();
        long before = service.sizeBytes();

        service.redact(id, "admin", "PII");

        assertTrue(service.sizeBytes() < before,
                "KEY_BYTES must shrink with the redacted payload");
        Resource node = resolver.getResource(BASE + "/" + id);
        String rewritten = node.getValueMap().get("payload", String.class);
        assertEquals((long) rewritten.getBytes(java.nio.charset.StandardCharsets.UTF_8).length,
                node.getValueMap().get("bytes", 0L));
    }

    @Test
    void sweepHonoursCancellationBeforeAnyCapture() {
        AtomicBoolean cancelled = new AtomicBoolean(true);
        Job failed = failedJob("instance_1", "com/acme/import", "boom");
        when(jobManager.findJobs(any(), any(), anyLong(), any())).thenReturn(List.of(failed));

        assertEquals(0, service.sweep(cancelled::get));
        assertEquals(0, service.list(null, 10).total());
    }

    @Test
    void snapshotCapsAnEnormousSingleProgressLogLineBeforeRedaction() {
        String huge = "at " + "a".repeat(1_000_000);
        Job job = failedJob("instance_1", "com/acme/import", "boom");
        when(job.getProgressLog()).thenReturn(new String[] { huge });

        Map<String, Object> payload = service.snapshot(job, "fp", "id");

        assertTrue(((String) payload.get("logTail")).length() <= 8 * 1024);
        assertTrue(Boolean.TRUE.equals(payload.get("logTruncated")));
        assertTrue(((String) payload.get("stack")).length() <= 16 * 1024);
    }

    @Test
    void releasingAnIdempotencyClaimOnlyDeletesTheCallersOwnRecord() throws Exception {
        context.create().resource("/var/aem-job-manager/redrive-requests/req-owned",
                "status", "IN_PROGRESS", ClaimService.KEY_CLAIM_OWNER, "owner-a");
        java.lang.reflect.Method release = QuarantineServiceImpl.class.getDeclaredMethod(
                "releaseIdempotent", String.class, String.class);
        release.setAccessible(true);

        release.invoke(service, "req-owned", "owner-b");
        assertNotNull(resolver.getResource("/var/aem-job-manager/redrive-requests/req-owned"),
                "a different owner must not delete the claim");

        release.invoke(service, "req-owned", "owner-a");
        assertNull(resolver.getResource("/var/aem-job-manager/redrive-requests/req-owned"));
    }

    @Test
    void redriveClaimTransfersOwnerOnStaleReclaimAndPersistsTheCreatedJobId() throws Exception {
        assertTrue(service.capture(failedJob("instance_1", "com/acme/import", "boom")));
        String id = service.list(null, 10).records().get(0).id();
        String claimKey = "req-cas";
        Resource claim = resolver.create(resolver.getResource("/var/aem-job-manager/redrive-requests"),
                claimKey, Map.of("status", "IN_PROGRESS", "quarantineId", id,
                        "created", new Date(System.currentTimeMillis() - 300_000L)));
        resolver.commit();
        assertFalse(claim.getValueMap().containsKey(ClaimService.KEY_CLAIM_OWNER),
                "a legacy claim has no owner token");

        org.apache.sling.event.jobs.JobBuilder builder =
                mock(org.apache.sling.event.jobs.JobBuilder.class);
        Job created = mock(Job.class);
        when(created.getId()).thenReturn("job-2");
        when(jobManager.createJob("com/acme/import")).thenReturn(builder);
        when(builder.properties(any())).thenReturn(builder);
        when(builder.add()).thenReturn(created);

        JobDtos.RedriveResponse response = service.redrive(id, "admin", claimKey);

        assertEquals("REDRIVEN", response.outcome());
        assertEquals("job-2", response.jobId());
        Resource completed = resolver.getResource("/var/aem-job-manager/redrive-requests/" + claimKey);
        assertNotNull(completed);
        assertEquals("COMPLETED", completed.getValueMap().get("status", String.class));
        assertEquals("job-2", completed.getValueMap().get("jobId", String.class));
        assertNotNull(completed.getValueMap().get(ClaimService.KEY_CLAIM_OWNER, String.class),
                "a stale reclaim transfers ownership to the new claimant");
    }

    private static Job failedJob(String id, String topic, String message) {
        Job job = mock(Job.class);
        when(job.getId()).thenReturn(id);
        when(job.getTopic()).thenReturn(topic);
        when(job.getQueueName()).thenReturn("default");
        when(job.getJobState()).thenReturn(Job.JobState.ERROR);
        when(job.getResultMessage()).thenReturn(message);
        when(job.getProgressLog()).thenReturn(new String[] { "Phase 1: start" });
        when(job.getPropertyNames()).thenReturn(java.util.Set.of("path"));
        when(job.getProperty("path")).thenReturn("/content/dam/a.jpg");
        return job;
    }

    private void set(String field, Object value) throws Exception {
        Field declared = QuarantineServiceImpl.class.getDeclaredField(field);
        declared.setAccessible(true);
        declared.set(service, value);
    }
}

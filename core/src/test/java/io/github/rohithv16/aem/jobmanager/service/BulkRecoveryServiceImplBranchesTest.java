package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.audit.AuditService;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.wcm.testing.mock.aem.junit5.AemContext;
import io.wcm.testing.mock.aem.junit5.AemContextExtension;
import org.apache.sling.api.resource.LoginException;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.AdditionalAnswers;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The 503, the empty status and the counting fallbacks.
 *
 * <p>{@link BulkRecoveryServiceImplTest} proves the feature; this class proves the paths that only
 * run when the repository or the audit trail is not there. They matter because a recovery batch is
 * started during an incident, which is exactly when a resolver or the audit store can be missing.
 */
@ExtendWith(AemContextExtension.class)
class BulkRecoveryServiceImplBranchesTest {

    private static final long WAIT_MS = 10_000L;

    private final AemContext context = new AemContext();

    private BulkRecoveryServiceImpl service;
    private JobControlService control;
    private JobManagerSettings settings;
    private AuditService audit;
    private io.github.rohithv16.aem.jobmanager.security.ElevationService elevation;

    @BeforeEach
    void setUp() {
        context.create().resource("/var", "jcr:primaryType", "sling:Folder");
        context.create().resource("/var/aem-job-manager", "jcr:primaryType", "sling:Folder");
        context.create().resource(BulkRecoveryService.BASE_PATH, "jcr:primaryType", "sling:Folder");

        settings = mock(JobManagerSettings.class);
        when(settings.writeSubservice()).thenReturn("write");
        when(settings.maxBulkActions()).thenReturn(25);
        when(settings.bulkRecoveryMaxJobs()).thenReturn(2000);
        when(settings.bulkRecoveryPauseMs()).thenReturn(0);

        control = mock(JobControlService.class);
        when(control.execute(any(), any(), any())).thenAnswer(invocation -> {
            JobDtos.ActionRequest request = invocation.getArgument(0);
            return new JobDtos.ActionResponse(List.of(), true, "ok",
                    new JobDtos.ActionSummary(request.jobIds().size(), 0, 0), false);
        });

        audit = mock(AuditService.class);
        elevation = mock(io.github.rohithv16.aem.jobmanager.security.ElevationService.class);

        service = new BulkRecoveryServiceImpl();
        set("settings", settings);
        set("resolverFactory", factory());
        set("control", control);
        set("audit", audit);
        set("elevation", elevation);
    }

    @AfterEach
    void tearDown() {
        service.deactivate();
    }

    // --- status ----------------------------------------------------------------------------------

    @Test
    void aBlankIdHasNoStatus() {
        assertNull(service.status(null));
        assertNull(service.status("   "));
    }

    @Test
    void anUnavailableResolverMakesStatusAndCancelAnswerNothing() {
        set("resolverFactory", refusingFactory());

        assertNull(service.status("anything"));
        assertFalse(service.cancel("anything"));
    }

    @Test
    void aBatchThatCannotBeRecordedIsRefusedBeforeAnythingRuns() {
        set("resolverFactory", refusingFactory());

        IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> service.start(request("RETRY", List.of("job-1")), admin(), "alice"));

        assertEquals(BulkRecoveryService.STORE_UNAVAILABLE, refused.getMessage());
    }

    // --- counting --------------------------------------------------------------------------------

    @Test
    void aNullOrSummarilessResponseIsCountedRatherThanTrusted() {
        assertEquals(List.of(0, 3, 0, 3), asList(BulkRecoveryServiceImpl.tally(null, 3)));

        JobDtos.ActionResponse empty = new JobDtos.ActionResponse(null, true, "ok");
        assertEquals(List.of(0, 2, 0, 2), asList(BulkRecoveryServiceImpl.tally(empty, 2)));
    }

    @Test
    void outcomesAreBucketedTheSameWayTheInteractivePathCountsThem() {
        assertEquals("applied", BulkRecoveryServiceImpl.outcomeKind("STOPPED"));
        assertEquals("applied", BulkRecoveryServiceImpl.outcomeKind("RETRIED"));
        assertEquals("failed", BulkRecoveryServiceImpl.outcomeKind("ERROR"));
        assertEquals("skipped", BulkRecoveryServiceImpl.outcomeKind("NOT_FOUND"));
        assertEquals("skipped", BulkRecoveryServiceImpl.outcomeKind(null));
    }

    @Test
    void aResponseWithResultsButNoSummaryIsCountedFromTheResults() {
        JobDtos.ActionResponse response = new JobDtos.ActionResponse(List.of(
                outcome("RETRIED"), outcome("NOT_FOUND"), outcome("ERROR")), true, "ok");

        assertEquals(List.of(1, 1, 1, 3), asList(BulkRecoveryServiceImpl.tally(response, 3)));
    }

    // --- the audit trail is optional -------------------------------------------------------------

    @Test
    void aFailingAuditStoreDoesNotFailTheBatch() {
        doThrow(new IllegalStateException("audit down")).when(audit).record(any());

        JobDtos.BulkStatus started = service.start(request("RETRY", List.of("job-1")), admin(), "alice");
        JobDtos.BulkStatus finished = await(started.id());

        assertEquals(BulkRecoveryServiceImpl.DONE, finished.status());
        assertEquals(1, finished.applied());
    }

    @Test
    void anAnonymousCallerIsRecordedAsUnknown() {
        JobDtos.BulkStatus started = service.start(request("RETRY", List.of("job-1")), admin(), "  ");

        assertEquals("unknown", started.createdBy());
        await(started.id());
    }

    @Test
    void aRequestThatArrivedWithoutABodyIsRefusedAsAnUnsupportedAction() {
        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> service.start(null, admin(), "alice"));

        assertEquals(BulkRecoveryService.ACTION_UNSUPPORTED, refused.getMessage());
    }

    @Test
    void duplicateIdsAreCountedOnce() {
        JobDtos.BulkStatus started = service.start(
                request("RETRY", List.of("job-1", "job-1", " job-1 ", "job-2")), admin(), "alice");

        // The chunk executor deduplicates within a chunk; the batch must not promise a total it can
        // never reach, so duplicates are dropped before chunking.
        assertEquals(2, started.total());
        await(started.id());
    }

    @Test
    void anIdThatIsNotTheOneWeMintIsNeverTurnedIntoAPath() {
        // `?id=../elevation/<hash>` would otherwise reach a sibling tree the write user can also
        // write, and `DELETE` would put `cancelled=true` on it.
        assertNull(service.status("../elevation/abc"));
        assertFalse(service.cancel("../elevation/abc"));
        assertNull(service.status("1765670400000-ZZZZZZ"));
        assertNull(service.status("/etc/passwd"));
    }

    @Test
    void retentionRemovesFinishedRecordsAndKeepsRunningOnes() {
        context.create().resource(BulkRecoveryService.BASE_PATH + "/1700000000000-aaaaaa",
                "status", "DONE", "createdAt", new java.util.Date(1_000L),
                "finishedAt", new java.util.Date(2_000L));
        context.create().resource(BulkRecoveryService.BASE_PATH + "/1700000000001-bbbbbb",
                "status", "RUNNING", "createdAt", new java.util.Date(1_000L));

        int removed = service.purgeOlderThan(3_600_000L);

        assertEquals(1, removed);
        assertNull(service.status("1700000000000-aaaaaa"), "the finished record is gone");
        assertNotNull(service.status("1700000000001-bbbbbb"), "a running batch is never removed");
    }

    @Test
    void aBatchStopsBetweenChunksWhenWritesAreDisabledAgain() {
        // read-only mode came back (or the grant lapsed) after the batch was submitted: the
        // remaining chunks must not inherit the capabilities captured at submit time.
        when(settings.readOnlyMode()).thenReturn(true);
        when(settings.allowElevation()).thenReturn(true);
        when(elevation.active("alice")).thenReturn(null);

        JobDtos.BulkStatus started = service.start(request("RETRY", List.of("job-1")), admin(), "alice");
        JobDtos.BulkStatus finished = await(started.id());

        assertEquals(BulkRecoveryServiceImpl.CANCELLED, finished.status());
        assertTrue(finished.message().contains("writes were disabled"));
        org.mockito.Mockito.verify(control, org.mockito.Mockito.never()).execute(any(), any(), any());
    }

    // --- harness ---------------------------------------------------------------------------------

    private static JobDtos.ActionOutcome outcome(String kind) {
        return new JobDtos.ActionOutcome("job-1", "RETRY", kind, null, null, false, true, "OK",
                "FAILED", null, false);
    }

    private static List<Integer> asList(int[] values) {
        return List.of(values[0], values[1], values[2], values[3]);
    }

    private JobDtos.BulkStatus await(String id) {
        long deadline = System.currentTimeMillis() + WAIT_MS;
        while (System.currentTimeMillis() < deadline) {
            JobDtos.BulkStatus status = service.status(id);
            if (status != null && !BulkRecoveryServiceImpl.QUEUED.equals(status.status())
                    && !BulkRecoveryServiceImpl.RUNNING.equals(status.status())) {
                return status;
            }
            try {
                Thread.sleep(10);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        throw new AssertionError("batch " + id + " did not finish: " + service.status(id));
    }

    private static JobDtos.BulkRequest request(String action, List<String> ids) {
        return new JobDtos.BulkRequest(action, ids, "vendor recovered", "recover-test-1");
    }

    private static JobDtos.Capabilities admin() {
        return new JobDtos.Capabilities("admin", true, true, true, true, true, true, true, false, true);
    }

    private ResourceResolverFactory factory() {
        ResourceResolverFactory factory = mock(ResourceResolverFactory.class);
        ResourceResolver wrapper = mock(ResourceResolver.class,
                AdditionalAnswers.delegatesTo(context.resourceResolver()));
        org.mockito.Mockito.doNothing().when(wrapper).close();
        try {
            when(factory.getServiceResourceResolver(any())).thenReturn(wrapper);
        } catch (LoginException exception) {
            throw new IllegalStateException(exception);
        }
        return factory;
    }

    private static ResourceResolverFactory refusingFactory() {
        ResourceResolverFactory factory = mock(ResourceResolverFactory.class);
        try {
            when(factory.getServiceResourceResolver(any()))
                    .thenThrow(new LoginException("no resolver"));
        } catch (LoginException exception) {
            throw new IllegalStateException(exception);
        }
        return factory;
    }

    private void set(String field, Object value) {
        try {
            Field declared = BulkRecoveryServiceImpl.class.getDeclaredField(field);
            declared.setAccessible(true);
            declared.set(service, value);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException(exception);
        }
    }
}

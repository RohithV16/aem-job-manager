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

import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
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
@SuppressWarnings({"java:S5778", "java:S2925"})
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
        doThrow(new IllegalStateException("audit down")).when(audit).append(any());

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
                "status", "RUNNING", "createdAt", new java.util.Date(System.currentTimeMillis()));

        int removed = service.purgeOlderThan(3_600_000L);

        assertEquals(1, removed);
        assertNull(service.status("1700000000000-aaaaaa"), "the finished record is gone");
        JobDtos.BulkStatus running = service.status("1700000000001-bbbbbb");
        assertNotNull(running, "a fresh running batch is never removed");
        assertEquals("RUNNING", running.status());
    }

    @Test
    void anAbandonedRunningRecordIsMarkedAbandonedAfterTwoHours() {
        long created = System.currentTimeMillis() - 3 * 3_600_000L;
        context.create().resource(BulkRecoveryService.BASE_PATH + "/1700000000002-cccccc",
                "status", "RUNNING", "createdAt", new java.util.Date(created));
        context.create().resource(BulkRecoveryService.BASE_PATH + "/1700000000003-dddddd",
                "status", "QUEUED", "createdAt", new java.util.Date(created));

        int removed = service.purgeOlderThan(90L * 86_400_000L);

        assertEquals(0, removed, "within retention the record is kept as evidence");
        assertEquals("ABANDONED", service.status("1700000000002-cccccc").status());
        assertEquals("ABANDONED", service.status("1700000000003-dddddd").status());
        assertTrue(service.status("1700000000002-cccccc").message().contains("recycled"));
    }

    @Test
    void aRunningBatchUpdatedAfterItsFirstWriteIsNotMarkedAbandoned() {
        long old = System.currentTimeMillis() - 3 * 3_600_000L;
        String id = "1700000000005-ffffff";
        context.create().resource(BulkRecoveryService.BASE_PATH + "/" + id,
                "status", "RUNNING", "createdAt", new java.util.Date(old),
                "updated", new java.util.Date(old));

        assertTrue(service.cancel(id), "cancelling writes an update to the record");
        int removed = service.purgeOlderThan(90L * 86_400_000L);

        assertEquals(0, removed, "within retention the record is kept as evidence");
        JobDtos.BulkStatus running = service.status(id);
        assertNotNull(running);
        assertEquals("RUNNING", running.status(),
                "the update advanced lastActivity, so a live batch is not reaped as ABANDONED");
    }

    @Test
    void anAbandonedNonTerminalRecordOlderThanRetentionAgesOut() {
        long created = System.currentTimeMillis() - 40L * 86_400_000L;
        context.create().resource(BulkRecoveryService.BASE_PATH + "/1700000000004-eeeeee",
                "status", "RUNNING", "createdAt", new java.util.Date(created));

        int removed = service.purgeOlderThan(30L * 86_400_000L);

        assertEquals(1, removed, "a non-terminal record past retention must not live forever");
        assertNull(service.status("1700000000004-eeeeee"));
    }

    @Test
    void anExecutorRejectionMarksTheNewRecordFailed() {
        BulkRecoveryServiceImpl rejecting = new BulkRecoveryServiceImpl() {
            @Override
            void submit(Runnable task) {
                throw new java.util.concurrent.RejectedExecutionException("executor shut down");
            }
        };
        set(rejecting, "settings", settings);
        set(rejecting, "resolverFactory", factory());
        set(rejecting, "control", control);
        set(rejecting, "audit", audit);
        set(rejecting, "elevation", elevation);
        try {
            JobDtos.BulkStatus status = rejecting.start(
                    request("RETRY", List.of("job-1")), admin(), "alice");

            assertEquals(BulkRecoveryServiceImpl.FAILED, status.status());
            assertEquals(BulkRecoveryServiceImpl.FAILED, rejecting.status(status.id()).status());
            assertNotNull(rejecting.status(status.id()).finishedAt());
            verify(control, never())
                    .execute(any(), any(), any());
        } finally {
            rejecting.deactivate();
        }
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
        verify(control, never()).execute(any(), any(), any());
    }

    @Test
    void cancellingAnAbandonedBatchIsRefused() {
        String id = "1700000000010-aaaaaa";
        context.create().resource(BulkRecoveryService.BASE_PATH + "/" + id, "status", "ABANDONED");

        assertFalse(service.cancel(id));
        assertEquals("ABANDONED", service.status(id).status());
    }

    @Test
    void missingTimestampsAreReapedAsStale() {
        String running = "1700000000011-bbbbbb";
        String queued = "1700000000012-cccccc";
        String terminal = "1700000000013-dddddd";
        context.create().resource(BulkRecoveryService.BASE_PATH + "/" + running, "status", "RUNNING");
        context.create().resource(BulkRecoveryService.BASE_PATH + "/" + queued, "status", "QUEUED");
        context.create().resource(BulkRecoveryService.BASE_PATH + "/" + terminal, "status", "DONE");

        int removed = service.purgeOlderThan(90L * 86_400_000L);

        assertEquals(1, removed, "a terminal record with no timestamp is stale");
        assertEquals("ABANDONED", service.status(running).status());
        assertEquals("ABANDONED", service.status(queued).status());
        assertNull(service.status(terminal));
    }

    @Test
    void theActiveBatchCapRefusesANewBatchBeforeClaimingOne() {
        for (int index = 0; index < BulkRecoveryServiceImpl.MAX_ACTIVE_BATCHES; index++) {
            context.create().resource(BulkRecoveryService.BASE_PATH + "/active-" + index,
                    "status", "RUNNING");
        }

        IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> service.start(request("RETRY", List.of("job-1")), admin(), "alice"));

        assertEquals(BulkRecoveryServiceImpl.ACTIVE_LIMIT, refused.getMessage());
        verify(control, never())
                .execute(any(), any(), any());
    }

    @Test
    void aQueuedTaskCannotResurrectABatchReapedAsAbandoned() throws Exception {
        java.util.concurrent.atomic.AtomicReference<Runnable> queued =
                new java.util.concurrent.atomic.AtomicReference<>();
        BulkRecoveryServiceImpl capturing = new BulkRecoveryServiceImpl() {
            @Override
            void submit(Runnable task) {
                queued.set(task);
            }
        };
        set(capturing, "settings", settings);
        set(capturing, "resolverFactory", factory());
        set(capturing, "control", control);
        set(capturing, "audit", audit);
        set(capturing, "elevation", elevation);
        try {
            JobDtos.BulkStatus started = capturing.start(
                    request("RETRY", List.of("job-1")), admin(), "alice");
            org.apache.sling.api.resource.Resource node = context.resourceResolver()
                    .getResource(BulkRecoveryService.BASE_PATH + "/" + started.id());
            org.apache.sling.api.resource.ModifiableValueMap values =
                    node.adaptTo(org.apache.sling.api.resource.ModifiableValueMap.class);
            values.put("status", BulkRecoveryServiceImpl.ABANDONED);
            context.resourceResolver().commit();

            queued.get().run();

            assertEquals(BulkRecoveryServiceImpl.ABANDONED, capturing.status(started.id()).status());
            verify(control, never())
                    .execute(any(), any(), any());
        } finally {
            capturing.deactivate();
        }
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
        set(service, field, value);
    }

    private static void set(Object target, String field, Object value) {
        try {
            Field declared = BulkRecoveryServiceImpl.class.getDeclaredField(field);
            declared.setAccessible(true);
            declared.set(target, value);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException(exception);
        }
    }
}

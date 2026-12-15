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
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * T10.7: the runner's arithmetic and its two control surfaces.
 *
 * <p>Chunking is the whole feature, so it is asserted exactly: {@code ceil(n / maxBulkActions)} calls
 * with the right slice sizes, in order. Cancellation is asserted at the only point where it can be
 * honoured - between chunks - and the cap is asserted before a record is claimed.</p>
 *
 * <p>The executor is real and single-threaded; the tests wait for the terminal status rather than
 * sleeping a fixed time, so a slow machine cannot turn a correct runner into a red suite.</p>
 */
@ExtendWith(AemContextExtension.class)
@SuppressWarnings({"java:S2925", "java:S5778"})
class BulkRecoveryServiceImplTest {

    private static final long WAIT_MS = 15_000L;

    private final AemContext context = new AemContext();

    private BulkRecoveryServiceImpl service;
    private JobControlService control;
    private JobManagerSettings settings;
    private AuditService audit;

    /** Every chunk the runner asked for, in order. */
    private final List<List<String>> chunks = new CopyOnWriteArrayList<>();
    private final AtomicInteger failures = new AtomicInteger();
    /** When set, the first chunk blocks until {@link #releaseChunk} runs (for the cancel test). */
    private volatile CountDownLatch reachedFirstChunk;
    private volatile CountDownLatch releaseChunk;
    /** When set, a chunk answers with skipped/failed counts instead of "all applied". */
    private volatile boolean splitSummary;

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
        // One answer for every test: re-stubbing with `when()` would re-run the previous answer
        // with null arguments, so the behaviours are switched by fields instead.
        doAnswer(invocation -> {
            JobDtos.ActionRequest request = invocation.getArgument(0);
            chunks.add(new ArrayList<>(request.jobIds()));
            if (reachedFirstChunk != null && chunks.size() == 1) {
                reachedFirstChunk.countDown();
                releaseChunk.await(10, TimeUnit.SECONDS);
            }
            if (failures.getAndDecrement() > 0) {
                throw new IllegalStateException("chunk refused");
            }
            if (splitSummary) {
                return new JobDtos.ActionResponse(List.of(), true, "ok",
                        new JobDtos.ActionSummary(request.jobIds().size() - 2, 1, 1), false);
            }
            return response(request.jobIds().size());
        }).when(control).execute(any(), any(), any());
        audit = mock(AuditService.class);

        service = new BulkRecoveryServiceImpl();
        set("settings", settings);
        set("resolverFactory", factory());
        set("control", control);
        set("audit", audit);
    }

    @AfterEach
    void tearDown() {
        service.deactivate();
    }

    // --- chunking --------------------------------------------------------------------------------

    @Test
    void aBatchIsSplitIntoChunksOfMaxBulkActions() {
        List<String> ids = ids(60);

        JobDtos.BulkStatus started = service.start(request("RETRY", ids), admin(), "alice");
        JobDtos.BulkStatus finished = await(started.id());

        assertEquals(BulkRecoveryServiceImpl.DONE, finished.status());
        assertEquals(60, finished.total());
        assertEquals(60, finished.processed());
        assertEquals(60, finished.applied());
        assertEquals(3, chunks.size(), "ceil(60 / 25) = 3 requests");
        assertEquals(List.of(25, 25, 10), chunks.stream().map(List::size).toList());
        assertEquals(ids, chunks.stream().flatMap(List::stream).toList(),
                "every id is sent exactly once, in order");
    }

    @Test
    void anUnknownBatchHasNoStatus() {
        assertNull(service.status("no-such-batch"));
    }

    @Test
    void aBatchOfExactlyOneChunkMakesOneCall() {
        JobDtos.BulkStatus started = service.start(request("STOP", ids(25)), admin(), "alice");
        await(started.id());

        assertEquals(1, chunks.size());
    }

    @Test
    void appliedSkippedAndFailedComeFromTheChunksOwnSummaries() {
        splitSummary = true;

        JobDtos.BulkStatus finished = await(service.start(request("RETRY", ids(4)), admin(), "alice").id());

        assertEquals(4, finished.processed());
        assertEquals(2, finished.applied());
        assertEquals(1, finished.skipped());
        assertEquals(1, finished.failed());
    }

    // --- cancellation ----------------------------------------------------------------------------

    @Test
    void aCancelAfterTheFirstChunkStopsFurtherCalls() throws Exception {
        List<String> ids = ids(60);
        // The cancel lands while the first chunk is in flight, which is the only place it can be
        // honoured: the chunk finishes, the next one never starts.
        reachedFirstChunk = new CountDownLatch(1);
        releaseChunk = new CountDownLatch(1);

        JobDtos.BulkStatus started = service.start(request("RETRY", ids), admin(), "alice");
        assertTrue(reachedFirstChunk.await(10, TimeUnit.SECONDS),
                "the runner should reach its first chunk");
        assertTrue(service.cancel(started.id()), "a running batch accepts a cancel");
        releaseChunk.countDown();

        JobDtos.BulkStatus finished = await(started.id());

        assertEquals(BulkRecoveryServiceImpl.CANCELLED, finished.status());
        assertEquals(1, chunks.size(), "the chunk in flight finished; the next one never started");
        assertEquals(25, finished.processed());
        assertTrue(finished.message().contains("Cancelled after"), finished.message());
    }

    @Test
    void cancellingAFinishedBatchChangesNothing() {
        JobDtos.BulkStatus finished = await(service.start(request("RETRY", ids(2)), admin(), "alice").id());

        assertFalse(service.cancel(finished.id()));
        assertEquals(BulkRecoveryServiceImpl.DONE, service.status(finished.id()).status());
    }

    @Test
    void cancellingAnUnknownBatchIsFalse() {
        assertFalse(service.cancel("no-such-batch"));
    }

    // --- bounds and validation -------------------------------------------------------------------

    @Test
    void moreIdsThanTheCapIsRefusedBeforeARecordIsClaimed() {
        when(settings.bulkRecoveryMaxJobs()).thenReturn(5);

        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> service.start(request("RETRY", ids(6)), admin(), "alice"));

        assertEquals(BulkRecoveryService.TOO_LARGE, refused.getMessage());
        assertTrue(chunks.isEmpty(), "nothing was claimed and nothing ran");
    }

    @Test
    void anUnsupportedActionIsRefused() {
        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> service.start(request("DELETE", ids(1)), admin(), "alice"));

        assertEquals(BulkRecoveryService.ACTION_UNSUPPORTED, refused.getMessage());
        assertTrue(chunks.isEmpty());
    }

    @Test
    void aScheduleIsNotBatched() {
        // SCHEDULE needs a per-job timestamp, which a batch does not carry.
        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> service.start(request("SCHEDULE", ids(1)), admin(), "alice"));

        assertEquals(BulkRecoveryService.ACTION_UNSUPPORTED, refused.getMessage());
    }

    @Test
    void anEmptySelectionIsRefused() {
        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> service.start(request("RETRY", List.of()), admin(), "alice"));

        assertEquals(BulkRecoveryService.IDS_REQUIRED, refused.getMessage());
    }

    @Test
    void aChunkThatThrowsIsCountedAsFailedAndTheBatchContinues() {
        failures.set(1);

        JobDtos.BulkStatus finished = await(service.start(request("RETRY", ids(30)), admin(), "alice").id());

        assertEquals(BulkRecoveryServiceImpl.DONE, finished.status());
        assertEquals(2, chunks.size(), "a refused chunk does not abandon the remaining jobs");
        assertEquals(25, finished.failed());
        assertEquals(30, finished.processed());
    }

    @Test
    void aBatchWhereEveryChunkFailsIsFailed() {
        failures.set(2);

        JobDtos.BulkStatus finished = await(service.start(request("RETRY", ids(2)), admin(), "alice").id());

        assertEquals(BulkRecoveryServiceImpl.FAILED, finished.status());
        assertTrue(finished.message().startsWith("No chunk could be executed"), finished.message());
    }

    @Test
    void theClaimRecordCarriesTheCreatorAndTheCount() {
        JobDtos.BulkStatus started = service.start(request("REQUEUE", ids(30)), admin(), "alice");

        JobDtos.BulkStatus read = service.status(started.id());
        assertNotNull(read);
        assertEquals("alice", read.createdBy());
        assertEquals("REQUEUE", read.action());
        assertEquals(30, read.total());
        await(started.id());
    }

    @Test
    void aChunkIsNotGivenARequestIdTheExecutorWouldValidateAsAUuid() {
        // `JobControlService.execute` reads ActionRequest.requestId as an idempotency key and refuses
        // anything that is not a UUID. A batch chunk is never replayed, so it must send none - the
        // batch id belongs in the audit context, where it is free-form.
        java.util.List<JobDtos.ActionRequest> sent = new java.util.concurrent.CopyOnWriteArrayList<>();
        doAnswer(invocation -> {
            sent.add(invocation.getArgument(0));
            return response(2);
        }).when(control).execute(any(), any(), any());

        await(service.start(request("RETRY", ids(2)), admin(), "alice").id());

        assertEquals(1, sent.size());
        assertNull(sent.get(0).requestId());
        assertFalse(sent.get(0).dryRunRequested());
    }

    @Test
    void anOperatorBatchPassesTheCallersCapabilitiesThrough() {
        JobDtos.Capabilities operator = new JobDtos.Capabilities("operator", true, true, true, false,
                true, false, false, false, true);

        await(service.start(request("RETRY", ids(2)), operator, "bob").id());

        // The safety property: the runner never invents capabilities, it replays the caller's.
        verify(control, atLeastOnce())
                .execute(any(), org.mockito.ArgumentMatchers.eq(operator), any());
    }

    // --- harness ---------------------------------------------------------------------------------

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

    private static List<String> ids(int count) {
        return IntStream.rangeClosed(1, count).mapToObj(index -> "job-" + index).toList();
    }

    private static JobDtos.BulkRequest request(String action, List<String> ids) {
        return new JobDtos.BulkRequest(action, ids, "vendor recovered", "recover-test-1");
    }

    private static JobDtos.ActionResponse response(int size) {
        return new JobDtos.ActionResponse(List.of(), true, "ok",
                new JobDtos.ActionSummary(size, 0, 0), false);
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

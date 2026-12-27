package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.service.impl.QueueHealthServiceImpl;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.apache.sling.event.jobs.JobManager;
import org.apache.sling.event.jobs.Queue;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The board before anyone sampled, and the board after a broken JobManager: both must say so
 * rather than render an empty, healthy-looking queue list.
 */
class QueueHealthServiceBoardTest {

    private final AtomicLong clock = new AtomicLong(1_700_000_000_000L);

    @Test
    void aBoardThatHasNeverBeenSampledSamplesOnDemandAndReportsAnUnreadableJobManager() throws Exception {
        JobManager jobManager = mock(JobManager.class);
        when(jobManager.getQueues()).thenReturn(null);
        QueueHealthService service = service(jobManager, settings(300_000L));

        QueueHealthService.Board board = service.board();

        assertTrue(board.stale());
        assertEquals("UNKNOWN", board.sloState());
        assertTrue(board.notes().get(0).contains("no queue collection"), board.notes().get(0));
        assertEquals(0L, board.sampleDurationMs());
        assertTrue(service.healthRows().isEmpty(), "no rows is not a breach");
        assertFalse(service.stalledAny());
    }

    @Test
    void concurrentBoardReadsCoalesceIntoASingleSample() throws Exception {
        JobManager jobManager = mock(JobManager.class);
        java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger samples =
                new java.util.concurrent.atomic.AtomicInteger();
        when(jobManager.getQueues()).thenAnswer(invocation -> {
            samples.incrementAndGet();
            entered.countDown();
            release.await(2, java.util.concurrent.TimeUnit.SECONDS);
            return List.of();
        });
        QueueHealthService service = service(jobManager, settings(300_000L));
        java.util.concurrent.ExecutorService pool =
                java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            java.util.concurrent.Future<QueueHealthService.Board> first =
                    pool.submit(service::board);
            assertTrue(entered.await(1, java.util.concurrent.TimeUnit.SECONDS));
            java.util.concurrent.Future<QueueHealthService.Board> second =
                    pool.submit(service::board);
            Thread.sleep(100);
            release.countDown();
            first.get(2, java.util.concurrent.TimeUnit.SECONDS);
            second.get(2, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(1, samples.get(), "the second reader must reuse the in-flight sample");
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void aSampleAfterAJobManagerFailureRecordsTheUnknownBoard() throws Exception {
        JobManager jobManager = mock(JobManager.class);
        when(jobManager.getQueues()).thenThrow(new IllegalStateException("job manager sleeping"));
        QueueHealthService service = service(jobManager, settings(300_000L));

        ((QueueHealthServiceImpl) service).sample();

        QueueHealthService.Board board = service.board();
        assertEquals("UNKNOWN", board.sloState());
        assertTrue(board.notes().get(0).contains("could not enumerate queues"), board.notes().get(0));
        assertTrue(board.notes().get(0).contains("IllegalStateException"), board.notes().get(0));
    }

    @Test
    void aNullQueueCollectionIsAlsoUnknown() throws Exception {
        JobManager jobManager = mock(JobManager.class);
        when(jobManager.getQueues()).thenReturn(null);
        QueueHealthService service = service(jobManager, settings(300_000L));

        ((QueueHealthServiceImpl) service).sample();

        assertTrue(service.board().notes().get(0).contains("no queue collection"),
                service.board().notes().get(0));
    }

    @Test
    void anonymousQueuesAreSkippedAndAQueueThatCannotBeDescribedDoesNotBreakTheSample() throws Exception {
        Queue named = mock(Queue.class);
        when(named.getName()).thenReturn("default");
        when(named.getStatistics()).thenThrow(new IllegalStateException("statistics unavailable"));
        Queue unnamed = mock(Queue.class);
        when(unnamed.getName()).thenReturn(null);
        JobManager jobManager = mock(JobManager.class);
        when(jobManager.getQueues()).thenReturn(Arrays.asList(null, unnamed, named));
        QueueHealthService service = service(jobManager, settings(300_000L));

        ((QueueHealthServiceImpl) service).sample();

        QueueHealthService.Board board = service.board();
        assertFalse(board.stale());
        assertEquals(1, board.queues().size(),
                "the null and nameless queues are skipped, the named one is still described");
    }

    @Test
    void aFreshBoardIsServedFromTheCacheAndAnOldOneIsSampledAgain() throws Exception {
        JobManager jobManager = mock(JobManager.class);
        when(jobManager.getQueues()).thenReturn(List.of());
        QueueHealthService service = service(jobManager, settings(300_000L));

        ((QueueHealthServiceImpl) service).sample();
        assertFalse(service.board().stale(), "a sample inside the window is fresh");

        clock.addAndGet(10 * 60_000L);
        QueueHealthService.Board refreshed = service.board();
        assertFalse(refreshed.stale(), "an expired cache is refreshed before the board is returned");
        assertEquals(0L, refreshed.ageMs());
    }

    @Test
    void theSloAndTheStaleBoundHaveHardFloorsAndFallBackWhenSettingsFail() throws Exception {
        JobManagerSettings broken = mock(JobManagerSettings.class);
        when(broken.queueWaitSloMs()).thenReturn(0L);
        when(broken.queueBoardStaleAfterSeconds()).thenThrow(new IllegalStateException("no config"));
        QueueHealthService service = service(mock(JobManager.class), broken);

        assertEquals(1_000L, service.sloMs(), "a configured zero SLO is not a valid target");
        assertEquals(180_000L, service.board().staleAfterMs(),
                "an unreadable stale bound falls back to the documented three minutes");
        assertNotNull(service.board().generatedAt());

        JobManagerSettings low = mock(JobManagerSettings.class);
        when(low.queueWaitSloMs()).thenReturn(500L);
        when(low.queueBoardStaleAfterSeconds()).thenReturn(5);
        assertEquals(1_000L, service(mock(JobManager.class), low).sloMs());
        assertEquals(30_000L, service(mock(JobManager.class), low).board().staleAfterMs(),
                "a five second stale bound is below the floor");
    }

    private QueueHealthService service(JobManager jobManager, JobManagerSettings settings)
            throws Exception {
        QueueHealthService service = new QueueHealthServiceImpl() {
            @Override
            public long now() {
                return clock.get();
            }
        };
        inject(service, "jobManager", jobManager);
        inject(service, "settings", settings);
        return service;
    }

    private static JobManagerSettings settings(long slo) {
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.queueWaitSloMs()).thenReturn(slo);
        when(settings.queueBoardStaleAfterSeconds()).thenReturn(180);
        return settings;
    }

    private static void inject(Object target, String field, Object value) throws Exception {
        Class<?> type = target.getClass();
        while (type != null) {
            try {
                Field declared = type.getDeclaredField(field);
                declared.setAccessible(true);
                declared.set(target, value);
                return;
            } catch (NoSuchFieldException missing) {
                type = type.getSuperclass();
            }
        }
        throw new NoSuchFieldException(field);
    }
}

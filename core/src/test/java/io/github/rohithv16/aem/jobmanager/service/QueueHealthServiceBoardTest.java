package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.service.impl.ConsoleMetricsImpl;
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
    void aBoardThatHasNeverBeenSampledIsUnknownAndSaysWhy() throws Exception {
        QueueHealthService service = service(mock(JobManager.class), settings(300_000L));

        QueueHealthService.Board board = service.board();

        assertTrue(board.stale());
        assertEquals("UNKNOWN", board.sloState());
        assertTrue(board.notes().get(0).contains("has not been sampled yet"), board.notes().get(0));
        assertEquals(0L, board.sampleDurationMs());
        assertTrue(service.healthRows().isEmpty(), "no rows is not a breach");
        assertFalse(service.stalledAny());
    }

    @Test
    void aSampleAfterAJobManagerFailureRecordsTheUnknownBoard() throws Exception {
        JobManager jobManager = mock(JobManager.class);
        when(jobManager.getQueues()).thenThrow(new IllegalStateException("job manager sleeping"));
        QueueHealthService service = service(jobManager, settings(300_000L));

        service.sample();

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

        service.sample();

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

        service.sample();

        QueueHealthService.Board board = service.board();
        assertFalse(board.stale());
        assertEquals(1, board.queues().size(),
                "the null and nameless queues are skipped, the named one is still described");
    }

    @Test
    void aFreshBoardIsServedFromTheCacheAndAnOldOneIsMarkedStale() throws Exception {
        JobManager jobManager = mock(JobManager.class);
        when(jobManager.getQueues()).thenReturn(List.of());
        QueueHealthService service = service(jobManager, settings(300_000L));

        service.sample();
        assertFalse(service.board().stale(), "a sample inside the window is fresh");

        clock.addAndGet(10 * 60_000L);
        QueueHealthService.Board stale = service.board();
        assertTrue(stale.stale(), "a board older than the stale bound admits its age");
        assertTrue(stale.ageMs() > 0);
    }

    @Test
    void theSloAndTheStaleBoundHaveHardFloorsAndFallBackWhenSettingsFail() throws Exception {
        JobManagerSettings broken = mock(JobManagerSettings.class);
        when(broken.queueWaitSloMs()).thenReturn(0L);
        when(broken.queueBoardStaleAfterSeconds()).thenThrow(new IllegalStateException("no config"));
        when(broken.metricsIntervalSeconds()).thenThrow(new IllegalStateException("no config"));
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
        inject(service, "metrics", new ConsoleMetricsImpl());
        return service;
    }

    private static JobManagerSettings settings(long slo) {
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.queueWaitSloMs()).thenReturn(slo);
        when(settings.queueBoardStaleAfterSeconds()).thenReturn(180);
        when(settings.metricsIntervalSeconds()).thenReturn(60);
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

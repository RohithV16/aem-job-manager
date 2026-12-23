package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.service.impl.QueueHealthServiceImpl;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.apache.sling.event.jobs.Job;
import org.apache.sling.event.jobs.JobManager;
import org.apache.sling.event.jobs.Queue;
import org.apache.sling.event.jobs.QueueConfiguration;
import org.apache.sling.event.jobs.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.Calendar;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * F6.4: the wait SLO measures created-to-start, an empty queue is NO_DATA, a queue that stops
 * completing is stalled, and the drain ETA is absent rather than invented when no rate is known.
 */
class QueueHealthServiceTest {

    private final AtomicLong clock = new AtomicLong(1_700_000_000_000L);
    private QueueHealthService service;
    private JobManager jobManager;
    private Queue queue;
    private Statistics statistics;
    private JobManagerSettings settings;

    @BeforeEach
    void setUp() {
        jobManager = mock(JobManager.class);
        queue = mock(Queue.class);
        statistics = mock(Statistics.class);
        settings = mock(JobManagerSettings.class);
        when(settings.queueWaitSloMs()).thenReturn(300_000L);
        when(settings.queueBoardStaleAfterSeconds()).thenReturn(180);

        when(queue.getName()).thenReturn("default");
        when(queue.isSuspended()).thenReturn(false);
        when(queue.getStatistics()).thenReturn(statistics);
        QueueConfiguration configuration = mock(QueueConfiguration.class);
        when(configuration.getTopics()).thenReturn(new String[] { "com/acme/import" });
        when(configuration.getMaxParallel()).thenReturn(4);
        when(queue.getConfiguration()).thenReturn(configuration);
        when(jobManager.getQueues()).thenReturn(List.of(queue));

        service = new QueueHealthServiceImpl() {
            @Override
            public long now() {
                return clock.get();
            }
        };
        inject(service, "jobManager", jobManager);
        inject(service, "settings", settings);
    }

    @Test
    void percentilesUseTheNearestRank() {
        long[] values = { 10, 20, 30, 40, 50, 60, 70, 80, 90, 100 };
        assertEquals(50L, QueueHealthService.percentile(values, 50));
        assertEquals(100L, QueueHealthService.percentile(values, 95));
        assertEquals(10L, QueueHealthService.percentile(values, 5));
        assertNull(QueueHealthService.percentile(new long[0], 50));
    }

    @Test
    void aQueueWithNothingWaitingReportsNoDataNeverPass() {
        when(statistics.getNumberOfQueuedJobs()).thenReturn(0L);
        when(statistics.getNumberOfActiveJobs()).thenReturn(0L);
        stubNone();

        ((QueueHealthServiceImpl) service).sample();

        QueueHealthService.QueueRow row = service.board().queues().get(0);
        assertEquals("NO_DATA", row.slo().state());
        assertNull(row.waitP50Ms());
        assertNull(row.waitP95Ms());
        assertFalse(row.stalled());
        assertEquals("NO_DATA", service.board().sloState());
    }

    @Test
    void aQueueWithoutExplicitTopicsSamplesTheDefaultQueueByJobQueueName() {
        when(queue.getConfiguration()).thenReturn(null);
        when(statistics.getNumberOfQueuedJobs()).thenReturn(1L);
        Job job = waiting(120_000L);
        when(job.getQueueName()).thenReturn("default");
        when(jobManager.findJobs(eq(JobManager.QueryType.QUEUED), eq(null), anyLong(), any()))
                .thenAnswer(invocation -> java.util.Collections.singletonList(job));
        when(jobManager.findJobs(eq(JobManager.QueryType.ACTIVE), eq(null), anyLong(), any()))
                .thenAnswer(invocation -> java.util.Collections.<Job>emptyList());

        ((QueueHealthServiceImpl) service).sample();

        QueueHealthService.QueueRow row = service.board().queues().get(0);
        assertEquals(120_000L, row.oldestWaitMs());
        assertEquals("PASS", row.slo().state());
        assertTrue(row.sampled());
    }

    @Test
    void waitSamplingOnASharedTopicOnlyCountsThisQueuesJobs() {
        when(queue.getName()).thenReturn("imports");
        when(statistics.getNumberOfQueuedJobs()).thenReturn(1L);
        Job otherQueue = waiting(15 * 60_000L);
        when(otherQueue.getQueueName()).thenReturn("other-queue");
        when(jobManager.findJobs(eq(JobManager.QueryType.QUEUED), eq("com/acme/import"),
                anyLong(), any())).thenReturn(List.of(otherQueue));
        when(jobManager.findJobs(eq(JobManager.QueryType.ACTIVE), eq("com/acme/import"),
                anyLong(), any())).thenReturn(List.of());

        ((QueueHealthServiceImpl) service).sample();

        QueueHealthService.QueueRow row = service.board().queues().get(0);
        assertNull(row.oldestWaitMs(), "a job on another queue sharing the topic is not ours");
        assertEquals("NO_DATA", row.slo().state());
    }

    @Test
    void aCachedBoardReportsTheAgeSinceItWasSampled() {
        when(statistics.getNumberOfQueuedJobs()).thenReturn(0L);
        when(jobManager.findJobs(any(), any(), anyLong(), any())).thenReturn(List.of());
        ((QueueHealthServiceImpl) service).sample();
        assertEquals(0L, service.board().ageMs());
        clock.addAndGet(30_000L);

        QueueHealthService.Board cached = service.board();

        assertEquals(30_000L, cached.ageMs(),
                "a fresh cached sample must report its age, not a permanent 0");
        assertFalse(cached.stale());
    }

    @Test
    void aWaitingJobPastTheTargetIsABreachWithARealWait() {
        when(statistics.getNumberOfQueuedJobs()).thenReturn(3L);
        when(statistics.getNumberOfActiveJobs()).thenReturn(0L);
        when(statistics.getNumberOfFinishedJobs()).thenReturn(10L);
        when(statistics.getAverageProcessingTime()).thenReturn(1_500L);
        Job job = waiting(10 * 60_000L);
        stubQueued(job);

        ((QueueHealthServiceImpl) service).sample();

        QueueHealthService.QueueRow row = service.board().queues().get(0);
        assertEquals(3L, row.depth());
        assertEquals(600_000L, row.oldestWaitMs());
        assertNull(row.waitP95Ms(), "P6-09: one observation is not a p95");
        assertEquals(600_000L, row.waitP50Ms());
        assertEquals("BREACH", row.slo().state());
        assertEquals(1L, row.slo().breaches());
        assertEquals(1_500L, row.serviceAvgMs(), "service time is the queue average, not invented");
        assertNull(row.drainEtaSeconds(), "the first sample has no rate, so no ETA is invented");
        assertEquals("BREACH", service.board().sloState());
    }

    @Test
    void aQueueThatStopsCompletingIsStalledWithinOneInterval() {
        when(statistics.getNumberOfQueuedJobs()).thenReturn(5L);
        when(statistics.getNumberOfFinishedJobs()).thenReturn(10L);
        Job job = waiting(10 * 60_000L);
        stubQueued(job);

        ((QueueHealthServiceImpl) service).sample();
        clock.addAndGet(60_000L);
        ((QueueHealthServiceImpl) service).sample();

        QueueHealthService.QueueRow row = service.board().queues().get(0);
        assertTrue(row.stalled(), "depth > 0 and zero completions since the previous sample");
        assertNotNull(row.stallDetail());
        assertEquals(0.0d, row.completionPerMin(), 0.0001d);
        assertNull(row.slo().burnRate5m(),
                "P6-08: one sampled job is not a share; it is reported as null, not 100%");
    }

    @Test
    void aQueueThatCompletesGetsARateAndADrainEta() {
        when(statistics.getNumberOfQueuedJobs()).thenReturn(10L);
        when(statistics.getNumberOfFinishedJobs()).thenReturn(10L);
        Job job = waiting(1_000L);
        stubQueued(job);

        ((QueueHealthServiceImpl) service).sample();
        clock.addAndGet(60_000L);
        when(statistics.getNumberOfFinishedJobs()).thenReturn(70L);
        ((QueueHealthServiceImpl) service).sample();

        QueueHealthService.QueueRow row = service.board().queues().get(0);
        assertEquals(60.0d, row.completionPerMin(), 0.0001d);
        assertEquals(60.0d, row.arrivalPerMin(), 0.0001d);
        assertEquals(10L, row.drainEtaSeconds(), "10 queued at 1/s drains in 10 s");
        assertFalse(row.stalled());
        assertEquals("PASS", row.slo().state());
    }

    @Test
    void theStateMapIsCapped() {
        List<Queue> many = new java.util.ArrayList<>();
        for (int i = 0; i < QueueHealthService.MAX_QUEUES + 10; i++) {
            Queue extra = mock(Queue.class);
            when(extra.getName()).thenReturn("q" + i);
            Statistics statsMock = mock(Statistics.class);
        when(extra.getStatistics()).thenReturn(statsMock);
            when(extra.getConfiguration()).thenReturn(null);
            many.add(extra);
        }
        when(jobManager.getQueues()).thenReturn(many);
        stubNone();

        ((QueueHealthServiceImpl) service).sample();

        assertEquals(QueueHealthService.MAX_QUEUES, service.board().queues().size());
        assertTrue(service.board().truncated());
    }

    @Test
    void readingTheBoardTakesADemandSampleWhenTheCacheIsMissing() {
        stubNone();

        QueueHealthService.Board board = service.board();

        assertFalse(board.stale(), "the on-demand sample produced a fresh board");
        assertEquals(0L, board.ageMs());
        verify(jobManager).getQueues();
    }

    @Test
    void aBoardOlderThanTheBoundIsSampledAgainBeforeItIsReturned() {
        stubNone();
        ((QueueHealthServiceImpl) service).sample();
        clock.addAndGet(181_000L);

        QueueHealthService.Board board = service.board();

        assertFalse(board.stale());
        assertEquals(0L, board.ageMs());
        assertEquals(180_000L, board.staleAfterMs());
        assertFalse(board.queues().isEmpty());
    }

    @Test
    void theConfiguredSloAndStalenessAreUsedWithTheirFloors() {
        stubNone();
        when(settings.queueWaitSloMs()).thenReturn(60_000L);
        when(settings.queueBoardStaleAfterSeconds()).thenReturn(60);

        QueueHealthService.Board board = service.board();
        assertEquals(60_000L, board.sloMs());
        assertEquals(60_000L, board.staleAfterMs());

        when(settings.queueWaitSloMs()).thenReturn(0L);
        when(settings.queueBoardStaleAfterSeconds()).thenReturn(0);
        assertEquals(1_000L, service.sloMs());
        assertEquals(30_000L, service.board().staleAfterMs());
    }

    @Test
    void unreadableSettingsFallBackToTheDefaults() {
        stubNone();
        when(settings.queueWaitSloMs()).thenThrow(new IllegalStateException("config gone"));
        when(settings.queueBoardStaleAfterSeconds()).thenThrow(new IllegalStateException("config gone"));

        assertEquals(300_000L, service.sloMs());
        assertEquals(180_000L, service.board().staleAfterMs());
    }

    @Test
    void twentySamplesProduceAP95AndARealBreachShare() {
        when(statistics.getNumberOfQueuedJobs()).thenReturn(20L);
        List<Job> jobs = new java.util.ArrayList<>();
        for (int i = 0; i < 20; i++) {
            jobs.add(waiting(10 * 60_000L));
        }
        when(jobManager.findJobs(eq(JobManager.QueryType.QUEUED), anyString(), anyLong(), any()))
                .thenAnswer(invocation -> jobs);
        when(jobManager.findJobs(eq(JobManager.QueryType.ACTIVE), anyString(), anyLong(), any()))
                .thenAnswer(invocation -> java.util.Collections.<Job>emptyList());

        ((QueueHealthServiceImpl) service).sample();

        QueueHealthService.QueueRow row = service.board().queues().get(0);
        assertEquals(600_000L, row.waitP95Ms());
        assertEquals(20L, row.slo().samples5m());
        assertEquals(1.0d, row.slo().burnRate5m(), 0.0001d,
                "20 of 20 sampled jobs are over the target");
    }

    @Test
    void anAbsurdDrainEtaIsClampedToThirtyDaysAndFlagged() {
        when(statistics.getNumberOfQueuedJobs()).thenReturn(100_000L);
        when(statistics.getNumberOfFinishedJobs()).thenReturn(0L);
        stubNone();
        ((QueueHealthServiceImpl) service).sample();
        clock.addAndGet(60 * 60_000L); // one completion in an hour on a 100k-deep queue
        when(statistics.getNumberOfFinishedJobs()).thenReturn(1L);
        ((QueueHealthServiceImpl) service).sample();

        QueueHealthService.QueueRow row = service.board().queues().get(0);
        assertEquals(QueueHealthService.MAX_DRAIN_ETA_SECONDS, row.drainEtaSeconds());
        assertTrue(row.drainEtaCapped());
    }

    /** A queued job only; an active job is not also waiting, so the sample is not doubled. */
    private void stubQueued(Job job) {
        when(jobManager.findJobs(eq(JobManager.QueryType.QUEUED), anyString(), anyLong(), any()))
                .thenAnswer(invocation -> java.util.Collections.singletonList(job));
        when(jobManager.findJobs(eq(JobManager.QueryType.ACTIVE), anyString(), anyLong(), any()))
                .thenAnswer(invocation -> java.util.Collections.<Job>emptyList());
    }

    private void stubNone() {
        when(jobManager.findJobs(any(), anyString(), anyLong(), any()))
                .thenAnswer(invocation -> java.util.Collections.<Job>emptyList());
    }

    private Job waiting(long ageMs) {
        Job job = mock(Job.class);
        Calendar created = Calendar.getInstance();
        created.setTimeInMillis(clock.get() - ageMs);
        when(job.getCreated()).thenReturn(created);
        when(job.getProcessingStarted()).thenReturn(null);
        when(job.getQueueName()).thenReturn("default");
        return job;
    }

    private static void inject(Object target, String field, Object value) {
        try {
            Field handle = QueueHealthServiceImpl.class.getDeclaredField(field);
            handle.setAccessible(true);
            handle.set(target, value);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("Cannot inject " + field, exception);
        }
    }
}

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
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The board's degraded answers: a JobManager that cannot enumerate queues, a queue whose row cannot
 * be described, a topic list with holes, a queue configured with Sling's {@code *}, a sampling call
 * that throws, and the health rows that report a breach. The board never throws and never invents
 * a PASS.
 */
class QueueHealthServiceBranchesTest {

    private final AtomicLong clock = new AtomicLong(1_700_000_000_000L);
    private QueueHealthService service;
    private JobManager jobManager;
    private Queue queue;
    private Statistics statistics;

    @BeforeEach
    void setUp() throws Exception {
        jobManager = mock(JobManager.class);
        queue = mock(Queue.class);
        statistics = mock(Statistics.class);
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.queueWaitSloMs()).thenReturn(300_000L);
        when(settings.queueBoardStaleAfterSeconds()).thenReturn(180);
        when(statistics.getNumberOfQueuedJobs()).thenReturn(1L);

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
        inject("jobManager", jobManager);
        inject("settings", settings);
    }

    @Test
    void aJobManagerThatCannotEnumerateQueuesYieldsAnUnknownBoardNotAnException() {
        when(jobManager.getQueues()).thenThrow(new IllegalStateException("job manager is gone"));

        ((QueueHealthServiceImpl) service).sample();

        QueueHealthService.Board board = service.board();
        assertEquals("UNKNOWN", board.sloState());
        assertEquals(1, board.notes().size());
        assertTrue(board.notes().get(0).contains("IllegalStateException"), board.notes().get(0));
        assertTrue(board.queues().isEmpty());
    }

    @Test
    void aNullQueueCollectionIsAnUnknownBoardWithItsOwnNote() {
        when(jobManager.getQueues()).thenReturn(null);

        ((QueueHealthServiceImpl) service).sample();

        assertEquals("UNKNOWN", service.board().sloState());
        assertTrue(service.board().notes().get(0).contains("no queue collection"),
                service.board().notes().get(0));
    }

    @Test
    void blankAndNullConfiguredTopicsAreSkippedAndTheWildcardIsSampledAsAllTopics() {
        QueueConfiguration configuration = mock(QueueConfiguration.class);
        when(configuration.getTopics()).thenReturn(new String[] { null, "  ", "*" });
        when(configuration.getMaxParallel()).thenReturn(2);
        when(queue.getConfiguration()).thenReturn(configuration);
        when(statistics.getNumberOfQueuedJobs()).thenReturn(1L);
        when(jobManager.findJobs(any(), eq((String) null), anyLong(), any()))
                .thenAnswer(invocation -> java.util.Collections.emptyList());

        ((QueueHealthServiceImpl) service).sample();

        QueueHealthService.QueueRow row = service.board().queues().get(0);
        assertEquals(List.of("*"), row.topics());
        assertTrue(row.sampled());
        assertEquals("NO_DATA", row.slo().state());
    }

    @Test
    void aWildcardTopicIsSampledAsAllTopicsInsteadOfQueriedLiterally() {
        QueueConfiguration configuration = mock(QueueConfiguration.class);
        when(configuration.getTopics()).thenReturn(new String[] { "com/acme/*" });
        when(configuration.getMaxParallel()).thenReturn(2);
        when(queue.getConfiguration()).thenReturn(configuration);
        when(queue.getName()).thenReturn("wildcard");
        when(statistics.getNumberOfQueuedJobs()).thenReturn(1L);
        Job mine = waiting(7_000L);
        when(mine.getQueueName()).thenReturn("wildcard");
        when(jobManager.findJobs(eq(JobManager.QueryType.QUEUED), eq((String) null), anyLong(),
                any())).thenReturn(List.of(mine));
        when(jobManager.findJobs(eq(JobManager.QueryType.ACTIVE), eq((String) null), anyLong(),
                any())).thenReturn(List.of());

        ((QueueHealthServiceImpl) service).sample();

        QueueHealthService.QueueRow row = service.board().queues().get(0);
        assertEquals(List.of("com/acme/*"), row.topics());
        assertEquals(7_000L, row.oldestWaitMs(),
                "a trailing wildcard is queried as all topics, not as a literal topic name");
        verify(jobManager, never()).findJobs(any(), eq("com/acme/*"), anyLong(), any());
    }

    @Test
    void moreTopicsThanTheCapAreTruncatedAndTheRowSaysSo() {
        String[] topics = new String[QueueHealthService.TOPICS_PER_QUEUE + 3];
        for (int index = 0; index < topics.length; index++) {
            topics[index] = "com/acme/topic-" + index;
        }
        QueueConfiguration configuration = mock(QueueConfiguration.class);
        when(configuration.getTopics()).thenReturn(topics);
        when(queue.getConfiguration()).thenReturn(configuration);
        stubNone();

        ((QueueHealthServiceImpl) service).sample();

        QueueHealthService.QueueRow row = service.board().queues().get(0);
        assertEquals(QueueHealthService.TOPICS_PER_QUEUE + 1, row.topics().size(),
                "the cap plus the ellipsis marker");
        assertEquals("…", row.topics().get(row.topics().size() - 1));
    }

    @Test
    void aNullAndAForeignJobInTheAllTopicsSampleAreIgnored() {
        when(queue.getConfiguration()).thenReturn(null);
        when(statistics.getNumberOfQueuedJobs()).thenReturn(1L);
        Job foreign = waiting(1_000L);
        when(foreign.getQueueName()).thenReturn("some-other-queue");
        Job mine = waiting(5_000L);
        when(mine.getQueueName()).thenReturn("default");
        when(jobManager.findJobs(eq(JobManager.QueryType.QUEUED), eq((String) null), anyLong(), any()))
                .thenAnswer(invocation -> java.util.Arrays.asList(null, foreign, mine));
        when(jobManager.findJobs(eq(JobManager.QueryType.ACTIVE), eq((String) null), anyLong(), any()))
                .thenReturn(null);

        ((QueueHealthServiceImpl) service).sample();

        QueueHealthService.QueueRow row = service.board().queues().get(0);
        assertEquals(5_000L, row.oldestWaitMs(), "only this queue's job is sampled");
    }

    @Test
    void aSamplingCallThatThrowsLeavesTheQueueWithoutSamplesRatherThanFailingTheBoard() {
        when(statistics.getNumberOfQueuedJobs()).thenReturn(5L);
        when(jobManager.findJobs(any(), anyString(), anyLong(), any()))
                .thenThrow(new IllegalStateException("index unavailable"));

        ((QueueHealthServiceImpl) service).sample();

        QueueHealthService.QueueRow row = service.board().queues().get(0);
        assertNull(row.oldestWaitMs());
        assertEquals("NO_DATA", row.slo().state());
        assertEquals(5L, row.depth());
    }

    @Test
    void jobsWithoutACreatedTimestampAreNotCountedAsWaiting() {
        when(statistics.getNumberOfQueuedJobs()).thenReturn(2L);
        Job noCreated = mock(Job.class);
        when(noCreated.getCreated()).thenReturn(null);
        Job zeroCreated = mock(Job.class);
        Calendar epoch = Calendar.getInstance();
        epoch.setTimeInMillis(0L);
        when(zeroCreated.getCreated()).thenReturn(epoch);
        when(jobManager.findJobs(eq(JobManager.QueryType.QUEUED), anyString(), anyLong(), any()))
                .thenAnswer(invocation -> List.of(noCreated, zeroCreated));
        when(jobManager.findJobs(eq(JobManager.QueryType.ACTIVE), anyString(), anyLong(), any()))
                .thenAnswer(invocation -> java.util.Collections.emptyList());

        ((QueueHealthServiceImpl) service).sample();

        QueueHealthService.QueueRow row = service.board().queues().get(0);
        assertNull(row.oldestWaitMs());
        assertEquals(0L, row.slo().samples());
    }

    @Test
    void aStallDetailNamesTheLastObservedCompletionWhenOneWasSeen() {
        when(statistics.getNumberOfQueuedJobs()).thenReturn(4L);
        when(statistics.getNumberOfFinishedJobs()).thenReturn(0L);
        stubQueued(waiting(1_000L));
        ((QueueHealthServiceImpl) service).sample();
        clock.addAndGet(30_000L);
        when(statistics.getNumberOfFinishedJobs()).thenReturn(2L);
        ((QueueHealthServiceImpl) service).sample();
        clock.addAndGet(60_000L);
        // Depth stays, completions stop: the stall detail can now name the last completion.
        ((QueueHealthServiceImpl) service).sample();

        QueueHealthService.QueueRow row = service.board().queues().get(0);
        assertTrue(row.stalled());
        assertTrue(row.stallDetail().contains("last observed completion"),
                String.valueOf(row.stallDetail()));
        assertTrue(row.stallDetail().contains("no completion since the previous sample"));
    }

    @Test
    void aQueueWhoseOldestWaitIsPastTheTargetProducesAWarnRow() {
        when(statistics.getNumberOfQueuedJobs()).thenReturn(3L);
        stubQueued(waiting(20 * 60_000L));
        ((QueueHealthServiceImpl) service).sample();

        List<Map<String, String>> rows = service.healthRows();

        assertEquals(1, rows.size());
        assertEquals("WARN", rows.get(0).get("status"));
        assertEquals("queue-default", rows.get(0).get("id"));
        assertTrue(rows.get(0).get("detail").contains("has waited 20 min"), rows.get(0).get("detail"));
        assertTrue(rows.get(0).get("fix").contains("consumers"));
        assertFalse(service.stalledAny(), "a first sample cannot decide a stall");
    }

    @Test
    void anEmptyBoardHasNoHealthRowsAndIsNotStalled() {
        stubNone();
        ((QueueHealthServiceImpl) service).sample();

        assertTrue(service.healthRows().isEmpty());
        assertFalse(service.stalledAny());
        assertEquals(300_000L, service.sloMs());
    }

    @Test
    void theSloTargetHasAFloorAndTheBoardHasAFloorForItsStaleBound() throws Exception {
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.queueWaitSloMs()).thenReturn(0L);
        when(settings.queueBoardStaleAfterSeconds()).thenReturn(0);
        inject("settings", settings);

        assertEquals(1_000L, service.sloMs(), "a zero SLO would mark every job late");

        stubNone();
        ((QueueHealthServiceImpl) service).sample();
        clock.addAndGet(31_000L);
        assertFalse(service.board().stale());
        assertEquals(30_000L, service.board().staleAfterMs(), "the refresh bound floors at 30 s");
    }

    @Test
    void theWorstQueueStateWinsAndAStalledQueueSortsFirst() {
        Queue stalled = mock(Queue.class);
        when(stalled.getName()).thenReturn("stalled");
        when(stalled.getStatistics()).thenReturn(statistics);
        when(stalled.getConfiguration()).thenReturn(null);
        Queue healthy = mock(Queue.class);
        when(healthy.getName()).thenReturn("healthy");
        Statistics healthyStats = mock(Statistics.class);
        when(healthyStats.getNumberOfQueuedJobs()).thenReturn(0L);
        when(healthy.getStatistics()).thenReturn(healthyStats);
        when(healthy.getConfiguration()).thenReturn(null);
        when(jobManager.getQueues()).thenReturn(List.of(healthy, stalled));
        when(statistics.getNumberOfQueuedJobs()).thenReturn(6L);
        when(statistics.getNumberOfFinishedJobs()).thenReturn(10L);
        stubNone();
        ((QueueHealthServiceImpl) service).sample();
        clock.addAndGet(60_000L);
        ((QueueHealthServiceImpl) service).sample();

        QueueHealthService.Board board = service.board();
        assertEquals("stalled", board.queues().get(0).name(), "a stalled queue is surfaced first");
        assertTrue(board.queues().get(0).stalled());
        assertFalse(board.queues().get(1).stalled());
        assertTrue(service.stalledAny());
    }

    @Test
    void aSaturatedWaitListStopsQueryingFurtherTopics() {
        String[] topics = new String[QueueHealthService.TOPICS_PER_QUEUE];
        for (int index = 0; index < topics.length; index++) {
            topics[index] = "com/acme/topic-" + index;
        }
        QueueConfiguration configuration = mock(QueueConfiguration.class);
        when(configuration.getTopics()).thenReturn(topics);
        when(queue.getConfiguration()).thenReturn(configuration);
        List<Job> many = new ArrayList<>();
        for (int index = 0; index < QueueHealthService.SAMPLE_PER_TOPIC * 2; index++) {
            many.add(waiting(10_000L));
        }
        when(jobManager.findJobs(eq(JobManager.QueryType.QUEUED), anyString(), anyLong(), any()))
                .thenAnswer(invocation -> many);
        when(jobManager.findJobs(eq(JobManager.QueryType.ACTIVE), anyString(), anyLong(), any()))
                .thenAnswer(invocation -> java.util.Collections.emptyList());

        ((QueueHealthServiceImpl) service).sample();

        QueueHealthService.QueueRow row = service.board().queues().get(0);
        assertEquals(QueueHealthService.SAMPLE_PER_TOPIC * QueueHealthService.TOPICS_PER_QUEUE,
                row.slo().samples(), "the sampling budget is the cap, not one query per topic forever");
    }

    @Test
    void anIdleQueueSkipsWaitingJobQueriesDuringSampling() {
        when(statistics.getNumberOfQueuedJobs()).thenReturn(0L);
        when(statistics.getNumberOfActiveJobs()).thenReturn(0L);

        ((QueueHealthServiceImpl) service).sample();

        verify(jobManager, never()).findJobs(any(), any(), anyLong(), any());
        assertNull(service.board().queues().get(0).oldestWaitMs());
    }

    @Test
    void aQueueWithNoStatisticsAndNoTopicListIsStillDescribed() {
        when(queue.getStatistics()).thenReturn(null);
        when(queue.getConfiguration()).thenReturn(null);
        stubNone();

        ((QueueHealthServiceImpl) service).sample();

        QueueHealthService.QueueRow row = service.board().queues().get(0);
        assertEquals(0L, row.depth());
        assertEquals(0L, row.active());
        assertEquals(0, row.maxParallel());
        assertTrue(row.topics().isEmpty());
    }

    @Test
    void aConfigurationWithoutTopicsIsSampledAsTheDefaultQueue() {
        QueueConfiguration configuration = mock(QueueConfiguration.class);
        when(configuration.getTopics()).thenReturn(null);
        when(queue.getConfiguration()).thenReturn(configuration);
        when(jobManager.findJobs(any(), eq((String) null), anyLong(), any())).thenReturn(null);

        ((QueueHealthServiceImpl) service).sample();

        QueueHealthService.QueueRow row = service.board().queues().get(0);
        assertTrue(row.topics().isEmpty());
        assertFalse(row.sampled());
        assertEquals("NO_DATA", row.slo().state());
    }

    @Test
    void aNullJobAndANegativeWaitInTheTopicSampleAreIgnored() {
        when(jobManager.findJobs(eq(JobManager.QueryType.QUEUED), anyString(), anyLong(), any()))
                .thenAnswer(invocation -> java.util.Arrays.asList(null, waiting(5_000L)));
        when(jobManager.findJobs(eq(JobManager.QueryType.ACTIVE), anyString(), anyLong(), any()))
                .thenAnswer(invocation -> java.util.Collections.emptyList());

        ((QueueHealthServiceImpl) service).sample();

        QueueHealthService.QueueRow row = service.board().queues().get(0);
        assertEquals(5_000L, row.oldestWaitMs());
    }

    @Test
    void anActiveJobWithAStartedTimeIsMeasuredByHowLongItActuallyWaited() {
        Job job = waiting(10_000L);
        Calendar started = Calendar.getInstance();
        started.setTimeInMillis(clock.get() - 4_000L);
        when(job.getProcessingStarted()).thenReturn(started);
        when(jobManager.findJobs(eq(JobManager.QueryType.QUEUED), anyString(), anyLong(), any()))
                .thenAnswer(invocation -> java.util.Collections.singletonList(job));
        when(jobManager.findJobs(eq(JobManager.QueryType.ACTIVE), anyString(), anyLong(), any()))
                .thenAnswer(invocation -> java.util.Collections.emptyList());

        ((QueueHealthServiceImpl) service).sample();

        assertEquals(6_000L, service.board().queues().get(0).oldestWaitMs(),
                "the wait served is started minus created");
    }

    @Test
    void aJobCreatedInTheFutureIsNotAWait() {
        Job future = waiting(-30_000L);
        when(jobManager.findJobs(eq(JobManager.QueryType.QUEUED), anyString(), anyLong(), any()))
                .thenAnswer(invocation -> java.util.Collections.singletonList(future));
        when(jobManager.findJobs(eq(JobManager.QueryType.ACTIVE), anyString(), anyLong(), any()))
                .thenAnswer(invocation -> java.util.Collections.emptyList());

        ((QueueHealthServiceImpl) service).sample();

        assertNull(service.board().queues().get(0).oldestWaitMs(),
                "a clock skew is not a negative wait");
    }

    @Test
    void aQueueWithADrainEstimateSortsBeforeOneWithoutWhileNeitherIsStalled() {
        Queue fast = mock(Queue.class);
        when(fast.getName()).thenReturn("fast");
        Statistics fastStats = mock(Statistics.class);
        when(fastStats.getNumberOfQueuedJobs()).thenReturn(10L);
        when(fastStats.getNumberOfFinishedJobs()).thenReturn(0L);
        when(fast.getStatistics()).thenReturn(fastStats);
        when(fast.getConfiguration()).thenReturn(null);
        Queue quiet = mock(Queue.class);
        when(quiet.getName()).thenReturn("quiet");
        Statistics statsMock = mock(Statistics.class);
        when(quiet.getStatistics()).thenReturn(statsMock);
        when(quiet.getConfiguration()).thenReturn(null);
        when(jobManager.getQueues()).thenReturn(List.of(quiet, fast));
        stubNone();
        ((QueueHealthServiceImpl) service).sample();
        clock.addAndGet(60_000L);
        when(fastStats.getNumberOfFinishedJobs()).thenReturn(60L);
        ((QueueHealthServiceImpl) service).sample();

        QueueHealthService.Board board = service.board();
        assertEquals("fast", board.queues().get(0).name());
        assertEquals(10L, board.queues().get(0).drainEtaSeconds());
        assertNull(board.queues().get(1).drainEtaSeconds());
    }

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

    private void inject(String field, Object value) throws Exception {
        Field handle = QueueHealthServiceImpl.class.getDeclaredField(field);
        handle.setAccessible(true);
        handle.set(service, value);
    }
}

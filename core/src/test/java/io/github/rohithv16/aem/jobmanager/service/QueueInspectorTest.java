package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.service.impl.QueueInspectorImpl;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import org.apache.sling.event.jobs.Job;
import org.apache.sling.event.jobs.JobManager;
import org.apache.sling.event.jobs.Queue;
import org.apache.sling.event.jobs.QueueConfiguration;
import org.apache.sling.event.jobs.Statistics;
import org.apache.sling.settings.SlingSettingsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * "Why is this job not running?" may only restate what the platform reports. Each case asserts the
 * sentence chosen - suspended, no handler, pinned to another instance, behind other work - and that
 * an unreadable queue produces {@code null} instead of an invented cause.
 */
class QueueInspectorTest {

    private QueueInspector inspector;
    private JobManager jobManager;
    private TopicCatalog catalog;
    private SlingSettingsService slingSettings;

    @BeforeEach
    void setUp() throws Exception {
        inspector = new QueueInspectorImpl();
        jobManager = mock(JobManager.class);
        catalog = mock(TopicCatalog.class);
        slingSettings = mock(SlingSettingsService.class);
        when(slingSettings.getSlingId()).thenReturn("instance-a");
        when(catalog.handlersKnown()).thenReturn(false);

        set("jobManager", jobManager);
        set("catalog", catalog);
        set("slingSettings", slingSettings);
    }

    @Test
    void noJobOrNoQueueNameIsNotAnAnswer() {
        assertNull(inspector.inspect((Job) null));

        Job unnamed = mock(Job.class);
        when(unnamed.getQueueName()).thenReturn(null);
        assertNull(inspector.inspect(unnamed));

        assertNull(inspector.inspect(null, "topic", null, null));
    }

    @Test
    void anUnknownQueueIsNotAnAnswer() {
        when(jobManager.getQueue("queue")).thenReturn(null);
        when(jobManager.getQueues()).thenReturn(List.of());

        assertNull(inspector.inspect("queue", "topic", null, null));
    }

    @Test
    void aQueueThatOnlyAppearsInTheEnumerationIsStillFound() {
        Queue queue = queue("queue", false, 0, 0);
        when(jobManager.getQueue("queue")).thenReturn(null);
        when(jobManager.getQueues()).thenReturn(Arrays.asList(null, queue));

        assertNotNull(inspector.inspect("queue", "topic", null, null));
    }

    @Test
    void aQueueThatThrowsOnTheDirectLookupIsRetriedThroughTheEnumeration() {
        Queue queue = queue("queue", false, 0, 0);
        when(jobManager.getQueue(anyString())).thenThrow(new IllegalStateException("registry down"));
        when(jobManager.getQueues()).thenReturn(List.of(queue));

        assertNull(inspector.inspect("queue", "topic", null, null),
                "an exception in the lookup leaves no queue to describe");
    }

    @Test
    void aSuspendedQueueIsTheStatedCause() {
        Queue queue = queue("queue", true, 5, 0);
        when(jobManager.getQueue("queue")).thenReturn(queue);

        JobDtos.QueueState state = inspector.inspect("queue", "topic", null, null);

        assertTrue(state.suspended());
        assertTrue(state.explanation().contains("suspended"), state.explanation());
        assertEquals(5, state.pending());
    }

    @Test
    void aTopicWithNoRegisteredHandlerIsStatedAsSuch() {
        Queue queue = queue("queue", false, 0, 0);
        when(jobManager.getQueue("queue")).thenReturn(queue);
        when(catalog.handlersKnown()).thenReturn(true);
        when(catalog.handlerTopics()).thenReturn(Set.of("com/acme/other"));

        JobDtos.QueueState state = inspector.inspect("queue", "com/acme/import", null, null);

        assertTrue(state.noHandler());
        assertTrue(state.explanation().contains("no registered job consumer"), state.explanation());
    }

    @Test
    void aTopicThatDoesHaveAHandlerIsNotReportedAsUnhandled() {
        Queue queue = queue("queue", false, 0, 0);
        when(jobManager.getQueue("queue")).thenReturn(queue);
        when(catalog.handlersKnown()).thenReturn(true);
        when(catalog.handlerTopics()).thenReturn(Set.of("com/acme/import"));

        JobDtos.QueueState state = inspector.inspect("queue", "com/acme/import", null, null);

        assertFalse(state.noHandler());
        assertNull(state.explanation(), "nothing is wrong, so nothing is explained");
    }

    @Test
    void aHandlerLookupThatThrowsIsNotEvidenceOfAMissingHandler() {
        Queue queue = queue("queue", false, 0, 0);
        when(jobManager.getQueue("queue")).thenReturn(queue);
        when(catalog.handlersKnown()).thenReturn(true);
        when(catalog.handlerTopics()).thenThrow(new IllegalStateException("bundle stopping"));

        JobDtos.QueueState state = inspector.inspect("queue", "com/acme/import", null, null);

        assertFalse(state.noHandler(), "a failed lookup is not proof that nobody handles the topic");
    }

    @Test
    void aJobPinnedToAnotherInstanceSaysSo() {
        Queue queue = queue("queue", false, 0, 0);
        when(jobManager.getQueue("queue")).thenReturn(queue);

        JobDtos.QueueState state = inspector.inspect("queue", "topic", "instance-b", null);

        assertTrue(state.explanation().contains("Assigned to instance"), state.explanation());
        assertEquals("instance-b", state.targetInstance());
    }

    @Test
    void aJobPinnedToThisInstanceHasNothingToExplain() {
        Queue queue = queue("queue", false, 0, 0);
        when(jobManager.getQueue("queue")).thenReturn(queue);

        assertNull(inspector.inspect("queue", "topic", "instance-a", null).explanation());
        assertNull(inspector.inspect("queue", "topic", "  ", null).explanation(),
                "a blank target is not a pin");
    }

    @Test
    void anUnreadableLocalInstanceDoesNotInventAPin() {
        Queue queue = queue("queue", false, 0, 0);
        when(jobManager.getQueue("queue")).thenReturn(queue);
        when(slingSettings.getSlingId()).thenThrow(new IllegalStateException("settings gone"));

        assertTrue(inspector.inspect("queue", "topic", "instance-b", null).explanation()
                .contains("instance-b"), "without a local id, any pin is reported as a fact");
    }

    @Test
    void queueDepthIsStatedInSingularAndPlural() {
        Queue empty = queue("queue", false, 1, 0);
        when(jobManager.getQueue("queue")).thenReturn(empty);
        assertTrue(inspector.inspect("queue", "topic", null, null).explanation()
                .contains("1 job ahead of it"), "one waiting job is not '1 jobs'");

        Queue idle = queue("queue2", false, 2, 0);
        when(jobManager.getQueue("queue2")).thenReturn(idle);
        assertTrue(inspector.inspect("queue2", "topic", null, null).explanation()
                .contains("2 jobs ahead of it"));

        Queue busy = queue("queue3", false, 1, 1);
        when(jobManager.getQueue("queue3")).thenReturn(busy);
        assertTrue(inspector.inspect("queue3", "topic", null, null).explanation()
                .contains("Waiting behind 1 other job"));

        Queue busierQueue = busy4(3, 2);
        when(jobManager.getQueue("queue4")).thenReturn(busierQueue);
        assertTrue(inspector.inspect("queue4", "topic", null, null).explanation()
                .contains("Waiting behind 3 other jobs"));
    }

    @Test
    void aQueueWithNoStatisticsAndNoConfigurationStillAnswers() {
        Queue queue = mock(Queue.class);
        when(queue.getName()).thenReturn("queue");
        when(queue.isSuspended()).thenReturn(false);
        when(queue.getStatistics()).thenReturn(null);
        when(queue.getConfiguration()).thenReturn(null);
        when(jobManager.getQueue("queue")).thenReturn(queue);

        JobDtos.QueueState state = inspector.inspect("queue", "topic", null, null);

        assertEquals(0, state.pending());
        assertEquals(0, state.active());
        assertEquals(List.of(), state.topics());
        assertNull(state.explanation());
    }

    @Test
    void configurationValuesAreCopiedAndBlankTopicsAreDropped() {
        Queue queue = mock(Queue.class);
        QueueConfiguration configuration = mock(QueueConfiguration.class);
        when(configuration.getTopics()).thenReturn(new String[] {"com/acme/import", " ", null});
        when(configuration.getMaxParallel()).thenReturn(4);
        when(configuration.getMaxRetries()).thenReturn(3);
        when(configuration.getRetryDelayInMs()).thenReturn(1_000L);
        when(queue.getName()).thenReturn("queue");
        when(queue.isSuspended()).thenReturn(false);
        when(queue.getConfiguration()).thenReturn(configuration);
        when(jobManager.getQueue("queue")).thenReturn(queue);

        JobDtos.QueueState state = inspector.inspect("queue", "topic", null, null);

        assertEquals(List.of("com/acme/import"), state.topics());
        assertEquals(4, state.maxParallel());
        assertEquals(3, state.maxRetries());
        assertEquals(1_000L, state.retryDelayMs());
    }

    @Test
    void aQueueThatCannotBeReadIsNotDescribed() {
        Queue queue = mock(Queue.class);
        when(queue.getName()).thenReturn("queue");
        when(queue.isSuspended()).thenThrow(new IllegalStateException("registry gone"));
        when(jobManager.getQueue("queue")).thenReturn(queue);

        assertNull(inspector.inspect("queue", "topic", null, null));
    }

    @Test
    void isSuspendedIsFalseForEverythingItCannotRead() {
        assertFalse(inspector.isSuspended(null));

        Job unnamed = mock(Job.class);
        when(unnamed.getQueueName()).thenReturn(null);
        assertFalse(inspector.isSuspended(unnamed));

        Job job = job("queue");
        when(jobManager.getQueue("queue")).thenReturn(null);
        assertFalse(inspector.isSuspended(job));

        Queue failing = mock(Queue.class);
        when(failing.isSuspended()).thenThrow(new IllegalStateException("gone"));
        when(jobManager.getQueue("queue")).thenReturn(failing);
        assertFalse(inspector.isSuspended(job), "an unreadable queue is not suspended");

        Queue suspended = mock(Queue.class);
        when(suspended.isSuspended()).thenReturn(true);
        when(jobManager.getQueue("queue")).thenReturn(suspended);
        assertTrue(inspector.isSuspended(job));
    }

    @Test
    void theJobOverloadDescribesTheQueueItSitsIn() {
        Job job = job("queue");
        when(job.getTopic()).thenReturn("com/acme/import");
        when(job.getTargetInstance()).thenReturn(null);
        when(job.getCreatedInstance()).thenReturn("instance-a");
        Queue queue = queue("queue", false, 0, 0);
        when(jobManager.getQueue("queue")).thenReturn(queue);

        JobDtos.QueueState state = inspector.inspect(job);

        assertNotNull(state);
        assertEquals("instance-a", state.createdInstance());
    }

    @Test
    void allQueuesSkipsNullsAndUnreadableEntries() {
        Queue good = queue("queue", false, 0, 0);
        Queue unnamed = mock(Queue.class);
        when(unnamed.getName()).thenReturn(null);
        when(jobManager.getQueues()).thenReturn(Arrays.asList(null, unnamed, good));

        List<JobDtos.QueueState> states = inspector.all();

        assertEquals(1, states.size());
        assertEquals("queue", states.get(0).name());
    }

    @Test
    void allQueuesAnswersEmptyWhenTheJobManagerCannotEnumerate() {
        when(jobManager.getQueues()).thenReturn(null);
        assertTrue(inspector.all().isEmpty());

        when(jobManager.getQueues()).thenThrow(new IllegalStateException("stopping"));
        assertTrue(inspector.all().isEmpty());
    }

    @Test
    void aRemotePinTakesPrecedenceOverMissingLocalHandlers() {
        Queue queue = queue("queue", false, 0, 0);
        when(jobManager.getQueue("queue")).thenReturn(queue);
        when(catalog.handlersKnown()).thenReturn(true);
        when(catalog.handlerTopics()).thenReturn(Set.of("com/acme/other"));

        JobDtos.QueueState state = inspector.inspect("queue", "com/acme/import", "instance-b", null);

        assertTrue(state.explanation().contains("Assigned to instance"), state.explanation());
        assertFalse(state.noHandler(),
                "a missing local consumer is not evidence about a remote instance");
        org.mockito.Mockito.verify(catalog, org.mockito.Mockito.never()).handlerTopics();
    }

    @Test
    void allQueuesReusesEachResolvedQueueInsteadOfEnumeratingAgain() {
        Queue first = queue("queue-1", false, 0, 0);
        Queue second = queue("queue-2", false, 1, 0);
        when(jobManager.getQueues()).thenReturn(List.of(first, second));

        List<JobDtos.QueueState> states = inspector.all();

        assertEquals(2, states.size());
        org.mockito.Mockito.verify(jobManager, org.mockito.Mockito.never()).getQueue(org.mockito.ArgumentMatchers.anyString());
        org.mockito.Mockito.verify(jobManager, org.mockito.Mockito.times(1)).getQueues();
    }

    // --- fixtures -------------------------------------------------------------------------------

    private static Job job(String queueName) {
        Job job = mock(Job.class);
        when(job.getQueueName()).thenReturn(queueName);
        when(job.getId()).thenReturn("job-1");
        return job;
    }

    private static Queue queue(String name, boolean suspended, long pending, long active) {
        Queue queue = mock(Queue.class);
        Statistics statistics = mock(Statistics.class);
        QueueConfiguration configuration = mock(QueueConfiguration.class);
        when(queue.getName()).thenReturn(name);
        when(queue.isSuspended()).thenReturn(suspended);
        when(queue.getStatistics()).thenReturn(statistics);
        when(statistics.getNumberOfQueuedJobs()).thenReturn(pending);
        when(statistics.getNumberOfActiveJobs()).thenReturn(active);
        when(queue.getConfiguration()).thenReturn(configuration);
        when(configuration.getTopics()).thenReturn(new String[] {"com/acme/import"});
        return queue;
    }

    private static Queue busy4(long pending, long active) {
        return queue("queue4", false, pending, active);
    }

    private void set(String field, Object value) throws Exception {
        Field declared = QueueInspectorImpl.class.getDeclaredField(field);
        declared.setAccessible(true);
        declared.set(inspector, value);
    }
}

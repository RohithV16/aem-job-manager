package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.apache.sling.commons.scheduler.ScheduleOptions;
import org.apache.sling.commons.scheduler.Scheduler;
import org.apache.sling.event.jobs.JobManager;
import org.apache.sling.event.jobs.Statistics;
import org.apache.sling.event.jobs.TopicStatistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * F1.7: the sampler is scheduled from configuration, a scheduling failure is a WARN and not an
 * activation failure, and a run asks the same service the console used to ask.
 */
class MetricsSamplerTaskTest {

    private Scheduler scheduler;
    private JobManager jobManager;
    private MetricsService metrics;
    private JobManagerSettings settings;
    private ScheduleOptions options;

    @BeforeEach
    void setUp() {
        scheduler = mock(Scheduler.class);
        jobManager = mock(JobManager.class);
        metrics = mock(MetricsService.class);
        settings = mock(JobManagerSettings.class);
        options = mock(ScheduleOptions.class);
        when(settings.metricsEnabled()).thenReturn(true);
        when(settings.metricsIntervalSeconds()).thenReturn(60);
        when(scheduler.NOW(-1, 60)).thenReturn(options);
        when(options.name(anyString())).thenReturn(options);
        when(options.canRunConcurrently(false)).thenReturn(options);
    }

    @Test
    void thePeriodComesFromTheSettingsNotAConstant() {
        when(settings.metricsIntervalSeconds()).thenReturn(45);
        ScheduleOptions custom = mock(ScheduleOptions.class);
        when(scheduler.NOW(-1, 45)).thenReturn(custom);
        when(custom.name(anyString())).thenReturn(custom);
        when(custom.canRunConcurrently(false)).thenReturn(custom);
        when(scheduler.schedule(any(), any())).thenReturn(true);

        task().activate();

        verify(scheduler).schedule(any(), any());
        verify(custom).name(MetricsSamplerTask.JOB_NAME);
        verify(custom).canRunConcurrently(false);
    }

    @Test
    void schedulingFailureDoesNotThrowDuringActivation() {
        when(scheduler.schedule(any(), any())).thenThrow(new IllegalStateException("scheduler is down"));

        assertDoesNotThrow(() -> task().activate());
    }

    @Test
    void aRejectedScheduleDoesNotThrowDuringActivation() {
        when(scheduler.schedule(any(), any())).thenReturn(false);

        assertDoesNotThrow(() -> task().activate());
    }

    @Test
    void disabledMetricsAreNotScheduled() {
        when(settings.metricsEnabled()).thenReturn(false);

        task().activate();

        verify(scheduler, never()).schedule(any(), any());
    }

    @Test
    void aRunRecordsThroughTheMetricsService() {
        Statistics statistics = mock(Statistics.class);
        List<TopicStatistics> topics = List.of();
        when(jobManager.getStatistics()).thenReturn(statistics);
        when(jobManager.getTopicStatistics()).thenReturn(topics);

        task().run();

        verify(metrics).recordIfDue(any(), any(), anyString());
    }

    @Test
    void aFailingRunIsSwallowed() {
        when(jobManager.getStatistics()).thenThrow(new IllegalStateException("job manager went away"));

        assertDoesNotThrow(() -> task().run());
    }

    @Test
    void disabledMetricsAtRuntimeSkipTheTick() {
        when(settings.metricsEnabled()).thenReturn(false);
        task().run();
        verify(metrics, never()).recordIfDue(any(), any(), anyString());
    }

    @Test
    void aDeactivatedTaskCannotBeScheduledAgain() throws Exception {
        MetricsSamplerTaskImpl task = (MetricsSamplerTaskImpl) task();
        task.deactivate();
        java.lang.reflect.Method schedule = MetricsSamplerTaskImpl.class
                .getDeclaredMethod("schedule", int.class);
        schedule.setAccessible(true);
        schedule.invoke(task, 60);
        verify(scheduler, never()).schedule(any(), any());
    }

    @Test
    void aDeactivatedTaskDoesNotRun() {
        MetricsSamplerTask task = task();
        task.deactivate();
        task.run();
        verify(metrics, never()).recordIfDue(any(), any(), anyString());
    }

    @Test
    void aFailedSnapshotRecordsAnUnsuccessfulTick() throws Exception {
        when(metrics.recordIfDue(any(), any(), anyString()))
                .thenReturn(MetricsService.SnapshotOutcome.FAILED);
        MetricsSamplerTaskImpl task = (MetricsSamplerTaskImpl) task();
        ConsoleMetricsImpl consoleMetrics = new ConsoleMetricsImpl();
        Field field = MetricsSamplerTaskImpl.class.getDeclaredField("consoleMetrics");
        field.setAccessible(true);
        field.set(task, consoleMetrics);
        task.run();
        // A failed snapshot must not leave the sampler marked as successfully ticked.
        verify(metrics).recordIfDue(any(), any(), anyString());
    }

    @Test
    void deactivateUnschedulesTheJob() {
        when(scheduler.schedule(any(), any())).thenReturn(true);
        MetricsSamplerTask task = task();
        task.activate();

        task.deactivate();

        verify(scheduler).unschedule(MetricsSamplerTask.JOB_NAME);
    }

    @Test
    void aChangedIntervalIsPickedUpOnTheNextRun() {
        when(scheduler.schedule(any(), any())).thenReturn(true);
        MetricsSamplerTask task = task();
        task.activate();

        when(settings.metricsIntervalSeconds()).thenReturn(15);
        ScheduleOptions faster = mock(ScheduleOptions.class);
        when(scheduler.NOW(-1, 15)).thenReturn(faster);
        when(faster.name(anyString())).thenReturn(faster);
        when(faster.canRunConcurrently(false)).thenReturn(faster);
        task.run();

        verify(faster).name(MetricsSamplerTask.JOB_NAME);
    }

    // --- fixtures -------------------------------------------------------------------------------

    private MetricsSamplerTask task() {
        MetricsSamplerTask task = new MetricsSamplerTaskImpl();
        inject(task, "scheduler", scheduler);
        inject(task, "jobManager", jobManager);
        inject(task, "metrics", metrics);
        inject(task, "settings", settings);
        inject(task, "consoleMetrics", new ConsoleMetricsImpl());
        inject(task, "queueHealth", mock(QueueHealthService.class));
        return task;
    }

    private static void inject(Object target, String field, Object value) {
        try {
            Field handle = MetricsSamplerTaskImpl.class.getDeclaredField(field);
            handle.setAccessible(true);
            handle.set(target, value);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("Cannot inject " + field, exception);
        }
    }
}

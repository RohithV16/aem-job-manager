package io.github.rohithv16.aem.jobmanager.audit;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.apache.sling.event.jobs.JobBuilder;
import org.apache.sling.event.jobs.JobManager;
import org.apache.sling.event.jobs.ScheduledJobInfo;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The nightly retention schedule follows the AEM archetype pattern: a dedicated component creates
 * a Sling JobManager scheduled job on activation, never Runnable, and leaves the cluster-wide
 * schedule in place across deactivation so a rolling restart cannot drop it.
 */
class AuditRetentionSchedulerTest {

    @Test
    void activateSchedulesTheNightlyRetentionJob() throws Exception {
        JobManager jobManager = mock(JobManager.class);
        JobBuilder builder = mock(JobBuilder.class);
        JobBuilder.ScheduleBuilder schedule = mock(JobBuilder.ScheduleBuilder.class);
        ScheduledJobInfo scheduled = mock(ScheduledJobInfo.class);
        when(jobManager.createJob(AuditRetentionJobExecutor.JOB_TOPIC)).thenReturn(builder);
        when(builder.schedule()).thenReturn(schedule);
        when(schedule.cron(anyString())).thenReturn(schedule);
        when(schedule.add()).thenReturn(scheduled);
        when(jobManager.getScheduledJobs(eq(AuditRetentionJobExecutor.JOB_TOPIC), anyLong(), any()))
                .thenReturn(List.of());
        AuditRetentionScheduler scheduler = new AuditRetentionScheduler();
        inject(scheduler, "jobManager", jobManager);

        scheduler.activate();

        verify(jobManager).createJob(AuditRetentionJobExecutor.JOB_TOPIC);
        verify(schedule).cron("0 30 3 * * ?");
        verify(schedule).add();
    }

    @Test
    void activateReplacesAnyPreviouslyScheduledJob() throws Exception {
        JobManager jobManager = mock(JobManager.class);
        ScheduledJobInfo existing = mock(ScheduledJobInfo.class);
        JobBuilder builder = mock(JobBuilder.class);
        JobBuilder.ScheduleBuilder schedule = mock(JobBuilder.ScheduleBuilder.class);
        when(jobManager.getScheduledJobs(eq(AuditRetentionJobExecutor.JOB_TOPIC), anyLong(), any()))
                .thenReturn(new ArrayList<>(Arrays.asList(existing, null)));
        when(jobManager.createJob(AuditRetentionJobExecutor.JOB_TOPIC)).thenReturn(builder);
        when(builder.schedule()).thenReturn(schedule);
        when(schedule.cron(anyString())).thenReturn(schedule);
        when(schedule.add()).thenReturn(mock(ScheduledJobInfo.class));
        AuditRetentionScheduler scheduler = new AuditRetentionScheduler();
        inject(scheduler, "jobManager", jobManager);

        scheduler.activate();

        verify(existing).unschedule();
        verify(schedule).add();
    }

    @Test
    void deactivationKeepsTheClusterWideSchedule() throws Exception {
        JobManager jobManager = mock(JobManager.class);
        ScheduledJobInfo existing = mock(ScheduledJobInfo.class);
        when(jobManager.getScheduledJobs(eq(AuditRetentionJobExecutor.JOB_TOPIC), anyLong(), any()))
                .thenReturn(List.of(existing));
        AuditRetentionScheduler scheduler = new AuditRetentionScheduler();
        inject(scheduler, "jobManager", jobManager);

        scheduler.deactivate();

        // Another cluster member may already run the corrected configuration: never clear it here.
        verify(jobManager, never()).getScheduledJobs(anyString(), anyLong(), any());
        verify(existing, never()).unschedule();
    }

    @Test
    void activateWithConfigUsesTheConfiguredCron() throws Exception {
        JobManager jobManager = mock(JobManager.class);
        JobBuilder builder = mock(JobBuilder.class);
        JobBuilder.ScheduleBuilder schedule = mock(JobBuilder.ScheduleBuilder.class);
        when(jobManager.getScheduledJobs(eq(AuditRetentionJobExecutor.JOB_TOPIC), anyLong(), any()))
                .thenReturn(List.of());
        when(jobManager.createJob(AuditRetentionJobExecutor.JOB_TOPIC)).thenReturn(builder);
        when(builder.schedule()).thenReturn(schedule);
        when(schedule.cron(anyString())).thenReturn(schedule);
        when(schedule.add()).thenReturn(mock(ScheduledJobInfo.class));
        AuditRetentionScheduler scheduler = new AuditRetentionScheduler();
        inject(scheduler, "jobManager", jobManager);

        scheduler.activateWithConfig(Map.of("auditRetentionCron", "0 5 4 * * ?"));

        verify(schedule).cron("0 5 4 * * ?");
    }

    @Test
    void anAbsentPropertyFallsBackToSettings() throws Exception {
        JobManager jobManager = mock(JobManager.class);
        JobBuilder builder = mock(JobBuilder.class);
        JobBuilder.ScheduleBuilder schedule = mock(JobBuilder.ScheduleBuilder.class);
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.auditRetentionCron()).thenReturn("0 0 1 * * ?");
        when(jobManager.getScheduledJobs(eq(AuditRetentionJobExecutor.JOB_TOPIC), anyLong(), any()))
                .thenReturn(List.of());
        when(jobManager.createJob(AuditRetentionJobExecutor.JOB_TOPIC)).thenReturn(builder);
        when(builder.schedule()).thenReturn(schedule);
        when(schedule.cron(anyString())).thenReturn(schedule);
        when(schedule.add()).thenReturn(mock(ScheduledJobInfo.class));
        AuditRetentionScheduler scheduler = new AuditRetentionScheduler();
        inject(scheduler, "jobManager", jobManager);
        inject(scheduler, "settings", settings);

        scheduler.activateWithConfig(Map.of());

        verify(schedule).cron("0 0 1 * * ?");
    }

    @Test
    void aBlankCronFailsClosed() throws Exception {
        JobManager jobManager = mock(JobManager.class);
        when(jobManager.getScheduledJobs(eq(AuditRetentionJobExecutor.JOB_TOPIC), anyLong(), any()))
                .thenReturn(List.of());
        AuditRetentionScheduler scheduler = new AuditRetentionScheduler();
        inject(scheduler, "jobManager", jobManager);

        scheduler.modified(Map.of("auditRetentionCron", " "));

        verify(jobManager, never()).createJob(anyString());
    }

    @Test
    void anInvalidModifiedCronClearsAnExistingSchedule() throws Exception {
        JobManager jobManager = mock(JobManager.class);
        ScheduledJobInfo existing = mock(ScheduledJobInfo.class);
        when(jobManager.getScheduledJobs(eq(AuditRetentionJobExecutor.JOB_TOPIC), anyLong(), any()))
                .thenReturn(List.of(existing));
        AuditRetentionScheduler scheduler = new AuditRetentionScheduler();
        inject(scheduler, "jobManager", jobManager);

        scheduler.modified(Map.of("auditRetentionCron", "not a cron"));

        verify(existing).unschedule();
        verify(jobManager, never()).createJob(anyString());
    }

    @Test
    void aModifiedCronReplacesTheExistingSchedule() throws Exception {
        JobManager jobManager = mock(JobManager.class);
        ScheduledJobInfo existing = mock(ScheduledJobInfo.class);
        JobBuilder builder = mock(JobBuilder.class);
        JobBuilder.ScheduleBuilder schedule = mock(JobBuilder.ScheduleBuilder.class);
        when(jobManager.getScheduledJobs(eq(AuditRetentionJobExecutor.JOB_TOPIC), anyLong(), any()))
                .thenReturn(List.of(existing));
        when(jobManager.createJob(AuditRetentionJobExecutor.JOB_TOPIC)).thenReturn(builder);
        when(builder.schedule()).thenReturn(schedule);
        when(schedule.cron(anyString())).thenReturn(schedule);
        when(schedule.add()).thenReturn(mock(ScheduledJobInfo.class));
        AuditRetentionScheduler scheduler = new AuditRetentionScheduler();
        inject(scheduler, "jobManager", jobManager);

        scheduler.modified(Map.of("auditRetentionCron", "0 15 2 * * ?"));

        verify(existing).unschedule();
        verify(schedule).cron("0 15 2 * * ?");
        verify(schedule).add();
    }

    @Test
    void anInvalidCronFailsClosedWithoutScheduling() throws Exception {
        JobManager jobManager = mock(JobManager.class);
        when(jobManager.getScheduledJobs(eq(AuditRetentionJobExecutor.JOB_TOPIC), anyLong(), any()))
                .thenReturn(List.of());
        AuditRetentionScheduler scheduler = new AuditRetentionScheduler();
        inject(scheduler, "jobManager", jobManager);

        scheduler.modified(Map.of("auditRetentionCron", "not a cron"));

        verify(jobManager, never()).createJob(anyString());
    }

    @Test
    void slingRejectingTheCronViaNullAddDoesNotThrow() throws Exception {
        JobManager jobManager = mock(JobManager.class);
        JobBuilder builder = mock(JobBuilder.class);
        JobBuilder.ScheduleBuilder schedule = mock(JobBuilder.ScheduleBuilder.class);
        when(jobManager.createJob(AuditRetentionJobExecutor.JOB_TOPIC)).thenReturn(builder);
        when(builder.schedule()).thenReturn(schedule);
        when(schedule.cron(anyString())).thenReturn(schedule);
        when(schedule.add()).thenReturn(null);
        when(jobManager.getScheduledJobs(eq(AuditRetentionJobExecutor.JOB_TOPIC), anyLong(), any()))
                .thenReturn(List.of());
        AuditRetentionScheduler scheduler = new AuditRetentionScheduler();
        inject(scheduler, "jobManager", jobManager);

        assertDoesNotThrow(scheduler::activate);
        verify(schedule).add();
    }

    @Test
    void schedulingFailuresAndUnscheduleErrorsAreCaught() throws Exception {
        JobManager jobManager = mock(JobManager.class);
        when(jobManager.getScheduledJobs(eq(AuditRetentionJobExecutor.JOB_TOPIC), anyLong(), any()))
                .thenThrow(new IllegalStateException("history down"));
        when(jobManager.createJob(AuditRetentionJobExecutor.JOB_TOPIC))
                .thenThrow(new IllegalStateException("sling down"));
        AuditRetentionScheduler scheduler = new AuditRetentionScheduler();
        inject(scheduler, "jobManager", jobManager);

        assertDoesNotThrow(scheduler::activate);
    }

    @Test
    void missingJobManagerIsANoOpOnActivate() {
        AuditRetentionScheduler scheduler = new AuditRetentionScheduler();

        assertDoesNotThrow(scheduler::activate);
    }

    private static void inject(Object target, String field, Object value) throws Exception {
        Field declared = target.getClass().getDeclaredField(field);
        declared.setAccessible(true);
        declared.set(target, value);
    }
}

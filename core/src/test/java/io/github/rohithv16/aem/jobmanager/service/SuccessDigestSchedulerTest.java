package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.apache.sling.event.jobs.JobBuilder;
import org.apache.sling.event.jobs.JobManager;
import org.apache.sling.event.jobs.ScheduledJobInfo;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The scheduler follows the AEM archetype pattern: a dedicated component creates a Sling
 * JobManager scheduled job only when enabled and a cron expression is present, never Runnable.
 */
class SuccessDigestSchedulerTest {

    @Test
    void schedulesOnlyWhenEnabledAndCronExpressionIsPresent() throws Exception {
        JobManager jobManager = mock(JobManager.class);
        List<String> crons = new ArrayList<>();
        List<ScheduledJobInfo> scheduled = new ArrayList<>();
        stubScheduling(jobManager, crons, scheduled);
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.relayEnabled()).thenReturn(true);
        when(settings.relayNotifySuccesses()).thenReturn(true);
        when(settings.relaySuccessCron()).thenReturn("0 0 8 * * ?");
        SuccessDigestScheduler scheduler = new SuccessDigestScheduler();
        inject(scheduler, "jobManager", jobManager);
        inject(scheduler, "settings", settings);

        scheduler.activate();

        assertEquals(List.of("0 0 8 * * ?"), crons);
        verify(jobManager).createJob(SuccessDigestJobExecutor.JOB_TOPIC);
        verify(scheduled.get(0), never()).unschedule();
    }

    @Test
    void disabledMasterOrBlankOrInvalidCronNeverCreatesAJob() throws Exception {
        assertNeverSchedules(true, false, "0 0 8 * * ?");
        assertNeverSchedules(false, true, "0 0 8 * * ?");
        assertNeverSchedules(true, true, "");
        assertNeverSchedules(true, true, "   ");
        assertNeverSchedules(true, true, "not a cron");
    }

    @Test
    void configMapValuesWinOverAStaleSettingsSnapshot() throws Exception {
        JobManager jobManager = mock(JobManager.class);
        List<String> crons = new ArrayList<>();
        List<ScheduledJobInfo> scheduled = new ArrayList<>();
        stubScheduling(jobManager, crons, scheduled);
        JobManagerSettings stale = mock(JobManagerSettings.class);
        when(stale.relayEnabled()).thenReturn(false);
        when(stale.relayNotifySuccesses()).thenReturn(false);
        when(stale.relaySuccessCron()).thenReturn("stale cron");
        SuccessDigestScheduler scheduler = new SuccessDigestScheduler();
        inject(scheduler, "jobManager", jobManager);
        inject(scheduler, "settings", stale);

        scheduler.activateWithConfig(Map.of(
                "relayEnabled", true,
                "relayNotifySuccesses", true,
                "relaySuccessCron", "0 0 8 * * ?"));

        assertEquals(List.of("0 0 8 * * ?"), crons);
    }

    @Test
    void modificationReschedulesAndBlankCronUnschedules() throws Exception {
        JobManager jobManager = mock(JobManager.class);
        List<String> crons = new ArrayList<>();
        List<ScheduledJobInfo> scheduled = new ArrayList<>();
        stubScheduling(jobManager, crons, scheduled);
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.relayEnabled()).thenReturn(true);
        when(settings.relayNotifySuccesses()).thenReturn(true);
        when(settings.relaySuccessCron()).thenReturn("0 0 8 * * ?");
        SuccessDigestScheduler scheduler = new SuccessDigestScheduler();
        inject(scheduler, "jobManager", jobManager);
        inject(scheduler, "settings", settings);

        scheduler.activate();
        scheduler.modified(Map.of(
                "relayEnabled", true,
                "relayNotifySuccesses", true,
                "relaySuccessCron", "0 0 20 * * ?"));
        assertEquals(List.of("0 0 8 * * ?", "0 0 20 * * ?"), crons);
        verify(scheduled.get(0)).unschedule();

        scheduler.modified(Map.of(
                "relayEnabled", true,
                "relayNotifySuccesses", true,
                "relaySuccessCron", ""));
        assertEquals(2, crons.size(), "blank cron must not schedule a new job");
        verify(scheduled.get(1)).unschedule();
    }

    @Test
    void deactivateUnschedulesTheDigestTopic() throws Exception {
        JobManager jobManager = mock(JobManager.class);
        ScheduledJobInfo existing = mock(ScheduledJobInfo.class);
        when(jobManager.getScheduledJobs(eq(SuccessDigestJobExecutor.JOB_TOPIC), anyLong(), any()))
                .thenReturn(List.of(existing));
        SuccessDigestScheduler scheduler = new SuccessDigestScheduler();
        inject(scheduler, "jobManager", jobManager);

        scheduler.deactivate();

        verify(existing).unschedule();
    }

    @Test
    void deactivateKeepsAValidEnabledDigestScheduled() throws Exception {
        JobManager jobManager = mock(JobManager.class);
        SuccessDigestScheduler scheduler = new SuccessDigestScheduler();
        inject(scheduler, "jobManager", jobManager);
        io.github.rohithv16.aem.jobmanager.config.JobManagerSettings settings =
                mock(io.github.rohithv16.aem.jobmanager.config.JobManagerSettings.class);
        when(settings.relayEnabled()).thenReturn(true);
        when(settings.relayNotifySuccesses()).thenReturn(true);
        when(settings.relaySuccessCron()).thenReturn("0 0 8 * * ?");
        inject(scheduler, "settings", settings);

        scheduler.deactivate();

        verify(jobManager, never()).getScheduledJobs(anyString(), anyLong(), any());
    }

    @Test
    void slingRejectingTheCronViaNullAddDoesNotThrowOrClaimSuccess() throws Exception {
        JobManager jobManager = mock(JobManager.class);
        JobBuilder builder = mock(JobBuilder.class);
        JobBuilder.ScheduleBuilder schedule = mock(JobBuilder.ScheduleBuilder.class);
        when(jobManager.createJob(SuccessDigestJobExecutor.JOB_TOPIC)).thenReturn(builder);
        when(builder.schedule()).thenReturn(schedule);
        when(schedule.cron(anyString())).thenReturn(schedule);
        when(schedule.add()).thenReturn(null);
        when(jobManager.getScheduledJobs(eq(SuccessDigestJobExecutor.JOB_TOPIC), anyLong(), any()))
                .thenReturn(List.of());
        SuccessDigestScheduler scheduler = new SuccessDigestScheduler();
        inject(scheduler, "jobManager", jobManager);
        inject(scheduler, "settings", null);

        scheduler.activateWithConfig(Map.of(
                "relayEnabled", true,
                "relayNotifySuccesses", true,
                "relaySuccessCron", "0 0 8 * * ?"));

        verify(schedule).add();
    }

    @Test
    void schedulingFailuresAndUnscheduleErrorsAreCaught() throws Exception {
        JobManager jobManager = mock(JobManager.class);
        when(jobManager.createJob(SuccessDigestJobExecutor.JOB_TOPIC))
                .thenThrow(new IllegalStateException("sling down"));
        when(jobManager.getScheduledJobs(eq(SuccessDigestJobExecutor.JOB_TOPIC), anyLong(), any()))
                .thenThrow(new IllegalStateException("history down"));
        SuccessDigestScheduler scheduler = new SuccessDigestScheduler();
        inject(scheduler, "jobManager", jobManager);
        inject(scheduler, "settings", null);

        scheduler.activateWithConfig(Map.of(
                "relayEnabled", true,
                "relayNotifySuccesses", true,
                "relaySuccessCron", "0 0 8 * * ?"));

        verify(jobManager).createJob(SuccessDigestJobExecutor.JOB_TOPIC);
    }

    @Test
    void missingJobManagerIsANoOpOnActivateAndDeactivate() {
        SuccessDigestScheduler scheduler = new SuccessDigestScheduler();
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.relayEnabled()).thenReturn(false);
        try {
            inject(scheduler, "settings", settings);
        } catch (Exception exception) {
            throw new AssertionError(exception);
        }

        assertDoesNotThrow(scheduler::activate);
        assertDoesNotThrow(scheduler::deactivate);
    }

    @Test
    void stringAndArrayConfigValuesAreAcceptedAndUnknownTypesDisableTheDigest() throws Exception {
        JobManager jobManager = mock(JobManager.class);
        List<String> crons = new ArrayList<>();
        List<ScheduledJobInfo> scheduled = new ArrayList<>();
        stubScheduling(jobManager, crons, scheduled);
        SuccessDigestScheduler scheduler = new SuccessDigestScheduler();
        inject(scheduler, "jobManager", jobManager);
        inject(scheduler, "settings", null);

        scheduler.activateWithConfig(Map.of(
                "relayEnabled", " true ",
                "relayNotifySuccesses", "true",
                "relaySuccessCron", new String[] {" 0 0 8 * * ? "}));
        assertEquals(List.of("0 0 8 * * ?"), crons);

        scheduler.modified(Map.of(
                "relayEnabled", "true",
                "relayNotifySuccesses", "true",
                "relaySuccessCron", 12345));
        assertEquals(1, crons.size(), "a non-string cron property is treated as blank");

        scheduler.modified(Map.of(
                "relayEnabled", 12345,
                "relayNotifySuccesses", true,
                "relaySuccessCron", "0 0 8 * * ?"));
        assertEquals(1, crons.size(), "a non-boolean switch falls back to the snapshot");
    }

    private static void assertNeverSchedules(boolean master, boolean enabled, String cron)
            throws Exception {
        JobManager jobManager = mock(JobManager.class);
        when(jobManager.getScheduledJobs(eq(SuccessDigestJobExecutor.JOB_TOPIC), anyLong(), any()))
                .thenReturn(List.of());
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.relayEnabled()).thenReturn(master);
        when(settings.relayNotifySuccesses()).thenReturn(enabled);
        when(settings.relaySuccessCron()).thenReturn(cron);
        SuccessDigestScheduler scheduler = new SuccessDigestScheduler();
        inject(scheduler, "jobManager", jobManager);
        inject(scheduler, "settings", settings);

        scheduler.activate();

        verify(jobManager, never()).createJob(anyString());
    }

    private static void stubScheduling(JobManager jobManager, List<String> crons,
                                       List<ScheduledJobInfo> schedules) {
        JobBuilder builder = mock(JobBuilder.class);
        JobBuilder.ScheduleBuilder schedule = mock(JobBuilder.ScheduleBuilder.class);
        when(jobManager.createJob(SuccessDigestJobExecutor.JOB_TOPIC)).thenReturn(builder);
        when(builder.schedule()).thenReturn(schedule);
        when(schedule.cron(anyString())).thenAnswer(invocation -> {
            crons.add(invocation.getArgument(0));
            schedules.add(mock(ScheduledJobInfo.class));
            return schedule;
        });
        when(schedule.add()).thenAnswer(invocation -> schedules.get(schedules.size() - 1));
        when(jobManager.getScheduledJobs(eq(SuccessDigestJobExecutor.JOB_TOPIC), anyLong(), any()))
                .thenAnswer(invocation -> new ArrayList<>(schedules));
    }

    private static void inject(Object target, String field, Object value) throws Exception {
        Field declared = target.getClass().getDeclaredField(field);
        declared.setAccessible(true);
        declared.set(target, value);
    }
}

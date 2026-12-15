package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.audit.AuditEvent;
import io.github.rohithv16.aem.jobmanager.audit.AuditService;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.security.ElevationService;
import org.apache.sling.commons.scheduler.ScheduleOptions;
import org.apache.sling.commons.scheduler.Scheduler;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.lang.reflect.Field;
import java.time.Instant;

import static org.mockito.Mockito.times;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The two periodic tasks that make an automatic decision visible in the audit trail: a lapsed
 * elevation writes an EXPIRED row, and the quarantine sampler captures failures while nobody is
 * watching. Both must survive a broken scheduler without taking the bundle down.
 */
class PeriodicTasksTest {

    @Test
    void theElevationExpiryAuditsOneRowPerLapsedHolder() throws Exception {
        ElevationExpiryTask task = new ElevationExpiryTaskImpl();
        ElevationService elevation = mock(ElevationService.class);
        AuditService audit = mock(AuditService.class);
        ElevationService.State alice = new ElevationService.State("grant-1", "alice", "incident",
                null, Instant.now().minusSeconds(3600), Instant.now().minusSeconds(60));
        ElevationService.State bob = new ElevationService.State("grant-2", "bob", "incident",
                null, Instant.now().minusSeconds(1800), Instant.now().minusSeconds(30));
        when(elevation.expireIfDue()).thenReturn(java.util.List.of(alice, bob));
        when(audit.append(any())).thenReturn(true);
        inject(task, "elevation", elevation);
        inject(task, "audit", audit);

        task.run();

        ArgumentCaptor<AuditEvent> event = ArgumentCaptor.forClass(AuditEvent.class);
        verify(audit, times(2)).append(event.capture());
        java.util.List<AuditEvent> rows = event.getAllValues();
        assertEquals("ELEVATION", rows.get(0).action());
        assertEquals("EXPIRED", rows.get(0).outcome());
        // One row per holder: the trail names who lost the window, not "someone did".
        assertEquals("alice", rows.get(0).actor());
        assertEquals("bob", rows.get(1).actor());
        assertTrue(rows.get(0).message().contains("lapsed at"), rows.get(0).message());
    }

    @Test
    void anElevationThatHasNotLapsedWritesNothingAndAFailureIsSwallowed() throws Exception {
        ElevationExpiryTask task = new ElevationExpiryTaskImpl();
        ElevationService elevation = mock(ElevationService.class);
        AuditService audit = mock(AuditService.class);
        when(elevation.expireIfDue()).thenReturn(java.util.List.of());
        inject(task, "elevation", elevation);
        inject(task, "audit", audit);

        task.run();
        verify(audit, never()).append(any());

        when(elevation.expireIfDue()).thenThrow(new IllegalStateException("store unavailable"));
        task.run();
    }

    @Test
    void theExpiryTaskSchedulesItselfAndUnschedulesOnlyWhenScheduled() throws Exception {
        ElevationExpiryTask task = new ElevationExpiryTaskImpl();
        Scheduler scheduler = mock(Scheduler.class);
        ScheduleOptions options = mock(ScheduleOptions.class);
        when(options.name(ElevationExpiryTask.JOB_NAME)).thenReturn(options);
        when(options.canRunConcurrently(false)).thenReturn(options);
        when(options.onSingleInstanceOnly(true)).thenReturn(options);
        when(scheduler.NOW(-1, 300)).thenReturn(options);
        when(scheduler.schedule(task, options)).thenReturn(true);
        inject(task, "scheduler", scheduler);

        task.activate();
        task.deactivate();

        verify(scheduler).schedule(task, options);
        verify(scheduler).unschedule(ElevationExpiryTask.JOB_NAME);
    }

    @Test
    void aSchedulerThatRefusesOrThrowsDoesNotStopTheExpiryTask() throws Exception {
        ElevationExpiryTask task = new ElevationExpiryTaskImpl();
        Scheduler scheduler = mock(Scheduler.class);
        ScheduleOptions options = mock(ScheduleOptions.class);
        when(options.name(any())).thenReturn(options);
        when(options.canRunConcurrently(false)).thenReturn(options);
        when(options.onSingleInstanceOnly(true)).thenReturn(options);
        when(scheduler.NOW(-1, 300)).thenReturn(options);
        when(scheduler.schedule(task, options)).thenReturn(false);
        inject(task, "scheduler", scheduler);

        task.activate();
        task.deactivate();
        verify(scheduler, never()).unschedule(any());

        Scheduler broken = mock(Scheduler.class);
        when(broken.NOW(-1, 300)).thenThrow(new IllegalStateException("no scheduler"));
        inject(task, "scheduler", broken);
        task.activate();
    }

    @Test
    void theQuarantineSamplerSweepsAndReportsTheCount() throws Exception {
        QuarantineSamplerTask task = new QuarantineSamplerTaskImpl();
        QuarantineService quarantine = mock(QuarantineService.class);
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.quarantineRetentionDays()).thenReturn(14);
        when(quarantine.sweep()).thenReturn(3);
        inject(task, "quarantine", quarantine);
        inject(task, "settings", settings);

        task.run();

        verify(quarantine).sweep();
    }

    @Test
    void theSamplerDoesNothingWhenRetentionIsOffOrTheSettingsAreMissing() throws Exception {
        QuarantineSamplerTask task = new QuarantineSamplerTaskImpl();
        QuarantineService quarantine = mock(QuarantineService.class);
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.quarantineRetentionDays()).thenReturn(0);
        inject(task, "quarantine", quarantine);
        inject(task, "settings", settings);

        task.run();
        verify(quarantine, never()).sweep();

        inject(task, "settings", null);
        task.run();
        verify(quarantine, never()).sweep();
    }

    @Test
    void aFailingSweepIsLoggedNotThrown() throws Exception {
        QuarantineSamplerTask task = new QuarantineSamplerTaskImpl();
        QuarantineService quarantine = mock(QuarantineService.class);
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.quarantineRetentionDays()).thenReturn(14);
        when(quarantine.sweep()).thenThrow(new IllegalStateException("job manager down"));
        inject(task, "quarantine", quarantine);
        inject(task, "settings", settings);

        // An exception here would fail the Sling scheduler task and stop every later run, so the
        // behaviour under test is "logged, not thrown".
        assertDoesNotThrow(task::run);
        verify(quarantine).sweep();
    }

    @Test
    void theSamplerSchedulesMinutelyAndUnschedulesOnlyWhenScheduled() throws Exception {
        QuarantineSamplerTask task = new QuarantineSamplerTaskImpl();
        Scheduler scheduler = mock(Scheduler.class);
        ScheduleOptions options = mock(ScheduleOptions.class);
        when(options.name(QuarantineSamplerTask.JOB_NAME)).thenReturn(options);
        when(options.canRunConcurrently(false)).thenReturn(options);
        when(options.onSingleInstanceOnly(true)).thenReturn(options);
        when(scheduler.NOW(-1, 60)).thenReturn(options);
        when(scheduler.schedule(task, options)).thenReturn(true);
        inject(task, "scheduler", scheduler);

        task.activate();
        task.deactivate();

        verify(scheduler).schedule(task, options);
        verify(scheduler).unschedule(QuarantineSamplerTask.JOB_NAME);
    }

    @Test
    void aRejectedOrBrokenScheduleIsAWarnNotAFailure() throws Exception {
        QuarantineSamplerTask task = new QuarantineSamplerTaskImpl();
        Scheduler scheduler = mock(Scheduler.class);
        ScheduleOptions options = mock(ScheduleOptions.class);
        when(options.name(QuarantineSamplerTask.JOB_NAME)).thenReturn(options);
        when(options.canRunConcurrently(false)).thenReturn(options);
        when(options.onSingleInstanceOnly(true)).thenReturn(options);
        when(scheduler.NOW(-1, 60)).thenReturn(options);
        when(scheduler.schedule(task, options)).thenReturn(false);
        inject(task, "scheduler", scheduler);

        task.activate();
        task.deactivate();
        verify(scheduler, never()).unschedule(any());

        Scheduler broken = mock(Scheduler.class);
        when(broken.NOW(-1, 60)).thenThrow(new IllegalStateException("scheduler gone"));
        inject(task, "scheduler", broken);
        task.activate();

        Scheduler unscheduleFails = mock(Scheduler.class);
        ScheduleOptions ok = mock(ScheduleOptions.class);
        when(ok.name(any())).thenReturn(ok);
        when(ok.canRunConcurrently(false)).thenReturn(ok);
        when(unscheduleFails.NOW(-1, 60)).thenReturn(ok);
        when(unscheduleFails.schedule(task, ok)).thenReturn(true);
        doThrow(new IllegalStateException("gone")).when(unscheduleFails)
                .unschedule(QuarantineSamplerTask.JOB_NAME);
        inject(task, "scheduler", unscheduleFails);
        task.activate();
        task.deactivate();
    }

    @Test
    void theRequestRetentionTaskPurgesTheConfiguredWindow() throws Exception {
        RequestRetentionTask task = new RequestRetentionTask();
        ActionRequestStore store = mock(ActionRequestStore.class);
        BulkRecoveryService bulk = mock(BulkRecoveryService.class);
        AuditService audit = mock(AuditService.class);
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.requestRetentionHours()).thenReturn(24);
        when(settings.auditRetentionDays()).thenReturn(90);
        when(audit.append(any())).thenReturn(true);
        when(store.purgeOlderThan(anyLong())).thenReturn(3);
        when(bulk.purgeOlderThan(anyLong())).thenReturn(2);
        inject(task, "store", store);
        inject(task, "bulk", bulk);
        inject(task, "audit", audit);
        inject(task, "settings", settings);

        task.run();

        ArgumentCaptor<AuditEvent> event = ArgumentCaptor.forClass(AuditEvent.class);
        verify(audit).append(event.capture());
        assertEquals("INTENT", event.getValue().outcome());
        verify(store).purgeOlderThan(24L * 3_600_000L);
        verify(bulk).purgeOlderThan(90L * 86_400_000L);
    }

    @Test
    void theRequestRetentionTaskSwallowsAStoreFailure() throws Exception {
        RequestRetentionTask task = new RequestRetentionTask();
        ActionRequestStore store = mock(ActionRequestStore.class);
        BulkRecoveryService bulk = mock(BulkRecoveryService.class);
        AuditService audit = mock(AuditService.class);
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.requestRetentionHours()).thenReturn(24);
        when(settings.auditRetentionDays()).thenReturn(90);
        when(audit.append(any())).thenReturn(true);
        when(store.purgeOlderThan(anyLong())).thenThrow(new IllegalStateException("store down"));
        when(bulk.purgeOlderThan(anyLong())).thenThrow(new IllegalStateException("bulk down"));
        inject(task, "store", store);
        inject(task, "bulk", bulk);
        inject(task, "audit", audit);
        inject(task, "settings", settings);

        assertDoesNotThrow(task::run, "the hourly sweep must not take the bundle down");
    }

    @Test
    void theRequestRetentionTaskFailsClosedWhenTheIntentCannotBeAudited() throws Exception {
        RequestRetentionTask task = new RequestRetentionTask();
        ActionRequestStore store = mock(ActionRequestStore.class);
        BulkRecoveryService bulk = mock(BulkRecoveryService.class);
        AuditService audit = mock(AuditService.class);
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.requestRetentionHours()).thenReturn(24);
        when(settings.auditRetentionDays()).thenReturn(90);
        when(audit.append(any())).thenReturn(false);
        inject(task, "store", store);
        inject(task, "bulk", bulk);
        inject(task, "audit", audit);
        inject(task, "settings", settings);

        task.run();

        verify(store, never()).purgeOlderThan(anyLong());
        verify(bulk, never()).purgeOlderThan(anyLong());
    }

    private static void inject(Object target, String field, Object value) throws Exception {
        Field declared = target.getClass().getDeclaredField(field);
        declared.setAccessible(true);
        declared.set(target, value);
    }
}

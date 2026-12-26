package io.github.rohithv16.aem.jobmanager.audit;

import io.github.rohithv16.aem.jobmanager.audit.impl.LoggerAuditSink;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.security.ElevationService;
import io.github.rohithv16.aem.jobmanager.service.ActionRequestStore;
import io.github.rohithv16.aem.jobmanager.service.QuarantineService;
import org.apache.sling.event.jobs.Job;
import org.apache.sling.event.jobs.consumer.JobExecutionResult;
import org.apache.sling.event.jobs.consumer.JobExecutionContext;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The nightly jobs and the logger sink: retention purges at the configured cutoff, and a sink that
 * cannot write reports itself rather than failing the caller.
 */
class AuditJobsAndSinkTest {

    @Test
    void theLoggerSinkIsEnabledOnlyWhenItIsConfigured() throws Exception {
        LoggerAuditSink sink = new LoggerAuditSink();
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.auditSinks()).thenReturn(Set.of("logger"));
        inject(sink, "settings", settings);

        assertEquals("logger", sink.id());
        assertTrue(sink.enabled());

        when(settings.auditSinks()).thenReturn(Set.of("jcr"));
        assertFalse(sink.enabled());

        when(settings.auditSinks()).thenThrow(new IllegalStateException("config unavailable"));
        assertFalse(sink.enabled(), "an unreadable configuration does not claim to be enabled");
    }

    @Test
    void anAcceptedRecordIsCountedAndReported() throws Exception {
        LoggerAuditSink sink = new LoggerAuditSink();
        sink.infoEnabled(() -> true);

        assertTrue(sink.accept(SinkRecord.of(mock(AuditEvent.class), "author")));

        assertEquals(1L, sink.health().get("sent"));
        assertEquals(0L, sink.health().get("failed"));
    }

    @Test
    void aSinkThatCannotWriteReportsTheFailureInsteadOfThrowing() throws Exception {
        LoggerAuditSink sink = new LoggerAuditSink();
        SinkRecord record = mock(SinkRecord.class);
        when(record.json()).thenThrow(new IllegalStateException("json unavailable"));

        assertFalse(sink.accept(record));

        assertEquals(1L, sink.health().get("failed"));
    }

    @Test
    void retentionPurgesAtTheConfiguredCutoff() throws Exception {
        AuditRetentionJobExecutor task = task();
        AuditService audit = mock(AuditService.class);
        JobManagerSettings settings = mock(JobManagerSettings.class);
        ActionRequestStore requests = mock(ActionRequestStore.class);
        ElevationService elevation = mock(ElevationService.class);
        when(elevation.lapsed()).thenReturn(List.of());
        when(settings.auditRetentionDays()).thenReturn(90);
        when(settings.requestRetentionHours()).thenReturn(24);
        when(audit.append(any())).thenReturn(true);
        when(audit.purge(90)).thenReturn(new JobDtos.PurgeOutcome(2, 40L, 0));
        when(requests.purgeOlderThan(anyLong())).thenReturn(0);
        inject(task, "auditService", audit);
        inject(task, "requestStore", requests);
        inject(task, "elevation", elevation);
        inject(task, "settings", settings);

        assertTrue(run(task).succeeded());

        verify(audit).purge(90);
        verify(requests).purgeOlderThan(24L * 3_600_000L);
    }

    @Test
    void retentionRecordsItsLastRunForReadiness() throws Exception {
        AuditRetentionJobExecutor task = task();
        AuditService audit = mock(AuditService.class);
        JobManagerSettings settings = mock(JobManagerSettings.class);
        ActionRequestStore requests = mock(ActionRequestStore.class);
        ElevationService elevation = mock(ElevationService.class);
        RetentionStatus status = mock(RetentionStatus.class);
        when(elevation.lapsed()).thenReturn(List.of());
        when(settings.auditRetentionDays()).thenReturn(90);
        when(settings.requestRetentionHours()).thenReturn(24);
        when(audit.append(any())).thenReturn(true);
        when(audit.purge(90)).thenReturn(new JobDtos.PurgeOutcome(0, 0L, 0));
        when(requests.purgeOlderThan(anyLong())).thenReturn(0);
        inject(task, "auditService", audit);
        inject(task, "requestStore", requests);
        inject(task, "elevation", elevation);
        inject(task, "settings", settings);
        inject(task, "retentionStatus", status);

        assertTrue(run(task).succeeded());

        verify(status).recordStarted();
        verify(status).recordFinished(eq("OK"), anyString());
    }

    @Test
    void aPartiallyFailingRetentionRunIsRecordedAsPartial() throws Exception {
        AuditRetentionJobExecutor task = task();
        AuditService audit = mock(AuditService.class);
        JobManagerSettings settings = mock(JobManagerSettings.class);
        ActionRequestStore requests = mock(ActionRequestStore.class);
        ElevationService elevation = mock(ElevationService.class);
        RetentionStatus status = mock(RetentionStatus.class);
        when(elevation.lapsed()).thenReturn(List.of());
        when(settings.auditRetentionDays()).thenReturn(90);
        when(settings.requestRetentionHours()).thenReturn(24);
        when(audit.append(any())).thenReturn(true);
        when(audit.purge(90)).thenThrow(new IllegalStateException("store down"));
        when(requests.purgeOlderThan(anyLong())).thenReturn(0);
        inject(task, "auditService", audit);
        inject(task, "requestStore", requests);
        inject(task, "elevation", elevation);
        inject(task, "settings", settings);
        inject(task, "retentionStatus", status);

        assertTrue(run(task).failed(), "a PARTIAL sweep must fail so queue retries can act");

        org.mockito.ArgumentCaptor<String> message =
                org.mockito.ArgumentCaptor.forClass(String.class);
        verify(status).recordFinished(eq("PARTIAL"), message.capture());
        assertTrue(message.getValue().contains("1 retention sweep"), message.getValue());
    }

    @Test
    void retentionDoesNotPurgeAuditWhenTheIntentCannotBeAuditedButStillSweepsRequests() throws Exception {
        AuditRetentionJobExecutor task = task();
        AuditService audit = mock(AuditService.class);
        JobManagerSettings settings = mock(JobManagerSettings.class);
        ActionRequestStore requests = mock(ActionRequestStore.class);
        ElevationService elevation = mock(ElevationService.class);
        when(elevation.lapsed()).thenReturn(List.of());
        when(settings.auditRetentionDays()).thenReturn(90);
        when(settings.requestRetentionHours()).thenReturn(24);
        when(audit.append(any())).thenReturn(false);
        when(requests.purgeOlderThan(anyLong())).thenReturn(0);
        inject(task, "auditService", audit);
        inject(task, "requestStore", requests);
        inject(task, "elevation", elevation);
        inject(task, "settings", settings);

        assertTrue(run(task).failed());

        verify(audit, never()).purge(anyInt());
        verify(requests).purgeOlderThan(24L * 3_600_000L);
        org.mockito.ArgumentCaptor<AuditEvent> event =
                org.mockito.ArgumentCaptor.forClass(AuditEvent.class);
        verify(audit).append(event.capture());
        assertEquals("INTENT", event.getValue().outcome());
    }

    @Test
    void retentionRecordsAPurgeAuditEvent() throws Exception {
        AuditRetentionJobExecutor task = task();
        AuditService audit = mock(AuditService.class);
        JobManagerSettings settings = mock(JobManagerSettings.class);
        ActionRequestStore requests = mock(ActionRequestStore.class);
        ElevationService elevation = mock(ElevationService.class);
        when(elevation.lapsed()).thenReturn(List.of());
        when(settings.auditRetentionDays()).thenReturn(90);
        when(settings.requestRetentionHours()).thenReturn(24);
        when(audit.append(any())).thenReturn(true);
        when(audit.purge(90)).thenReturn(new JobDtos.PurgeOutcome(2, 40L, 1));
        when(requests.purgeOlderThan(anyLong())).thenReturn(0);
        inject(task, "auditService", audit);
        inject(task, "requestStore", requests);
        inject(task, "elevation", elevation);
        inject(task, "settings", settings);

        assertTrue(run(task).failed(), "a partial purge fails the job so Sling retries can act");

        org.mockito.ArgumentCaptor<AuditEvent> captor =
                org.mockito.ArgumentCaptor.forClass(AuditEvent.class);
        verify(audit, times(2)).append(captor.capture());
        assertEquals("INTENT", captor.getAllValues().get(0).outcome());
        AuditEvent event = captor.getAllValues().get(1);
        assertEquals("PURGE", event.action());
        assertEquals("retention-task", event.actor());
        assertEquals("PARTIAL", event.outcome());
        assertEquals("90", event.metadata().get("days"));
        assertEquals("2", event.metadata().get("buckets"));
        assertEquals("40", event.metadata().get("records"));
        assertEquals("1", event.metadata().get("failed"));
    }

    @Test
    void retentionSweepsExpiredRequestsAndAuditsOnlyWhenSomethingWasRemoved() throws Exception {
        AuditRetentionJobExecutor task = task();
        AuditService audit = mock(AuditService.class);
        JobManagerSettings settings = mock(JobManagerSettings.class);
        ActionRequestStore requests = mock(ActionRequestStore.class);
        ElevationService elevation = mock(ElevationService.class);
        when(elevation.lapsed()).thenReturn(List.of());
        when(settings.auditRetentionDays()).thenReturn(90);
        when(settings.requestRetentionHours()).thenReturn(24);
        when(audit.append(any())).thenReturn(true);
        when(audit.purge(90)).thenReturn(new JobDtos.PurgeOutcome(0, 0L, 0));
        when(requests.purgeOlderThan(anyLong())).thenReturn(3);
        inject(task, "auditService", audit);
        inject(task, "requestStore", requests);
        inject(task, "elevation", elevation);
        inject(task, "settings", settings);

        assertTrue(run(task).succeeded());

        org.mockito.ArgumentCaptor<AuditEvent> captor =
                org.mockito.ArgumentCaptor.forClass(AuditEvent.class);
        verify(audit, times(3)).append(captor.capture());
        assertEquals("PURGE", captor.getAllValues().get(1).action());
        assertEquals("OK", captor.getAllValues().get(1).outcome());
        AuditEvent event = captor.getAllValues().get(2);
        assertEquals("RETENTION", event.action());
        assertEquals("OK", event.outcome());
        assertEquals("3", event.metadata().get("removed"));
    }

    @Test
    void aRetentionFailureIsLoggedNotThrown() throws Exception {
        AuditRetentionJobExecutor task = task();
        AuditService audit = mock(AuditService.class);
        JobManagerSettings settings = mock(JobManagerSettings.class);
        ActionRequestStore requests = mock(ActionRequestStore.class);
        ElevationService elevation = mock(ElevationService.class);
        when(elevation.lapsed()).thenReturn(List.of());
        when(settings.auditRetentionDays()).thenReturn(30);
        when(settings.requestRetentionHours()).thenReturn(24);
        when(audit.append(any())).thenReturn(true);
        when(audit.purge(anyInt())).thenThrow(new IllegalStateException("store down"));
        when(requests.purgeOlderThan(anyLong())).thenReturn(0);
        inject(task, "auditService", audit);
        inject(task, "requestStore", requests);
        inject(task, "elevation", elevation);
        inject(task, "settings", settings);

        assertTrue(run(task).failed());

        verify(audit).purge(30);
        verify(requests).purgeOlderThan(24L * 3_600_000L);
    }

    @Test
    void aRequestRetentionFailureIsAuditedAsRetentionError() throws Exception {
        AuditRetentionJobExecutor task = task();
        AuditService audit = mock(AuditService.class);
        JobManagerSettings settings = mock(JobManagerSettings.class);
        ActionRequestStore requests = mock(ActionRequestStore.class);
        ElevationService elevation = mock(ElevationService.class);
        when(elevation.lapsed()).thenReturn(List.of());
        when(settings.auditRetentionDays()).thenReturn(90);
        when(settings.requestRetentionHours()).thenReturn(24);
        when(audit.append(any())).thenReturn(true);
        when(audit.purge(90)).thenReturn(new JobDtos.PurgeOutcome(0, 0L, 0));
        when(requests.purgeOlderThan(anyLong()))
                .thenThrow(new IllegalStateException("request store down"));
        inject(task, "auditService", audit);
        inject(task, "requestStore", requests);
        inject(task, "elevation", elevation);
        inject(task, "settings", settings);

        assertTrue(run(task).failed());

        org.mockito.ArgumentCaptor<AuditEvent> captor =
                org.mockito.ArgumentCaptor.forClass(AuditEvent.class);
        verify(audit, times(3)).append(captor.capture());
        AuditEvent event = captor.getAllValues().get(2);
        assertEquals("RETENTION", event.action());
        assertEquals("ERROR", event.outcome());
        assertTrue(event.message().contains("Idempotency retention failed"));
        assertEquals("24", event.metadata().get("requestRetentionHours"));
    }

    @Test
    void unreadableRequestRetentionSettingsAreAuditedAsRetentionError() throws Exception {
        AuditRetentionJobExecutor task = task();
        AuditService audit = mock(AuditService.class);
        JobManagerSettings settings = mock(JobManagerSettings.class);
        ActionRequestStore requests = mock(ActionRequestStore.class);
        ElevationService elevation = mock(ElevationService.class);
        when(elevation.lapsed()).thenReturn(List.of());
        when(settings.auditRetentionDays()).thenReturn(90);
        when(settings.requestRetentionHours()).thenThrow(new IllegalStateException("config bad"));
        when(audit.append(any())).thenReturn(true);
        when(audit.purge(90)).thenReturn(new JobDtos.PurgeOutcome(0, 0L, 0));
        inject(task, "auditService", audit);
        inject(task, "requestStore", requests);
        inject(task, "elevation", elevation);
        inject(task, "settings", settings);

        assertTrue(run(task).failed());

        org.mockito.ArgumentCaptor<AuditEvent> captor =
                org.mockito.ArgumentCaptor.forClass(AuditEvent.class);
        verify(audit, times(3)).append(captor.capture());
        AuditEvent event = captor.getAllValues().get(2);
        assertEquals("RETENTION", event.action());
        assertEquals("ERROR", event.outcome());
        assertTrue(event.message().contains("settings could not be read"));
        assertEquals("-1", event.metadata().get("requestRetentionHours"));
    }

    @Test
    void retentionExpiresLapsedElevationsAndAuditsOneRowPerHolder() throws Exception {
        AuditRetentionJobExecutor task = task();
        AuditService audit = mock(AuditService.class);
        JobManagerSettings settings = mock(JobManagerSettings.class);
        ActionRequestStore requests = mock(ActionRequestStore.class);
        ElevationService elevation = mock(ElevationService.class);
        when(settings.auditRetentionDays()).thenReturn(90);
        when(settings.requestRetentionHours()).thenReturn(24);
        when(audit.append(any())).thenReturn(true);
        when(audit.purge(90)).thenReturn(new JobDtos.PurgeOutcome(0, 0L, 0));
        when(requests.purgeOlderThan(anyLong())).thenReturn(0);
        Instant now = Instant.now();
        ElevationService.State alice = new ElevationService.State("grant-1", "alice", "incident",
                null, now.minusSeconds(3600), now.minusSeconds(60));
        ElevationService.State bob = new ElevationService.State("grant-2", "bob", "incident",
                null, now.minusSeconds(1800), now.minusSeconds(30));
        when(elevation.lapsed()).thenReturn(List.of(alice, bob));
        when(elevation.clearLapsed(any())).thenReturn(true);
        inject(task, "auditService", audit);
        inject(task, "requestStore", requests);
        inject(task, "elevation", elevation);
        inject(task, "settings", settings);

        assertTrue(run(task).succeeded());

        org.mockito.ArgumentCaptor<AuditEvent> captor =
                org.mockito.ArgumentCaptor.forClass(AuditEvent.class);
        verify(audit, times(4)).append(captor.capture());
        List<AuditEvent> expired = captor.getAllValues().stream()
                .filter(event -> "ELEVATION".equals(event.action())).toList();
        assertEquals(2, expired.size());
        assertEquals("EXPIRED", expired.get(0).outcome());
        assertEquals("alice", expired.get(0).actor());
        assertEquals("bob", expired.get(1).actor());
        assertTrue(expired.get(0).message().contains("lapsed at"), expired.get(0).message());
        verify(elevation).clearLapsed(alice);
        verify(elevation).clearLapsed(bob);
        verify(elevation).clearRevoked();
    }

    @Test
    void anElevationExpiryFailureIsIsolatedFromAuditAndRequestCleanup() throws Exception {
        AuditRetentionJobExecutor task = task();
        AuditService audit = mock(AuditService.class);
        JobManagerSettings settings = mock(JobManagerSettings.class);
        ActionRequestStore requests = mock(ActionRequestStore.class);
        ElevationService elevation = mock(ElevationService.class);
        when(settings.auditRetentionDays()).thenReturn(90);
        when(settings.requestRetentionHours()).thenReturn(24);
        when(audit.append(any())).thenReturn(true);
        when(audit.purge(90)).thenReturn(new JobDtos.PurgeOutcome(0, 0L, 0));
        when(requests.purgeOlderThan(anyLong())).thenReturn(0);
        when(elevation.lapsed()).thenThrow(new IllegalStateException("store unavailable"));
        inject(task, "auditService", audit);
        inject(task, "requestStore", requests);
        inject(task, "elevation", elevation);
        inject(task, "settings", settings);

        assertTrue(run(task).failed());

        verify(audit).purge(90);
        verify(requests).purgeOlderThan(24L * 3_600_000L);
    }

    @Test
    void elevationExpiryAuditFailuresAreIsolatedPerHolder() throws Exception {
        AuditRetentionJobExecutor task = task();
        AuditService audit = mock(AuditService.class);
        JobManagerSettings settings = mock(JobManagerSettings.class);
        ActionRequestStore requests = mock(ActionRequestStore.class);
        ElevationService elevation = mock(ElevationService.class);
        when(settings.auditRetentionDays()).thenReturn(90);
        when(settings.requestRetentionHours()).thenReturn(24);
        when(audit.purge(90)).thenReturn(new JobDtos.PurgeOutcome(0, 0L, 0));
        when(requests.purgeOlderThan(anyLong())).thenReturn(0);
        Instant now = Instant.now();
        ElevationService.State alice = new ElevationService.State("grant-1", "alice", "incident",
                null, now.minusSeconds(3600), now.minusSeconds(60));
        ElevationService.State bob = new ElevationService.State("grant-2", "bob", "incident",
                null, now.minusSeconds(1800), now.minusSeconds(30));
        ElevationService.State carol = new ElevationService.State("grant-3", "carol", "incident",
                null, now.minusSeconds(1200), now.minusSeconds(10));
        when(elevation.lapsed()).thenReturn(Arrays.asList(null, alice, bob, carol));
        when(elevation.clearLapsed(any())).thenReturn(true);
        when(audit.append(any())).thenAnswer(invocation -> {
            AuditEvent event = invocation.getArgument(0);
            if ("ELEVATION".equals(event.action())) {
                if ("alice".equals(event.actor())) {
                    throw new IllegalStateException("audit store down");
                }
                if ("bob".equals(event.actor())) {
                    return false;
                }
            }
            return true;
        });
        inject(task, "auditService", audit);
        inject(task, "requestStore", requests);
        inject(task, "elevation", elevation);
        inject(task, "settings", settings);

        assertTrue(run(task).failed());

        verify(elevation).lapsed();
        verify(audit, times(5)).append(any());
        verify(elevation, never()).clearLapsed(alice);
        verify(elevation, never()).clearLapsed(bob);
        verify(elevation).clearLapsed(carol);
    }

    @Test
    void aMissingElevationExpiryResultIsTolerated() throws Exception {
        AuditRetentionJobExecutor task = task();
        AuditService audit = mock(AuditService.class);
        JobManagerSettings settings = mock(JobManagerSettings.class);
        ActionRequestStore requests = mock(ActionRequestStore.class);
        ElevationService elevation = mock(ElevationService.class);
        when(settings.auditRetentionDays()).thenReturn(90);
        when(settings.requestRetentionHours()).thenReturn(24);
        when(audit.append(any())).thenReturn(true);
        when(audit.purge(90)).thenReturn(new JobDtos.PurgeOutcome(0, 0L, 0));
        when(requests.purgeOlderThan(anyLong())).thenReturn(0);
        when(elevation.lapsed()).thenReturn(null);
        inject(task, "auditService", audit);
        inject(task, "requestStore", requests);
        inject(task, "elevation", elevation);
        inject(task, "settings", settings);

        assertTrue(run(task).succeeded());

        verify(elevation).lapsed();
    }

    @Test
    void retentionEvictsQuarantineOnEveryNightlyRunEvenWhenNothingWasCaptured() throws Exception {
        AuditRetentionJobExecutor task = task();
        AuditService audit = mock(AuditService.class);
        JobManagerSettings settings = mock(JobManagerSettings.class);
        ActionRequestStore requests = mock(ActionRequestStore.class);
        ElevationService elevation = mock(ElevationService.class);
        QuarantineService quarantine = mock(QuarantineService.class);
        when(elevation.lapsed()).thenReturn(List.of());
        when(settings.auditRetentionDays()).thenReturn(90);
        when(settings.requestRetentionHours()).thenReturn(24);
        when(audit.append(any())).thenReturn(true);
        when(audit.purge(90)).thenReturn(new JobDtos.PurgeOutcome(0, 0L, 0));
        when(requests.purgeOlderThan(anyLong())).thenReturn(0);
        inject(task, "auditService", audit);
        inject(task, "requestStore", requests);
        inject(task, "elevation", elevation);
        inject(task, "quarantine", quarantine);
        inject(task, "settings", settings);

        assertTrue(run(task).succeeded());

        verify(quarantine).evict();
    }

    @Test
    void aQuarantineEvictionFailureIsIsolatedFromTheOtherRetentionSweeps() throws Exception {
        AuditRetentionJobExecutor task = task();
        AuditService audit = mock(AuditService.class);
        JobManagerSettings settings = mock(JobManagerSettings.class);
        ActionRequestStore requests = mock(ActionRequestStore.class);
        ElevationService elevation = mock(ElevationService.class);
        QuarantineService quarantine = mock(QuarantineService.class);
        when(elevation.lapsed()).thenReturn(List.of());
        when(settings.auditRetentionDays()).thenReturn(90);
        when(settings.requestRetentionHours()).thenReturn(24);
        when(audit.append(any())).thenReturn(true);
        when(audit.purge(90)).thenReturn(new JobDtos.PurgeOutcome(0, 0L, 0));
        when(requests.purgeOlderThan(anyLong())).thenReturn(0);
        org.mockito.Mockito.doThrow(new IllegalStateException("quarantine store down"))
                .when(quarantine).evict();
        inject(task, "auditService", audit);
        inject(task, "requestStore", requests);
        inject(task, "elevation", elevation);
        inject(task, "quarantine", quarantine);
        inject(task, "settings", settings);

        assertTrue(run(task).failed());

        verify(audit).purge(90);
        verify(requests).purgeOlderThan(24L * 3_600_000L);
        verify(elevation).lapsed();
        verify(quarantine).evict();
    }

    private static AuditRetentionJobExecutor task() {
        return new AuditRetentionJobExecutor();
    }

    private static JobExecutionResult run(AuditRetentionJobExecutor task) {
        return task.process(mock(Job.class), jobContext());
    }

    private static JobExecutionContext jobContext() {
        JobExecutionContext context = mock(JobExecutionContext.class);
        JobExecutionContext.ResultBuilder results = mock(JobExecutionContext.ResultBuilder.class);
        JobExecutionResult succeeded = result(true, false, false);
        JobExecutionResult failed = result(false, false, true);
        when(context.result()).thenReturn(results);
        when(results.succeeded()).thenReturn(succeeded);
        when(results.failed()).thenReturn(failed);
        return context;
    }

    private static JobExecutionResult result(boolean succeeded, boolean cancelled, boolean failed) {
        JobExecutionResult result = mock(JobExecutionResult.class);
        when(result.succeeded()).thenReturn(succeeded);
        when(result.cancelled()).thenReturn(cancelled);
        when(result.failed()).thenReturn(failed);
        return result;
    }

    private static void inject(Object target, String field, Object value) throws Exception {
        Field declared = target.getClass().getDeclaredField(field);
        declared.setAccessible(true);
        declared.set(target, value);
    }
}

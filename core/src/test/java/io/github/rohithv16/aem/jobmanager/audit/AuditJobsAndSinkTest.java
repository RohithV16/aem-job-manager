package io.github.rohithv16.aem.jobmanager.audit;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.service.ConsoleMetrics;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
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
        ConsoleMetrics metrics = mock(ConsoleMetrics.class);
        inject(sink, "metrics", metrics);

        assertTrue(sink.accept(SinkRecord.of(mock(AuditEvent.class), "author", "us-east-1")));

        verify(metrics).sink("logger", "sent");
        assertEquals(1L, sink.health().get("sent"));
        assertEquals(0L, sink.health().get("failed"));
    }

    @Test
    void aSinkThatCannotWriteReportsTheFailureInsteadOfThrowing() throws Exception {
        LoggerAuditSink sink = new LoggerAuditSink();
        ConsoleMetrics metrics = mock(ConsoleMetrics.class);
        org.mockito.Mockito.doThrow(new IllegalStateException("metrics down"))
                .when(metrics).sink("logger", "sent");
        inject(sink, "metrics", metrics);

        assertFalse(sink.accept(SinkRecord.of(mock(AuditEvent.class), "author", null)));

        verify(metrics).sink("logger", "failed");
        assertEquals(1L, sink.health().get("failed"));
    }

    @Test
    void retentionPurgesAtTheConfiguredCutoff() throws Exception {
        AuditRetentionTask task = new AuditRetentionTask();
        AuditService audit = mock(AuditService.class);
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.auditRetentionDays()).thenReturn(90);
        when(audit.append(any())).thenReturn(true);
        when(audit.purge(90, "retention-task")).thenReturn(
                new JobDtos.PurgeOutcome(2, 40L, 1));
        inject(task, "auditService", audit);
        inject(task, "settings", settings);

        task.run();

        verify(audit).purge(90, "retention-task");
    }

    @Test
    void retentionDoesNotPurgeWhenTheIntentCannotBeAudited() throws Exception {
        AuditRetentionTask task = new AuditRetentionTask();
        AuditService audit = mock(AuditService.class);
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.auditRetentionDays()).thenReturn(90);
        when(audit.append(any())).thenReturn(false);
        inject(task, "auditService", audit);
        inject(task, "settings", settings);

        task.run();

        verify(audit, never()).purge(anyInt(), anyString());
        org.mockito.ArgumentCaptor<AuditEvent> event =
                org.mockito.ArgumentCaptor.forClass(AuditEvent.class);
        verify(audit).append(event.capture());
        assertEquals("INTENT", event.getValue().outcome());
    }

    @Test
    void retentionRecordsAPurgeAuditEvent() throws Exception {
        AuditRetentionTask task = new AuditRetentionTask();
        AuditService audit = mock(AuditService.class);
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.auditRetentionDays()).thenReturn(90);
        when(audit.append(any())).thenReturn(true);
        when(audit.purge(90, "retention-task")).thenReturn(
                new JobDtos.PurgeOutcome(2, 40L, 1));
        inject(task, "auditService", audit);
        inject(task, "settings", settings);

        task.run();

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
    void aRetentionFailureIsLoggedNotThrown() throws Exception {
        AuditRetentionTask task = new AuditRetentionTask();
        AuditService audit = mock(AuditService.class);
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.auditRetentionDays()).thenReturn(30);
        when(audit.append(any())).thenReturn(true);
        when(audit.purge(anyInt(), anyString())).thenThrow(new IllegalStateException("store down"));
        inject(task, "auditService", audit);
        inject(task, "settings", settings);

        task.run();

        verify(audit).purge(30, "retention-task");
    }

    private static void inject(Object target, String field, Object value) throws Exception {
        Field declared = target.getClass().getDeclaredField(field);
        declared.setAccessible(true);
        declared.set(target, value);
    }
}

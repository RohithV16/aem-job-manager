package io.github.rohithv16.aem.jobmanager.audit;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.service.ConsoleMetrics;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.time.LocalDate;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The nightly jobs and the logger sink: retention seals before it purges, a hold-blocked purge is
 * still a success, and a sink that cannot write reports itself rather than failing the caller.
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
    void retentionSealsYesterdayBeforeItPurges() throws Exception {
        AuditRetentionTask task = new AuditRetentionTask();
        AuditService audit = mock(AuditService.class);
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.auditSeal()).thenReturn(true);
        when(settings.auditRetentionDays()).thenReturn(90);
        when(audit.seal(any())).thenReturn(
                new AuditChain.Seal("2026-12-10", 5, "hh", "path", "head-a", "head-b"));
        when(audit.purge(90, "retention-task")).thenReturn(
                new JobDtos.PurgeOutcome(2, 40L, 1, java.util.List.of("2026-01-01"), "receipt-1",
                        "none", true));
        inject(task, "auditService", audit);
        inject(task, "settings", settings);

        task.run();

        verify(audit).seal(LocalDate.now().minusDays(1));
        verify(audit).purge(90, "retention-task");
    }

    @Test
    void retentionSkipsTheSealWhenSealingIsOffAndToleratesNoSealAndNoReceipt() throws Exception {
        AuditRetentionTask task = new AuditRetentionTask();
        AuditService audit = mock(AuditService.class);
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.auditSeal()).thenReturn(false);
        when(settings.auditRetentionDays()).thenReturn(30);
        when(audit.purge(anyInt(), anyString())).thenReturn(
                new JobDtos.PurgeOutcome(0, 0L, 0, java.util.List.of(), null, null, true));
        inject(task, "auditService", audit);
        inject(task, "settings", settings);

        task.run();

        verify(audit, never()).seal(any());
        verify(audit).purge(30, "retention-task");

        when(settings.auditSeal()).thenReturn(true);
        when(audit.seal(any())).thenReturn(null);
        task.run();
    }

    @Test
    void aRetentionFailureIsLoggedNotThrown() throws Exception {
        AuditRetentionTask task = new AuditRetentionTask();
        AuditService audit = mock(AuditService.class);
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.auditSeal()).thenReturn(true);
        when(audit.seal(any())).thenThrow(new IllegalStateException("chain unavailable"));
        inject(task, "auditService", audit);
        inject(task, "settings", settings);

        task.run();

        verify(audit, never()).purge(eq(0), anyString());
    }

    private static void inject(Object target, String field, Object value) throws Exception {
        Field declared = target.getClass().getDeclaredField(field);
        declared.setAccessible(true);
        declared.set(target, value);
    }
}

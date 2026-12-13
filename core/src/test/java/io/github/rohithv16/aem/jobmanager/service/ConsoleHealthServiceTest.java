package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.service.impl.ConsoleHealthServiceImpl;
import io.github.rohithv16.aem.jobmanager.service.impl.ConsoleMetricsImpl;

import io.github.rohithv16.aem.jobmanager.audit.AuditSinkService;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.apache.sling.event.jobs.JobManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * F6.3: a check that cannot decide reports UNKNOWN, the aggregate is worst-row-wins, and a slow
 * AEM queue is a WARN on the platform check - never a CRITICAL console failure.
 */
class ConsoleHealthServiceTest {

    private ConsoleHealthService health;
    private ConsoleMetrics metrics;
    private QueueHealthService queues;
    private ReadinessService readiness;

    @BeforeEach
    void setUp() {
        health = new ConsoleHealthServiceImpl();
        metrics = new ConsoleMetricsImpl();
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.metricsEnabled()).thenReturn(true);
        when(settings.metricsIntervalSeconds()).thenReturn(60);
        queues = mock(QueueHealthService.class);
        readiness = mock(ReadinessService.class);
        when(readiness.report(null)).thenReturn(
                new ReadinessService.Report("PASS", 0, 0, 0, Instant.now().toString(), List.of()));
        when(queues.board()).thenReturn(new QueueHealthService.Board(Instant.now().toString(),
                "NO_DATA", 300_000L, 50, false, List.of(), List.of(), false, 0L, 180_000L, 0L));
        when(queues.healthRows()).thenReturn(List.of());
        when(queues.sloMs()).thenReturn(300_000L);

        AuditSinkService sinks = mock(AuditSinkService.class);
        when(sinks.health()).thenReturn(List.of(
                Map.of("id", "jcr", "enabled", true, "durable", true)));

        inject(health, "settings", settings);
        inject(health, "metrics", metrics);
        inject(health, "queueHealth", queues);
        inject(health, "readiness", readiness);
        inject(health, "sinks", sinks);
        inject(health, "jobManager", mock(JobManager.class));
    }

    @Test
    void unknownIsNeverGreen() {
        ConsoleHealthService.Report report = health.report();

        assertEquals("UNKNOWN", report.status());
        assertNotEquals("PASS", report.status());
        assertTrue(row(report, "sampler").status().equals("UNKNOWN"));
        assertTrue(row(report, "queues").status().equals("UNKNOWN"),
                "an empty queue board is NO_DATA, which must not read as a passing SLO");
    }

    @Test
    void aFailedAuditWriteTurnsTheConsoleRed() {
        metrics.auditResult(true, System.currentTimeMillis() - 60_000L);
        metrics.auditResult(false, System.currentTimeMillis());

        ConsoleHealthService.Report report = health.report();

        assertEquals("FAIL", report.status());
        assertEquals("FAIL", row(report, "audit").status());
        assertEquals(1, report.fail());
    }

    @Test
    void aStaleSamplerIsAWarningNotAFailure() {
        metrics.auditResult(true, System.currentTimeMillis());
        metrics.samplerTick(true, System.currentTimeMillis() - 10 * 60_000L);
        metrics.snapshotWritten(true, System.currentTimeMillis());

        ConsoleHealthService.Report report = health.report();

        assertEquals("WARN", row(report, "sampler").status());
        assertEquals("WARN", report.status());
    }

    @Test
    void aQueueBreachIsAWarnOnThePlatformScopeOnly() {
        metrics.auditResult(true, System.currentTimeMillis());
        metrics.samplerTick(true, System.currentTimeMillis());
        metrics.snapshotWritten(true, System.currentTimeMillis());
        when(queues.healthRows()).thenReturn(List.of(Map.of(
                "id", "queue-default", "queue", "default", "status", "WARN",
                "detail", "The oldest waiting job has waited 9 min (SLO 5 min).",
                "fix", "Check consumers.")));
        when(queues.board()).thenReturn(new QueueHealthService.Board(Instant.now().toString(),
                "BREACH", 300_000L, 50, false, List.of(), List.of(), false, 0L, 180_000L, 0L));

        ConsoleHealthService.Report report = health.report();

        assertEquals("WARN", report.status());
        assertEquals(0, report.fail());
        ConsoleHealthService.Row queue = row(report, "queue-default");
        assertEquals("platform", queue.scope());
        assertEquals("WARN", queue.status());
    }

    @Test
    void aMissingJobManagerIsAConsoleFailure() {
        inject(health, "jobManager", null);
        assertEquals("FAIL", row(health.report(), "jobManager").status());
    }

    @Test
    void statusRanksFailAboveWarnAboveUnknownAbovePass() {
        assertEquals("FAIL", ConsoleHealthService.status(List.of(
                new ConsoleHealthService.Row("a", "a", "PASS", "", null, "console"),
                new ConsoleHealthService.Row("b", "b", "UNKNOWN", "", null, "console"),
                new ConsoleHealthService.Row("c", "c", "FAIL", "", null, "console"))));
        assertEquals("UNKNOWN", ConsoleHealthService.status(List.of(
                new ConsoleHealthService.Row("a", "a", "PASS", "", null, "console"),
                new ConsoleHealthService.Row("b", "b", "UNKNOWN", "", null, "console"))));
        assertEquals("PASS", ConsoleHealthService.status(List.of(
                new ConsoleHealthService.Row("a", "a", "PASS", "", null, "console"))));
    }

    @Test
    void aDisabledSamplerIsUnknownNotPass() {
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.metricsEnabled()).thenReturn(false);
        inject(health, "settings", settings);
        ConsoleHealthService.Report report = health.report();
        assertEquals("UNKNOWN", row(report, "sampler").status());
        assertFalse("PASS".equals(row(report, "snapshot").status()));
    }

    @Test
    void aDisabledDurableStoreIsAFailureNotAFallbackPass() {
        AuditSinkService sinks = mock(AuditSinkService.class);
        when(sinks.health()).thenReturn(List.of(
                Map.of("id", "jcr", "enabled", false, "durable", true)));
        when(sinks.configuredSinkIds()).thenReturn(java.util.Set.of("logger"));
        when(sinks.unregisteredSinkIds()).thenReturn(java.util.Set.of());
        inject(health, "sinks", sinks);

        ConsoleHealthService.Report report = health.report();

        assertEquals("FAIL", row(report, "sink-jcr").status());
        assertEquals("FAIL", row(report, "sinks").status(),
                "no durable store and no enabled side sink is a FAIL, not a PASS");
    }

    @Test
    void aConfiguredSinkIdNoSinkAnswersToIsAWarningNamingIt() {
        AuditSinkService sinks = mock(AuditSinkService.class);
        when(sinks.health()).thenReturn(List.of(
                Map.of("id", "jcr", "enabled", true, "durable", true)));
        when(sinks.unregisteredSinkIds()).thenReturn(java.util.Set.of("loger"));
        inject(health, "sinks", sinks);

        ConsoleHealthService.Row unknown = row(health.report(), "sink-unknown-loger");

        assertEquals("WARN", unknown.status());
        assertTrue(unknown.detail().contains("loger"));
    }

    @Test
    void aStaleQueueBoardIsUnknownAndNeverReSampled() {
        when(queues.board()).thenReturn(new QueueHealthService.Board(Instant.now().toString(),
                "PASS", 300_000L, 50, false, List.of(), List.of(), true, 600_000L, 180_000L, 5L));

        ConsoleHealthService.Row queuesRow = row(health.report(), "queues");

        assertEquals("UNKNOWN", queuesRow.status());
        assertTrue(queuesRow.detail().contains("staleness bound"));
    }

    private static ConsoleHealthService.Row row(ConsoleHealthService.Report report, String id) {
        return report.rows().stream().filter(row -> id.equals(row.id())).findFirst()
                .orElseThrow(() -> new AssertionError("No row " + id + " in " + report.rows()));
    }

    private static void inject(Object target, String field, Object value) {
        try {
            Field handle = ConsoleHealthServiceImpl.class.getDeclaredField(field);
            handle.setAccessible(true);
            handle.set(target, value);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("Cannot inject " + field, exception);
        }
    }
}

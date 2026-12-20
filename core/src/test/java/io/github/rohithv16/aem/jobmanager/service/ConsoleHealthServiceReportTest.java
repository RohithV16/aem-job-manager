package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.audit.AuditSinkService;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.apache.sling.event.jobs.JobManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The console health report decides whether an operator is told the console is broken or AEM is
 * merely slow. Every row is asserted in both directions: a healthy instance is PASS, and each way a
 * check can fail or be undecidable produces its own status with a fix.
 */
class ConsoleHealthServiceReportTest {

    private ConsoleHealthService service;
    private JobManagerSettings settings;
    private ConsoleMetrics metrics;
    private QueueHealthService queueHealth;
    private ReadinessService readiness;
    private AuditSinkService sinks;
    private JobManager jobManager;

    @BeforeEach
    void setUp() throws Exception {
        settings = mock(JobManagerSettings.class);
        metrics = mock(ConsoleMetrics.class);
        queueHealth = mock(QueueHealthService.class);
        readiness = mock(ReadinessService.class);
        sinks = mock(AuditSinkService.class);
        jobManager = mock(JobManager.class);

        when(settings.metricsIntervalSeconds()).thenReturn(60);
        when(settings.metricsEnabled()).thenReturn(true);
        when(metrics.samplerLastTick()).thenReturn(System.currentTimeMillis() - 1_000L);
        when(metrics.snapshotLastWrite()).thenReturn(System.currentTimeMillis() - 1_000L);
        when(metrics.snapshotLastObserved()).thenReturn(System.currentTimeMillis() - 1_000L);
        when(metrics.auditLastOk()).thenReturn(System.currentTimeMillis() - 1_000L);
        when(metrics.auditLastFailure()).thenReturn(0L);
        when(sinks.health()).thenReturn(List.of(Map.of("id", "jcr", "enabled", true)));
        when(sinks.configuredSinkIds()).thenReturn(Set.of("jcr"));
        when(sinks.unregisteredSinkIds()).thenReturn(Set.of());
        when(readiness.report(any())).thenReturn(new ReadinessService.Report("PASS", 0, 0, 0,
                "2026-12-11T00:00:00Z", List.of()));
        when(queueHealth.board()).thenReturn(board("PASS", false, 300_000L, 0L, 180_000L));
        when(queueHealth.healthRows()).thenReturn(List.of());

        service = new ConsoleHealthServiceImpl();
        set("settings", settings);
        set("metrics", metrics);
        set("queueHealth", queueHealth);
        set("readiness", readiness);
        set("sinks", sinks);
        set("jobManager", jobManager);
    }

    @Test
    void aHealthyInstanceIsAPassWithOneRowPerCheck() {
        ConsoleHealthService.Report report = service.report();

        assertEquals("PASS", report.status());
        assertEquals(0, report.fail());
        assertEquals(0, report.warn());
        assertEquals(0, report.unknown());
        assertTrue(report.rows().size() >= 6);
        assertEquals("PASS", report.shield().status());
        assertNotNull(report.generatedAt());
    }

    @Test
    void aMissingJobManagerIsAFailureOfTheConsoleScope() throws Exception {
        set("jobManager", null);

        ConsoleHealthService.Report report = service.report();

        ConsoleHealthService.Row row = row(report, "jobManager");
        assertEquals("FAIL", row.status());
        assertEquals("console", row.scope());
        assertTrue(row.detail().contains("cannot list"), row.detail());
        assertNotNull(row.fix());
    }

    @Test
    void aSamplerThatIsDisabledNeverRanOrLagsIsReportedDifferently() {
        when(settings.metricsEnabled()).thenReturn(false);
        assertEquals("UNKNOWN", row(service.report(), "sampler").status());

        when(settings.metricsEnabled()).thenReturn(true);
        when(metrics.samplerLastTick()).thenReturn(0L);
        ConsoleHealthService.Row never = row(service.report(), "sampler");
        assertEquals("UNKNOWN", never.status());
        assertTrue(never.fix().contains("Wait one interval"), never.fix());

        when(metrics.samplerLastTick()).thenReturn(System.currentTimeMillis() - 600_000L);
        ConsoleHealthService.Row lagging = row(service.report(), "sampler");
        assertEquals("WARN", lagging.status());
        assertTrue(lagging.detail().contains("more than 3 x"), lagging.detail());
    }

    @Test
    void aSnapshotWrittenByAnotherInstanceIsAPassNotAnUnknown() {
        when(metrics.snapshotLastWrite()).thenReturn(0L);
        when(metrics.snapshotLastObserved()).thenReturn(System.currentTimeMillis() - 1_000L);

        ConsoleHealthService.Row row = row(service.report(), "snapshot");

        assertEquals("PASS", row.status());
        assertTrue(row.detail().contains("another instance"), row.detail());
    }

    @Test
    void aStaleOrMissingSnapshotIsReportedAsSuch() {
        when(metrics.snapshotLastWrite()).thenReturn(0L);
        when(metrics.snapshotLastObserved()).thenReturn(0L);
        assertEquals("UNKNOWN", row(service.report(), "snapshot").status());

        when(settings.metricsEnabled()).thenReturn(false);
        assertEquals("UNKNOWN", row(service.report(), "snapshot").status());

        when(settings.metricsEnabled()).thenReturn(true);
        when(metrics.snapshotLastWrite()).thenReturn(System.currentTimeMillis() - 600_000L);
        ConsoleHealthService.Row stale = row(service.report(), "snapshot");
        assertEquals("WARN", stale.status());
        assertTrue(stale.detail().contains("was written"), stale.detail());
    }

    @Test
    void auditWritesAreUnknownUntilOneHasBeenAttemptedAndFailWhenTheLastOneDid() {
        when(metrics.auditLastOk()).thenReturn(0L);
        when(metrics.auditLastFailure()).thenReturn(0L);
        assertEquals("UNKNOWN", row(service.report(), "audit").status());

        when(metrics.auditLastFailure()).thenReturn(System.currentTimeMillis());
        ConsoleHealthService.Row failed = row(service.report(), "audit");
        assertEquals("FAIL", failed.status());
        assertTrue(failed.detail().contains("failing closed"), failed.detail());
        assertTrue(failed.fix().contains("service-user"), failed.fix());
    }

    @Test
    void aDurableStoreThatIsNotConfiguredIsAFailureNotASilentFallback() {
        when(sinks.health()).thenReturn(List.of(Map.of("id", "jcr", "enabled", false)));

        ConsoleHealthService.Row row = row(service.report(), "sink-jcr");

        assertEquals("FAIL", row.status());
        assertTrue(row.detail().contains("no durable audit store"), row.detail());
    }

    @Test
    void sideSinksReportTheirLastErrorAsAWarnAndStaySoft() {
        when(sinks.health()).thenReturn(List.of(
                Map.of("id", "jcr", "enabled", true),
                Map.of("id", "webhook", "enabled", true, "lastError", "connect timeout"),
                Map.of("id", "logger", "enabled", true, "dispatcherLastError", "queue full"),
                Map.of("id", "disabled", "enabled", false)));

        ConsoleHealthService.Report report = service.report();

        ConsoleHealthService.Row webhook = row(report, "sink-webhook");
        assertEquals("WARN", webhook.status());
        assertTrue(webhook.detail().contains("connect timeout"), webhook.detail());
        assertTrue(row(report, "sink-logger").detail().contains("queue full"));
        assertTrue(report.rows().stream().noneMatch(candidate -> "sink-disabled".equals(candidate.id())),
                "a disabled side sink is not a row the operator must act on");
    }

    @Test
    void anUnregisteredSinkIdIsAWarnRatherThanASilentPass() {
        when(sinks.unregisteredSinkIds()).thenReturn(Set.of("JCR"));

        ConsoleHealthService.Row row = row(service.report(), "sink-unknown-JCR");

        assertEquals("WARN", row.status());
        assertTrue(row.detail().contains("case-sensitive"), row.detail());
    }

    @Test
    void noEnabledSinkAtAllIsAFailure() {
        when(sinks.health()).thenReturn(List.of(
                Map.of("id", "jcr", "enabled", false),
                Map.of("id", "webhook", "enabled", false)));

        ConsoleHealthService.Report report = service.report();

        ConsoleHealthService.Row row = row(report, "sinks");
        assertEquals("FAIL", row.status());
        assertTrue(row.detail().contains("Every audited write is refused"), row.detail());
    }

    @Test
    void aMissingSinkDispatcherIsUnknownNotGreen() throws Exception {
        set("sinks", null);

        ConsoleHealthService.Row row = row(service.report(), "sinks");

        assertEquals("UNKNOWN", row.status());
        assertNull(row.fix());
    }

    @Test
    void readinessFailuresAreAWarnThatNamesAtMostFiveChecks() {
        List<ReadinessService.Check> checks = new java.util.ArrayList<>();
        for (int index = 0; index < 7; index++) {
            checks.add(ReadinessService.Check.fail("id" + index, "Check " + index, "broken", "fix"));
        }
        when(readiness.report(any())).thenReturn(new ReadinessService.Report("FAIL", 7, 0, 0,
                "2026-12-11T00:00:00Z", checks));

        ConsoleHealthService.Row row = row(service.report(), "readiness");

        assertEquals("WARN", row.status(), "a broken configuration is not a broken console");
        assertTrue(row.detail().contains("7 readiness check(s) failed"), row.detail());
        assertFalse(row.detail().contains("Check 5"), "the row names at most five checks");
        assertTrue(row.detail().contains("Check 4"), row.detail());
    }

    @Test
    void aReadinessWarnOrAllSkippedIsNotReportedAsPass() {
        when(readiness.report(any())).thenReturn(new ReadinessService.Report("WARN", 0, 1, 0,
                "2026-12-11T00:00:00Z", List.of(
                ReadinessService.Check.warn("prefixes", "Topic prefixes", "unmatched", null))));
        ConsoleHealthService.Row warn = row(service.report(), "readiness");
        assertEquals("WARN", warn.status());
        assertTrue(warn.detail().contains("warned"), warn.detail());

        when(readiness.report(any())).thenReturn(new ReadinessService.Report("PASS", 0, 0, 2,
                "2026-12-11T00:00:00Z", List.of(
                ReadinessService.Check.skip("a", "A", "skipped"),
                ReadinessService.Check.skip("b", "B", "skipped"))));
        ConsoleHealthService.Row skipped = row(service.report(), "readiness");
        assertEquals("UNKNOWN", skipped.status());
    }

    @Test
    void aReadinessDoctorThatThrowsIsUnknown() {
        when(readiness.report(any())).thenThrow(new IllegalStateException("no resolver"));

        ConsoleHealthService.Row row = row(service.report(), "readiness");

        assertEquals("UNKNOWN", row.status());
        assertTrue(row.detail().contains("IllegalStateException"), row.detail());
    }

    @Test
    void aQueueBoardThatCannotBeSampledIsUnknown() {
        when(queueHealth.board()).thenThrow(new IllegalStateException("sampler down"));

        assertEquals("UNKNOWN", row(service.report(), "queues").status());
    }

    @Test
    void aStaleQueueBoardReportsItsAgeInsteadOfSamplingAgain() {
        when(queueHealth.board()).thenReturn(board("PASS", true, 300_000L, 12_000L, 180_000L));

        ConsoleHealthService.Row row = row(service.report(), "queues");

        assertEquals("UNKNOWN", row.status());
        assertTrue(row.detail().contains("12 s old"), row.detail());
        assertTrue(row.detail().contains("does not re-sample"), row.detail());
    }

    @Test
    void avenueWithoutSamplesIsNotAPassingSlo() {
        when(queueHealth.board()).thenReturn(board("NO_DATA", false, 300_000L, -1L, 180_000L));

        ConsoleHealthService.Row row = row(service.report(), "queues");

        assertEquals("UNKNOWN", row.status());
        assertTrue(row.detail().contains("empty board is not a passing SLO"), row.detail());
    }

    @Test
    void queueRowsBecomeWarnsAndAPassIsStatedWhenThereAreNone() {
        when(queueHealth.healthRows()).thenReturn(List.of(
                Map.of("id", "queue-import", "queue", "import", "detail", "waiting 12m", "fix", "scale")));

        ConsoleHealthService.Row row = row(service.report(), "queue-import");
        assertEquals("WARN", row.status());
        assertEquals("Queue import", row.label());
        assertEquals("platform", row.scope());

        when(queueHealth.healthRows()).thenReturn(List.of());
        ConsoleHealthService.Row pass = row(service.report(), "queues");
        assertEquals("PASS", pass.status());
        assertTrue(pass.detail().contains("300 s wait SLO"), pass.detail());
    }

    @Test
    void theReportStatusIsTheWorstRowAndCountsAgreeWithIt() {
        List<ConsoleHealthService.Row> rows = List.of(
                new ConsoleHealthService.Row("a", "A", "PASS", "", null, "console"),
                new ConsoleHealthService.Row("b", "B", "UNKNOWN", "", null, "console"),
                new ConsoleHealthService.Row("c", "C", "WARN", "", null, "console"),
                new ConsoleHealthService.Row("d", "D", "FAIL", "", null, "console"));
        assertEquals("FAIL", ConsoleHealthService.status(rows));
        assertEquals("WARN", ConsoleHealthService.status(rows.subList(0, 3)));
        assertEquals("UNKNOWN", ConsoleHealthService.status(rows.subList(0, 2)));
        assertEquals("PASS", ConsoleHealthService.status(rows.subList(0, 1)));
        assertEquals("PASS", ConsoleHealthService.status(List.of()));

        ConsoleHealthService.Report report = service.report();
        assertEquals(0, report.unknown());
        assertNotNull(report.shield());
    }

    // --- fixtures -------------------------------------------------------------------------------

    private static ConsoleHealthService.Row row(ConsoleHealthService.Report report, String id) {
        return report.rows().stream().filter(candidate -> id.equals(candidate.id())).findFirst()
                .orElseThrow(() -> new AssertionError("no row " + id + " in " + report.rows()));
    }

    private static QueueHealthService.Board board(String sloState, boolean stale, long sloMs,
                                                  long ageMs, long staleAfterMs) {
        return new QueueHealthService.Board("2026-12-11T00:00:00Z", sloState, sloMs, 50, false,
                List.of(), List.of(), stale, ageMs, staleAfterMs, 12L);
    }

    private void set(String field, Object value) throws Exception {
        Field declared = ConsoleHealthServiceImpl.class.getDeclaredField(field);
        declared.setAccessible(true);
        declared.set(service, value);
    }
}

package io.github.rohithv16.aem.jobmanager.service.impl;

import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.service.ConsoleHealthService;
import io.github.rohithv16.aem.jobmanager.service.QueueBoardScoping;
import io.github.rohithv16.aem.jobmanager.service.QueueHealthService;
import io.github.rohithv16.aem.jobmanager.service.ReadinessService;
import io.github.rohithv16.aem.jobmanager.service.TopicCatalog;

import io.github.rohithv16.aem.jobmanager.audit.AuditSinkService;
import io.github.rohithv16.aem.jobmanager.audit.AuditWriteHealth;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.apache.sling.event.jobs.JobManager;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;
import org.osgi.service.component.annotations.ReferencePolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Console health report for the console itself.
 *
 * <p>Two things this must get right:</p>
 * <ul>
 *   <li><b>Unknown is not green.</b> When a check cannot decide - no queue can be measured, a
 *       readiness row is skipped, or no audit sink is enabled - it returns {@code UNKNOWN}.
 *       {@link ConsoleHealthService#status(List)} ranks FAIL over WARN over UNKNOWN over PASS.</li>
 *   <li><b>Console broken vs AEM slow.</b> Rows carry a {@code scope}: {@code console} rows describe
 *       this bundle and its audit sinks; {@code platform} rows describe AEM's own queue and
 *       readiness, so a slow queue is never misreported as a broken console.</li>
 * </ul>
 *
 * <p>The report backs {@code /api/health.model.json}.</p>
 */
@Component(service = ConsoleHealthService.class, immediate = true)
public class ConsoleHealthServiceImpl implements ConsoleHealthService {

    private static final Logger LOG = LoggerFactory.getLogger(ConsoleHealthServiceImpl.class);
    private static final String STATUS_UNKNOWN = "UNKNOWN";
    private static final String SCOPE_CONSOLE = "console";
    private static final String SINKS_ID = "sinks";
    private static final String SINKS_LABEL = "Audit sinks";
    private static final String AUDIT_SINK_PREFIX = "Audit sink: ";
    private static final String READINESS_ID = "readiness";
    private static final String READINESS_LABEL = "Readiness doctor";
    private static final String SCOPE_PLATFORM = "platform";
    private static final String QUEUES_ID = "queues";
    private static final String QUEUES_LABEL = "Queue wait SLO";
    private static final String AUDIT_WRITE_ID = "audit-write";
    private static final String AUDIT_WRITE_LABEL = "Durable audit writes";

    @Reference
    private QueueHealthService queueHealth;

    @Reference
    private ReadinessService readiness;

    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    @SuppressWarnings("java:S3077")
    private volatile TopicCatalog catalog;

    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    @SuppressWarnings("java:S3077")
    private volatile AuditSinkService sinks;

    /** the runtime outcome of the durable audit write path, if the holder is present. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    @SuppressWarnings("java:S3077")
    private volatile AuditWriteHealth auditWriteHealth;

    /** Optional on purpose: its absence is itself a FAIL row, not a model-creation exception. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    @SuppressWarnings("java:S3077")
    private volatile JobManager jobManager;

    @Override
    public Report report() {
        return report(null);
    }

    @Override
    public Report report(JobDtos.Capabilities capabilities) {
        List<Row> rows = new ArrayList<>();
        rows.add(jobManagerRow());
        rows.addAll(sinkRows());
        Row auditWrite = auditWriteRow();
        if (auditWrite != null) {
            rows.add(auditWrite);
        }
        rows.add(readinessRow());
        rows.addAll(queueRows(capabilities));
        int fail = count(rows, "FAIL");
        int warn = count(rows, "WARN");
        int unknown = count(rows, STATUS_UNKNOWN);
        return new Report(ConsoleHealthService.status(rows), fail, warn, unknown,
                Instant.now().toString(), List.copyOf(rows));
    }

    private static int count(List<Row> rows, String status) {
        int total = 0;
        for (Row row : rows) {
            if (status.equals(row.status())) {
                total++;
            }
        }
        return total;
    }

    // --- console scope --------------------------------------------------------------------------

    private Row jobManagerRow() {
        if (jobManager == null) {
            return new Row("jobManager", "JobManager service", "FAIL",
                    "No org.apache.sling.event.jobs.JobManager service is registered. The console "
                            + "cannot list, measure or control any job.", "Start (or reinstall) the "
                            + "Sling Jobs bundle; check that the event handler bundle is active.",
                    SCOPE_CONSOLE);
        }
        return new Row("jobManager", "JobManager service", "PASS",
                "The JobManager service is registered.", null, SCOPE_CONSOLE);
    }

    private List<Row> sinkRows() {
        AuditSinkService current = sinks;
        if (current == null) {
            return List.of(new Row(SINKS_ID, SINKS_LABEL, STATUS_UNKNOWN,
                    "The sink dispatcher is not available; side-sink delivery cannot be judged.",
                    null, SCOPE_CONSOLE));
        }
        List<Row> rows = new ArrayList<>();
        SinkScan scan = new SinkScan();
        for (Map<String, Object> health : current.health()) {
            addSinkRow(health, rows, scan);
        }
        if (!scan.durable && !scan.anyEnabledSideSink) {
            rows.add(new Row(SINKS_ID, SINKS_LABEL, "FAIL",
                    "No audit sink is enabled: auditSinks=" + configuredSinks(current)
                            + ". Every audited write is refused.",
                    "Set auditSinks to at least ['jcr'] or name a registered sink id.", SCOPE_CONSOLE));
        } else if (!scan.durable && current.anyFailure()) {
                    // with no durable JCR store, an unhealthy side sink leaves no evidence at all.
            rows.add(new Row(SINKS_ID, SINKS_LABEL, "FAIL",
                    "No durable audit store and the enabled side sink(s) reported a delivery "
                            + "failure; sink-only writes have no surviving record.",
                    "Re-enable 'jcr' in auditSinks or repair the failing side sink.", SCOPE_CONSOLE));
        }
        // A typo such as 'JCR' or 'loger' used to fall through to a PASS row.
        for (String unknown : current.unregisteredSinkIds()) {
            rows.add(new Row("sink-unknown-" + unknown, AUDIT_SINK_PREFIX + unknown, "WARN",
                    "'" + unknown + "' is configured in auditSinks but no sink answers to that id "
                            + "(ids are case-sensitive: jcr, logger).",
                    "Correct the id or remove it; an unmapped id receives no record.", SCOPE_CONSOLE));
        }
        if (rows.isEmpty()) {
            rows.add(new Row(SINKS_ID, SINKS_LABEL, STATUS_UNKNOWN,
                    "No configured sink could be evaluated.", null, SCOPE_CONSOLE));
        }
        return rows;
    }

    private static void addSinkRow(Map<String, Object> health, List<Row> rows, SinkScan scan) {
        String id = String.valueOf(health.getOrDefault("id", "sink"));
        boolean enabled = Boolean.TRUE.equals(health.get("enabled"));
        if (AuditSinkService.JCR_SINK_ID.equals(id)) {
            scan.durable = enabled;
            // The durable store gets its own row. Without it the fallback said PASS
            // while jcr was disabled and every write was refused.
            rows.add(enabled
                    ? new Row("sink-jcr", "Audit store: jcr", "PASS",
                            "The durable JCR store is enabled; its commit is what gates a write.",
                            null, SCOPE_CONSOLE)
                    : new Row("sink-jcr", "Audit store: jcr", "FAIL",
                            "jcr is not in auditSinks, so there is no durable audit store; "
                                    + "sink-only writes are accepted only while a configured side "
                                    + "sink acknowledges each record.",
                            "Add 'jcr' to auditSinks; a side sink is not a durable record.",
                            SCOPE_CONSOLE));
        } else if (enabled) {
            scan.anyEnabledSideSink = true;
            Object lastError = health.get("lastError");
            if (lastError == null) {
                lastError = health.get("dispatcherLastError");
            }
            rows.add(sideSinkRow(id, lastError));
        }
    }

    private static Row sideSinkRow(String id, Object lastError) {
        if (lastError != null) {
            return new Row("sink-" + id, AUDIT_SINK_PREFIX + id, "WARN",
                    "The sink is enabled and its last delivery reported: " + lastError,
                    "Side sinks fail soft: actions still succeed. Fix the endpoint or disable "
                            + "the sink in auditSinks.", SCOPE_CONSOLE);
        }
        return new Row("sink-" + id, AUDIT_SINK_PREFIX + id, "PASS",
                "Enabled, last delivery reported no error.", null, SCOPE_CONSOLE);
    }

    private static final class SinkScan {
        private boolean durable;
        private boolean anyEnabledSideSink;
    }

    private static String configuredSinks(AuditSinkService service) {
        try {
            java.util.Set<String> configured = service.configuredSinkIds();
            return configured.isEmpty() ? "[]" : configured.toString();
        } catch (RuntimeException exception) {
            return "unknown";
        }
    }

    // --- platform scope -------------------------------------------------------------------------

    private Row auditWriteRow() {
        AuditWriteHealth current = auditWriteHealth;
        if (current == null) {
            // Only absent in unit slices: the holder ships with the bundle.
            return null;
        }
        AuditWriteHealth.Snapshot snapshot = current.snapshot();
        if (snapshot == null) {
            return new Row(AUDIT_WRITE_ID, AUDIT_WRITE_LABEL, STATUS_UNKNOWN,
                    "No durable audit write has been attempted since this instance started.",
                    "Exercise an audited write or check the audit service user and the Diagnostics report.",
                    SCOPE_CONSOLE);
        }
        if ("PASS".equals(snapshot.outcome())) {
            return new Row(AUDIT_WRITE_ID, AUDIT_WRITE_LABEL, "PASS",
                    "The last durable audit write succeeded.", null, SCOPE_CONSOLE);
        }
        String status = "FAIL".equals(snapshot.outcome()) ? "FAIL" : STATUS_UNKNOWN;
        return new Row(AUDIT_WRITE_ID, AUDIT_WRITE_LABEL, status,
                "The last durable audit write reported " + snapshot.outcome() + " ("
                        + snapshot.consecutiveFailures() + " consecutive failure(s)): "
                        + snapshot.lastError(),
                "Check the audit service user's access to /var/aem-job-manager/audit and the "
                        + "Diagnostics report.",
                SCOPE_CONSOLE);
    }

    private Row readinessRow() {
        try {
            ReadinessService.Report report = readiness.report(null);
            if (report.fail() > 0) {
                List<String> failed = new ArrayList<>();
                for (ReadinessService.Check check : report.checks()) {
                    if ("FAIL".equals(check.status()) && failed.size() < 5) {
                        failed.add(check.label());
                    }
                }
                return new Row(READINESS_ID, READINESS_LABEL, "WARN",
                        report.fail() + " readiness check(s) failed: " + String.join(", ", failed)
                                + ". The console is serving, but a configured capability is broken.",
                        "Open About > Readiness for the named FAIL rows and their fixes.",
                        SCOPE_PLATFORM);
            }
            if (report.warn() > 0) {
                List<String> warned = new ArrayList<>();
                for (ReadinessService.Check check : report.checks()) {
                    if ("WARN".equals(check.status()) && warned.size() < 5) {
                        warned.add(check.label());
                    }
                }
                return new Row(READINESS_ID, READINESS_LABEL, "WARN",
                        report.warn() + " readiness check(s) warned: " + String.join(", ", warned)
                                + ". The console is serving, but a configured capability needs attention.",
                        "Open About > Readiness for the named WARN rows and their fixes.",
                        SCOPE_PLATFORM);
            }
            if (report.skip() > 0 && report.skip() == report.checks().size()) {
                return new Row(READINESS_ID, READINESS_LABEL, STATUS_UNKNOWN,
                        "Every readiness check was skipped, so readiness could not be verified.",
                        "Inspect the readiness configuration and permissions.", SCOPE_PLATFORM);
            }
            return new Row(READINESS_ID, READINESS_LABEL, "PASS",
                    "All " + report.checks().size() + " readiness checks passed"
                            + (report.skip() > 0 ? " (" + report.skip() + " skipped)" : "") + ".",
                    null, SCOPE_PLATFORM);
        } catch (RuntimeException exception) {
            LOG.debug("Readiness report unavailable for the health check", exception);
            return new Row(READINESS_ID, READINESS_LABEL, STATUS_UNKNOWN,
                    "The readiness doctor could not run: " + exception.getClass().getSimpleName(),
                    "Inspect the AEM error log.", SCOPE_PLATFORM);
        }
    }

    private List<Row> queueRows(JobDtos.Capabilities capabilities) {
        QueueHealthService.Board board;
        try {
            board = queueHealth.board();
            if (capabilities != null) {
                board = QueueBoardScoping.scope(board, capabilities, catalog);
            }
        } catch (RuntimeException exception) {
            return List.of(new Row(QUEUES_ID, QUEUES_LABEL, STATUS_UNKNOWN,
                    "The queue board could not be sampled: " + exception.getClass().getSimpleName(),
                    "Inspect the AEM error log.", SCOPE_PLATFORM));
        }
        if (board == null) {
            return List.of(new Row(QUEUES_ID, QUEUES_LABEL, STATUS_UNKNOWN,
                    "The queue board is unavailable.", "Inspect the AEM error log.", SCOPE_PLATFORM));
        }
        List<Row> rows = new ArrayList<>();
        if (board.stale()) {
            return List.of(new Row(QUEUES_ID, QUEUES_LABEL, STATUS_UNKNOWN,
                    "The queue board could not be sampled"
                            + (board.ageMs() >= 0
                            ? " (last sample " + Math.max(0, board.ageMs()) / 1000L + " s old)." : "."),
                    "Inspect the AEM error log and the JobManager service; the board is sampled "
                            + "again after the refresh bound "
                            + Math.max(0, board.staleAfterMs()) / 1000L + " s.",
                    SCOPE_PLATFORM));
        }
        for (Map<String, String> row : capabilities == null
                ? queueHealth.healthRows() : queueHealth.healthRows(board)) {
            rows.add(new Row(row.get("id"), "Queue " + row.get("queue"), "WARN",
                    row.get("detail"), row.get("fix"), SCOPE_PLATFORM));
        }
        if (rows.isEmpty()) {
            String state = board.sloState();
            if ("NO_DATA".equals(state) || STATUS_UNKNOWN.equals(state)) {
                rows.add(new Row(QUEUES_ID, QUEUES_LABEL, STATUS_UNKNOWN,
                        "No waiting job has been sampled, so the wait SLO cannot be evaluated. "
                                + "An empty board is not a passing SLO.", null, SCOPE_PLATFORM));
            } else {
                rows.add(new Row(QUEUES_ID, QUEUES_LABEL, "PASS",
                        "No queue is over its " + board.sloMs() / 1000L + " s wait SLO.", null,
                        SCOPE_PLATFORM));
            }
        }
        return rows;
    }
}

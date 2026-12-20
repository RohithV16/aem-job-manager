package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.audit.AuditSinkService;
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
 * F6.3: tagged health checks for the console itself.
 *
 * <p>Two things this must get right:</p>
 * <ul>
 *   <li><b>Unknown is not green.</b> When a check cannot decide - the sampler has never run, no
 *       audit write has been attempted, the queue board has nothing to measure - it returns
 *       {@code UNKNOWN}. {@link ConsoleHealthService#status(List)} ranks FAIL over WARN over
 *       UNKNOWN over PASS, and the two Sling health checks map UNKNOWN to WARN, never OK.</li>
 *   <li><b>Console broken vs AEM slow.</b> Rows carry a {@code scope}: {@code console} rows describe
 *       this bundle (no JobManager, audit writes failing) and can turn the console health check
 *       CRITICAL; {@code platform} rows describe AEM's own queue and can only ever be WARN on a
 *       separate check, so a slow queue is never misreported as a broken console.</li>
 * </ul>
 *
 * <p>The same report backs {@code /api/health.model.json}, so the console renders exactly the
 * status it reports to the platform.</p>
 */
@Component(service = ConsoleHealthService.class, immediate = true)
public class ConsoleHealthServiceImpl implements ConsoleHealthService {

    private static final Logger LOG = LoggerFactory.getLogger(ConsoleHealthServiceImpl.class);
    private static final String STATUS_UNKNOWN = "UNKNOWN";
    private static final String SCOPE_CONSOLE = "console";
    private static final String SAMPLER_ID = "sampler";
    private static final String SAMPLER_LABEL = "Metrics sampler";
    private static final String SNAPSHOT_ID = "snapshot";
    private static final String SNAPSHOT_LABEL = "Metrics persistence";
    private static final String AUDIT_ID = "audit";
    private static final String AUDIT_LABEL = "Audit writes";
    private static final String SINKS_ID = "sinks";
    private static final String SINKS_LABEL = "Audit sinks";
    private static final String AUDIT_SINK_PREFIX = "Audit sink: ";
    private static final String READINESS_ID = "readiness";
    private static final String READINESS_LABEL = "Readiness doctor";
    private static final String SCOPE_PLATFORM = "platform";
    private static final String QUEUES_ID = "queues";
    private static final String QUEUES_LABEL = "Queue wait SLO";

    @Reference
    private JobManagerSettings settings;

    @Reference
    private ConsoleMetrics metrics;

    @Reference
    private QueueHealthService queueHealth;

    @Reference
    private ReadinessService readiness;

    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    @SuppressWarnings("java:S3077")
    private volatile AuditSinkService sinks;

    /** Optional on purpose: its absence is itself a FAIL row, not a model-creation exception. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    @SuppressWarnings("java:S3077")
    private volatile JobManager jobManager;

    @Override
    public Report report() {
        List<Row> rows = new ArrayList<>();
        rows.add(jobManagerRow());
        rows.add(samplerRow());
        rows.add(snapshotRow());
        rows.add(auditRow());
        rows.addAll(sinkRows());
        rows.add(readinessRow());
        rows.addAll(queueRows());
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

    private Row samplerRow() {
        long intervalMs = Math.max(1, settings.metricsIntervalSeconds()) * 1000L;
        if (!settings.metricsEnabled()) {
            return new Row(SAMPLER_ID, SAMPLER_LABEL, STATUS_UNKNOWN,
                    "Snapshot sampling is disabled (metricsEnabled=false); sampler freshness cannot "
                            + "be judged. This is configuration, not a failure.", null, SCOPE_CONSOLE);
        }
        long last = metrics.samplerLastTick();
        long now = System.currentTimeMillis();
        if (last <= 0) {
            return new Row(SAMPLER_ID, SAMPLER_LABEL, STATUS_UNKNOWN,
                    "The sampler has not run on this instance yet; freshness cannot be judged.",
                    "Wait one interval (" + settings.metricsIntervalSeconds() + " s) or check the "
                            + "scheduler; the metrics sampler is registered as a Sling scheduled job.",
                    SCOPE_CONSOLE);
        }
        long age = now - last;
        if (age > 3 * intervalMs) {
            return new Row(SAMPLER_ID, SAMPLER_LABEL, "WARN",
                    "The last sampler tick was " + age / 1000L + " s ago, more than 3 x the "
                            + settings.metricsIntervalSeconds() + " s interval. Trend history is "
                            + "lagging; the console itself is serving.",
                    "Check the Sling Scheduler health and the bundle's log for sampler warnings.",
                    SCOPE_CONSOLE);
        }
        return new Row(SAMPLER_ID, SAMPLER_LABEL, "PASS",
                "The sampler ticked " + age / 1000L + " s ago (interval "
                        + settings.metricsIntervalSeconds() + " s).", null, SCOPE_CONSOLE);
    }

    private Row snapshotRow() {
        long intervalMs = Math.max(1, settings.metricsIntervalSeconds()) * 1000L;
        if (!settings.metricsEnabled()) {
            return new Row(SNAPSHOT_ID, SNAPSHOT_LABEL, STATUS_UNKNOWN,
                    "Snapshot persistence is disabled (metricsEnabled=false).", null, SCOPE_CONSOLE);
        }
        long last = Math.max(metrics.snapshotLastWrite(), metrics.snapshotLastObserved());
        if (last <= 0) {
            return new Row(SNAPSHOT_ID, SNAPSHOT_LABEL, STATUS_UNKNOWN,
                    "No snapshot has been persisted yet on this instance; writability cannot be "
                            + "proven from the sampler alone.",
                    "Wait one interval, then re-run diagnostics; the audit write probe covers the "
                            + "same service-user path.", SCOPE_CONSOLE);
        }
        long age = System.currentTimeMillis() - last;
        if (age > 3 * intervalMs) {
            return new Row(SNAPSHOT_ID, SNAPSHOT_LABEL, "WARN",
                    "The last metrics snapshot was written " + age / 1000L + " s ago (interval "
                            + settings.metricsIntervalSeconds() + " s).", "Inspect the metrics write "
                    + "WARN in the log; the trend chart is behind.", SCOPE_CONSOLE);
        }
        if (metrics.snapshotLastWrite() <= 0) {
            // P6-12: the interval bucket is a cluster singleton. The pod that lost the race must
            // not report UNKNOWN (a permanent WARN) for a series that is demonstrably current.
            return new Row(SNAPSHOT_ID, SNAPSHOT_LABEL, "PASS",
                    "The current interval bucket was written by another instance " + age / 1000L
                            + " s ago; snapshots are a cluster singleton.", null, SCOPE_CONSOLE);
        }
        return new Row(SNAPSHOT_ID, SNAPSHOT_LABEL, "PASS",
                "A snapshot was written " + age / 1000L + " s ago.", null, SCOPE_CONSOLE);
    }

    private Row auditRow() {
        long ok = metrics.auditLastOk();
        long failed = metrics.auditLastFailure();
        long failures = metrics.count(ConsoleMetrics.Named.AUDIT_WRITE_FAILED);
        if (ok == 0 && failed == 0) {
            return new Row(AUDIT_ID, AUDIT_LABEL, STATUS_UNKNOWN,
                    "No audit write has been attempted on this instance yet; writability cannot be "
                            + "judged.", "Run the diagnostics probe or perform one audited action.",
                    SCOPE_CONSOLE);
        }
        if (failed > ok) {
            return new Row(AUDIT_ID, AUDIT_LABEL, "FAIL",
                    "The most recent durable audit write failed (" + Instant.ofEpochMilli(failed)
                            + "), after " + failures + " failure(s) since start. Writes that must "
                            + "be audited are failing closed.",
                    "Check the service-user mapping and jcr:write on /var/aem-job-manager/audit; "
                            + "run diagnostics for the probe result.", SCOPE_CONSOLE);
        }
        return new Row(AUDIT_ID, AUDIT_LABEL, "PASS",
                "The most recent durable audit write succeeded (" + Instant.ofEpochMilli(ok) + "); "
                        + failures + " failure(s) since start.", null, SCOPE_CONSOLE);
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
        }
        // P6-05: a typo such as 'JCR' or 'loger' used to fall through to a PASS row.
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
            // P6-05: the durable store gets its own row. Without it the fallback said PASS
            // while jcr was disabled and every write was refused.
            rows.add(enabled
                    ? new Row("sink-jcr", "Audit store: jcr", "PASS",
                            "The durable JCR store is enabled; its commit is what gates a write.",
                            null, SCOPE_CONSOLE)
                    : new Row("sink-jcr", "Audit store: jcr", "FAIL",
                            "jcr is not in auditSinks, so there is no durable audit store. "
                                    + "Every audited write is refused or, with a sink-only "
                                    + "configuration, only as durable as that sink.",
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

    private List<Row> queueRows() {
        QueueHealthService.Board board;
        try {
            board = queueHealth.board();
        } catch (RuntimeException exception) {
            return List.of(new Row(QUEUES_ID, QUEUES_LABEL, STATUS_UNKNOWN,
                    "The queue board could not be sampled: " + exception.getClass().getSimpleName(),
                    "Inspect the AEM error log.", SCOPE_PLATFORM));
        }
        List<Row> rows = new ArrayList<>();
        if (board.stale()) {
            // P6-03: a health check that silently re-samples is the failure this fix removes.
            // The cached board is used, and its age is reported instead of hidden.
            return List.of(new Row(QUEUES_ID, QUEUES_LABEL, STATUS_UNKNOWN,
                    "The queue board is " + (board.ageMs() < 0 ? "not sampled yet"
                            : Math.max(0, board.ageMs()) / 1000L + " s old")
                            + " (staleness bound " + board.staleAfterMs() / 1000L + " s). Sampling "
                            + "runs on the metrics tick; the health check does not re-sample.",
                    "Check the Sling Scheduler and metricsEnabled; the board clears on the next tick.",
                    SCOPE_PLATFORM));
        }
        for (Map<String, String> row : queueHealth.healthRows()) {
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

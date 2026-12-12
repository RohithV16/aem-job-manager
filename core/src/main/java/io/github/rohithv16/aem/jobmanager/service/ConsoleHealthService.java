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
 *       {@code UNKNOWN}. {@link #status()} ranks FAIL over WARN over UNKNOWN over PASS, and the two
 *       Sling health checks map UNKNOWN to WARN, never OK.</li>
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
public class ConsoleHealthService {

    private static final Logger LOG = LoggerFactory.getLogger(ConsoleHealthService.class);

    public static final String CONSOLE_TAG = "aem-job-manager-console";
    public static final String PLATFORM_TAG = "aem-job-manager-platform";

    @Reference
    private JobManagerSettings settings;

    @Reference
    private ConsoleMetrics metrics;

    @Reference
    private QueueHealthService queueHealth;

    @Reference
    private ReadinessService readiness;

    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    private volatile AuditSinkService sinks;

    /** Optional on purpose: its absence is itself a FAIL row, not a model-creation exception. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    private volatile JobManager jobManager;

    public record Row(String id, String label, String status, String detail, String fix,
                      String scope) {
    }

    public record Report(String status, int fail, int warn, int unknown, String generatedAt,
                         List<Row> rows) {
        public Shield shield() {
            return new Shield(status, fail, warn, unknown);
        }
    }

    /** The compact form the health endpoint and the console header use. */
    public record Shield(String status, int fail, int warn, int unknown) {
    }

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
        int unknown = count(rows, "UNKNOWN");
        return new Report(status(rows), fail, warn, unknown, Instant.now().toString(),
                List.copyOf(rows));
    }

    /** Worst row wins. UNKNOWN is deliberately below WARN and above PASS. */
    public static String status(List<Row> rows) {
        int rank = 0;
        String status = "PASS";
        for (Row row : rows) {
            int rowRank = rank(row.status());
            if (rowRank > rank) {
                rank = rowRank;
                status = row.status();
            }
        }
        return status;
    }

    private static int rank(String status) {
        return switch (status == null ? "" : status) {
            case "FAIL" -> 4;
            case "WARN" -> 3;
            case "UNKNOWN" -> 2;
            default -> 1;
        };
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
                    "console");
        }
        return new Row("jobManager", "JobManager service", "PASS",
                "The JobManager service is registered.", null, "console");
    }

    private Row samplerRow() {
        long intervalMs = Math.max(1, settings.metricsIntervalSeconds()) * 1000L;
        if (!settings.metricsEnabled()) {
            return new Row("sampler", "Metrics sampler", "UNKNOWN",
                    "Snapshot sampling is disabled (metricsEnabled=false); sampler freshness cannot "
                            + "be judged. This is configuration, not a failure.", null, "console");
        }
        long last = metrics.samplerLastTick();
        long now = System.currentTimeMillis();
        if (last <= 0) {
            return new Row("sampler", "Metrics sampler", "UNKNOWN",
                    "The sampler has not run on this instance yet; freshness cannot be judged.",
                    "Wait one interval (" + settings.metricsIntervalSeconds() + " s) or check the "
                            + "scheduler; the metrics sampler is registered as a Sling scheduled job.",
                    "console");
        }
        long age = now - last;
        if (age > 3 * intervalMs) {
            return new Row("sampler", "Metrics sampler", "WARN",
                    "The last sampler tick was " + age / 1000L + " s ago, more than 3 x the "
                            + settings.metricsIntervalSeconds() + " s interval. Trend history is "
                            + "lagging; the console itself is serving.",
                    "Check the Sling Scheduler health and the bundle's log for sampler warnings.",
                    "console");
        }
        return new Row("sampler", "Metrics sampler", "PASS",
                "The sampler ticked " + age / 1000L + " s ago (interval "
                        + settings.metricsIntervalSeconds() + " s).", null, "console");
    }

    private Row snapshotRow() {
        long intervalMs = Math.max(1, settings.metricsIntervalSeconds()) * 1000L;
        if (!settings.metricsEnabled()) {
            return new Row("snapshot", "Metrics persistence", "UNKNOWN",
                    "Snapshot persistence is disabled (metricsEnabled=false).", null, "console");
        }
        long last = Math.max(metrics.snapshotLastWrite(), metrics.snapshotLastObserved());
        if (last <= 0) {
            return new Row("snapshot", "Metrics persistence", "UNKNOWN",
                    "No snapshot has been persisted yet on this instance; writability cannot be "
                            + "proven from the sampler alone.",
                    "Wait one interval, then re-run diagnostics; the audit write probe covers the "
                            + "same service-user path.", "console");
        }
        long age = System.currentTimeMillis() - last;
        if (age > 3 * intervalMs) {
            return new Row("snapshot", "Metrics persistence", "WARN",
                    "The last metrics snapshot was written " + age / 1000L + " s ago (interval "
                            + settings.metricsIntervalSeconds() + " s).", "Inspect the metrics write "
                    + "WARN in the log; the trend chart is behind.", "console");
        }
        if (metrics.snapshotLastWrite() <= 0) {
            // P6-12: the interval bucket is a cluster singleton. The pod that lost the race must
            // not report UNKNOWN (a permanent WARN) for a series that is demonstrably current.
            return new Row("snapshot", "Metrics persistence", "PASS",
                    "The current interval bucket was written by another instance " + age / 1000L
                            + " s ago; snapshots are a cluster singleton.", null, "console");
        }
        return new Row("snapshot", "Metrics persistence", "PASS",
                "A snapshot was written " + age / 1000L + " s ago.", null, "console");
    }

    private Row auditRow() {
        long ok = metrics.auditLastOk();
        long failed = metrics.auditLastFailure();
        long failures = metrics.count(ConsoleMetrics.Named.AUDIT_WRITE_FAILED);
        if (ok == 0 && failed == 0) {
            return new Row("audit", "Audit writes", "UNKNOWN",
                    "No audit write has been attempted on this instance yet; writability cannot be "
                            + "judged.", "Run the diagnostics probe or perform one audited action.",
                    "console");
        }
        if (failed > ok) {
            return new Row("audit", "Audit writes", "FAIL",
                    "The most recent durable audit write failed (" + Instant.ofEpochMilli(failed)
                            + "), after " + failures + " failure(s) since start. Writes that must "
                            + "be audited are failing closed.",
                    "Check the service-user mapping and jcr:write on /var/aem-job-manager/audit; "
                            + "run diagnostics for the probe result.", "console");
        }
        return new Row("audit", "Audit writes", "PASS",
                "The most recent durable audit write succeeded (" + Instant.ofEpochMilli(ok) + "); "
                        + failures + " failure(s) since start.", null, "console");
    }

    private List<Row> sinkRows() {
        AuditSinkService current = sinks;
        if (current == null) {
            return List.of(new Row("sinks", "Audit sinks", "UNKNOWN",
                    "The sink dispatcher is not available; side-sink delivery cannot be judged.",
                    null, "console"));
        }
        List<Row> rows = new ArrayList<>();
        boolean durable = false;
        boolean anyEnabledSideSink = false;
        for (Map<String, Object> health : current.health()) {
            String id = String.valueOf(health.getOrDefault("id", "sink"));
            boolean enabled = Boolean.TRUE.equals(health.get("enabled"));
            if (AuditSinkService.JCR_SINK_ID.equals(id)) {
                durable = enabled;
                // P6-05: the durable store gets its own row. Without it the fallback said PASS
                // while jcr was disabled and every write was refused.
                rows.add(enabled
                        ? new Row("sink-jcr", "Audit store: jcr", "PASS",
                                "The durable JCR store is enabled; its commit is what gates a write.",
                                null, "console")
                        : new Row("sink-jcr", "Audit store: jcr", "FAIL",
                                "jcr is not in auditSinks, so there is no durable audit store. "
                                        + "Every audited write is refused or, with a sink-only "
                                        + "configuration, only as durable as that sink.",
                                "Add 'jcr' to auditSinks; a side sink is not a durable record.",
                                "console"));
                continue;
            }
            Object lastError = health.get("lastError");
            if (lastError == null) {
                lastError = health.get("dispatcherLastError");
            }
            if (!enabled) {
                continue;
            }
            anyEnabledSideSink = true;
            if (lastError != null) {
                rows.add(new Row("sink-" + id, "Audit sink: " + id, "WARN",
                        "The sink is enabled and its last delivery reported: " + lastError,
                        "Side sinks fail soft: actions still succeed. Fix the endpoint or disable "
                                + "the sink in auditSinks.", "console"));
            } else {
                rows.add(new Row("sink-" + id, "Audit sink: " + id, "PASS",
                        "Enabled, last delivery reported no error.", null, "console"));
            }
        }
        if (!durable && !anyEnabledSideSink) {
            rows.add(new Row("sinks", "Audit sinks", "FAIL",
                    "No audit sink is enabled: auditSinks=" + configuredSinks(current)
                            + ". Every audited write is refused.",
                    "Set auditSinks to at least ['jcr'] or name a registered sink id.", "console"));
        }
        // P6-05: a typo such as 'JCR' or 'loger' used to fall through to a PASS row.
        for (String unknown : current.unregisteredSinkIds()) {
            rows.add(new Row("sink-unknown-" + unknown, "Audit sink: " + unknown, "WARN",
                    "'" + unknown + "' is configured in auditSinks but no sink answers to that id "
                            + "(ids are case-sensitive: jcr, logger, webhook).",
                    "Correct the id or remove it; an unmapped id receives no record.", "console"));
        }
        if (rows.isEmpty()) {
            rows.add(new Row("sinks", "Audit sinks", "UNKNOWN",
                    "No configured sink could be evaluated.", null, "console"));
        }
        return rows;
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
                return new Row("readiness", "Readiness doctor", "WARN",
                        report.fail() + " readiness check(s) failed: " + String.join(", ", failed)
                                + ". The console is serving, but a configured capability is broken.",
                        "Open About > Readiness for the named FAIL rows and their fixes.",
                        "platform");
            }
            return new Row("readiness", "Readiness doctor", "PASS",
                    "All " + report.checks().size() + " readiness checks passed or skipped.", null,
                    "platform");
        } catch (RuntimeException exception) {
            LOG.debug("Readiness report unavailable for the health check", exception);
            return new Row("readiness", "Readiness doctor", "UNKNOWN",
                    "The readiness doctor could not run: " + exception.getClass().getSimpleName(),
                    "Inspect the AEM error log.", "platform");
        }
    }

    private List<Row> queueRows() {
        QueueHealthService.Board board;
        try {
            board = queueHealth.board();
        } catch (RuntimeException exception) {
            return List.of(new Row("queues", "Queue wait SLO", "UNKNOWN",
                    "The queue board could not be sampled: " + exception.getClass().getSimpleName(),
                    "Inspect the AEM error log.", "platform"));
        }
        List<Row> rows = new ArrayList<>();
        if (board.stale()) {
            // P6-03: a health check that silently re-samples is the failure this fix removes.
            // The cached board is used, and its age is reported instead of hidden.
            return List.of(new Row("queues", "Queue wait SLO", "UNKNOWN",
                    "The queue board is " + (board.ageMs() < 0 ? "not sampled yet"
                            : Math.max(0, board.ageMs()) / 1000L + " s old")
                            + " (staleness bound " + board.staleAfterMs() / 1000L + " s). Sampling "
                            + "runs on the metrics tick; the health check does not re-sample.",
                    "Check the Sling Scheduler and metricsEnabled; the board clears on the next tick.",
                    "platform"));
        }
        for (Map<String, String> row : queueHealth.healthRows()) {
            rows.add(new Row(row.get("id"), "Queue " + row.get("queue"), "WARN",
                    row.get("detail"), row.get("fix"), "platform"));
        }
        if (rows.isEmpty()) {
            String state = board.sloState();
            if ("NO_DATA".equals(state) || "UNKNOWN".equals(state)) {
                rows.add(new Row("queues", "Queue wait SLO", "UNKNOWN",
                        "No waiting job has been sampled, so the wait SLO cannot be evaluated. "
                                + "An empty board is not a passing SLO.", null, "platform"));
            } else {
                rows.add(new Row("queues", "Queue wait SLO", "PASS",
                        "No queue is over its " + board.sloMs() / 1000L + " s wait SLO.", null,
                        "platform"));
            }
        }
        return rows;
    }
}

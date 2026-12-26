package io.github.rohithv16.aem.jobmanager.audit;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.security.ElevationService;
import io.github.rohithv16.aem.jobmanager.service.ActionRequestStore;
import io.github.rohithv16.aem.jobmanager.service.QuarantineService;
import org.apache.sling.event.jobs.Job;
import org.apache.sling.event.jobs.consumer.JobExecutionResult;
import org.apache.sling.event.jobs.consumer.JobExecutionContext;
import org.apache.sling.event.jobs.consumer.JobExecutor;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Nightly retention: the only scheduled job that purges audit evidence, and the one place that
 * sweeps expired console idempotency records and lapsed elevation windows. The schedule is owned
 * by {@link AuditRetentionScheduler}; this executor only runs one retention pass when Sling
 * dispatches the job.
 *
 * <p>Every day bucket older than {@code auditRetentionDays} is deleted by
 * {@link AuditService#purge(int)}. Quarantine TTL/size eviction runs in the same nightly pass so
 * {@code quarantineRetentionDays} and {@code quarantineMaxMegabytes} are enforced even on quiet
 * instances. Request cleanup, elevation expiry and quarantined TTL/ceiling eviction are isolated:
 * an audit failure never skips any of them, and a failure in one store never skips the others.</p>
 */
@Component(service = JobExecutor.class, immediate = true,
        property = { JobExecutor.PROPERTY_TOPICS + "=" + AuditRetentionJobExecutor.JOB_TOPIC })
public class AuditRetentionJobExecutor implements JobExecutor {

    /** OSGi EventAdmin topic syntax: slash-separated segments, never dots. */
    public static final String JOB_TOPIC = "io/github/rohithv16/aem/jobmanager/audit-retention";

    private static final Logger LOG = LoggerFactory.getLogger(AuditRetentionJobExecutor.class);

    @Reference
    private AuditService auditService;

    @Reference
    private ActionRequestStore requestStore;

    @Reference
    private QuarantineService quarantine;

    @Reference
    private ElevationService elevation;

    @Reference
    private JobManagerSettings settings;

    @Reference
    private RetentionStatus retentionStatus;

    @Override
    public JobExecutionResult process(Job job, JobExecutionContext context) {
        if (retentionStatus != null) {
            retentionStatus.recordStarted();
        }
        try {
            boolean audit = purgeAudit();
            boolean requests = purgeRequests();
            boolean elevations = expireElevations();
            boolean quarantineEvicted = evictQuarantine();
            int failures = (audit ? 0 : 1) + (requests ? 0 : 1) + (elevations ? 0 : 1)
                    + (quarantineEvicted ? 0 : 1);
            if (retentionStatus != null) {
                retentionStatus.recordFinished(failures == 0 ? "OK" : "PARTIAL",
                        failures == 0
                                ? "The nightly retention job completed."
                                : failures + " retention sweep(s) reported a failure; see the audit "
                                        + "trail and the AEM error log.");
            }
            // a PARTIAL sweep must fail the job so Sling's queue retries can act on a
        // transient store failure instead of waiting for the next nightly cron.
            return failures > 0 ? context.result().failed() : context.result().succeeded();
        } catch (RuntimeException exception) {
            LOG.warn("Audit retention job failed", exception);
            if (retentionStatus != null) {
                retentionStatus.recordFinished("ERROR", "The nightly retention job failed: "
                        + exception.getClass().getSimpleName()
                        + (exception.getMessage() == null ? "" : ": " + exception.getMessage()));
            }
            return context.result().failed();
        }
    }

    private boolean purgeAudit() {
        int days;
        try {
            days = settings.auditRetentionDays();
        } catch (RuntimeException exception) {
            LOG.warn("Audit retention skipped: settings could not be read", exception);
            return false;
        }
        // Write-ahead fail-closed: if the INTENT row cannot be durably recorded, do not purge
        // evidence. This matches the INTENT-first rule every other destructive write follows.
        boolean intent = recordPurge("INTENT",
                "Audit retention requested for buckets older than " + days + " day(s).",
                days, 0, 0L, 0);
        if (!intent) {
            LOG.warn("Audit retention skipped because the PURGE INTENT audit record could not be written");
            return false;
        }
        try {
            JobDtos.PurgeOutcome outcome = auditService.purge(days);
            LOG.info("Audit retention complete: {} day bucket(s), {} record(s) removed; {} bucket(s) "
                            + "failed", outcome.buckets(), outcome.records(), outcome.failed());
            recordPurge(outcome.failed() > 0 ? "PARTIAL" : "OK",
                    "Audit retention purged " + outcome.buckets() + " bucket(s) / "
                            + outcome.records() + " record(s) older than " + days + " day(s); "
                            + outcome.failed() + " bucket(s) failed.",
                    days, outcome.buckets(), outcome.records(), outcome.failed());
            return outcome.failed() == 0;
        } catch (RuntimeException exception) {
            LOG.warn("Audit retention failed", exception);
            recordPurge("ERROR", "Audit retention failed: " + exception.getMessage(), days, 0, 0L, 0);
            return false;
        }
    }

    private boolean purgeRequests() {
        int requestHours;
        try {
            requestHours = settings.requestRetentionHours();
        } catch (RuntimeException exception) {
            LOG.warn("Request retention skipped: settings could not be read", exception);
            auditRequestOutcome("ERROR", "Idempotency retention skipped: settings could not be read",
                    -1, 0, System.currentTimeMillis());
            return false;
        }
        long started = System.currentTimeMillis();
        try {
            long maxAgeMillis = requestHours * 3_600_000L;
            int removed = requestStore.purgeOlderThan(maxAgeMillis);
            if (removed > 0) {
                LOG.info("Idempotency retention removed {} record(s) older than {} hour(s)",
                        removed, requestHours);
                auditRequestOutcome("OK", "Removed " + removed + " idempotency record(s) older than "
                        + requestHours + " hour(s).", requestHours, removed, started);
            }
            return true;
        } catch (RuntimeException exception) {
            LOG.warn("Idempotency retention failed", exception);
            auditRequestOutcome("ERROR", "Idempotency retention failed: "
                    + exception.getClass().getSimpleName(), requestHours, 0, started);
            return false;
        }
    }

    private boolean expireElevations() {
        java.util.List<ElevationService.State> lapsed;
        try {
            lapsed = elevation.lapsed();
        } catch (RuntimeException exception) {
            LOG.warn("Elevation expiry run failed", exception);
            return false;
        }
        boolean ok = true;
        if (lapsed != null && !lapsed.isEmpty()) {
            for (ElevationService.State state : lapsed) {
                if (state == null) {
                    continue;
                }
                try {
                    LOG.info("Write mode elevation for {} lapsed at {}", state.userId(),
                            state.expiresAt());
                    // One row per holder: the audit trail names who lost the window, not "someone
                    // did". A false return is as much a lost audit row as an exception, so both are
                    // logged and isolated per holder so one failure cannot suppress the remaining
                    // rows. The record is cleared only after its EXPIRED row is stored, so a failed
                    // audit leaves the lapse on record for the next run instead of losing it.
                    boolean recorded = auditService.append(new AuditEvent("ELEVATION", state.userId(),
                            "system", null, null, "EXPIRED",
                            "Write mode elevation lapsed at " + state.expiresAt() + ".", null, null, 0,
                            java.util.Map.of(), System.currentTimeMillis()));
                    if (!recorded) {
                        ok = false;
                        LOG.warn("Unable to audit the expired write mode elevation for {}; "
                                + "leaving its record for the next run", state.userId());
                        continue;
                    }
                    if (!elevation.clearLapsed(state)) {
                        ok = false;
                        LOG.warn("The expired elevation for {} was audited but its record could not "
                                + "be cleared", state.userId());
                    }
                } catch (RuntimeException exception) {
                    ok = false;
                    LOG.warn("Unable to audit the expired write mode elevation for {}", state.userId(),
                            exception);
                }
            }
        }
        try {
            elevation.clearRevoked();
        } catch (RuntimeException exception) {
            ok = false;
            LOG.warn("Revoked elevation cleanup failed", exception);
        }
        return ok;
    }

    /**
     * Nightly quarantine TTL/ceiling enforcement, isolated so a failure never skips or fails the
     * audit, request and elevation sweeps. Capture-time eviction still runs for prompt cleanup.
     */
    private boolean evictQuarantine() {
        if (quarantine == null) {
            return true;
        }
        try {
            quarantine.evict();
            return true;
        } catch (RuntimeException exception) {
            LOG.warn("Quarantine retention failed", exception);
            return false;
        }
    }

    private boolean recordPurge(String outcome, String message, int days, int buckets, long records,
                                int failed) {
        try {
            java.util.Map<String, String> metadata = new java.util.LinkedHashMap<>();
            metadata.put("days", Integer.toString(days));
            metadata.put("buckets", Integer.toString(buckets));
            metadata.put("records", Long.toString(records));
            metadata.put("failed", Integer.toString(failed));
            return auditService.append(new AuditEvent("PURGE", "retention-task", "system", null, null,
                    outcome, message, null, null, 0L, metadata, System.currentTimeMillis()));
        } catch (RuntimeException exception) {
            LOG.warn("Unable to record the retention PURGE audit event", exception);
            return false;
        }
    }

    private void auditRequestOutcome(String outcome, String message, int requestHours, int removed,
                                     long started) {
        if (auditService == null) {
            return;
        }
        try {
            java.util.Map<String, String> metadata = new java.util.LinkedHashMap<>();
            metadata.put("requestRetentionHours", Integer.toString(requestHours));
            metadata.put("removed", Integer.toString(removed));
            auditService.append(new AuditEvent("RETENTION", "retention-task", "system", null, null,
                    outcome, message, null, null, System.currentTimeMillis() - started, metadata,
                    System.currentTimeMillis()));
        } catch (RuntimeException exception) {
            LOG.warn("Unable to write retention outcome audit record", exception);
        }
    }
}

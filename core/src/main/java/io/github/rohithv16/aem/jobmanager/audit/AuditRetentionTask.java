package io.github.rohithv16.aem.jobmanager.audit;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Nightly audit retention. Registered through the Sling Scheduler whiteboard so only one instance
 * in a cluster runs it.
 *
 * <p>Every day bucket older than {@code auditRetentionDays} is deleted by
 * {@link AuditService#purge(int, String)}.</p>
 */
@Component(service = Runnable.class, property = {
        "scheduler.expression=0 30 3 * * ?",
        // MUST carry the :Boolean type hint: DS otherwise hands the whiteboard a String, which it
        // rejects ("Property scheduler.concurrent is not of type Boolean") and the task is silently
        // never scheduled - that is exactly what happened to the nightly audit purge.
        "scheduler.concurrent:Boolean=false",
        "scheduler.runOn=SINGLE",
        "scheduler.description=AEM Job Manager audit retention"
})
public class AuditRetentionTask implements Runnable {

    private static final Logger LOG = LoggerFactory.getLogger(AuditRetentionTask.class);

    @Reference
    private AuditService auditService;

    @Reference
    private JobManagerSettings settings;

    @Override
    public void run() {
        int days = settings.auditRetentionDays();
        // Write-ahead fail-closed: if the INTENT row cannot be durably recorded, do not purge
        // evidence. This matches the INTENT-first rule every other destructive write follows.
        boolean intent = recordPurge("INTENT",
                "Audit retention requested for buckets older than " + days + " day(s).",
                days, 0, 0L, 0);
        if (!intent) {
            LOG.warn("Audit retention skipped because the PURGE INTENT audit record could not be written");
            return;
        }
        try {
            JobDtos.PurgeOutcome outcome = auditService.purge(days, "retention-task");
            LOG.info("Audit retention complete: {} day bucket(s), {} record(s) removed; {} bucket(s) "
                            + "failed", outcome.buckets(), outcome.records(), outcome.failed());
            recordPurge(outcome.failed() > 0 ? "PARTIAL" : "OK",
                    "Audit retention purged " + outcome.buckets() + " bucket(s) / "
                            + outcome.records() + " record(s) older than " + days + " day(s); "
                            + outcome.failed() + " bucket(s) failed.",
                    days, outcome.buckets(), outcome.records(), outcome.failed());
        } catch (RuntimeException exception) {
            LOG.warn("Audit retention failed", exception);
            recordPurge("ERROR", "Audit retention failed: " + exception.getMessage(), days, 0, 0L, 0);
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
}

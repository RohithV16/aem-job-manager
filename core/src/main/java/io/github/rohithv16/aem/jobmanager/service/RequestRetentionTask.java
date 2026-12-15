package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.audit.AuditEvent;
import io.github.rohithv16.aem.jobmanager.audit.AuditService;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Hourly purge of the console's own bookkeeping trees.
 *
 * <p>{@code ActionRequestStoreImpl} writes one node per {@code POST …/api/action} and
 * {@code BulkRecoveryServiceImpl} one per recovery batch; nothing read them after their windows, so
 * in a long-lived instance the trees only ever grew. The stores are the only places that know their
 * path and shape, so the sweep delegates to them rather than walking JCR here.</p>
 *
 * <p>Registered through the Sling Scheduler whiteboard with {@code runOn=SINGLE}, so one instance in
 * the cluster performs it. Scheduled at :15 past the hour, after the metrics sampler, so the two
 * never contend for the write resolver.</p>
 */
@Component(service = Runnable.class, property = {
        "scheduler.expression=0 15 * * * ?",
        // The :Boolean hint is required; without it DS hands the whiteboard a String and the task
        // is silently never scheduled.
        "scheduler.concurrent:Boolean=false",
        "scheduler.runOn=SINGLE",
        "scheduler.description=AEM Job Manager idempotency and batch record retention"
})
public class RequestRetentionTask implements Runnable {

    private static final Logger LOG = LoggerFactory.getLogger(RequestRetentionTask.class);

    @Reference
    private ActionRequestStore store;

    @Reference
    private BulkRecoveryService bulk;

    @Reference
    private JobManagerSettings settings;

    @Reference
    private AuditService audit;

    @Override
    public void run() {
        int requestHours;
        int auditDays;
        try {
            requestHours = settings.requestRetentionHours();
            auditDays = settings.auditRetentionDays();
        } catch (RuntimeException exception) {
            LOG.warn("Retention skipped: settings could not be read", exception);
            return;
        }
        // Fail closed: if the write-ahead intent cannot be recorded, delete nothing. The same rule
        // applies to audited purges performed through the API.
        boolean intent;
        try {
            java.util.Map<String, String> metadata = new java.util.LinkedHashMap<>();
            metadata.put("requestRetentionHours", Integer.toString(requestHours));
            metadata.put("auditRetentionDays", Integer.toString(auditDays));
            intent = audit != null && audit.append(new AuditEvent("RETENTION", "retention-task",
                    "system", null, null, "INTENT",
                    "Retention requested for idempotency records older than " + requestHours
                            + " hour(s) and batch records older than " + auditDays + " day(s).",
                    null, null, 0L, metadata, System.currentTimeMillis()));
        } catch (RuntimeException exception) {
            LOG.warn("Retention intent audit failed", exception);
            intent = false;
        }
        if (!intent) {
            LOG.warn("Retention skipped: the INTENT audit record could not be written");
            return;
        }
        try {
            long maxAgeMillis = requestHours * 3_600_000L;
            int removed = store.purgeOlderThan(maxAgeMillis);
            if (removed > 0) {
                LOG.info("Idempotency retention removed {} record(s) older than {} hour(s)",
                        removed, requestHours);
            }
        } catch (RuntimeException exception) {
            LOG.warn("Idempotency retention failed", exception);
        }
        try {
            // Batch progress is operational history, so it follows the audit window rather than the
            // (much shorter) idempotency one.
            long maxAgeMillis = auditDays * 86_400_000L;
            int removed = bulk.purgeOlderThan(maxAgeMillis);
            if (removed > 0) {
                LOG.info("Batch retention removed {} record(s) older than {} day(s)",
                        removed, auditDays);
            }
        } catch (RuntimeException exception) {
            LOG.warn("Batch retention failed", exception);
        }
    }
}

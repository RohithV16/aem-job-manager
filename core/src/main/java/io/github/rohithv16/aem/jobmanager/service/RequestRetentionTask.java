package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.audit.AuditEvent;
import io.github.rohithv16.aem.jobmanager.audit.AuditService;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Hourly purge of the console's own bookkeeping tree.
 *
 * <p>{@code ActionRequestStoreImpl} writes one node per {@code POST …/api/action}; nothing read them
 * after their windows, so in a long-lived instance the tree only ever grew. The store is the only
 * place that knows its path and shape, so the sweep delegates to it rather than walking JCR here.</p>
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
        "scheduler.description=AEM Job Manager idempotency record retention"
})
public class RequestRetentionTask implements Runnable {

    private static final Logger LOG = LoggerFactory.getLogger(RequestRetentionTask.class);

    @Reference
    private ActionRequestStore store;

    @Reference
    private JobManagerSettings settings;

    @Reference
    private AuditService audit;

    @Override
    public void run() {
        int requestHours;
        try {
            requestHours = settings.requestRetentionHours();
        } catch (RuntimeException exception) {
            LOG.warn("Retention skipped: settings could not be read", exception);
            return;
        }
        long started = System.currentTimeMillis();
        try {
            long maxAgeMillis = requestHours * 3_600_000L;
            int removed = store.purgeOlderThan(maxAgeMillis);
            if (removed > 0) {
                LOG.info("Idempotency retention removed {} record(s) older than {} hour(s)",
                        removed, requestHours);
                auditOutcome("OK", "Removed " + removed + " idempotency record(s) older than "
                        + requestHours + " hour(s).", requestHours, removed, started);
            }
        } catch (RuntimeException exception) {
            LOG.warn("Idempotency retention failed", exception);
            auditOutcome("ERROR", "Idempotency retention failed: "
                    + exception.getClass().getSimpleName(), requestHours, 0, started);
        }
    }

    private void auditOutcome(String outcome, String message, int requestHours, int removed,
                              long started) {
        if (audit == null) {
            return;
        }
        try {
            java.util.Map<String, String> metadata = new java.util.LinkedHashMap<>();
            metadata.put("requestRetentionHours", Integer.toString(requestHours));
            metadata.put("removed", Integer.toString(removed));
            audit.append(new AuditEvent("RETENTION", "retention-task", "system", null, null,
                    outcome, message, null, null, System.currentTimeMillis() - started, metadata,
                    System.currentTimeMillis()));
        } catch (RuntimeException exception) {
            LOG.warn("Unable to write retention outcome audit record", exception);
        }
    }
}

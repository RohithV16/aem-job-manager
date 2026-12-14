package io.github.rohithv16.aem.jobmanager.service;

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

    @Override
    public void run() {
        try {
            long maxAgeMillis = settings.requestRetentionHours() * 3_600_000L;
            int removed = store.purgeOlderThan(maxAgeMillis);
            if (removed > 0) {
                LOG.info("Idempotency retention removed {} record(s) older than {} hour(s)",
                        removed, settings.requestRetentionHours());
            }
        } catch (RuntimeException exception) {
            LOG.warn("Idempotency retention failed", exception);
        }
        try {
            // Batch progress is operational history, so it follows the audit window rather than the
            // (much shorter) idempotency one.
            long maxAgeMillis = settings.auditRetentionDays() * 86_400_000L;
            int removed = bulk.purgeOlderThan(maxAgeMillis);
            if (removed > 0) {
                LOG.info("Batch retention removed {} record(s) older than {} day(s)",
                        removed, settings.auditRetentionDays());
            }
        } catch (RuntimeException exception) {
            LOG.warn("Batch retention failed", exception);
        }
    }
}

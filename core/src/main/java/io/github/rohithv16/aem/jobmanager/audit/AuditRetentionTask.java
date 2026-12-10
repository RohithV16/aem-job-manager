package io.github.rohithv16.aem.jobmanager.audit;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Nightly audit retention. Registered through the Sling Scheduler whiteboard so only one
 * instance in a cluster runs it.
 */
@Component(service = Runnable.class, property = {
        "scheduler.expression=0 30 3 * * ?",
        "scheduler.concurrent=false",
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
        try {
            int removed = auditService.purge(settings.auditRetentionDays());
            LOG.info("Audit retention complete: {} day buckets removed (retention {} days)",
                    removed, settings.auditRetentionDays());
        } catch (RuntimeException exception) {
            LOG.warn("Audit retention failed", exception);
        }
    }
}

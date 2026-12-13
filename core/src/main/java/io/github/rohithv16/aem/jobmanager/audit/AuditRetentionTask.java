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
        try {
            JobDtos.PurgeOutcome outcome = auditService.purge(settings.auditRetentionDays(),
                    "retention-task");
            LOG.info("Audit retention complete: {} day bucket(s), {} record(s) removed; {} bucket(s) "
                            + "failed", outcome.buckets(), outcome.records(), outcome.failed());
        } catch (RuntimeException exception) {
            LOG.warn("Audit retention failed", exception);
        }
    }
}

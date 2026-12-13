package io.github.rohithv16.aem.jobmanager.audit;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.audit.AuditDates;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.LocalDate;

/**
 * Nightly audit retention and (F7.2) sealing. Registered through the Sling Scheduler whiteboard so
 * only one instance in a cluster runs it.
 *
 * <p>The seal runs first: sealing yesterday's bucket before retention deletes anything older keeps
 * the chain's own record of a closed day independent of what retention later removes. A legal hold
 * (F7.3) refuses the delete inside {@link AuditService#purge(int, String)} and the refusal is
 * audited there.</p>
 */
@Component(service = Runnable.class, property = {
        "scheduler.expression=0 30 3 * * ?",
        // MUST carry the :Boolean type hint: DS otherwise hands the whiteboard a String, which it
        // rejects ("Property scheduler.concurrent is not of type Boolean") and the task is silently
        // never scheduled - that is exactly what happened to the nightly audit purge.
        "scheduler.concurrent:Boolean=false",
        "scheduler.runOn=SINGLE",
        "scheduler.description=AEM Job Manager audit retention and seal"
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
            if (settings.auditSeal()) {
                AuditChain.Seal seal = auditService.seal(AuditDates.today().minusDays(1));
                LOG.info("Audit seal for yesterday: {}", seal == null ? "none (no chained rows or "
                        + "already sealed)" : seal.day() + " / " + seal.count() + " records");
            }
            JobDtos.PurgeOutcome outcome = auditService.purge(settings.auditRetentionDays(),
                    "retention-task");
            LOG.info("Audit retention complete: {} day bucket(s), {} record(s) removed; {} bucket(s) "
                            + "blocked by a hold; receipt {}",
                    outcome.buckets(), outcome.records(), outcome.blocked(),
                    outcome.receiptId() == null ? "not written" : outcome.receiptId());
        } catch (RuntimeException exception) {
            LOG.warn("Audit retention failed", exception);
        }
    }
}

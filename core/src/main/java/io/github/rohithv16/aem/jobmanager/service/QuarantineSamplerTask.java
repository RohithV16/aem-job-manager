package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.apache.sling.commons.scheduler.Scheduler;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Captures terminal failures into quarantine on a timer (F2.5).
 *
 * <p>It has to be a sampler rather than a query-path write: a list request must not create
 * repository nodes, and evidence is most valuable exactly when nobody is watching the console.
 * Every pod runs it; {@link QuarantineServiceImpl#capture} is idempotent because the node name is
 * the job id, so concurrent pods write one record, not several.</p>
 */
@Component(service = {}, immediate = true)
public class QuarantineSamplerTask implements Runnable {

    static final String JOB_NAME = "io.github.rohithv16.aem.jobmanager.quarantine-sampler";
    /** Capture is cheap (bounded scan, dedup by node name), so a minute is fine. */
    static final int PERIOD_SECONDS = 60;

    private static final Logger LOG = LoggerFactory.getLogger(QuarantineSamplerTask.class);

    @Reference
    private Scheduler scheduler;

    @Reference
    private QuarantineService quarantine;

    @Reference
    private JobManagerSettings settings;

    private volatile boolean scheduled;

    @Activate
    protected void activate() {
        try {
            scheduled = scheduler.schedule(this, scheduler.NOW(-1, PERIOD_SECONDS)
                    .name(JOB_NAME)
                    .canRunConcurrently(false));
            if (!scheduled) {
                LOG.warn("Quarantine sampler was rejected by the Sling Scheduler; failures will only "
                        + "be captured when something else calls sweep()");
            }
        } catch (RuntimeException exception) {
            LOG.warn("Quarantine sampler could not be scheduled", exception);
        }
    }

    @Deactivate
    protected void deactivate() {
        if (!scheduled) {
            return;
        }
        try {
            scheduler.unschedule(JOB_NAME);
        } catch (RuntimeException exception) {
            LOG.debug("Could not unschedule the quarantine sampler", exception);
        } finally {
            scheduled = false;
        }
    }

    @Override
    public void run() {
        try {
            if (settings == null || settings.quarantineRetentionDays() <= 0) {
                return;
            }
            int captured = quarantine.sweep();
            if (captured > 0) {
                LOG.debug("Quarantined {} newly seen failure(s)", captured);
            }
        } catch (RuntimeException exception) {
            LOG.warn("Quarantine sampler run failed", exception);
        }
    }
}

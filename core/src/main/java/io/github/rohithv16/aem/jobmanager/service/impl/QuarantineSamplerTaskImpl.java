package io.github.rohithv16.aem.jobmanager.service.impl;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.service.QuarantineSamplerTask;
import io.github.rohithv16.aem.jobmanager.service.QuarantineService;
import org.apache.sling.commons.scheduler.Scheduler;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * OSGi implementation of {@link QuarantineSamplerTask}: schedules the Sling job named
 * {@value QuarantineSamplerTask#JOB_NAME} every {@value QuarantineSamplerTask#PERIOD_SECONDS}
 * seconds and unschedules it on deactivation.
 */
@Component(service = QuarantineSamplerTask.class, immediate = true)
public class QuarantineSamplerTaskImpl implements QuarantineSamplerTask {

    private static final Logger LOG = LoggerFactory.getLogger(QuarantineSamplerTaskImpl.class);

    @Reference
    private Scheduler scheduler;

    @Reference
    private QuarantineService quarantine;

    @Reference
    private JobManagerSettings settings;

    private volatile boolean scheduled;

    @Activate
    public void activate() {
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
    public void deactivate() {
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

package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.audit.AuditEvent;
import io.github.rohithv16.aem.jobmanager.audit.AuditService;
import io.github.rohithv16.aem.jobmanager.security.ElevationService;
import org.apache.sling.commons.scheduler.ScheduleOptions;
import org.apache.sling.commons.scheduler.Scheduler;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Expires a lapsed break-glass elevation so the end of the write window is a fact in the audit
 * trail instead of something inferred from a timestamp.
 *
 * <p>Scheduled programmatically rather than through the whiteboard: the whiteboard rejects a
 * {@code String} for {@code scheduler.concurrent} and silently drops the task, which is exactly how
 * the nightly audit purge went unregistered. {@link ScheduleOptions#canRunConcurrently(boolean)}
 * has no such trap.</p>
 */
@Component(service = ElevationExpiryTask.class, immediate = true)
public class ElevationExpiryTaskImpl implements ElevationExpiryTask {

    private static final Logger LOG = LoggerFactory.getLogger(ElevationExpiryTaskImpl.class);

    /** Five minutes: an elevation lapses within five minutes of its deadline, not later. */
    private static final int PERIOD_SECONDS = 300;

    @Reference
    private Scheduler scheduler;

    @Reference
    private ElevationService elevation;

    @Reference
    private AuditService audit;

    private volatile boolean scheduled;

    @Override
    @Activate
    public void activate() {
        try {
            ScheduleOptions options = scheduler.NOW(-1, PERIOD_SECONDS)
                    .name(JOB_NAME)
                    .canRunConcurrently(false)
                    // One instance clears the records; without this every pod audits the same
                    // lapse every five minutes.
                    .onSingleInstanceOnly(true);
            scheduled = scheduler.schedule(this, options);
            if (scheduled) {
                LOG.info("Elevation expiry task scheduled every {} s as {}", PERIOD_SECONDS, JOB_NAME);
            } else {
                LOG.warn("Elevation expiry task was not scheduled; lapsed elevations are still refused "
                        + "on read, but their expiry will not be audited");
            }
        } catch (RuntimeException exception) {
            // Never take the bundle down for a scheduler problem.
            LOG.warn("Elevation expiry task could not be activated", exception);
        }
    }

    @Override
    @Deactivate
    public void deactivate() {
        if (scheduled) {
            scheduler.unschedule(JOB_NAME);
            scheduled = false;
        }
    }

    @Override
    public void run() {
        java.util.List<ElevationService.State> lapsed;
        try {
            lapsed = elevation.expireIfDue();
        } catch (RuntimeException exception) {
            LOG.warn("Elevation expiry run failed", exception);
            return;
        }
        if (lapsed == null || lapsed.isEmpty()) {
            return;
        }
        for (ElevationService.State state : lapsed) {
            if (state == null) {
                continue;
            }
            try {
                LOG.info("Write mode elevation for {} lapsed at {}", state.userId(), state.expiresAt());
                // One row per holder: the audit trail names who lost the window, not "someone did".
                // A false return is as much a lost audit row as an exception, so both are logged and
                // isolated per holder so one failure cannot suppress the remaining rows.
                boolean recorded = audit.append(new AuditEvent("ELEVATION", state.userId(), "system",
                        null, null, "EXPIRED",
                        "Write mode elevation lapsed at " + state.expiresAt() + ".", null, null, 0,
                        java.util.Map.of(), System.currentTimeMillis()));
                if (!recorded) {
                    LOG.warn("Unable to audit the expired write mode elevation for {}", state.userId());
                }
            } catch (RuntimeException exception) {
                LOG.warn("Unable to audit the expired write mode elevation for {}", state.userId(),
                        exception);
            }
        }
    }
}

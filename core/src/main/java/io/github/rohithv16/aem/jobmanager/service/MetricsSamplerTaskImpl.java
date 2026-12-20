package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.config.InstanceId;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.apache.sling.commons.scheduler.Scheduler;
import org.apache.sling.event.jobs.JobManager;
import org.apache.sling.settings.SlingSettingsService;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Drives {@link MetricsService#recordIfDue} on a timer so the trend history keeps filling up while
 * nobody has the console open.
 *
 * <p>Registered with the Sling Scheduler programmatically (not through the whiteboard) because the
 * period comes from {@link JobManagerSettings#metricsIntervalSeconds()} and therefore has to be a
 * runtime value, not a component property constant.</p>
 *
 * <p>The task fires on every pod. It adds no lock of its own: the single-writer guarantee stays in
 * {@link MetricsService#recordIfDue}, where the interval compare-and-set and the interval-bucket
 * node name make exactly one snapshot per interval win, cluster-wide.</p>
 */
@Component(service = MetricsSamplerTask.class, immediate = true)
public class MetricsSamplerTaskImpl implements MetricsSamplerTask {

    private static final Logger LOG = LoggerFactory.getLogger(MetricsSamplerTaskImpl.class);

    /**
     * Optional: the stamp is diagnostic, so an unbound settings service must degrade to
     * {@code "unknown"} rather than stop the component from activating.
     */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL)
    private SlingSettingsService slingSettings;

    @Reference
    private Scheduler scheduler;

    @Reference
    private JobManager jobManager;

    @Reference
    private MetricsService metrics;

    @Reference
    private JobManagerSettings settings;

    /** F6.1/F6.3: records freshness so the health check can tell "sampler stopped" from "AEM slow". */
    @Reference
    private ConsoleMetrics consoleMetrics;

    /** F6.4: the queue board is sampled on the same tick, so stall detection has an interval. */
    @Reference
    private QueueHealthService queueHealth;

    private volatile boolean scheduled;
    private volatile int scheduledPeriod;
    private volatile boolean active = true;

    @Override
    @Activate
    public synchronized void activate() {
        // Nothing in here may throw: a configuration or scheduler problem must not take the
        // bundle down during activation.
        try {
            active = true;
            if (!settings.metricsEnabled()) {
                active = false;
                LOG.info("Metrics sampler not scheduled: metrics snapshots are disabled");
                return;
            }
            schedule(settings.metricsIntervalSeconds());
        } catch (RuntimeException exception) {
            LOG.warn("Metrics sampler could not be activated; snapshots will not be recorded on a timer",
                    exception);
        }
    }

    @Override
    @Deactivate
    public synchronized void deactivate() {
        active = false;
        if (!scheduled) {
            return;
        }
        try {
            scheduler.unschedule(JOB_NAME);
        } catch (RuntimeException exception) {
            LOG.debug("Could not unschedule the metrics sampler", exception);
        } finally {
            scheduled = false;
        }
    }

    private synchronized void schedule(int intervalSeconds) {
        if (!active) {
            return;
        }
        int period = Math.max(1, intervalSeconds);
        boolean accepted;
        try {
            accepted = scheduler.schedule(this, scheduler.NOW(-1, period)
                    .name(JOB_NAME)
                    .canRunConcurrently(false));
        } catch (RuntimeException exception) {
            LOG.warn("Metrics sampler failed to schedule every {} s", period, exception);
            return;
        }
        scheduled = accepted;
        if (accepted) {
            scheduledPeriod = period;
            LOG.info("Metrics sampler scheduled every {} s as {}; snapshots no longer depend on console traffic",
                    period, JOB_NAME);
        } else {
            LOG.warn("Metrics sampler was rejected by the Sling Scheduler ({} s period); "
                    + "snapshots will only be written when something else calls recordIfDue", period);
        }
    }

    @Override
    public void run() {
        if (!active || !settings.metricsEnabled()) {
            return;
        }
        try {
            int configured = Math.max(1, settings.metricsIntervalSeconds());
            if (configured != scheduledPeriod) {
                // The interval is configuration, so a change has to take effect without a bundle
                // restart. The stored setting is already updated by the time a tick runs.
                LOG.info("Metrics sampler interval changed from {} s to {} s; rescheduling",
                        scheduledPeriod, configured);
                schedule(configured);
            }
            if (!active) {
                return;
            }
            MetricsService.SnapshotOutcome outcome = metrics.recordIfDue(
                    jobManager.getStatistics(), jobManager.getTopicStatistics(), instanceId());
            sampleQueueHealth();
            consoleMetrics.samplerTick(outcome != MetricsService.SnapshotOutcome.FAILED,
                    System.currentTimeMillis());
        } catch (RuntimeException exception) {
            consoleMetrics.samplerTick(false, System.currentTimeMillis());
            LOG.warn("Metrics sampler run failed", exception);
        }
    }

    private void sampleQueueHealth() {
        try {
            queueHealth.sample();
        } catch (RuntimeException exception) {
            // The queue board is a side product of this tick; never fail the snapshot for it.
            LOG.debug("Queue sampling failed during the metrics tick", exception);
        }
    }

    private String instanceId() {
        return InstanceId.stamp(slingSettings);
    }
}

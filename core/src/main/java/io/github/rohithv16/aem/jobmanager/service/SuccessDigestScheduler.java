package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.apache.sling.event.jobs.JobManager;
import org.apache.sling.event.jobs.ScheduledJobInfo;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Modified;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collection;
import java.util.Map;

/**
 * Schedules the success digest as a Sling JobManager scheduled job, following the AEM archetype
 * pattern: a dedicated scheduler component (never Runnable) plus a JobExecutor handling the job.
 * The schedule exists only when the digest is enabled and a cron expression is configured.
 */
@Component(immediate = true,
        configurationPid = "io.github.rohithv16.aem.jobmanager.config.JobManagerConfig")
public class SuccessDigestScheduler {

    private static final Logger LOG = LoggerFactory.getLogger(SuccessDigestScheduler.class);
    private static final String KEY_ENABLED = "relayNotifySuccesses";
    private static final String KEY_CRON = "relaySuccessCron";
    private static final String KEY_MASTER = "relayEnabled";

    @Reference
    private JobManager jobManager;

    @Reference
    private JobManagerSettings settings;

    /** Kept for tests and direct callers; DS uses {@link #activateWithConfig(Map)}. */
    public void activate() {
        scheduleFromProperties(null);
    }

    @Activate
    void activateWithConfig(Map<String, Object> properties) {
        scheduleFromProperties(properties);
    }

    @Modified
    void modified(Map<String, Object> properties) {
        scheduleFromProperties(properties);
    }

    @Deactivate
    void deactivate() {
        // A rolling pod restart must not remove the cluster-wide scheduled job while the digest
        // remains enabled and valid. Only an explicitly disabled or invalid configuration clears it.
        boolean stillEnabled = settings != null && settings.relayEnabled()
                && settings.relayNotifySuccesses()
                && JobManagerSettings.validCron(settings.relaySuccessCron());
        if (!stillEnabled) {
            unscheduleJobs();
        }
    }

    private void scheduleFromProperties(Map<String, Object> properties) {
        unscheduleJobs();
        boolean master = boolProperty(properties, KEY_MASTER,
                settings != null && settings.relayEnabled());
        boolean enabled = boolProperty(properties, KEY_ENABLED,
                settings != null && settings.relayNotifySuccesses());
        String cron = stringProperty(properties, KEY_CRON,
                settings == null ? "" : settings.relaySuccessCron());
        if (!master || !enabled) {
            LOG.debug("Success digest scheduler is disabled; no Sling job scheduled");
            return;
        }
        if (cron == null || cron.isBlank()) {
            LOG.debug("Success digest scheduler has no cron expression configured; not scheduling");
            return;
        }
        if (!JobManagerSettings.validCron(cron)) {
            LOG.warn("Success digest not scheduled: relaySuccessCron ('{}') is not a valid 6 or 7 "
                    + "field cron expression", cron);
            return;
        }
        String scheduledCron = cron.trim();
        try {
            ScheduledJobInfo added = jobManager.createJob(SuccessDigestJobExecutor.JOB_TOPIC)
                    .schedule()
                    .cron(scheduledCron)
                    .add();
            if (added == null) {
                LOG.warn("Success digest not scheduled: Sling rejected cron '{}'", scheduledCron);
                return;
            }
            LOG.info("Success digest scheduled with cron '{}' as Sling job topic {}",
                    scheduledCron, SuccessDigestJobExecutor.JOB_TOPIC);
        } catch (RuntimeException exception) {
            LOG.warn("Success digest failed to schedule for cron '{}'", cron, exception);
        }
    }

    private void unscheduleJobs() {
        if (jobManager == null) {
            return;
        }
        try {
            Collection<ScheduledJobInfo> scheduledJobs = jobManager.getScheduledJobs(
                    SuccessDigestJobExecutor.JOB_TOPIC, 10, (Map<String, Object>[]) null);
            if (scheduledJobs != null) {
                for (ScheduledJobInfo jobInfo : scheduledJobs) {
                    if (jobInfo != null) {
                        jobInfo.unschedule();
                    }
                }
            }
        } catch (RuntimeException exception) {
            LOG.debug("Could not unschedule existing success digest jobs", exception);
        }
    }

    private static boolean boolProperty(Map<String, Object> properties, String key, boolean fallback) {
        if (properties != null && properties.containsKey(key)) {
            Object raw = properties.get(key);
            if (raw instanceof Boolean value) {
                return value;
            }
            if (raw instanceof String text) {
                return Boolean.parseBoolean(text.trim());
            }
        }
        return fallback;
    }

    private static String stringProperty(Map<String, Object> properties, String key, String fallback) {
        if (properties != null && properties.containsKey(key)) {
            Object raw = properties.get(key);
            if (raw instanceof String text) {
                return text.trim();
            }
            if (raw instanceof String[] values && values.length > 0 && values[0] != null) {
                return values[0].trim();
            }
            return "";
        }
        return fallback;
    }
}

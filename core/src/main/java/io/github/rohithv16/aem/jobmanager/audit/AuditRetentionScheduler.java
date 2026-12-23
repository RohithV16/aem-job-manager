package io.github.rohithv16.aem.jobmanager.audit;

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
 * Schedules the nightly audit retention as a Sling JobManager scheduled job, following the AEM
 * archetype pattern: a dedicated scheduler component (never Runnable) plus a JobExecutor handling
 * the job. The cron expression is the {@code auditRetentionCron} OSGi key (default
 * {@code 0 30 3 * * ?}); an invalid value fails closed. Only one cluster member owns the schedule in
 * Sling's scheduled-job store. Deactivation deliberately leaves the cluster-wide schedule in place
 * while the cron is valid, so a rolling restart cannot remove the nightly run.
 */
@Component(immediate = true,
        configurationPid = "io.github.rohithv16.aem.jobmanager.config.JobManagerConfig")
public class AuditRetentionScheduler {

    private static final Logger LOG = LoggerFactory.getLogger(AuditRetentionScheduler.class);
    private static final String KEY_CRON = "auditRetentionCron";
    private static final int MAX_SCHEDULED = 10;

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
        // Leave the cluster-wide schedule in place: in a rolling deployment another member may
        // already run a corrected configuration, and unscheduling here would silently disable
        // retention until the next activation. An invalid cron is cleared by the next
        // activate/modified, which always unschedules before deciding.
        LOG.debug("Audit retention scheduler deactivated; keeping the cluster-wide schedule");
    }

    private void scheduleFromProperties(Map<String, Object> properties) {
        unscheduleJobs();
        String cron = stringProperty(properties, KEY_CRON,
                settings == null ? JobManagerSettings.DEFAULT_AUDIT_RETENTION_CRON : settings.auditRetentionCron());
        if (cron == null || cron.isBlank()) {
            LOG.warn("Audit retention not scheduled: auditRetentionCron is blank");
            return;
        }
        if (!JobManagerSettings.validCron(cron)) {
            LOG.warn("Audit retention not scheduled: auditRetentionCron ('{}') is not a valid 6 or 7 "
                    + "field cron expression", cron);
            return;
        }
        if (jobManager == null) {
            LOG.warn("Audit retention not scheduled: JobManager is unavailable");
            return;
        }
        String scheduledCron = cron.trim();
        try {
            ScheduledJobInfo added = jobManager.createJob(AuditRetentionJobExecutor.JOB_TOPIC)
                    .schedule()
                    .cron(scheduledCron)
                    .add();
            if (added == null) {
                LOG.warn("Audit retention not scheduled: Sling rejected cron '{}'", scheduledCron);
                return;
            }
            LOG.info("Audit retention scheduled with cron '{}' as Sling job topic {}",
                    scheduledCron, AuditRetentionJobExecutor.JOB_TOPIC);
        } catch (RuntimeException exception) {
            LOG.warn("Audit retention failed to schedule for cron '{}'", cron, exception);
        }
    }

    private void unscheduleJobs() {
        if (jobManager == null) {
            return;
        }
        try {
            Collection<ScheduledJobInfo> scheduledJobs = jobManager.getScheduledJobs(
                    AuditRetentionJobExecutor.JOB_TOPIC, MAX_SCHEDULED, (Map<String, Object>[]) null);
            if (scheduledJobs != null) {
                for (ScheduledJobInfo jobInfo : scheduledJobs) {
                    if (jobInfo != null) {
                        jobInfo.unschedule();
                    }
                }
            }
        } catch (RuntimeException exception) {
            LOG.debug("Could not unschedule existing audit retention jobs", exception);
        }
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

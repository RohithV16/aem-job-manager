package io.github.rohithv16.aem.jobmanager.audit;

import org.apache.sling.event.jobs.JobManager;
import org.apache.sling.event.jobs.ScheduledJobInfo;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collection;
import java.util.Map;

/**
 * Schedules the nightly audit retention as a Sling JobManager scheduled job, following the AEM
 * archetype pattern: a dedicated scheduler component (never Runnable) plus a JobExecutor handling
 * the job. The schedule is always present at the fixed nightly cron expression; only one cluster
 * member owns it in Sling's scheduled-job store. Deactivation deliberately leaves the cluster-wide
 * schedule in place so a rolling restart cannot remove the nightly run.
 */
@Component(immediate = true)
public class AuditRetentionScheduler {

    private static final Logger LOG = LoggerFactory.getLogger(AuditRetentionScheduler.class);
    private static final String CRON = "0 30 3 * * ?";
    private static final int MAX_SCHEDULED = 10;

    @Reference
    private JobManager jobManager;

    @Activate
    void activate() {
        schedule();
    }

    private void schedule() {
        if (jobManager == null) {
            LOG.warn("Audit retention not scheduled: JobManager is unavailable");
            return;
        }
        try {
            unscheduleJobs();
            ScheduledJobInfo added = jobManager.createJob(AuditRetentionJobExecutor.JOB_TOPIC)
                    .schedule()
                    .cron(CRON)
                    .add();
            if (added == null) {
                LOG.warn("Audit retention not scheduled: Sling rejected cron '{}'", CRON);
                return;
            }
            LOG.info("Audit retention scheduled with cron '{}' as Sling job topic {}",
                    CRON, AuditRetentionJobExecutor.JOB_TOPIC);
        } catch (RuntimeException exception) {
            LOG.warn("Audit retention failed to schedule for cron '{}'", CRON, exception);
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
}

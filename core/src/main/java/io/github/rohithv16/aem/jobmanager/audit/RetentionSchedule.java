package io.github.rohithv16.aem.jobmanager.audit;

import org.apache.sling.event.jobs.JobManager;
import org.apache.sling.event.jobs.ScheduleInfo;
import org.apache.sling.event.jobs.ScheduledJobInfo;

import java.util.Collection;
import java.util.Map;

/**
 * Read-only inspection of the persisted retention schedule, shared by readiness and diagnostics so
 * both report the same facts (#108/#219).
 *
 * <p>{@code present} and {@code suspended} are {@code null} when the JobManager is missing or the
 * read failed; {@code error} then carries the reason. A schedule that exists but is suspended or
 * runs a different cron than the configured one is not a healthy schedule.</p>
 */
public final class RetentionSchedule {

    public record State(Boolean present, Boolean suspended, String cron, String nextExecution,
                        String error) {

        /** True when a live schedule runs exactly the configured expression. */
        public boolean matches(String configured) {
            return Boolean.TRUE.equals(present) && !Boolean.TRUE.equals(suspended)
                    && cron != null && cron.equals(configured);
        }
    }

    private RetentionSchedule() {
    }

    public static State inspect(JobManager jobManager, String topic) {
        if (jobManager == null) {
            return new State(null, null, null, null, "JobManager is unavailable");
        }
        try {
            Collection<ScheduledJobInfo> jobs = jobManager.getScheduledJobs(
                    topic, 10, (Map<String, Object>[]) null);
            if (jobs == null || jobs.isEmpty()) {
                return new State(false, false, null, null, null);
            }
            ScheduledJobInfo first = null;
            ScheduledJobInfo live = null;
            for (ScheduledJobInfo job : jobs) {
                if (job == null) {
                    continue;
                }
                if (first == null) {
                    first = job;
                }
                if (!job.isSuspended()) {
                    live = job;
                    break;
                }
            }
            ScheduledJobInfo chosen = live == null ? first : live;
            boolean suspended = chosen != null && chosen.isSuspended();
            String cron = null;
            if (chosen != null) {
                Collection<ScheduleInfo> schedules = chosen.getSchedules();
                if (schedules != null) {
                    for (ScheduleInfo info : schedules) {
                        if (info != null && info.getExpression() != null) {
                            cron = info.getExpression().trim();
                            break;
                        }
                    }
                }
            }
            String next = chosen == null || chosen.getNextScheduledExecution() == null
                    ? null
                    : chosen.getNextScheduledExecution().toInstant().toString();
            return new State(true, suspended, cron, next, null);
        } catch (RuntimeException exception) {
            return new State(null, null, null, null, exception.getClass().getSimpleName());
        }
    }
}

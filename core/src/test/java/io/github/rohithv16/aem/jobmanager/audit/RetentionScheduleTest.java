package io.github.rohithv16.aem.jobmanager.audit;

import org.apache.sling.event.jobs.JobManager;
import org.apache.sling.event.jobs.ScheduleInfo;
import org.apache.sling.event.jobs.ScheduledJobInfo;
import org.junit.jupiter.api.Test;

import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RetentionScheduleTest {

    private static final String TOPIC = AuditRetentionJobExecutor.JOB_TOPIC;

    @Test
    void aMissingJobManagerIsReportedAsUnknown() {
        RetentionSchedule.State state = RetentionSchedule.inspect(null, TOPIC);

        assertNull(state.present());
        assertEquals("JobManager is unavailable", state.error());
        assertFalse(state.matches("0 30 3 * * ?"));
    }

    @Test
    void aFailedReadIsReportedAsUnknownWithItsExceptionType() {
        JobManager jobManager = mock(JobManager.class);
        when(jobManager.getScheduledJobs(anyString(), anyLong(), any()))
                .thenThrow(new IllegalStateException("history down"));

        RetentionSchedule.State state = RetentionSchedule.inspect(jobManager, TOPIC);

        assertNull(state.present());
        assertEquals("IllegalStateException", state.error());
    }

    @Test
    void noScheduledJobIsReportedAsAbsent() {
        JobManager jobManager = mock(JobManager.class);
        when(jobManager.getScheduledJobs(anyString(), anyLong(), any())).thenReturn(List.of());

        RetentionSchedule.State state = RetentionSchedule.inspect(jobManager, TOPIC);

        assertEquals(Boolean.FALSE, state.present());
        assertNull(state.cron());
    }

    @Test
    void aLiveMatchingScheduleCarriesItsCronAndNextExecution() {
        JobManager jobManager = mock(JobManager.class);
        ScheduledJobInfo job = mock(ScheduledJobInfo.class);
        ScheduleInfo schedule = mock(ScheduleInfo.class);
        when(schedule.getExpression()).thenReturn("0 30 3 * * ?");
        when(job.getSchedules()).thenReturn(List.of(schedule));
        when(job.isSuspended()).thenReturn(false);
        when(job.getNextScheduledExecution()).thenReturn(new Date(1_800_000_000_000L));
        when(jobManager.getScheduledJobs(anyString(), anyLong(), any())).thenReturn(List.of(job));

        RetentionSchedule.State state = RetentionSchedule.inspect(jobManager, TOPIC);

        assertEquals(Boolean.TRUE, state.present());
        assertEquals(Boolean.FALSE, state.suspended());
        assertEquals("0 30 3 * * ?", state.cron());
        assertEquals("2027-01-15T08:00:00Z", state.nextExecution());
        assertTrue(state.matches("0 30 3 * * ?"));
        assertFalse(state.matches("0 0 1 * * ?"));
    }

    @Test
    void aSuspendedScheduleIsNotAHealthyMatch() {
        JobManager jobManager = mock(JobManager.class);
        ScheduledJobInfo job = mock(ScheduledJobInfo.class);
        when(job.isSuspended()).thenReturn(true);
        when(jobManager.getScheduledJobs(anyString(), anyLong(), any())).thenReturn(List.of(job));

        RetentionSchedule.State state = RetentionSchedule.inspect(jobManager, TOPIC);

        assertEquals(Boolean.TRUE, state.present());
        assertEquals(Boolean.TRUE, state.suspended());
        assertFalse(state.matches("0 30 3 * * ?"));
    }
}

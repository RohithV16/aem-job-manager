package io.github.rohithv16.aem.jobmanager.util;

import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import org.apache.sling.event.jobs.Job;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Calendar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * F5.5/F5.6: the tenant and ownership annotations describe a job without changing what may be
 * done to it.
 */
class JobMapperAnnotationsTest {

    private static JobDtos.Capabilities admin() {
        return new JobDtos.Capabilities("admin", true, true, true, true, true, true, true, false, true, null);
    }

    private static Job job(String topic, Calendar created) {
        Job job = mock(Job.class);
        when(job.getId()).thenReturn("job-1");
        when(job.getTopic()).thenReturn(topic);
        when(job.getJobState()).thenReturn(Job.JobState.ACTIVE);
        when(job.getCreated()).thenReturn(created);
        return job;
    }

    @Test
    void annotationsAreCarriedWithoutChangingTheTopicLabel() {
        Calendar created = Calendar.getInstance();
        created.add(Calendar.HOUR_OF_DAY, -2);
        JobMapper.Annotations notes = new JobMapper.Annotations("payroll", "Payroll team", 30);
        JobDtos.Job dto = JobMapper.toDtoWithDetails(job("com/acme/payroll/run", created), null, false,
                admin(), null, new JobMapper.Details(null, false, null, notes, null));

        assertEquals("payroll", dto.site());
        assertEquals("Payroll team", dto.owner());
        assertEquals("Run", dto.topicLabel());
        assertTrue(dto.slaBreached(), "two hours is past a 30 minute SLA");
    }

    @Test
    void noAnnotationsLeaveTheJobExactlyAsBefore() {
        JobDtos.Job dto = JobMapper.toDtoWithDetails(job("com/acme/payroll/run", null), null, false,
                admin(), null, new JobMapper.Details(null, false, null, JobMapper.Annotations.NONE, null));

        assertNull(dto.site());
        assertNull(dto.owner());
        assertFalse(dto.slaBreached());
    }

    @Test
    void anSlaOfZeroNeverBreaches() {
        Calendar created = Calendar.getInstance();
        created.add(Calendar.DAY_OF_MONTH, -5);
        JobDtos.Job dto = JobMapper.toDtoWithDetails(job("com/acme/x", created), null, false, admin(), null,
                new JobMapper.Details(null, false, null, new JobMapper.Annotations("acme", "Acme", 0), null));
        assertFalse(dto.slaBreached(), "0 disables SLA highlighting");
    }

    @Test
    void slaBreachNeedsAStartTime() {
        assertFalse(JobMapper.slaBreached(30, null, null, "ACTIVE"));
        assertTrue(JobMapper.slaBreached(30, Instant.now().minusSeconds(3600),
                Instant.now(), "SUCCEEDED"));
        assertFalse(JobMapper.slaBreached(30, Instant.now().minusSeconds(60),
                Instant.now(), "SUCCEEDED"));
    }
}

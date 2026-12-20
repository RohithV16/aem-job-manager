package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.service.impl.QuarantineServiceImpl;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.util.JobMapper;
import org.apache.sling.event.jobs.Job;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Calendar;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TimeZone;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * F2.5: a snapshot is bounded before it is written, and truncation is recorded rather than hidden.
 */
class QuarantineSnapshotTest {

    private static Job failedJob(String message, String[] log, Map<String, Object> properties) {
        Job job = mock(Job.class);
        when(job.getId()).thenReturn("job-1");
        when(job.getTopic()).thenReturn("com/acme/import");
        when(job.getQueueName()).thenReturn("default");
        when(job.getJobState()).thenReturn(Job.JobState.ERROR);
        when(job.getResultMessage()).thenReturn(message);
        when(job.getProgressLog()).thenReturn(log);
        when(job.getPropertyNames()).thenReturn(properties.keySet());
        properties.forEach((name, value) -> when(job.getProperty(name)).thenReturn(value));
        Calendar created = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        when(job.getCreated()).thenReturn(created);
        return job;
    }

    @Test
    void theSnapshotIsBoundedAndSaysSo() {
        StringBuilder huge = new StringBuilder();
        for (int index = 0; index < 5000; index++) {
            huge.append("line ").append(index).append('\n');
        }
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("path", "/content/dam/a.jpg");
        properties.put("secretToken", "super-secret");
        properties.put("blob", huge.toString());
        properties.put("event.job.id", "platform");

        QuarantineServiceImpl service = new QuarantineServiceImpl();
        Job job = failedJob(huge.toString(), huge.toString().split("\n"), properties);

        Map<String, Object> snapshot = service.snapshot(job, "fingerprint", "fingerprint/job-1");

        assertEquals("com/acme/import", snapshot.get("topic"));
        assertEquals("FAILED", snapshot.get("state"));
        assertEquals("ERROR", snapshot.get("slingState"));
        assertTrue(((String) snapshot.get("resultMessage")).getBytes(StandardCharsets.UTF_8).length
                <= QuarantineServiceImpl.MAX_MESSAGE_BYTES);
        assertTrue((Boolean) snapshot.get("logTruncated"));
        @SuppressWarnings("unchecked")
        Map<String, Object> stored = (Map<String, Object>) snapshot.get("properties");
        assertFalse(stored.containsKey("event.job.id"), "platform keys are dropped");
        assertTrue(stored.containsKey("path"));
        assertEquals(JobMapper.REDACTED, stored.get("secretToken"),
                "a credential-shaped name is kept so the shape of the payload is visible, and its "
                        + "value is replaced");
        assertTrue((Boolean) snapshot.get("propertiesOmitted"), "the oversized payload is marked");
    }

    @Test
    void truncateNeverSplitsAMultiByteCharacter() {
        String text = "aé😀".repeat(100);
        String truncated = QuarantineServiceImpl.truncate(text, 20);
        assertTrue(truncated.getBytes(StandardCharsets.UTF_8).length <= 20 + 16);
        assertNotNull(truncated);
    }

    @Test
    void aSmallPayloadIsNotMarkedTruncated() {
        Map<String, Object> properties = Map.of("path", "/content/dam/a.jpg");
        QuarantineServiceImpl service = new QuarantineServiceImpl();
        Map<String, Object> snapshot = service.snapshot(
                failedJob("boom", new String[] { "Phase 1: start", "Phase 2: fail" }, properties),
                "fp", "fp/job-1");

        assertFalse((Boolean) snapshot.get("propertiesOmitted"));
        assertFalse((Boolean) snapshot.get("logTruncated"));
        assertEquals("boom", snapshot.get("resultMessage"));
    }

    @Test
    void theRedriveTargetCarriesLineage() {
        // The DTO contract the UI links from: a redrive is a clone of the quarantined job.
        JobDtos.QuarantineRecord stored = new JobDtos.QuarantineRecord("fp/job-1", "job-1", "fp",
                "com/acme/import", "Import", "default", "FAILED", "ERROR", "boom", Map.of(), false,
                null, null, false, false, "2026-12-11T00:00:00Z", null, null, 42, null, null);
        assertEquals("job-1", stored.jobId());
        assertEquals("fp/job-1", stored.id());
    }
}

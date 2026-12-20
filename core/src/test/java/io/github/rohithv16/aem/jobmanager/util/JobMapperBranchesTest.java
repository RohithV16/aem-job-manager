package io.github.rohithv16.aem.jobmanager.util;

import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import org.apache.sling.event.jobs.Job;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Calendar;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The mapper is the boundary between a job's payload and an operator's screen, so what it refuses
 * to show is the subject: the sensitive-name blocklist, the platform keys, the 200-property cap and
 * the 4000-character value limit, the 40-phase cap, and the redaction of credential-shaped text.
 * The rendering helpers are asserted at each of their scales.
 */
class JobMapperBranchesTest {

    // --- details are bounded ---------------------------------------------------------------------

    @Test
    void detailsAreCappedRedactedAndTheCountsSayWhatWasDropped() {
        Job job = job(Job.JobState.ERROR);
        Set<String> names = new LinkedHashSet<>();
        names.add("event.job.id");
        names.add("slingevent:created");
        names.add("jcr:path");
        names.add("rep:user");
        names.add("password");
        names.add("apiKey");
        names.add("sessionData");
        names.add("authorization");
        names.add("authorizationHeader");
        names.add("author");
        names.add("counterparty");
        names.add("nullable");
        names.add("aardvark");
        for (int index = 0; index < 210; index++) {
            names.add(String.format("p%03d", index));
        }
        when(job.getPropertyNames()).thenReturn(names);
        when(job.getProperty("aardvark")).thenReturn("value");
        when(job.getProperty("counterparty")).thenReturn("alice");
        when(job.getProperty("author")).thenReturn("alice");
        when(job.getProperty("nullable")).thenReturn(null);
        when(job.getProperty("password")).thenReturn("hunter2");
        when(job.getProperty("apiKey")).thenReturn("abc");
        when(job.getProperty("sessionData")).thenReturn("s");
        when(job.getProperty("authorization")).thenReturn("Bearer x");
        when(job.getProperty("authorizationHeader")).thenReturn("Bearer y");
        for (int index = 0; index < 210; index++) {
            when(job.getProperty(String.format("p%03d", index))).thenReturn(index);
        }
        when(job.getProgressLog()).thenReturn(new String[] { "Phase 1: login token=abc123",
                "Phase 2: upload", "", null });
        when(job.getFinishedProgressStep()).thenReturn(1);
        when(job.getProgressStepCount()).thenReturn(2);

        JobDtos.Job dto = JobMapper.toDto(job, null, true, admin(), null);

        assertEquals("value", dto.properties().get("aardvark"));
        assertEquals("alice", dto.properties().get("counterparty"));
        // `author` is not a credential: redacting it hid a field support actually needs. The
        // authorization prefix is redacted, which is what the rule is for - and the NAME survives,
        // because an operator must be able to see that the payload carried an Authorization header.
        assertEquals("alice", dto.properties().get("author"),
                "author is ordinary payload, not a credential");
        for (String name : new String[] { "authorization", "authorizationHeader", "apiKey" }) {
            assertEquals(JobMapper.REDACTED, dto.properties().get(name),
                    name + " keeps its name and loses its value");
        }
        // `password` and `sessionData` sort after the p*** names, so the 200-name cap excludes them
        // from this fixture; their redaction is pinned by
        // everyCredentialShapedNameIsRedactedAndOrdinaryNamesSurvive.
        assertFalse(dto.properties().containsKey("password"), "the cap cut it, not the redaction");
        assertFalse(dto.properties().containsKey("event.job.id"));
        assertFalse(dto.properties().containsKey("slingevent:created"));
        assertFalse(dto.properties().containsKey("nullable"), "a null value is not a property");
        assertEquals(200, dto.properties().size(), "the property cap is 200");
        assertEquals(4, dto.progressLog().size(), "the log is stored line for line, redacted");
        assertNull(dto.progressLog().get(3));
        assertTrue(dto.progressLog().get(0).contains("[redacted]"), dto.progressLog().get(0));
        assertFalse(dto.progressLog().get(0).contains("abc123"));
        assertEquals(2, dto.phases().size());
    }

    @Test
    void withoutDetailsTheLogAndPropertiesAreAbsentButTheAffordancesAreNot() {
        Job job = job(Job.JobState.ERROR);
        when(job.getPropertyNames()).thenReturn(Set.of("plain"));
        when(job.getProperty("aardvark")).thenReturn("value");

        JobDtos.Job dto = JobMapper.toDto(job, null, false, admin(), null);

        assertNull(dto.progressLog());
        assertNull(dto.properties());
        assertTrue(dto.phases().isEmpty());
        assertNotNull(dto.allowedActions());
        assertFalse(dto.allowedActions().isEmpty(), "a failed job can be retried or removed");
    }

    @Test
    void detailsOnButNoProgressLogStillLeavesTheLogNull() {
        Job job = job(Job.JobState.ERROR);
        when(job.getPropertyNames()).thenReturn(Set.of());
        when(job.getProgressLog()).thenReturn(null);

        JobDtos.Job dto = JobMapper.toDto(job, null, true, admin(), null);

        assertNull(dto.progressLog(), "an absent log is not an empty list");
        assertTrue(dto.properties().isEmpty());
    }

    @Test
    void aLineagePropertyThatCannotBeReadIsNullOrOmittedRatherThanFailingTheRow() {
        Job job = job(Job.JobState.ERROR);
        when(job.getProperty("ajm:requeuedFrom")).thenThrow(new IllegalStateException("gone"));
        when(job.getPropertyNames()).thenReturn(Set.of());

        JobDtos.Job dto = JobMapper.toDto(job, null, true, admin(), null);

        assertNull(dto.requeuedFrom());
    }

    @Test
    void theProgressEtaIsRenderedWhenSlingPublishesOne() {
        Job job = job(Job.JobState.ACTIVE);
        Calendar eta = Calendar.getInstance();
        eta.setTimeInMillis(1_700_000_000_000L);
        when(job.getProgressETA()).thenReturn(eta);

        JobDtos.Job dto = JobMapper.toDto(job, null, false, admin(), null);

        assertNotNull(dto.progressEta());
        assertTrue(dto.progressEta().endsWith("Z"), dto.progressEta());
    }

    @Test
    void aNullAnnotationsBlobBehavesLikeNoAnnotations() {
        Job job = job(Job.JobState.SUCCEEDED);

        JobDtos.Job dto = JobMapper.toDtoWithDetails(job, null, false, admin(), null,
                new JobMapper.Details(null, false, null, null, null));

        assertNull(dto.site());
        assertFalse(dto.slaBreached());
    }

    // --- sanitize --------------------------------------------------------------------------------

    @Test
    void sanitizeDropsPlatformKeysAndRedactsSensitiveValuesWithoutCallingItTruncation() {
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("event.job.id", "job-1");
        source.put("sling:resourceType", "x");
        source.put("jcr:path", "/content");
        source.put("rep:user", "admin");
        source.put("password", "hunter2");
        source.put("token", "abc");
        source.put("author", "alice");
        source.put("counterparty", "alice");
        source.put("count", 42);
        source.put("nothing", null);

        JobMapper.Sanitized sanitized = JobMapper.sanitize(source, 10_000);

        assertEquals(Map.of("password", JobMapper.REDACTED, "token", JobMapper.REDACTED,
                        "author", "alice", "counterparty", "alice", "count", "42"),
                sanitized.properties(),
                "the credential keeps its name so support can see the payload's shape, and loses "
                        + "its value; author survives because it is payload, not a credential");
        assertFalse(sanitized.omitted(), "dropping platform keys is not a truncation");
    }

    @Test
    void sanitizeReportsOmissionWhenTheByteBudgetIsExceeded() {
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("a", "b");
        source.put("c", "d");

        JobMapper.Sanitized sanitized = JobMapper.sanitize(source, 2);

        assertEquals(Map.of("a", "b"), sanitized.properties());
        assertTrue(sanitized.omitted());
    }

    @Test
    void sanitizeReportsOmissionWhenAValueWasRenderedDownFromItsRealLength() {
        String huge = "x".repeat(5_000);
        JobMapper.Sanitized sanitized = JobMapper.sanitize(Map.of("payload", huge), 100_000);

        assertEquals(4_001, String.valueOf(sanitized.properties().get("payload")).length());
        assertTrue(String.valueOf(sanitized.properties().get("payload")).endsWith("…"));
        assertTrue(sanitized.omitted(), "a shortened value is an omission, even inside the budget");
    }

    @Test
    void sanitizeOfNothingIsEmptyAndNotOmitted() {
        JobMapper.Sanitized sanitized = JobMapper.sanitize(null, 100);

        assertTrue(sanitized.properties().isEmpty());
        assertFalse(sanitized.omitted());
    }

    // --- rendering helpers ----------------------------------------------------------------------

    @Test
    void durationRendersMillisecondsSecondsMinutesAndHours() {
        assertNull(JobMapper.duration(null));
        assertEquals("999 ms", JobMapper.duration(999L));
        assertEquals("1.5 s", JobMapper.duration(1_500L));
        assertEquals("1m 1s", JobMapper.duration(61_000L));
        assertEquals("1h 0m", JobMapper.duration(3_600_000L));
        assertEquals("2h 2m", JobMapper.duration(7_320_000L));
    }

    @Test
    void formatRendersCalendarsDatesArraysAndScalars() {
        Calendar calendar = Calendar.getInstance();
        calendar.setTimeInMillis(1_700_000_000_000L);
        assertEquals("2023-11-14T22:13:20.000Z", JobMapper.format(calendar));
        assertEquals("2023-11-14T22:13:20.000Z", JobMapper.format(new Date(1_700_000_000_000L)));
        assertEquals("[1, 2]", JobMapper.format(new int[] { 1, 2 }));
        assertEquals("42", JobMapper.format(42));
        assertEquals("x".repeat(4_000) + "…", JobMapper.format("x".repeat(4_001)));
    }

    @Test
    void redactTextOnlyRedactsCredentialShapedValues() {
        assertNull(JobMapper.redactText(null));
        assertEquals("", JobMapper.redactText(""));
        assertEquals("author=alice", JobMapper.redactText("author=alice"),
                "a value mentioning a person is not a credential assignment");
        assertEquals("password: [redacted]", JobMapper.redactText("password: hunter2"));
        assertEquals("token=[redacted] and more", JobMapper.redactText("token=abc123 and more"));
    }

    // --- phases ----------------------------------------------------------------------------------

    @Test
    void phasesSkipBlankLinesAndAcceptDashAndBareMarkers() {
        List<JobDtos.Phase> phases = JobMapper.phases(
                new String[] { "", "  ", null, "Phase 1 - download", "Phase 2", "no marker" },
                1, 0, "ACTIVE");

        assertEquals(2, phases.size());
        assertEquals("download", phases.get(0).detail());
        assertEquals("COMPLETED", phases.get(0).status());
        assertEquals("", phases.get(1).detail());
        assertEquals("IN_PROGRESS", phases.get(1).status());
    }

    @Test
    void aNegativeStepCountIsTreatedAsNoSteps() {
        assertTrue(JobMapper.phases(null, 0, -5, "QUEUED").isEmpty());
    }

    @Test
    void thePercentIsClampedWhenTheStepCounterRunsAheadOfTheTotal() {
        Job job = job(Job.JobState.ACTIVE);
        when(job.getFinishedProgressStep()).thenReturn(50);
        when(job.getProgressStepCount()).thenReturn(10);

        JobDtos.Job dto = JobMapper.toDto(job, null, false, admin(), null);

        assertEquals(100, dto.progressPercent(), "a job cannot be more than done");
        assertEquals(50, dto.progressStep());
        assertEquals(10, dto.progressSteps());
    }

    @Test
    void aJobWithNoStepCountHasNoPercent() {
        Job job = job(Job.JobState.QUEUED);
        when(job.getFinishedProgressStep()).thenReturn(0);
        when(job.getProgressStepCount()).thenReturn(0);

        assertNull(JobMapper.toDto(job, null, false, admin(), null).progressPercent());
    }

    // --- blocklist breadth ----------------------------------------------------------------------

    @Test
    void everyCredentialShapedNameIsRedactedAndOrdinaryNamesSurvive() {
        Map<String, Object> source = new LinkedHashMap<>();
        for (String name : new String[] { "passwd", "pwd", "secret", "token", "apikey", "api_key",
                "api-key", "credential", "authorization", "auth", "cookie", "session", "privatekey",
                "private_key", "dsn", "connectionstring", "xpass", "key", "x_key", "x-key",
                "key_name", "password" }) {
            source.put(name, "value");
        }
        source.put("counterparty", "acme");
        source.put("owningTeam", "support");

        JobMapper.Sanitized sanitized = JobMapper.sanitize(source, 10_000);

        assertEquals(24, sanitized.properties().size(),
                "every name survives; only the two ordinary values are readable");
        assertEquals("acme", sanitized.properties().get("counterparty"));
        assertEquals("support", sanitized.properties().get("owningTeam"));
        assertEquals(22, sanitized.properties().values().stream()
                .filter(JobMapper.REDACTED::equals).count(), "the credential-shaped names are redacted");
    }

    @Test
    void aFinishedJobHasADurationAndEveryTimestamp() {
        Job job = job(Job.JobState.SUCCEEDED);
        when(job.getCreated()).thenReturn(calendar(1_700_000_000_000L));
        when(job.getProcessingStarted()).thenReturn(calendar(1_700_000_060_000L));
        when(job.getFinishedDate()).thenReturn(calendar(1_700_000_090_000L));

        JobDtos.Job dto = JobMapper.toDto(job, null, false, admin(), null);

        assertEquals(30_000L, dto.durationMs(), "duration is started to finished");
        assertEquals("30.0 s", dto.duration());
        assertNotNull(dto.created());
        assertNotNull(dto.started());
        assertNotNull(dto.finished());
    }

    @Test
    void aQueuedJobHasNoDurationUntilItStarts() {
        Job job = job(Job.JobState.QUEUED);
        when(job.getCreated()).thenReturn(calendar(1_700_000_000_000L));
        when(job.getProcessingStarted()).thenReturn(calendar(1_700_000_060_000L));

        JobDtos.Job dto = JobMapper.toDto(job, null, false, admin(), null);

        assertNull(dto.durationMs(), "no finish and not active: there is no end to measure to");
        assertNull(dto.duration());
    }

    @Test
    void aLineageValueIsRenderedIntoTheRow() {
        Job job = job(Job.JobState.QUEUED);
        when(job.getProperty("ajm:requeuedFrom")).thenReturn("parent-1");

        JobDtos.Job dto = JobMapper.toDto(job, null, false, admin(), null);

        assertEquals("parent-1", dto.requeuedFrom());
    }

    @Test
    void annotationsNeverPrefixTheTopicLabel() {
        Job job = job(Job.JobState.ERROR);

        JobDtos.Job dto = JobMapper.toDtoWithDetails(job, null, false, admin(), null,
                new JobMapper.Details(null, false, null, new JobMapper.Annotations("acme", "Acme", 30), null));

        assertFalse(dto.topicLabel().startsWith("·"), dto.topicLabel());
        assertEquals("acme", dto.site());
    }

    @Test
    void anSlaWithNoKnownEndCannotBeBreached() {
        assertFalse(JobMapper.slaBreached(30, Instant.now().minusSeconds(7_200),
                null, "FAILED"), "a failed job with no finish time cannot be judged late");
    }

    private static Calendar calendar(long millis) {
        Calendar value = Calendar.getInstance();
        value.setTimeInMillis(millis);
        return value;
    }

    // --- fixtures -------------------------------------------------------------------------------

    private static Job job(Job.JobState state) {
        Job job = mock(Job.class);
        when(job.getId()).thenReturn("job-1");
        when(job.getTopic()).thenReturn("com/acme/import");
        when(job.getJobState()).thenReturn(state);
        when(job.getQueueName()).thenReturn("default");
        when(job.getResultMessage()).thenReturn("boom password=hunter2");
        when(job.getRetryCount()).thenReturn(1);
        when(job.getNumberOfRetries()).thenReturn(3);
        when(job.getCreated()).thenReturn(null);
        when(job.getProcessingStarted()).thenReturn(null);
        when(job.getFinishedDate()).thenReturn(null);
        when(job.getProgressStepCount()).thenReturn(0);
        when(job.getFinishedProgressStep()).thenReturn(0);
        when(job.getPropertyNames()).thenReturn(Set.of());
        return job;
    }

    private static JobDtos.Capabilities admin() {
        return new JobDtos.Capabilities("admin", true, true, true, true, true, true, true, false, true, null);
    }
}

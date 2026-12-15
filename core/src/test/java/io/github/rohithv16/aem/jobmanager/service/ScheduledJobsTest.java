package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.util.JobMapper;
import org.apache.sling.event.jobs.JobManager;
import org.apache.sling.event.jobs.ScheduledJobInfo;
import org.apache.sling.event.jobs.ScheduleInfo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.time.Instant;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Scheduled jobs are announcements, not queued work: the page must say what it filtered out, the
 * cancel path must match one schedule by id or every schedule of a topic, and neither may fail
 * because the job manager is unreadable.
 */
class ScheduledJobsTest {

    private ScheduledJobs scheduledJobs;
    private JobManager jobManager;
    private TopicCatalog catalog;
    private JobManagerSettings settings;

    @BeforeEach
    void setUp() throws Exception {
        scheduledJobs = new ScheduledJobsImpl();
        jobManager = mock(JobManager.class);
        catalog = mock(TopicCatalog.class);
        settings = mock(JobManagerSettings.class);

        when(catalog.isHidden(any())).thenReturn(false);
        when(catalog.isOperable(anyString())).thenReturn(true);
        when(catalog.label(anyString())).thenAnswer(invocation -> "Label " + invocation.getArgument(0));
        when(settings.allowOotbOperations()).thenReturn(false);
        when(settings.scheduleHorizonDays()).thenReturn(30);

        set("jobManager", jobManager);
        set("catalog", catalog);
        set("settings", settings);
    }

    @Test
    void aScheduledPageIsSortedByNextExecutionWithUndatedSchedulesLast() {
        ScheduledJobInfo later = info("com/acme/later", Date.from(Instant.parse("2026-12-20T00:00:00Z")), 1);
        ScheduledJobInfo sooner = info("com/acme/sooner", Date.from(Instant.parse("2026-12-11T00:00:00Z")), 2);
        ScheduledJobInfo undated = info("com/acme/undated", null, 0);
        when(jobManager.getScheduledJobs()).thenReturn(List.of(later, undated, sooner));

        JobDtos.ScheduledPage page = scheduledJobs.listPage();

        assertEquals(List.of("com/acme/sooner", "com/acme/later", "com/acme/undated"),
                page.items().stream().map(JobDtos.ScheduledJob::topic).toList());
        assertEquals("2026-12-11T00:00:00Z", page.items().get(0).nextExecution());
        assertNull(page.items().get(2).nextExecution());
        assertEquals(2, page.items().get(0).scheduleCount());
        assertEquals(0, page.items().get(2).scheduleCount());
        assertTrue(page.scopedToConsole(),
                "the page states that platform topics were filtered, so the count is explainable");
    }

    @Test
    void nullRowsHiddenTopicsAndUnoperableTopicsAreHandledDifferently() {
        ScheduledJobInfo hidden = info("com/acme/hidden", new Date(), 0);
        ScheduledJobInfo platform = info("org/apache/sling/x", new Date(), 0);
        ScheduledJobInfo visible = info("com/acme/visible", new Date(), 0);
        when(jobManager.getScheduledJobs()).thenReturn(Arrays.asList(null, hidden, platform, visible));
        when(catalog.isHidden("com/acme/hidden")).thenReturn(true);
        when(catalog.isOperable("org/apache/sling/x")).thenReturn(false);

        JobDtos.ScheduledPage page = scheduledJobs.listPage();

        assertEquals(1, page.items().size());
        assertEquals("com/acme/visible", page.items().get(0).topic());
        assertEquals(1, page.filteredOut(),
                "a platform topic is counted, not listed: only the missing row is silent");
    }

    @Test
    void aScheduledJobWithoutATopicIsSkipped() {
        ScheduledJobInfo anonymous = mock(ScheduledJobInfo.class);
        when(anonymous.getJobTopic()).thenReturn(null);
        when(jobManager.getScheduledJobs()).thenReturn(List.of(anonymous));

        assertTrue(scheduledJobs.listPage().items().isEmpty());
    }

    @Test
    void platformBookkeepingPropertiesNeverReachThePage() {
        ScheduledJobInfo info = info("com/acme/import", new Date(), 0);
        when(info.getJobProperties()).thenReturn(Map.of(
                "event.job.topic", "internal",
                "slingevent:created", "internal",
                "payload", "keep me",
                "password", "never"));
        when(jobManager.getScheduledJobs()).thenReturn(List.of(info));

        JobDtos.ScheduledJob row = scheduledJobs.listPage().items().get(0);

        assertEquals(Map.of("payload", "keep me", "password", JobMapper.REDACTED), row.properties(),
                "platform bookkeeping never reaches the page; a credential keeps its name and loses "
                        + "its value");
    }

    @Test
    void aScheduleWithoutPropertiesHasAnEmptyButHonestMap() {
        ScheduledJobInfo info = info("com/acme/import", new Date(), 0);
        when(info.getJobProperties()).thenReturn(null);
        when(jobManager.getScheduledJobs()).thenReturn(List.of(info));

        JobDtos.ScheduledJob row = scheduledJobs.listPage().items().get(0);

        assertEquals(Map.of(), row.properties());
        assertFalse(row.propertiesOmitted());
        assertEquals("Label com/acme/import", row.topicLabel());
    }

    @Test
    void anUnreadableOrMissingScheduleListIsAnEmptyPage() {
        when(jobManager.getScheduledJobs()).thenThrow(new IllegalStateException("stopping"));
        assertEquals(0, scheduledJobs.listPage().items().size());

        org.mockito.Mockito.doReturn(null).when(jobManager).getScheduledJobs();
        assertEquals(0, scheduledJobs.listPage().items().size());
        assertFalse(scheduledJobs.listPage().scopedToConsole(),
                "a page that could not be read claims nothing about scope");
    }

    @Test
    void aScopedViewerSeesOnlyTheSchedulesInTheirTopicPrefixes() {
        ScheduledJobInfo payments = info("com/payments/import", new Date(1_000L), 0);
        ScheduledJobInfo hr = info("com/hr/import", new Date(2_000L), 0);
        when(jobManager.getScheduledJobs()).thenReturn(List.of(payments, hr));

        JobDtos.ScheduledPage page = scheduledJobs.listPage(List.of("com/payments/"));

        assertEquals(List.of("com/payments/import"),
                page.items().stream().map(JobDtos.ScheduledJob::topic).toList(),
                "a schedule for another team's topic must not leak through the page");
        assertEquals(0, page.filteredOut(),
                "an out-of-scope schedule is omitted silently, not counted");
    }

    @Test
    void listIsThePageItems() {
        ScheduledJobInfo info = info("com/acme/import", new Date(), 0);
        when(jobManager.getScheduledJobs()).thenReturn(List.of(info));

        assertEquals(1, scheduledJobs.list().size());
    }

    @Test
    void cancelNeedsAnIdOrATopic() {
        ApiException failure = assertThrows(ApiException.class,
                () -> scheduledJobs.cancel(null, "  "));

        assertEquals("BAD_REQUEST", failure.code());
        assertEquals(400, failure.status());
    }

    @Test
    void cancellingByTopicUnschedulesEveryScheduleOfThatTopic() {
        ScheduledJobInfo first = info("com/acme/import", new Date(), 0);
        ScheduledJobInfo second = info("com/acme/import", new Date(9_000L), 0);
        ScheduledJobInfo other = info("com/acme/other", new Date(), 0);
        when(jobManager.getScheduledJobs()).thenReturn(List.of(first, second, other));

        assertEquals(2, scheduledJobs.cancel(null, "com/acme/import"));
        verify(first).unschedule();
        verify(second).unschedule();
        verify(other, never()).unschedule();
    }

    @Test
    void cancellingByIdOnlyTouchesTheMatchingSchedule() {
        Date next = new Date(5_000L);
        ScheduledJobInfo matching = info("com/acme/import", next, 0);
        ScheduledJobInfo sibling = info("com/acme/import", new Date(9_000L), 0);
        when(jobManager.getScheduledJobs()).thenReturn(List.of(matching, sibling));

        String id = ScheduledJobs.id("com/acme/import", next);
        assertEquals(1, scheduledJobs.cancel(id, null));
        verify(matching).unschedule();
        verify(sibling, never()).unschedule();
    }

    @Test
    void cancellingAsksForTheSchedulesOnceAndSurvivesAnUnreadableList() {
        when(jobManager.getScheduledJobs()).thenThrow(new IllegalStateException("stopping"));
        assertEquals(0, scheduledJobs.cancel("id", null));

        org.mockito.Mockito.doReturn(null).when(jobManager).getScheduledJobs();
        assertEquals(0, scheduledJobs.cancel("id", null));
    }

    @Test
    void aPlatformTopicIsNeverUnscheduled() {
        ScheduledJobInfo platform = info("org/apache/sling/x", new Date(), 0);
        ScheduledJobInfo visible = info("com/acme/import", new Date(1_000L), 0);
        when(jobManager.getScheduledJobs()).thenReturn(List.of(platform, visible));
        when(catalog.isOperable("org/apache/sling/x")).thenReturn(false);

        assertEquals(0, scheduledJobs.cancel(null, "org/apache/sling/x"));
        verify(platform, never()).unschedule();
    }

    @Test
    void aHiddenTopicIsNeverUnscheduled() {
        Date next = new Date(3_000L);
        ScheduledJobInfo hidden = info("com/acme/internal", next, 0);
        ScheduledJobInfo visible = info("com/acme/import", next, 0);
        when(jobManager.getScheduledJobs()).thenReturn(List.of(hidden, visible));
        // A hidden topic that matches a configured prefix is still "custom", so isOperable is true:
        // only the hidden flag keeps it out of scope. The list refuses to show it, so the cancel
        // path must refuse to act on it - by id and by topic alike.
        when(catalog.isHidden("com/acme/internal")).thenReturn(true);
        when(catalog.isOperable("com/acme/internal")).thenReturn(true);

        assertEquals(0, scheduledJobs.cancel(ScheduledJobs.id("com/acme/internal", next), null),
                "a hidden topic is 'never listed or operated on', so its schedule is not cancellable by id");
        assertEquals(0, scheduledJobs.cancel(null, "com/acme/internal"),
                "and not cancellable by topic either");
        verify(hidden, never()).unschedule();
        assertEquals(1, scheduledJobs.cancel(null, "com/acme/import"),
                "the visible topic next to it still cancels");
    }

    @Test
    void aScheduleThatRefusesToBeUnscheduledIsCountedOnlyIfItWorked() {
        ScheduledJobInfo stubborn = info("com/acme/import", new Date(), 0);
        doThrow(new IllegalStateException("stuck")).when(stubborn).unschedule();
        ScheduledJobInfo fine = info("com/acme/import", new Date(1_000L), 0);
        when(jobManager.getScheduledJobs()).thenReturn(List.of(stubborn, fine));

        assertEquals(1, scheduledJobs.cancel(null, "com/acme/import"),
                "a failed unschedule is not a cancellation");
    }

    @Test
    void aRowWithoutATopicIsIgnoredWhileCancelling() {
        ScheduledJobInfo anonymous = mock(ScheduledJobInfo.class);
        when(anonymous.getJobTopic()).thenReturn(null);
        ScheduledJobInfo fine = info("com/acme/import", new Date(), 0);
        when(jobManager.getScheduledJobs()).thenReturn(Arrays.asList(null, anonymous, fine));

        assertEquals(1, scheduledJobs.cancel(null, "com/acme/import"));
    }

    @Test
    void theHorizonEndsInTheFuture() {
        Instant now = Instant.now();
        assertTrue(scheduledJobs.withinHorizon(now.plusSeconds(3_600)));
        assertFalse(scheduledJobs.withinHorizon(now.minusSeconds(60)));
        assertFalse(scheduledJobs.withinHorizon(now.plusSeconds(86_400L * 31)));
        assertFalse(scheduledJobs.withinHorizon(null));
    }

    @Test
    void theIdIsOpaqueButItsTopicComesBack() {
        Date next = new Date(7_000L);
        String id = ScheduledJobs.id("com/acme/import", next);

        assertNotNull(id);
        assertEquals("com/acme/import", ScheduledJobs.topicOf(id));
        assertNull(ScheduledJobs.id(null, next));

        String undated = ScheduledJobs.id("com/acme/import", null);
        assertEquals("com/acme/import|0", decoded(undated),
                "a schedule with no next run still gets a stable id");
    }

    @Test
    void anIdThatIsNotOursHasNoTopic() {
        assertNull(ScheduledJobs.topicOf("not-base64-!!"));
        String noPipe = java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString("nopipe".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertNull(ScheduledJobs.topicOf(noPipe));
    }

    // --- fixtures -------------------------------------------------------------------------------

    private static ScheduledJobInfo info(String topic, Date next, int schedules) {
        ScheduledJobInfo info = mock(ScheduledJobInfo.class);
        when(info.getJobTopic()).thenReturn(topic);
        when(info.getNextScheduledExecution()).thenReturn(next);
        when(info.getJobProperties()).thenReturn(Map.of());
        if (schedules > 0) {
            List<ScheduleInfo> rows = new java.util.ArrayList<>();
            for (int index = 0; index < schedules; index++) {
                rows.add(mock(ScheduleInfo.class));
            }
            when(info.getSchedules()).thenReturn(rows);
        }
        return info;
    }

    private void set(String field, Object value) throws Exception {
        Field declared = ScheduledJobsImpl.class.getDeclaredField(field);
        declared.setAccessible(true);
        declared.set(scheduledJobs, value);
    }

    private static String decoded(String id) {
        String padded = id + "=".repeat((4 - id.length() % 4) % 4);
        return new String(java.util.Base64.getUrlDecoder().decode(padded),
                java.nio.charset.StandardCharsets.UTF_8);
    }
}

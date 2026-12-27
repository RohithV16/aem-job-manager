package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.service.impl.JobQueryServiceImpl;
import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.util.CursorCodec;
import org.apache.sling.event.jobs.Job;
import org.apache.sling.event.jobs.JobManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.GregorianCalendar;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The decisions inside the read model: which query types are scanned, what is refused, what is
 * filtered in memory, and how a partial or truncated answer is reported.
 *
 * <p>The happy path is covered elsewhere; these assert the second half of every {@code if} - the
 * guard clauses, the fallbacks and the refusal paths - because a console that silently widens or
 * blanks a query is worse than one that answers 503.</p>
 */
class JobQueryServiceImplBehaviourTest {

    private JobQueryServiceImpl service;
    private JobManager jobManager;
    private TopicCatalog catalog;

    private JobManagerSettings settings;
    private QueueInspector queues;
    private JobLineage lineage;
    private OwnershipRegistry ownership;

    private static final String TOPIC = "com/acme/import";

    @BeforeEach
    void setUp() throws Exception {
        service = new JobQueryServiceImpl();
        jobManager = mock(JobManager.class);
        catalog = mock(TopicCatalog.class);
        settings = mock(JobManagerSettings.class);
        queues = mock(QueueInspector.class);
        lineage = mock(JobLineage.class);
        ownership = mock(OwnershipRegistry.class);

        inject("jobManager", jobManager);
        inject("catalog", catalog);
        inject("settings", settings);
        inject("queueInspector", queues);
        inject("lineage", lineage);
        inject("ownership", ownership);

        when(settings.maxLimit()).thenReturn(500);
        when(settings.defaultLimit()).thenReturn(100);
        when(settings.maxQueryLimit()).thenReturn(1000);
        when(settings.queryCacheSeconds()).thenReturn(0);
        when(settings.defaultScope()).thenReturn("custom");
        when(settings.revision()).thenReturn(7L);
        when(settings.allowStop()).thenReturn(true);
        when(settings.allowRetry()).thenReturn(true);
        when(settings.allowRemove()).thenReturn(true);
        when(settings.allowRequeue()).thenReturn(true);
        when(settings.allowRerun()).thenReturn(true);
        when(settings.allowOotbOperations()).thenReturn(true);

        when(catalog.label(any())).thenAnswer(invocation -> "Label " + invocation.getArgument(0));
        when(catalog.isCustom(anyString())).thenReturn(true);
        when(catalog.isHidden(any())).thenReturn(false);
        when(catalog.topics()).thenReturn(List.of());
        when(catalog.customTopicMap()).thenReturn(Map.of());
        when(jobManager.getTopicStatistics()).thenReturn(null);
        when(jobManager.findJobs(any(), any(), anyLong(), any())).thenReturn(List.of());
    }

    // --- refusals -------------------------------------------------------------------------------

    @Test
    void everyReadRefusesACallerWhoCannotViewTheConsole() {
        JobDtos.Capabilities none = JobDtos.Capabilities.none();
        JobQuery all = query("all");

        assertEquals(403, assertThrows(ApiException.class,
                () -> service.list(all, none)).status());
        assertEquals(403, assertThrows(ApiException.class,
                () -> service.detail("job-1", none)).status());
        assertEquals(403, assertThrows(ApiException.class,
                () -> service.statistics("all", Set.of(), none)).status());
    }

    @Test
    void detailRefusesABlankIdAMissingJobAndAHiddenTopic() {
        JobDtos.Capabilities admin = admin();

        assertEquals("BAD_REQUEST", assertThrows(ApiException.class,
                () -> service.detail("  ", admin)).code());
        assertEquals("NOT_FOUND", assertThrows(ApiException.class,
                () -> service.detail("job-1", admin)).code());
        for (String hostile : List.of("'", "1' or '1'='1", "a] b", "job\n1", "job;1")) {
            assertEquals("NOT_FOUND", assertThrows(ApiException.class,
                    () -> service.detail(hostile, admin)).code(), hostile);
        }
        verify(jobManager, times(0)).getJobById("'");

        Job hidden = job("job-2", TOPIC, Job.JobState.ERROR, null);
        when(catalog.isHidden(TOPIC)).thenReturn(true);
        when(jobManager.getJobById("job-2")).thenReturn(hidden);
        assertEquals("NOT_FOUND", assertThrows(ApiException.class,
                () -> service.detail("job-2", admin)).code(),
                "a hidden topic must not be readable through the detail path");
    }

    // --- detail annotations ---------------------------------------------------------------------

    @Test
    void detailCarriesTheCloneTheQueueStateAndTheOwnershipAnnotation() {
        Job job = job("job-1", TOPIC, Job.JobState.ERROR, Instant.parse("2026-12-11T10:00:00Z"));
        when(jobManager.getJobById("job-1")).thenReturn(job);
        Job clone = job("clone-1", TOPIC, Job.JobState.ACTIVE, null);
        when(lineage.cloneOf(job)).thenReturn(clone);
        JobDtos.QueueState state = queueState(true);
        when(queues.inspect(job)).thenReturn(state);
        when(ownership.forTopic(TOPIC, true))
                .thenReturn(new OwnershipRegistry.Ownership("site-a", "Team A", "", "", "", 15,
                        "com/acme/*", false));
        JobDtos.Job dto = service.detail("job-1", admin());

        assertEquals("clone-1", dto.requeuedAs());
        assertNotNull(dto.queueState());
        assertTrue(dto.queueState().suspended());
        assertEquals("site-a", dto.site());
        assertEquals("Team A", dto.owner());
        assertEquals("Label com/acme/import", dto.topicLabel());
    }

    @Test
    void aBrokenLineageOrQueueLookupDegradesToNoAnnotationInsteadOfFailingTheRead() {
        Job job = job("job-1", TOPIC, Job.JobState.ERROR, null);
        when(jobManager.getJobById("job-1")).thenReturn(job);
        when(lineage.cloneOf(job)).thenThrow(new IllegalStateException("lineage store down"));
        when(queues.inspect(job)).thenThrow(new IllegalStateException("queue api down"));
        when(ownership.forTopic(anyString(), anyBoolean())).thenThrow(new IllegalStateException("conf unreadable"));
        JobDtos.Job dto = service.detail("job-1", admin());

        assertNull(dto.requeuedAs(), "a lineage failure is not a read failure");
        assertNull(dto.queueState());
        assertNull(dto.site());
    }

    // --- statistics -----------------------------------------------------------------------------

    @Test
    void statisticsSurvivesAMissingJobManagerStatisticsAndASparseTopicList() {
        when(jobManager.getStatistics()).thenReturn(null);
        org.apache.sling.event.jobs.TopicStatistics nullTopic = mock(org.apache.sling.event.jobs.TopicStatistics.class);
        when(nullTopic.getTopic()).thenReturn(null);
        org.apache.sling.event.jobs.TopicStatistics oneTopic = mock(org.apache.sling.event.jobs.TopicStatistics.class);
        when(oneTopic.getTopic()).thenReturn(TOPIC);
        when(oneTopic.getNumberOfFinishedJobs()).thenReturn(3L);
        when(oneTopic.getNumberOfFailedJobs()).thenReturn(1L);
        when(jobManager.getTopicStatistics())
                .thenReturn(java.util.Arrays.asList(null, nullTopic, oneTopic));

        JobDtos.Stats stats = service.statistics("all", Set.of(), admin());

        assertTrue(stats.overall().isEmpty(), "no statistics is an empty block, not an NPE");
        assertEquals(1, stats.topics().size(), "a null row and a null topic are skipped");
        assertEquals(Boolean.FALSE, stats.health().get("available"));
        assertEquals("unknown", stats.health().get("instanceId"),
                "outside OSGi there is no sling.id, and the report says unknown");
    }

    @Test
    void statisticsSkipsTopicsOutsideTheRequestedScope() {
        org.apache.sling.event.jobs.TopicStatistics outOfScope =
                mock(org.apache.sling.event.jobs.TopicStatistics.class);
        when(outOfScope.getTopic()).thenReturn("org/apache/sling/housekeeping");
        when(catalog.isCustom("org/apache/sling/housekeeping")).thenReturn(false);
        when(jobManager.getTopicStatistics()).thenReturn(List.of(outOfScope));

        JobDtos.Stats stats = service.statistics("custom", Set.of(), admin());

        assertEquals(0, stats.topics().size(), "scope=custom must not report platform topics");
    }

    @Test
    void statisticsScopeSiteOnlyReportsTopicsOwnedByThatSite() {
        org.apache.sling.event.jobs.TopicStatistics kept =
                mock(org.apache.sling.event.jobs.TopicStatistics.class);
        when(kept.getTopic()).thenReturn("com/acme/a");
        org.apache.sling.event.jobs.TopicStatistics other =
                mock(org.apache.sling.event.jobs.TopicStatistics.class);
        when(other.getTopic()).thenReturn("com/acme/b");
        when(jobManager.getTopicStatistics()).thenReturn(List.of(kept, other));
        when(ownership.forTopic(eq("com/acme/a"), anyBoolean())).thenReturn(
                new OwnershipRegistry.Ownership("site-a", "Team A", "", "", "", 0, null, false));
        when(ownership.forTopic(eq("com/acme/b"), anyBoolean())).thenReturn(
                new OwnershipRegistry.Ownership("site-b", "Team B", "", "", "", 0, null, false));

        JobDtos.Stats stats = service.statistics("site:site-a", Set.of(), admin());

        assertEquals(1, stats.topics().size());
        assertEquals("com/acme/a", stats.topics().get(0).get("topic"));
    }

    // --- failures and truncation ----------------------------------------------------------------

    @Test
    void aQueryWhoseEveryCallFailsIsReportedAsUnavailable() {
        when(jobManager.findJobs(any(), any(), anyLong(), any()))
                .thenThrow(new IllegalStateException("job manager down"));
        JobQuery all = query("all");
        JobDtos.Capabilities admin = admin();

        ApiException failure = assertThrows(ApiException.class,
                () -> service.list(all, admin));

        assertEquals(503, failure.status());
        assertEquals("UNAVAILABLE", failure.code());
    }

    @Test
    void oneFailedTypeIsPartialWithAWarningWhileTheOtherRowsStillRender() {
        Job job = job("job-1", TOPIC, Job.JobState.ERROR, null);
        when(jobManager.findJobs(eq(JobManager.QueryType.ALL), any(), anyLong(), any()))
                .thenThrow(new IllegalStateException("live query failed"));
        when(jobManager.findJobs(eq(JobManager.QueryType.HISTORY), any(), anyLong(), any()))
                .thenReturn(List.of(job));

        JobDtos.ListResponse response = service.list(query("all"), admin());

        assertTrue(response.partial(), "a real failure must be distinguished from truncation");
        assertEquals(1, response.jobs().size());
        assertTrue(response.warnings().stream().anyMatch(line -> line.startsWith("Unable to load all ")),
                response.warnings().toString());
    }

    @Test
    void theStateCountsIgnoreTheStateFilterSoTheChipsDoNotCollapse() {
        // The reported bug: selecting Failed made every other chip read 0, because the strip was fed
        // the filtered summary. stateCounts is the same window counted before the state filter.
        Job failed = job("job-1", TOPIC, Job.JobState.ERROR, null);
        Job succeeded = job("job-2", TOPIC, Job.JobState.SUCCEEDED, null);
        when(jobManager.findJobs(any(), any(), anyLong(), any())).thenReturn(List.of(failed, succeeded));

        JobDtos.ListResponse response = service.list(queryWithStates("all", Set.of("FAILED")), admin());

        assertEquals(1, response.jobs().size(), "the table is still filtered");
        assertEquals(1, response.summary().failed());
        assertEquals(0, response.summary().succeeded(), "summary counts the returned rows only");
        assertEquals(1, response.stateCounts().failed());
        assertEquals(1, response.stateCounts().succeeded(),
                "a chip must report what selecting Succeeded would show");
        assertEquals(2, response.stateCounts().total());
    }

    @Test
    void aPlatformScopeOffersTheTopicsItIsActuallyShowing() {
        // The reported bug: scope=all showed platform rows (ref-updater/delete) while the topic
        // filter still offered only the application's configured topics, so those rows could not be
        // selected at all.
        when(catalog.topics()).thenReturn(List.of(
                new JobDtos.Topic("com/acme/import", "Payments import")));
        when(catalog.label("ref-updater/delete")).thenReturn("Delete");
        Job platform = job("job-1", "ref-updater/delete", Job.JobState.SUCCEEDED, null);
        when(jobManager.findJobs(any(), any(), anyLong(), any())).thenReturn(List.of(platform));

        JobDtos.ListResponse response = service.list(query("all"), admin());

        List<String> offered = response.topics().stream().map(JobDtos.Topic::topic).toList();
        assertTrue(offered.contains("ref-updater/delete"),
                "a row the table shows must be selectable in the filter: " + offered);
        assertTrue(offered.contains("com/acme/import"), "configured topics stay listed: " + offered);
        assertEquals("Delete", response.topics().stream()
                .filter(topic -> "ref-updater/delete".equals(topic.topic()))
                .findFirst().orElseThrow().label());
    }

    @Test
    void aSelectedTopicFilterDoesNotShrinkTheTopicPickerChoices() {
        when(catalog.topics()).thenReturn(List.of(
                new JobDtos.Topic("com/acme/import", "Import"),
                new JobDtos.Topic("com/acme/catalog", "Catalog")));
        when(catalog.resolveTopics(eq("custom"), any())).thenReturn(List.of("com/acme/import"));
        Job own = job("job-1", "com/acme/import", Job.JobState.SUCCEEDED, null);
        when(jobManager.findJobs(any(), any(), anyLong(), any())).thenReturn(List.of(own));

        JobDtos.ListResponse response = service.list(new JobQuery("custom",
                Set.of("com/acme/import"), Set.of(), Set.of(), null, "", null, null, 10, null,
                "created", "desc", false, null, null), admin());

        assertTrue(response.topics().stream().map(JobDtos.Topic::topic)
                        .toList().containsAll(List.of("com/acme/import", "com/acme/catalog")),
                "selecting a topic must not remove the other choices from the picker");
        assertEquals(1, response.jobs().size());
    }

    @Test
    void anApplicationScopeOffersOnlyTheApplicationTopics() {
        when(catalog.topics()).thenReturn(List.of(
                new JobDtos.Topic("com/acme/import", "Payments import")));
        when(catalog.resolveTopics(eq("custom"), any()))
                .thenReturn(List.of("com/acme/import"));
        Job own = job("job-1", "com/acme/import", Job.JobState.SUCCEEDED, null);
        when(jobManager.findJobs(any(), any(), anyLong(), any())).thenReturn(List.of(own));

        JobDtos.ListResponse response = service.list(query("custom"), admin());

        assertEquals(List.of("com/acme/import"),
                response.topics().stream().map(JobDtos.Topic::topic).toList(),
                "a custom scope must not offer platform topics it is not scanning");
    }

    @Test
    void aScannedWindowOneRowOverTheLimitWarnsOnceAndCountsAsTruncated() {
        when(settings.maxQueryLimit()).thenReturn(2);
        List<Job> jobs = List.of(
                job("job-1", TOPIC, Job.JobState.ERROR, null),
                job("job-2", TOPIC, Job.JobState.ERROR, null),
                job("job-3", TOPIC, Job.JobState.ERROR, null));
        when(jobManager.findJobs(any(), any(), anyLong(), any())).thenReturn(jobs);

        JobDtos.ListResponse response = service.list(query("all"), admin());

        assertTrue(response.pagination().truncated());
        assertEquals(2, response.warnings().size(),
                "one warning per query type, not one per row: " + response.warnings());
        assertFalse(response.partial(), "truncation is routine and must not be reported as a failure");
    }

    @Test
    void anIdenticalResponseIsNotWarnedTwiceWhenTwoTypesReturnTheSameJob() {
        Job job = job("job-1", TOPIC, Job.JobState.ERROR, null);
        when(jobManager.findJobs(any(), any(), anyLong(), any())).thenReturn(List.of(job));

        JobDtos.ListResponse response = service.list(query("all"), admin());

        assertEquals(1, response.jobs().size(), "the scan de-duplicates by job id");
        assertEquals(1, response.pagination().windowSize());
    }

    @Test
    void aNullQueryResultIsNotAFailure() {
        when(jobManager.findJobs(any(), any(), anyLong(), any())).thenReturn(null);

        JobDtos.ListResponse response = service.list(query("all"), admin());

        assertEquals(0, response.jobs().size());
        assertFalse(response.partial(), "a null result is 'nothing there', not a failed query");
    }

    // --- filters --------------------------------------------------------------------------------

    @Test
    void theStateBucketAndTheRawStateFormAUnion() {
        Job error = job("job-0", TOPIC, Job.JobState.ERROR, null);
        Job stopped = job("job-1", TOPIC, Job.JobState.STOPPED, null);
        Job givenUp = job("job-2", TOPIC, Job.JobState.GIVEN_UP, null);
        when(jobManager.findJobs(any(), any(), anyLong(), any())).thenReturn(List.of(error, stopped, givenUp));

        JobQuery onlyFailed = new JobQuery("all", Set.of(), Set.of("FAILED"), Set.of(), null,
                "", null, null, 10, null, "created", "desc", false, null, null);
        JobDtos.ListResponse failed = service.list(onlyFailed, admin());
        assertEquals(2, failed.jobs().size());
        assertTrue(failed.jobs().stream().anyMatch(row -> "job-0".equals(row.id())));
        assertTrue(failed.jobs().stream().anyMatch(row -> "job-2".equals(row.id())));

        JobQuery withRawState = new JobQuery("all", Set.of(), Set.of("FAILED"), Set.of("GIVEN_UP"),
                null, "", null, null, 10, null, "created", "desc", false, null, null);
        assertEquals(failed.jobs().size(), service.list(withRawState, admin()).jobs().size(),
                "adding a raw state to FAILED must never narrow the result");

        JobQuery rawOnly = new JobQuery("all", Set.of(), Set.of(), Set.of("GIVEN_UP"), null, "",
                null, null, 10, null, "created", "desc", false, null, null);
        assertEquals(1, service.list(rawOnly, admin()).jobs().size(),
                "a raw state on its own still selects just that Sling state");
    }

    @Test
    void aTopicFilterQueueFilterAndSearchAllExcludeRowsThatDoNotMatch() {
        Job match = job("job-1", TOPIC, Job.JobState.ERROR, null);
        Job otherTopic = job("job-2", "com/other/job", Job.JobState.ERROR, null);
        Job otherQueue = job("job-3", TOPIC, Job.JobState.ERROR, null);
        when(otherQueue.getQueueName()).thenReturn("slow-queue");
        when(otherQueue.getResultMessage()).thenReturn("nothing here");
        when(jobManager.findJobs(any(), any(), anyLong(), any()))
                .thenReturn(List.of(match, otherTopic, otherQueue));

        JobQuery filtered = new JobQuery("all", Set.of(TOPIC), Set.of(), Set.of(), "queue", "",
                null, null, 10, null, "created", "desc", false, null, null);
        JobDtos.ListResponse byQueue = service.list(filtered, admin());
        assertEquals(1, byQueue.jobs().size());
        assertEquals("job-1", byQueue.jobs().get(0).id());

        JobQuery byTopicOnly = new JobQuery("all", Set.of(TOPIC), Set.of(), Set.of(), null, "",
                null, null, 10, null, "created", "desc", false, null, null);
        assertEquals(2, service.list(byTopicOnly, admin()).jobs().size(),
                "the topic filter keeps both queues and drops the other topic");
    }

    @Test
    void searchIsAppliedToTheRenderedTextNotJustTheId() {
        Job match = job("job-1", TOPIC, Job.JobState.ERROR, null);
        when(match.getResultMessage()).thenReturn("vendor returned 503 SERVICE UNAVAILABLE");
        Job other = job("job-2", TOPIC, Job.JobState.ERROR, null);
        when(jobManager.findJobs(any(), any(), anyLong(), any())).thenReturn(List.of(match, other));

        JobQuery search = new JobQuery("all", Set.of(), Set.of(), Set.of(), null, "503",
                null, null, 10, null, "created", "desc", false, null, null);

        JobDtos.ListResponse response = service.list(search, admin());

        assertEquals(1, response.jobs().size());
        assertEquals("job-1", response.jobs().get(0).id());
    }

    @Test
    void aTimeWindowDropsJobsOutsideItAndKeepsUndatedOnesOnlyWhenNoWindowWasAsked() {
        Job inside = job("job-1", TOPIC, Job.JobState.ERROR, Instant.parse("2026-12-10T00:00:00Z"));
        Job before = job("job-2", TOPIC, Job.JobState.ERROR, Instant.parse("2026-01-01T00:00:00Z"));
        Job undated = job("job-3", TOPIC, Job.JobState.ERROR, null);
        when(jobManager.findJobs(any(), any(), anyLong(), any()))
                .thenReturn(List.of(inside, before, undated));

        JobQuery window = new JobQuery("all", Set.of(), Set.of(), Set.of(), null, "",
                Instant.parse("2026-12-01T00:00:00Z"), Instant.parse("2026-12-11T00:00:00Z"),
                10, null, "created", "desc", false, null, null);

        JobDtos.ListResponse response = service.list(window, admin());

        assertEquals(1, response.jobs().size(),
                "an undated job cannot be placed in a window, so it is dropped with the old one");
        assertEquals("job-1", response.jobs().get(0).id());
    }

    // --- scope ----------------------------------------------------------------------------------

    @Test
    void everyScopeSpellingNormalizesToOneOfTheKnownScopes() {
        when(catalog.resolveTopics(any(), any())).thenReturn(List.of());

        for (String scope : List.of("system", "ootb", "ALL", "all_system", "custom",
                "site:site-a")) {
            JobDtos.ListResponse response = service.list(
                    new JobQuery(scope, Set.of(), Set.of(), Set.of(), null, "", null, null, 10,
                            null, "created", "desc", false, null, null), admin());
            assertNotNull(response, scope + " must normalize instead of failing");
        }
    }

    @Test
    void aSiteScopedQueryDropsTopicsOwnedByAnotherSiteOrByNobody() {
        Job owned = job("job-1", TOPIC, Job.JobState.ERROR, null);
        Job unowned = job("job-2", "com/acme/payroll", Job.JobState.ERROR, null);
        when(jobManager.findJobs(any(), any(), anyLong(), any())).thenReturn(List.of(owned, unowned));
        when(ownership.forTopic(eq(TOPIC), anyBoolean())).thenReturn(
                new OwnershipRegistry.Ownership("site-a", "Team A", "", "", "", 0, null, false));
        when(ownership.forTopic(eq("com/acme/payroll"), anyBoolean())).thenReturn(null);

        JobDtos.ListResponse response = service.list(
                new JobQuery("site:site-a", Set.of(), Set.of(), Set.of(), null, "", null, null,
                        10, null, "created", "desc", false, null, null), admin());

        assertEquals(1, response.jobs().size(), "a topic nobody owns is not this site's job");
        assertEquals("job-1", response.jobs().get(0).id());
    }

    // --- grouping -------------------------------------------------------------------------------

    @Test
    void groupingCollapsesIdenticalFailuresIntoOneIssueWithASampleJob() {
        Job first = job("job-1", TOPIC, Job.JobState.ERROR, Instant.parse("2026-12-01T00:00:00Z"));
        Job second = job("job-2", TOPIC, Job.JobState.ERROR, Instant.parse("2026-12-02T00:00:00Z"));
        Job succeeded = job("job-3", TOPIC, Job.JobState.SUCCEEDED, null);
        when(jobManager.findJobs(any(), any(), anyLong(), any()))
                .thenReturn(List.of(first, second, succeeded));

        JobDtos.ListResponse response = service.list(
                new JobQuery("all", Set.of(), Set.of(), Set.of(), null, "", null, null, 10,
                        null, "created", "desc", false, "fingerprint", null), admin());

        assertEquals(1, response.issues().size(), "two identical failures are one issue");
        assertEquals(2, response.issues().get(0).count());
        assertEquals(1, response.jobs().size(), "jobs[] carries only the sample");
        assertEquals("fingerprint", response.group());
        assertEquals("2026-12-01T00:00:00.000Z", response.issues().get(0).firstSeen());
        assertEquals("2026-12-02T00:00:00.000Z", response.issues().get(0).lastSeen());
    }

    @Test
    void aFingerprintFilterNarrowsTheRowsWithoutSwitchingToIssueRows() {
        Job first = job("job-1", TOPIC, Job.JobState.ERROR, null);
        Job second = job("job-2", TOPIC, Job.JobState.ERROR, null);
        when(second.getResultMessage()).thenReturn("a different failure");
        when(jobManager.findJobs(any(), any(), anyLong(), any())).thenReturn(List.of(first, second));
        String fingerprint = io.github.rohithv16.aem.jobmanager.util.FailureFingerprint
                .of(TOPIC, "queue", "boom");

        JobDtos.ListResponse response = service.list(
                new JobQuery("all", Set.of(), Set.of(), Set.of(), null, "", null, null, 10,
                        null, "created", "desc", false, "fingerprint", fingerprint), admin());

        assertEquals(1, response.jobs().size());
        assertEquals("job-1", response.jobs().get(0).id());
        assertTrue(response.issues().isEmpty(), "only the unfiltered grouping returns issues");
    }

    // --- pagination -----------------------------------------------------------------------------

    @Test
    void aCursorSeeksPastTheRowItNamesAndMintsTheNextToken() {
        List<Job> jobs = List.of(
                job("job-1", TOPIC, Job.JobState.ERROR, Instant.parse("2026-12-01T00:00:00Z")),
                job("job-2", TOPIC, Job.JobState.ERROR, Instant.parse("2026-12-02T00:00:00Z")),
                job("job-3", TOPIC, Job.JobState.ERROR, Instant.parse("2026-12-03T00:00:00Z")),
                job("job-4", TOPIC, Job.JobState.ERROR, Instant.parse("2026-12-04T00:00:00Z")));
        when(jobManager.findJobs(any(), any(), anyLong(), any())).thenReturn(jobs);
        JobQuery firstPage = new JobQuery("all", Set.of(), Set.of(), Set.of(), null, "",
                null, null, 2, null, "created", "desc", false, null, null);
        // First page desc is job-4, job-3; the cursor names job-4 (the last returned when limit=1)
        // or job-3 for limit=2. Use job-4 with limit=2 so the next page is job-3, job-2 and hasMore.
        String cursor = CursorCodec.encode(firstPage,
                Long.toString(Instant.parse("2026-12-04T00:00:00Z").toEpochMilli()), "job-4");

        JobDtos.ListResponse response = service.list(
                new JobQuery("all", Set.of(), Set.of(), Set.of(), null, "", null, null, 2,
                        cursor, "created", "desc", false, null, null), admin());

        assertFalse(response.pagination().cursorExpired());
        assertEquals(2, response.pagination().returned());
        assertFalse(response.jobs().stream().anyMatch(row -> "job-4".equals(row.id())),
                "the cursor row itself is not repeated");
        assertEquals(List.of("job-3", "job-2"),
                response.jobs().stream().map(JobDtos.Job::id).toList(),
                "descending order returns newest-first");
        assertTrue(response.pagination().hasMore());
        assertNotNull(response.pagination().nextCursorToken());
    }

    @Test
    void aCursorMintedForAnotherFilterIsReportedAndThePageStartsAtTheTop() {
        List<Job> jobs = List.of(
                job("job-1", TOPIC, Job.JobState.ERROR, null),
                job("job-2", TOPIC, Job.JobState.ERROR, null));
        when(jobManager.findJobs(any(), any(), anyLong(), any())).thenReturn(jobs);
        JobQuery other = new JobQuery("all", Set.of(), Set.of(), Set.of(), null, "different",
                null, null, 2, null, "created", "desc", false, null, null);
        String cursor = CursorCodec.encode(other, "1", "job-2");

        JobDtos.ListResponse response = service.list(
                new JobQuery("all", Set.of(), Set.of(), Set.of(), null, "", null, null, 2,
                        cursor, "created", "desc", false, null, null), admin());

        assertTrue(response.pagination().cursorExpired(),
                "a cursor from another filter must never be applied to this one");
        assertEquals(2, response.pagination().returned());
    }

    @Test
    void theJobIdBreaksATieSoTwoIdenticalSortKeysNeverSwapBetweenRequests() {
        Job first = job("job-a", TOPIC, Job.JobState.ERROR, Instant.parse("2026-12-01T00:00:00Z"));
        when(first.getProcessingStarted()).thenReturn(calendar(1_000L));
        when(first.getFinishedDate()).thenReturn(calendar(2_000L));
        Job second = job("job-b", TOPIC, Job.JobState.ERROR, Instant.parse("2026-12-01T00:00:00Z"));
        when(second.getProcessingStarted()).thenReturn(calendar(1_000L));
        when(second.getFinishedDate()).thenReturn(calendar(2_000L));
        when(jobManager.findJobs(any(), any(), anyLong(), any())).thenReturn(List.of(first, second));

        JobDtos.ListResponse descending = service.list(
                new JobQuery("all", Set.of(), Set.of(), Set.of(), null, "", null, null, 10,
                        null, "duration", "desc", false, null, null), admin());
        JobDtos.ListResponse ascending = service.list(
                new JobQuery("all", Set.of(), Set.of(), Set.of(), null, "", null, null, 10,
                        null, "duration", "asc", false, null, null), admin());

        assertEquals(List.of("job-b", "job-a"),
                descending.jobs().stream().map(JobDtos.Job::id).toList(),
                "descending id tie-break puts the larger id first");
        assertEquals(List.of("job-a", "job-b"),
                ascending.jobs().stream().map(JobDtos.Job::id).toList(),
                "the id tie-break must reverse with the direction, not stay put");
    }

    @Test
    void stateSortKeepsActiveAndQueuedFirstAndOrdersTheRestNewestFirst() {
        Job activeOld = job("job-active-old", TOPIC, Job.JobState.ACTIVE, Instant.parse("2026-12-01T00:00:00Z"));
        Job activeNew = job("job-active-new", TOPIC, Job.JobState.ACTIVE, Instant.parse("2026-12-01T01:00:00Z"));
        Job queued = job("job-queued", TOPIC, Job.JobState.QUEUED, Instant.parse("2026-12-01T02:00:00Z"));
        Job failedOld = job("job-failed-old", TOPIC, Job.JobState.ERROR, Instant.parse("2026-12-01T00:30:00Z"));
        Job succeededNew = job("job-succeeded-new", TOPIC, Job.JobState.SUCCEEDED, Instant.parse("2026-12-01T03:00:00Z"));
        when(jobManager.findJobs(any(), any(), anyLong(), any())).thenReturn(
                List.of(failedOld, succeededNew, activeOld, queued, activeNew));

        JobDtos.ListResponse response = service.list(
                new JobQuery("all", Set.of(), Set.of(), Set.of(), null, "", null, null, 10,
                        null, "state", "asc", false, null, null), admin());

        assertEquals(List.of("job-active-new", "job-active-old", "job-queued", "job-succeeded-new",
                        "job-failed-old"),
                response.jobs().stream().map(JobDtos.Job::id).toList(),
                "active first, then queued, then terminal states as one timeline");
    }

    @Test
    void everySortKeyIsComputedWithoutFallingBackToTheCreatedInstant() {
        Job job = job("job-1", TOPIC, Job.JobState.QUEUED, Instant.parse("2026-12-01T00:00:00Z"));
        when(job.getProcessingStarted()).thenReturn(calendar(1_000L));
        when(job.getFinishedDate()).thenReturn(calendar(2_000L));
        when(jobManager.findJobs(any(), any(), anyLong(), any())).thenReturn(List.of(job));

        for (String sort : List.of("topic", "state", "started", "finished", "created", "queue")) {
            JobDtos.ListResponse response = service.list(
                    new JobQuery("all", Set.of(), Set.of(), Set.of(), null, "", null, null, 10,
                            null, sort, "desc", false, null, null), admin());
            assertEquals(1, response.jobs().size(), sort);
        }
    }

    // --- caching --------------------------------------------------------------------------------

    @Test
    void aCachedAnswerIsServedWithoutQueryingTheJobManagerAgain() {
        when(settings.queryCacheSeconds()).thenReturn(60);
        Job cached = job("job-1", TOPIC, Job.JobState.ERROR, null);
        when(jobManager.findJobs(any(), any(), anyLong(), any())).thenReturn(List.of(cached));
        JobDtos.ListResponse reference = service.list(query("all"), admin());
        // A second call for the same key must return the same object, not a second query.
        JobDtos.ListResponse second = service.list(query("all"), admin());

        assertEquals(reference.jobs().size(), second.jobs().size());
        assertEquals(1, (int) org.mockito.Mockito.mockingDetails(jobManager).getInvocations().stream()
                .filter(invocation -> "findJobs".equals(invocation.getMethod().getName()))
                .count() / 2, "one two-type query, not four");
    }

    @Test
    void twoOperatorsScopedToDifferentTopicPrefixesDoNotShareACacheEntry() {
        when(settings.queryCacheSeconds()).thenReturn(60);
        Job cached = job("job-1", TOPIC, Job.JobState.ERROR, null);
        when(jobManager.findJobs(any(), any(), anyLong(), any())).thenReturn(List.of(cached));

        long before = countFindJobs();
        service.list(query("all"), operator(List.of("com/acme")));
        long afterAlice = countFindJobs();
        service.list(query("all"), operator(List.of("com/other")));
        long afterBob = countFindJobs();

        assertTrue(afterAlice > before);
        assertTrue(afterBob > afterAlice,
                "a different topic scope must not be served from another operator's entry");
    }

    @Test
    void aPageAndAnExportDoNotShareACacheEntry() {
        when(settings.queryCacheSeconds()).thenReturn(60);
        when(settings.maxLimit()).thenReturn(2);
        when(settings.maxExportRows()).thenReturn(5);
        when(settings.maxQueryLimit()).thenReturn(50);
        when(jobManager.findJobs(any(), any(), anyLong(), any())).thenReturn(List.of());

        long before = countFindJobs();
        service.list(query("all"), admin(), false);
        long afterPage = countFindJobs();
        service.list(query("all"), admin(), true);
        long afterExport = countFindJobs();

        assertTrue(afterPage > before);
        assertTrue(afterExport > afterPage,
                "the export intent changes the scan ceiling and must not reuse the page entry");
    }

    @Test
    void theCacheIsClearedRatherThanGrowingWithoutBound() {
        when(settings.queryCacheSeconds()).thenReturn(60);
        for (int index = 0; index < 70; index++) {
            service.list(new JobQuery("all", Set.of(), Set.of(), Set.of(), null,
                    "search-" + index, null, null, 1, null, "created", "desc", false, null, null), admin());
        }
        long before = countFindJobs();
        service.list(query("all"), admin());
        long first = countFindJobs();
        service.list(query("all"), admin());
        long second = countFindJobs();

        assertTrue(first > before, "the first request after a reset must query again");
        assertEquals(first, second, "and its answer is then cached");
    }

    // --- the export ceiling ----------------------------------------------------------------------

    /**
     * {@code GET …/api/list.csv} is documented as "capped by maxExportRows" ({@code docs/reference/api.md})
     * and the configuration describes {@code maxExportRows} as the "upper bound for CSV/JSON
     * exports". {@code maxLimit} is a *page* ceiling. Before this test the servlet clamped its own
     * request to {@code maxLimit} and the service clamped again, so with the shipped
     * 500 / 5000 pair a CSV download could never hold more than 500 rows and the larger bound was
     * dead configuration.
     */
    @Test
    void anExportIsBoundedByTheExportCeilingWhileAPageIsBoundedByThePageCeiling() {
        when(settings.maxLimit()).thenReturn(2);
        when(settings.maxExportRows()).thenReturn(5);
        when(settings.maxQueryLimit()).thenReturn(50);
        List<Job> jobs = new ArrayList<>();
        for (int index = 0; index < 5; index++) {
            jobs.add(job("job-" + index, TOPIC, Job.JobState.SUCCEEDED, null));
        }
        when(jobManager.findJobs(any(), any(), anyLong(), any())).thenReturn(jobs);

        JobDtos.ListResponse page = service.list(query("all"), admin());

        assertEquals(2, page.jobs().size(), "a page is bounded by maxLimit");
        assertEquals(5, page.pagination().available(),
                "and still reports how many rows the view has, so the header can disclose the cut");

        JobDtos.ListResponse export = service.list(query("all"), admin(), true);

        assertEquals(5, export.jobs().size(),
                "an export is bounded by maxExportRows, so list.csv must not shrink to one page");
    }

    @Test
    void anExportCanReadBeyondThePageQueryCap() {
        when(settings.maxLimit()).thenReturn(100);
        when(settings.maxQueryLimit()).thenReturn(100);
        when(settings.maxExportRows()).thenReturn(500);
        Job exportJob = job("job-1", TOPIC, Job.JobState.ERROR, null);
        when(jobManager.findJobs(any(), any(), anyLong(), any()))
                .thenReturn(List.of(exportJob));

        service.list(new JobQuery("all", Set.of(), Set.of(), Set.of(), null, "", null, null,
                500, null, "created", "desc", false, null, null), admin(), true);

        verify(jobManager).findJobs(eq(JobManager.QueryType.ALL), any(), eq(501L), any());
    }

    // --- fixtures -------------------------------------------------------------------------------

    @Test
    void aTimedOutScanCancelsQueuedWorkAndReleasesItsPermits() throws Exception {
        inject("scanTimeoutMs", 300L);
        List<String> topics = new ArrayList<>();
        for (int index = 0; index < 12; index++) {
            topics.add("com/acme/topic" + index);
        }
        List<String> scanned = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch started = new CountDownLatch(8);
        CountDownLatch finished = new CountDownLatch(8);
        CountDownLatch release = new CountDownLatch(1);
        when(jobManager.findJobs(any(), anyString(), anyLong(), any())).thenAnswer(invocation -> {
            scanned.add(invocation.getArgument(1));
            started.countDown();
            try {
                release.await(3, TimeUnit.SECONDS);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
            finished.countDown();
            return List.of();
        });
        Method scanMethod = JobQueryServiceImpl.class.getDeclaredMethod("scan",
                JobQuery.class, String.class, List.class, List.class, int.class,
                JobDtos.Capabilities.class);
        scanMethod.setAccessible(true);
        JobQuery query = query("all");
        Object scan = scanMethod.invoke(service, query, "all",
                List.of(JobManager.QueryType.ALL), topics, 11, admin());

        assertEquals(Boolean.TRUE, access(scan, "truncated"));
        assertEquals(Boolean.TRUE, access(scan, "failed"));
        @SuppressWarnings("unchecked")
        Set<String> warnings = (Set<String>) access(scan, "warnings");
        assertTrue(warnings.stream().anyMatch(warning -> warning.contains("timed out")), warnings.toString());
        assertTrue(started.await(1, TimeUnit.SECONDS));
        release.countDown();
        assertTrue(finished.await(2, TimeUnit.SECONDS));
        assertEquals(8, scanned.size(), "queued scans must not start after the timeout cancellation");

        org.mockito.Mockito.doReturn(List.of()).when(jobManager)
                .findJobs(any(), anyString(), anyLong(), any());
        inject("scanTimeoutMs", 2_000L);
        Object second = scanMethod.invoke(service, query, "all",
                List.of(JobManager.QueryType.ALL), topics, 11, admin());
        assertEquals(Boolean.FALSE, access(second, "failed"), "timed-out scans release their permits");
        assertEquals(8, scanned.size(), "second scan must use the new stub");
    }

    @Test
    void searchRedactsCredentialsInFormattedNonStringProperties() {
        Job job = job("job-1", TOPIC, Job.JobState.ERROR, null);
        when(job.getPropertyNames()).thenReturn(Set.of("note"));
        when(job.getProperty("note")).thenReturn(new StringBuilder("password=secret"));
        when(jobManager.findJobs(any(), any(), anyLong(), any())).thenReturn(List.of(job));

        JobQuery secret = new JobQuery("all", Set.of(), Set.of(), Set.of(), null, "secret",
                null, null, 10, null, "created", "desc", false, null, null);
        assertTrue(service.list(secret, admin()).jobs().isEmpty());

        JobQuery redacted = new JobQuery("all", Set.of(), Set.of(), Set.of(), null, "redacted",
                null, null, 10, null, "created", "desc", false, null, null);
        assertEquals(1, service.list(redacted, admin()).jobs().size());
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void aScanExecutorThatRejectsSubmissionFailsUnavailable() throws Exception {
        java.util.concurrent.ExecutorService rejecting =
                mock(java.util.concurrent.ExecutorService.class);
        when(rejecting.submit(any(java.util.concurrent.Callable.class)))
                .thenThrow(new java.util.concurrent.RejectedExecutionException("shutting down"));
        inject("scanExecutor", rejecting);

        ApiException error = assertThrows(ApiException.class,
                () -> service.list(query("all"), admin()));

        assertEquals(503, error.status());
        assertEquals("UNAVAILABLE", error.code());
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void aScanWorkerFailureIsReportedAsAPartialScan() throws Exception {
        java.util.concurrent.ExecutorService executor =
                mock(java.util.concurrent.ExecutorService.class);
        java.util.concurrent.Future future = mock(java.util.concurrent.Future.class);
        when(future.get(anyLong(), eq(TimeUnit.NANOSECONDS)))
                .thenThrow(new java.util.concurrent.ExecutionException(
                        new IllegalStateException("worker failed")));
        when(executor.submit(any(java.util.concurrent.Callable.class))).thenReturn(future);
        inject("scanExecutor", executor);

        JobDtos.ListResponse response = service.list(query("all"), admin());

        assertTrue(response.partial());
        assertTrue(response.warnings().stream().anyMatch(warning ->
                warning.contains("A topic/state scan failed")), response.warnings().toString());
        verify(future, org.mockito.Mockito.atLeastOnce()).cancel(true);
    }

    @Test
    void aDeactivatedServiceRefusesQueriesWithUnavailable() throws Exception {
        Method deactivate = JobQueryServiceImpl.class.getDeclaredMethod("deactivate");
        deactivate.setAccessible(true);
        deactivate.invoke(service);

        ApiException error = assertThrows(ApiException.class,
                () -> service.list(query("all"), admin()));

        assertEquals(503, error.status());
        assertEquals("UNAVAILABLE", error.code());
    }

    @Test
    void deactivationDuringAScanMarksTheResultFailed() throws Exception {
        inject("scanTimeoutMs", 5_000L);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(jobManager.findJobs(any(), anyString(), anyLong(), any())).thenAnswer(invocation -> {
            started.countDown();
            try {
                release.await(2, TimeUnit.SECONDS);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
            return List.of();
        });
        Method scanMethod = JobQueryServiceImpl.class.getDeclaredMethod("scan",
                JobQuery.class, String.class, List.class, List.class, int.class,
                JobDtos.Capabilities.class);
        scanMethod.setAccessible(true);
        Method deactivate = JobQueryServiceImpl.class.getDeclaredMethod("deactivate");
        deactivate.setAccessible(true);
        java.util.concurrent.ExecutorService caller =
                java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            java.util.concurrent.Future<Object> pending = caller.submit(() -> scanMethod.invoke(
                    service, query("all"), "all", List.of(JobManager.QueryType.ALL),
                    List.of(TOPIC), 11, admin()));
            assertTrue(started.await(1, TimeUnit.SECONDS));
            deactivate.invoke(service);
            release.countDown();
            Object scan = pending.get(2, TimeUnit.SECONDS);

            assertEquals(Boolean.TRUE, access(scan, "failed"));
            @SuppressWarnings("unchecked")
            Set<String> warnings = (Set<String>) access(scan, "warnings");
            assertTrue(warnings.stream().anyMatch(warning -> warning.contains("shut down")),
                    warnings.toString());
        } finally {
            release.countDown();
            caller.shutdownNow();
        }
    }

    private static Object access(Object target, String method) throws Exception {
        Method accessor = target.getClass().getDeclaredMethod(method);
        accessor.setAccessible(true);
        return accessor.invoke(target);
    }

    private long countFindJobs() {
        return org.mockito.Mockito.mockingDetails(jobManager).getInvocations().stream()
                .filter(invocation -> "findJobs".equals(invocation.getMethod().getName()))
                .count();
    }

    private static JobDtos.Capabilities admin() {
        return new JobDtos.Capabilities("admin", true, true, true, true, true, true, false, true, null);
    }

    private static JobDtos.Capabilities operator(List<String> prefixes) {
        return new JobDtos.Capabilities("operator", true, true, true, false, true, false,
                false, true, prefixes);
    }

    private static JobDtos.Capabilities scoped() {
        return operator(List.of("com/payments/"));
    }

    private static JobQuery query(String scope) {
        return new JobQuery(scope, Set.of(), Set.of(), Set.of(), null, "", null, null, 10,
                null, "created", "desc", false, null, null);
    }

    private static JobQuery queryWithStates(String scope, Set<String> states) {
        return new JobQuery(scope, Set.of(), states, Set.of(), null, "", null, null, 10,
                null, "created", "desc", false, null, null);
    }

    private static JobDtos.QueueState queueState(boolean suspended) {
        return new JobDtos.QueueState("queue", suspended, List.of(TOPIC), 2, 0, false, null, null,
                1, 3, 1000L, "Not processing now: the queue is suspended.");
    }

    private static Job job(String id, String topic, Job.JobState state, Instant created) {
        Job job = mock(Job.class);
        when(job.getId()).thenReturn(id);
        when(job.getTopic()).thenReturn(topic);
        when(job.getQueueName()).thenReturn("queue");
        when(job.getJobState()).thenReturn(state);
        when(job.getCreated()).thenReturn(created == null ? null : calendar(created.toEpochMilli()));
        when(job.getResultMessage()).thenReturn("boom");
        when(job.getRetryCount()).thenReturn(0);
        when(job.getNumberOfRetries()).thenReturn(3);
        when(job.getPropertyNames()).thenReturn(Set.of());
        return job;
    }

    private static Calendar calendar(long epochMillis) {
        Calendar calendar = new GregorianCalendar(TimeZone.getTimeZone("UTC"));
        calendar.setTimeInMillis(epochMillis);
        return calendar;
    }

    private void inject(String field, Object value) throws Exception {
        Field declared = JobQueryServiceImpl.class.getDeclaredField(field);
        declared.setAccessible(true);
        declared.set(service, value);
    }

    // --- second pass: the remaining branches of the same class --------------------------------

    @Test
    void aLiveStatisticsBlockIsReportedFieldByField() {
        org.apache.sling.event.jobs.Statistics live = mock(org.apache.sling.event.jobs.Statistics.class);
        when(live.getStartTime()).thenReturn(1L);
        when(live.getNumberOfActiveJobs()).thenReturn(2L);
        when(live.getNumberOfQueuedJobs()).thenReturn(3L);
        when(live.getNumberOfFinishedJobs()).thenReturn(4L);
        when(live.getNumberOfFailedJobs()).thenReturn(5L);
        when(live.getNumberOfCancelledJobs()).thenReturn(6L);
        when(live.getNumberOfProcessedJobs()).thenReturn(7L);
        when(live.getNumberOfJobs()).thenReturn(8L);
        when(live.getAverageWaitingTime()).thenReturn(9L);
        when(live.getAverageProcessingTime()).thenReturn(10L);
        when(live.getLastActivatedJobTime()).thenReturn(11L);
        when(live.getLastFinishedJobTime()).thenReturn(12L);
        when(jobManager.getStatistics()).thenReturn(live);

        JobDtos.Stats stats = service.statistics(null, Set.of(), admin());

        assertEquals(8L, stats.overall().get("jobs"));
        assertEquals(5L, stats.overall().get("failed"));
        assertEquals(1L, stats.overall().get("startTime"));
        assertEquals(Boolean.TRUE, stats.health().get("available"));
    }

    @Test
    void aJobWithoutATopicIsNeverListedButAnOotbTopicIsGroupedSeparately() {
        Job noTopic = job("job-1", null, Job.JobState.ERROR, null);
        Job ootb = job("job-2", "org/apache/sling/housekeeping", Job.JobState.SUCCEEDED, null);
        when(catalog.isCustom("org/apache/sling/housekeeping")).thenReturn(false);
        when(jobManager.findJobs(any(), any(), anyLong(), any())).thenReturn(List.of(noTopic, ootb));

        JobDtos.ListResponse response = service.list(query("ootb"), admin());

        assertEquals(1, response.jobs().size(), "a job with no topic cannot be attributed to a scope");
        assertEquals("job-2", response.jobs().get(0).id());
        assertTrue(response.topicGroups().get("ootb").containsKey("org/apache/sling/housekeeping"));
        assertTrue(response.topicGroups().get("all_system").containsKey("org/apache/sling/housekeeping"));
    }

    @Test
    void theListResponseCarriesOnlyTheTopicStatisticsThatAreInScope() {
        org.apache.sling.event.jobs.TopicStatistics inside = mock(org.apache.sling.event.jobs.TopicStatistics.class);
        when(inside.getTopic()).thenReturn(TOPIC);
        when(inside.getNumberOfFinishedJobs()).thenReturn(2L);
        org.apache.sling.event.jobs.TopicStatistics excluded = mock(org.apache.sling.event.jobs.TopicStatistics.class);
        when(excluded.getTopic()).thenReturn(TOPIC);
        when(excluded.getNumberOfFailedJobs()).thenReturn(9L);
        when(jobManager.getTopicStatistics())
                .thenReturn(java.util.Arrays.asList(null, inside, excluded));

        JobDtos.ListResponse response = service.list(query("all"), admin());

        assertEquals(2, response.topicStatistics().size(), "a null row is skipped, the rest are kept");
        assertEquals(TOPIC, response.topicStatistics().get(0).get("topic"));
        assertEquals(2L, response.topicStatistics().get(0).get("finished"));
        assertEquals("Label " + TOPIC, response.topicStatistics().get(0).get("label"));
    }

    @Test
    void aCursorWhoseRowHasBeenDeletedSeeksToTheSamePositionInsteadOfTheTop() {
        List<Job> jobs = List.of(
                job("job-1", TOPIC, Job.JobState.ERROR, Instant.parse("2026-12-01T00:00:00Z")),
                job("job-3", TOPIC, Job.JobState.ERROR, Instant.parse("2026-12-03T00:00:00Z")));
        when(jobManager.findJobs(any(), any(), anyLong(), any())).thenReturn(jobs);
        JobQuery query = new JobQuery("all", Set.of(), Set.of(), Set.of(), null, "", null,
                null, 5, null, "created", "desc", false, null, null);
        // In descending order the 12-02 cursor sits between job-3 (newer) and job-1 (older).
        String deletedRowCursor = CursorCodec.encode(query,
                Long.toString(Instant.parse("2026-12-02T00:00:00Z").toEpochMilli()), "job-gone");

        JobDtos.ListResponse response = service.list(
                new JobQuery("all", Set.of(), Set.of(), Set.of(), null, "", null, null, 5,
                        deletedRowCursor, "created", "desc", false, null, null), admin());

        assertFalse(response.jobs().stream().anyMatch(row -> "job-3".equals(row.id())),
                "the page resumes after the last key that sorts before the deleted row");
        assertEquals(List.of("job-1"),
                response.jobs().stream().map(JobDtos.Job::id).toList());
    }

    @Test
    void theSeekTieBreakMatchesTheComparatorWhenTheCursorRowIsGone() {
        // Two rows share the same created instant; the cursor row (between them by id) was deleted.
        List<Job> jobs = List.of(
                job("job-b", TOPIC, Job.JobState.ERROR, Instant.parse("2026-12-02T00:00:00Z")),
                job("job-a", TOPIC, Job.JobState.ERROR, Instant.parse("2026-12-02T00:00:00Z")));
        when(jobManager.findJobs(any(), any(), anyLong(), any())).thenReturn(jobs);
        JobQuery query = new JobQuery("all", Set.of(), Set.of(), Set.of(), null, "", null,
                null, 5, null, "created", "desc", false, null, null);
        String cursor = CursorCodec.encode(query,
                Long.toString(Instant.parse("2026-12-02T00:00:00Z").toEpochMilli()), "job-b");

        JobDtos.ListResponse response = service.list(
                new JobQuery("all", Set.of(), Set.of(), Set.of(), null, "", null, null, 5,
                        cursor, "created", "desc", false, null, null), admin());

        assertEquals(List.of("job-a"),
                response.jobs().stream().map(JobDtos.Job::id).toList(),
                "desc tie-break puts job-b before job-a, so the page after job-b starts at job-a");
    }

    @Test
    void aCursorPastTheWholeWindowYieldsAnEmptyPageRatherThanAnError() {
        List<Job> jobs = List.of(
                job("job-1", TOPIC, Job.JobState.ERROR, Instant.parse("2026-12-01T00:00:00Z")));
        when(jobManager.findJobs(any(), any(), anyLong(), any())).thenReturn(jobs);
        JobQuery query = new JobQuery("all", Set.of(), Set.of(), Set.of(), null, "", null,
                null, 5, null, "created", "desc", false, null, null);
        String lateCursor = CursorCodec.encode(query,
                // In descending order a key older than every row is past the end of the window.
                Long.toString(Instant.parse("2020-01-01T00:00:00Z").toEpochMilli()), "job-9");

        JobDtos.ListResponse response = service.list(
                new JobQuery("all", Set.of(), Set.of(), Set.of(), null, "", null, null, 5,
                        lateCursor, "created", "desc", false, null, null), admin());

        assertEquals(0, response.jobs().size());
        assertFalse(response.pagination().hasMore());
        assertNull(response.pagination().nextCursorToken());
    }

    @Test
    void groupingPagesOneIssueAtATimeAndMintsAnIssueCursor() {
        Job first = job("job-1", TOPIC, Job.JobState.ERROR, null);
        Job second = job("job-2", TOPIC, Job.JobState.ERROR, null);
        when(second.getResultMessage()).thenReturn("a second, different failure");
        Job third = job("job-3", TOPIC, Job.JobState.ERROR, null);
        when(third.getResultMessage()).thenReturn("a third, different failure");
        when(jobManager.findJobs(any(), any(), anyLong(), any()))
                .thenReturn(List.of(first, second, third));

        JobDtos.ListResponse response = service.list(
                new JobQuery("all", Set.of(), Set.of(), Set.of(), null, "", null, null, 1,
                        null, "created", "desc", false, "fingerprint", null), admin());

        assertEquals(3, response.issues().size());
        assertEquals(1, response.pagination().returned());
        assertTrue(response.pagination().hasMore());
        assertNotNull(response.pagination().nextCursorToken());
        assertFalse(response.pagination().truncated(),
                "a next issue page is not a truncated scan");
    }

    @Test
    void twoJobsInOneQueueShareASingleQueueLookup() {
        Job first = job("job-1", TOPIC, Job.JobState.ERROR, null);
        Job second = job("job-2", TOPIC, Job.JobState.ERROR, null);
        when(jobManager.findJobs(any(), any(), anyLong(), any())).thenReturn(List.of(first, second));
        JobDtos.QueueState state = queueState(false);
        when(queues.inspect(any())).thenReturn(state);

        JobDtos.ListResponse response = service.list(query("all"), admin());

        assertEquals(2, response.jobs().size());
        assertNotNull(response.jobs().get(0).queueState());
        verify(queues, times(1)).inspect(any());
    }

    @Test
    void thePureSortHelpersAnswerTheEdgesTheyAreAsked() {
        assertEquals(0, JobQueryServiceImpl.stateRankStatic("ACTIVE"));
        assertEquals(1, JobQueryServiceImpl.stateRankStatic("QUEUED"));
        assertEquals(2, JobQueryServiceImpl.stateRankStatic("FAILED"));
        assertEquals(2, JobQueryServiceImpl.stateRankStatic("STOPPED"),
                "terminal states share one bucket");
        assertEquals(2, JobQueryServiceImpl.stateRankStatic("SUCCEEDED"),
                "terminal states share one bucket");

        Job neverStarted = job("job-1", TOPIC, Job.JobState.QUEUED, null);
        assertEquals(-1L, JobQueryServiceImpl.durationStatic(neverStarted),
                "a job that never started has no duration, not a zero");

        assertEquals(1, JobQueryServiceImpl.compareKeys(null, "a", "topic", false),
                "nulls sort last in the base (descending) order");
        assertEquals(-1, JobQueryServiceImpl.compareKeys("a", null, "topic", false));
        assertEquals(0, JobQueryServiceImpl.compareKeys(null, null, "topic", false));
        assertTrue(JobQueryServiceImpl.compareKeys("a", "b", "topic", false) > 0,
                "descending returns b before a");
        assertTrue(JobQueryServiceImpl.compareKeys("a", "b", "topic", true) < 0,
                "ascending returns a before b");
        assertFalse(JobQueryServiceImpl.compareKeys("1", "2", "created", false) < 0,
                "a numeric sort compares numbers, not strings: desc puts 2 first");
    }

    @Test
    void aScopedViewerNeverSeesInstanceWideOverallStatistics() {
        org.apache.sling.event.jobs.Statistics instance =
                mock(org.apache.sling.event.jobs.Statistics.class);
        when(instance.getNumberOfActiveJobs()).thenReturn(99L);
        when(instance.getNumberOfQueuedJobs()).thenReturn(98L);
        when(instance.getNumberOfJobs()).thenReturn(100L);
        when(instance.getNumberOfFinishedJobs()).thenReturn(97L);
        when(instance.getStartTime()).thenReturn(1L);
        when(jobManager.getStatistics()).thenReturn(instance);
        org.apache.sling.event.jobs.TopicStatistics payments = mock(
                org.apache.sling.event.jobs.TopicStatistics.class);
        when(payments.getTopic()).thenReturn("com/payments/import");
        when(payments.getNumberOfFinishedJobs()).thenReturn(2L);
        when(payments.getNumberOfFailedJobs()).thenReturn(0L);
        when(payments.getNumberOfProcessedJobs()).thenReturn(2L);
        when(payments.getAverageWaitingTime()).thenReturn(10L);
        when(payments.getAverageProcessingTime()).thenReturn(20L);
        org.apache.sling.event.jobs.TopicStatistics hr = mock(
                org.apache.sling.event.jobs.TopicStatistics.class);
        when(hr.getTopic()).thenReturn("com/hr/import");
        when(hr.getNumberOfFinishedJobs()).thenReturn(50L);
        when(hr.getNumberOfFailedJobs()).thenReturn(4L);
        when(hr.getNumberOfProcessedJobs()).thenReturn(50L);
        when(jobManager.getTopicStatistics()).thenReturn(List.of(payments, hr));
        JobDtos.Capabilities scoped = new JobDtos.Capabilities("viewer", true, false, false,
                false, false, false, false, false, List.of("com/payments/"));

        JobDtos.Stats stats = service.statistics("all", Set.of(), scoped);

        Map<String, Object> overall = stats.overall();
        assertEquals("filtered", overall.get("scope"));
        assertEquals(2L, overall.get("finished"), "only the visible topic row is counted");
        assertEquals(0L, overall.get("failed"));
        assertEquals(2L, overall.get("processed"));
        assertEquals(10L, overall.get("averageWaitingTime"));
        assertFalse(overall.containsKey("active"), "instance-wide active count is not exposed");
        assertFalse(overall.containsKey("queued"));
        assertFalse(overall.containsKey("jobs"));
        assertFalse(overall.containsKey("startTime"));
        assertTrue(String.valueOf(overall.get("note")).contains("scoped"), overall.toString());
        assertEquals(1, stats.topics().size());
        assertEquals("com/payments/import", stats.topics().get(0).get("topic"));
    }

    @Test
    void aScopedViewerIsNeverOfferedOutOfScopeTopicsInEmptyResponses() {
        when(catalog.topics()).thenReturn(List.of(
                new JobDtos.Topic("com/payments/import", "Payments"),
                new JobDtos.Topic("com/hr/import", "HR")));
        when(catalog.resolveTopics(any(), any())).thenReturn(List.of());
        JobDtos.Capabilities scoped = scoped();

        JobDtos.ListResponse custom = service.list(query("custom"), scoped);

        assertEquals(List.of("com/payments/import"),
                custom.topics().stream().map(JobDtos.Topic::topic).toList(),
                "an empty custom response must not offer another team's topics");
    }

    @Test
    void aScopedViewerTopicGroupsOnlyListVisibleTopics() {
        Map<String, String> customMap = new java.util.LinkedHashMap<>();
        customMap.put("com/payments/import", "Payments");
        customMap.put("com/hr/import", "HR");
        when(catalog.customTopicMap()).thenReturn(customMap);
        Job job = job("payments-1", "com/payments/import", Job.JobState.ERROR, null);
        when(jobManager.findJobs(any(), any(), anyLong(), any())).thenReturn(List.of(job));

        JobDtos.ListResponse response = service.list(query("all"), scoped());

        Map<String, String> custom = response.topicGroups().get("custom");
        assertTrue(custom.containsKey("com/payments/import"));
        assertFalse(custom.containsKey("com/hr/import"),
                "the catalog's custom topics must be filtered by the caller's prefix scope");
        assertFalse(response.topicGroups().get("all_system").containsKey("com/hr/import"));
    }

    @Test
    void aScopedViewerNeverSeesAnotherTopicsJobsInListStatsOrDetail() {
        Job payments = job("payments-1", "com/payments/import", Job.JobState.ERROR,
                Instant.parse("2026-12-02T00:00:00Z"));
        Job hr = job("hr-1", "com/hr/import", Job.JobState.ERROR,
                Instant.parse("2026-12-01T00:00:00Z"));
        when(jobManager.findJobs(any(), any(), anyLong(), any())).thenReturn(List.of(payments, hr));
        when(catalog.isCustom(anyString())).thenReturn(true);
        org.apache.sling.event.jobs.TopicStatistics paymentsStats = mock(
                org.apache.sling.event.jobs.TopicStatistics.class);
        when(paymentsStats.getTopic()).thenReturn("com/payments/import");
        org.apache.sling.event.jobs.TopicStatistics hrStats = mock(
                org.apache.sling.event.jobs.TopicStatistics.class);
        when(hrStats.getTopic()).thenReturn("com/hr/import");
        when(jobManager.getTopicStatistics()).thenReturn(List.of(paymentsStats, hrStats));
        JobDtos.Capabilities scoped = new JobDtos.Capabilities("viewer", true, false, false, false,
                false, false, true, false, List.of("com/payments/"));

        when(jobManager.getJobById("payments-1")).thenReturn(payments);
        JobDtos.ListResponse response = service.list(query("all"), scoped);

        assertEquals(List.of("payments-1"),
                response.jobs().stream().map(JobDtos.Job::id).toList());
        assertEquals(1, response.pagination().available(), "counts must not include other topics");
        assertEquals(1, response.topicStatistics().size());
        assertEquals("com/payments/import", response.topicStatistics().get(0).get("topic"));
        assertTrue(response.topics().stream().allMatch(topic -> topic.topic().startsWith("com/payments/")));

        JobDtos.Stats stats = service.statistics("all", Set.of(), scoped);
        assertEquals(1, stats.topics().size());
        assertEquals("com/payments/import", stats.topics().get(0).get("topic"));

        assertEquals("payments-1", service.detail("payments-1", scoped).id(),
                "a permitted topic is still readable");
        when(jobManager.getJobById("hr-1")).thenReturn(hr);
        assertEquals(404, assertThrows(ApiException.class,
                () -> service.detail("hr-1", scoped)).status(),
                "a scoped read must not open a job outside its prefixes");
    }

    @Test
    void searchNeverMatchesASecretPrefixFromTheRawMessageOrProperty() {
        Job job = job("job-1", TOPIC, Job.JobState.ERROR, null);
        when(job.getResultMessage()).thenReturn("failed with password supersecret");
        when(job.getPropertyNames()).thenReturn(Set.of("apiToken"));
        when(job.getProperty("apiToken")).thenReturn("tok-abc-123");
        when(jobManager.findJobs(any(), any(), anyLong(), any())).thenReturn(List.of(job));

        assertEquals(0, service.list(new JobQuery("all", Set.of(), Set.of(), Set.of(), null,
                "supersecret", null, null, 10, null, "created", "desc", false, null, null), admin())
                .jobs().size(), "the raw message secret must not be searchable");
        assertEquals(0, service.list(new JobQuery("all", Set.of(), Set.of(), Set.of(), null,
                "tok-abc-123", null, null, 10, null, "created", "desc", false, null, null), admin())
                .jobs().size(), "a redacted property value must not be searchable");
        assertEquals(1, service.list(new JobQuery("all", Set.of(), Set.of(), Set.of(), null,
                "password", null, null, 10, null, "created", "desc", false, null, null), admin())
                .jobs().size(), "the redacted placeholder/name remains searchable");
    }

    @Test
    void searchRedactsNestedPropertiesMatchedByAConfiguredPattern() {
        when(settings.redactPropertyPatterns())
                .thenReturn(List.of(java.util.regex.Pattern.compile("secret.*")));
        Job job = job("job-1", TOPIC, Job.JobState.ERROR, null);
        when(job.getPropertyNames()).thenReturn(Set.of("nested"));
        when(job.getProperty("nested")).thenReturn(Map.of(
                "secretToken", "nested-secret-value", "keep", "visible-value"));
        when(jobManager.findJobs(any(), any(), anyLong(), any())).thenReturn(List.of(job));

        assertEquals(0, service.list(new JobQuery("all", Set.of(), Set.of(), Set.of(), null,
                "nested-secret-value", null, null, 10, null, "created", "desc", false, null, null),
                admin()).jobs().size(), "a nested custom-redacted value must not be searchable");
        assertEquals(1, service.list(new JobQuery("all", Set.of(), Set.of(), Set.of(), null,
                "visible-value", null, null, 10, null, "created", "desc", false, null, null),
                admin()).jobs().size(), "non-sensitive nested values remain searchable");
    }

    @Test
    void groupedFingerprintPaginationAdvancesWithTheCursor() {
        Job first = job("job-1", TOPIC, Job.JobState.ERROR, null);
        Job second = job("job-2", TOPIC, Job.JobState.ERROR, null);
        when(second.getResultMessage()).thenReturn("a second, different failure");
        Job third = job("job-3", TOPIC, Job.JobState.ERROR, null);
        when(third.getResultMessage()).thenReturn("a third, different failure");
        when(jobManager.findJobs(any(), any(), anyLong(), any()))
                .thenReturn(List.of(first, second, third));

        JobQuery page1Query = new JobQuery("all", Set.of(), Set.of(), Set.of(), null, "",
                null, null, 1, null, "created", "desc", false, "fingerprint", null);
        JobDtos.ListResponse page1 = service.list(page1Query, admin());
        assertEquals(3, page1.issues().size());
        assertNotNull(page1.pagination().nextCursorToken());
        assertTrue(page1.pagination().hasMore());
        assertFalse(page1.pagination().truncated(),
                "a next page is pagination, not a truncated scan");

        JobDtos.ListResponse page2 = service.list(
                new JobQuery("all", Set.of(), Set.of(), Set.of(), null, "", null, null, 1,
                        page1.pagination().nextCursorToken(), "created", "desc", false,
                        "fingerprint", null), admin());

        assertFalse(page2.pagination().cursorExpired());
        assertEquals(1, page2.pagination().returned());
        assertNotNull(page2.pagination().nextCursorToken());
        assertTrue(page2.pagination().hasMore());
        assertFalse(page2.pagination().truncated(),
                "grouped page 2 also has a next page without being truncated");
        String firstSample = page1.jobs().get(0).id();
        String secondSample = page2.jobs().get(0).id();
        assertNotEquals(firstSample, secondSample,
                "the second page must show the next issue sample, not repeat the first");

        JobDtos.ListResponse page3 = service.list(
                new JobQuery("all", Set.of(), Set.of(), Set.of(), null, "", null, null, 1,
                        page2.pagination().nextCursorToken(), "created", "desc", false,
                        "fingerprint", null), admin());
        assertFalse(page3.pagination().hasMore());
        assertNull(page3.pagination().nextCursorToken());
        assertNotEquals(secondSample, page3.jobs().get(0).id());
    }

    @Test
    void groupedKeysetCursorDoesNotShiftWhenANewHighCountIssueAppears() {
        Job issueA1 = job("a-1", TOPIC, Job.JobState.ERROR, Instant.parse("2026-12-01T00:00:00Z"));
        Job issueB1 = job("b-1", TOPIC, Job.JobState.ERROR, Instant.parse("2026-12-01T00:00:00Z"));
        Job issueB2 = job("b-2", TOPIC, Job.JobState.ERROR, Instant.parse("2026-12-01T00:00:00Z"));
        Job issueC1 = job("c-1", TOPIC, Job.JobState.ERROR, Instant.parse("2026-12-01T00:00:00Z"));
        when(issueA1.getResultMessage()).thenReturn("issue A");
        when(issueB1.getResultMessage()).thenReturn("issue B");
        when(issueB2.getResultMessage()).thenReturn("issue B");
        when(issueC1.getResultMessage()).thenReturn("issue C");
        when(jobManager.findJobs(any(), any(), anyLong(), any()))
                .thenReturn(List.of(issueA1, issueB1, issueB2, issueC1));

        JobQuery firstPage = new JobQuery("all", Set.of(), Set.of(), Set.of(), null, "",
                null, null, 1, null, "created", "desc", false, "fingerprint", null);
        JobDtos.ListResponse page1 = service.list(firstPage, admin());
        String token = page1.pagination().nextCursorToken();
        assertNotNull(token);
        String secondFingerprint = page1.issues().get(1).fingerprint();

        // A new high-count issue arrives between page requests; offset pagination would repeat A.
        Job issueNew1 = job("n-1", TOPIC, Job.JobState.ERROR, Instant.parse("2026-12-02T00:00:00Z"));
        Job issueNew2 = job("n-2", TOPIC, Job.JobState.ERROR, Instant.parse("2026-12-02T00:00:00Z"));
        when(issueNew1.getResultMessage()).thenReturn("new issue");
        when(issueNew2.getResultMessage()).thenReturn("new issue");
        when(jobManager.findJobs(any(), any(), anyLong(), any()))
                .thenReturn(List.of(issueA1, issueB1, issueB2, issueC1, issueNew1, issueNew2));

        JobDtos.ListResponse page2 = service.list(
                new JobQuery("all", Set.of(), Set.of(), Set.of(), null, "", null, null, 1,
                        token, "created", "desc", false, "fingerprint", null), admin());
        assertFalse(page2.pagination().cursorExpired());
        assertEquals(page1.issues().get(1).sampleJobId(), page2.jobs().get(0).id(),
                "the keyset resumes at the issue that followed the previous page rather than "
                        + "shifting with the new high-count issue (" + secondFingerprint + ")");
}

    @Test
    void anOldOffsetGroupedCursorStillWorksAndNewTokensAreKeysets() {
        Job first = job("job-1", TOPIC, Job.JobState.ERROR, null);
        Job second = job("job-2", TOPIC, Job.JobState.ERROR, null);
        when(second.getResultMessage()).thenReturn("another failure");
        when(jobManager.findJobs(any(), any(), anyLong(), any())).thenReturn(List.of(first, second));
        JobQuery base = new JobQuery("all", Set.of(), Set.of(), Set.of(), null, "",
                null, null, 1, null, "created", "desc", false, "fingerprint", null);
        String oldToken = CursorCodec.encode(base, "1", "issue-1");

        JobDtos.ListResponse legacy = service.list(
                new JobQuery("all", Set.of(), Set.of(), Set.of(), null, "", null, null, 1,
                        oldToken, "created", "desc", false, "fingerprint", null), admin());
        assertFalse(legacy.pagination().cursorExpired());
        assertEquals(1, legacy.jobs().size(),
                "the legacy offset token still selects one page of sample jobs");
        String newToken = service.list(base, admin()).pagination().nextCursorToken();
        assertTrue(CursorCodec.decode(newToken).key().contains("|"),
                "new grouped cursors carry (count, lastSeen, fingerprint)");
    }

    @Test
    void wideScansAreCappedInPairsAndProbeSizeWithATruncationWarning() {
        List<String> topics = new ArrayList<>();
        for (int index = 0; index < 60; index++) {
            topics.add("com/acme/topic-" + index);
        }
        when(catalog.resolveTopics(any(), any())).thenReturn(topics);
        when(settings.maxQueryLimit()).thenReturn(5000);

        JobDtos.ListResponse response = service.list(query("custom"), admin());

        assertEquals(64, countFindJobs(), "at most 64 (topic, type) scan pairs");
        assertTrue(response.pagination().truncated());
        assertTrue(response.warnings().stream().anyMatch(line -> line.contains("scan limit")),
                response.warnings().toString());
        verify(jobManager, org.mockito.Mockito.times(64))
                .findJobs(any(), any(), eq(2001L), any());
    }
}

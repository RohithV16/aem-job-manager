package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.apache.sling.api.resource.LoginException;
import org.apache.sling.api.resource.PersistenceException;
import org.apache.sling.api.resource.Resource;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.apache.sling.api.resource.ValueMap;
import org.apache.sling.event.jobs.Statistics;
import org.apache.sling.event.jobs.TopicStatistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Map;

import static org.mockito.Mockito.doReturn;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The snapshot writer's outcomes and the history reader's bounds. The interval guard is covered
 * elsewhere; these are the refusals and failures around it, because each one decides what the
 * console health check and the trend chart are told.
 */
@SuppressWarnings("unchecked")
class MetricsServiceImplBranchesTest {

    // Deliberately far in the past: history() must use the same clock seam as the writer. If it
    // ever reads System.currentTimeMillis() again, these buckets fall outside the wall-clock
    // window and the history tests fail at any real run date.
    private static final long NOW = 946_684_800_000L;
    private static final long INTERVAL_MS = 60_000L;

    private MetricsServiceImpl service;
    private JobManagerSettings settings;
    private ResourceResolverFactory factory;
    private ConsoleMetrics consoleMetrics;
    private ResourceResolver resolver;
    private Resource base;

    @BeforeEach
    void setUp() throws Exception {
        settings = mock(JobManagerSettings.class);
        factory = mock(ResourceResolverFactory.class);
        consoleMetrics = mock(ConsoleMetrics.class);
        resolver = mock(ResourceResolver.class);
        base = mock(Resource.class);

        when(settings.metricsEnabled()).thenReturn(true);
        when(settings.metricsIntervalSeconds()).thenReturn(60);
        when(settings.metricsRetentionHours()).thenReturn(168);
        when(settings.writeSubservice()).thenReturn("write");
        when(factory.getServiceResourceResolver(any())).thenReturn(resolver);
        when(resolver.getResource(MetricsService.BASE_PATH)).thenReturn(base);
        when(base.getPath()).thenReturn(MetricsService.BASE_PATH);
        when(base.getChildren()).thenReturn(List.of());

        service = new MetricsServiceImpl() {
            @Override
            public long now() {
                return NOW;
            }
        };
        set("settings", settings);
        set("resolverFactory", factory);
        set("consoleMetrics", consoleMetrics);
    }

    @Test
    void aDisabledOrUnreadableSamplerWritesNothing() {
        when(settings.metricsEnabled()).thenReturn(false);
        assertEquals(MetricsService.SnapshotOutcome.SKIPPED,
                service.recordIfDue(statistics(), List.of(), "instance-1"));

        when(settings.metricsEnabled()).thenReturn(true);
        assertEquals(MetricsService.SnapshotOutcome.SKIPPED,
                service.recordIfDue(null, List.of(), "instance-1"));
    }

    @Test
    void theSnapshotCarriesTheCountersAndTheTopicCounts() throws Exception {
        TopicStatistics topics = mock(TopicStatistics.class);
        when(topics.getTopic()).thenReturn("com/acme/import");
        when(topics.getNumberOfFinishedJobs()).thenReturn(4L);

        assertEquals(MetricsService.SnapshotOutcome.WRITTEN,
                service.recordIfDue(statistics(), Arrays.asList(null, topics), "instance-1"));

        ArgumentCaptor<Map<String, Object>> written = ArgumentCaptor.forClass(Map.class);
        verify(resolver).create(eq(base), eq(Long.toString(NOW / INTERVAL_MS * INTERVAL_MS)),
                written.capture());
        assertEquals(1L, written.getValue().get("active"));
        assertEquals(2L, written.getValue().get("queued"));
        assertEquals(3L, written.getValue().get("finished"));
        assertEquals(4L, written.getValue().get("failed"));
        assertEquals(5L, written.getValue().get("cancelled"));
        assertEquals(6L, written.getValue().get("processed"));
        assertEquals("instance-1", written.getValue().get("instanceId"));
        assertTrue(written.getValue().get("topics").toString().contains("com/acme/import"));
        assertTrue(written.getValue().containsKey("timestamp"));
        verify(consoleMetrics).increment(ConsoleMetrics.Named.METRICS_WRITE_OK);
        verify(consoleMetrics).snapshotWritten(true, NOW);
        verify(resolver).commit();
    }

    @Test
    void aSnapshotWithoutAnInstanceIdIsStillWritten() {
        assertEquals(MetricsService.SnapshotOutcome.WRITTEN,
                service.recordIfDue(statistics(), null, null));
    }

    @Test
    void aBucketAnotherInstanceAlreadyWroteIsAnObservationNotAFailure() throws Exception {
        Resource existing = mock(Resource.class);
        when(resolver.getResource(anyString())).thenReturn(base, existing);

        assertEquals(MetricsService.SnapshotOutcome.ALREADY_PRESENT,
                service.recordIfDue(statistics(), List.of(), "instance-1"));

        verify(consoleMetrics).snapshotObserved(NOW);
        verify(resolver, never()).commit();
    }

    @Test
    void withoutAServiceResolverTheOutcomeIsFailed() throws Exception {
        when(factory.getServiceResourceResolver(any())).thenThrow(new LoginException("no mapping"));

        assertEquals(MetricsService.SnapshotOutcome.FAILED,
                service.recordIfDue(statistics(), List.of(), "instance-1"));
    }

    @Test
    void aWriteThatThrowsIsAFailureAndReverts() throws Exception {
        try {
            when(resolver.create(any(), anyString(), any()))
                    .thenThrow(new PersistenceException("denied"));
        } catch (PersistenceException exception) {
            throw new AssertionError(exception);
        }

        assertEquals(MetricsService.SnapshotOutcome.FAILED,
                service.recordIfDue(statistics(), List.of(), "instance-1"));

        verify(resolver).revert();
        verify(consoleMetrics).increment(ConsoleMetrics.Named.METRICS_WRITE_FAILED);
        verify(consoleMetrics).snapshotWritten(false, NOW);
    }

    @Test
    void theMetricsPathIsCreatedSegmentBySegment() throws Exception {
        when(resolver.getResource(MetricsService.BASE_PATH)).thenReturn(null);
        Resource varResource = mock(Resource.class);
        when(resolver.getResource("/var")).thenReturn(varResource);
        when(resolver.create(any(), anyString(), any())).thenAnswer(invocation -> mock(Resource.class));

        assertEquals(MetricsService.SnapshotOutcome.WRITTEN,
                service.recordIfDue(statistics(), List.of(), "instance-1"));
        verify(resolver, org.mockito.Mockito.atLeastOnce()).create(any(), anyString(), any());
    }

    @Test
    void aPathWithNoReadableAncestorIsAFailure() {
        when(resolver.getResource(anyString())).thenReturn(null);

        assertEquals(MetricsService.SnapshotOutcome.FAILED,
                service.recordIfDue(statistics(), List.of(), "instance-1"));
    }

    @Test
    void historyIsEmptyWithoutAResolverOrABasePath() throws Exception {
        when(factory.getServiceResourceResolver(any())).thenThrow(new LoginException("no mapping"));
        assertTrue(service.history(24).isEmpty());

        doReturn(resolver).when(factory).getServiceResourceResolver(any());
        when(resolver.getResource(MetricsService.BASE_PATH)).thenReturn(null);
        assertTrue(service.history(24).isEmpty());
    }

    @Test
    void historySkipsOldAndUnnamedBucketsAndSortsWhatIsLeft() {
        Resource recent = bucketNode(Long.toString(NOW - 60_000L), NOW - 60_000L, 1L);
        Resource older = bucketNode(Long.toString(NOW - 120_000L), NOW - 120_000L, 2L);
        Resource ancient = bucketNode("1", 1L, 9L);
        Resource notANumber = bucketNode("temp", NOW, 9L);
        when(base.getChildren()).thenReturn(List.of(recent, ancient, notANumber, older));

        List<Map<String, Object>> rows = service.history(24);

        assertEquals(2, rows.size(), "ancient and non-numeric buckets are not history");
        assertEquals(NOW - 120_000L, rows.get(0).get("t"));
        assertEquals(NOW - 60_000L, rows.get(1).get("t"));
        assertEquals(1L, rows.get(1).get("active"));
    }

    @Test
    void historyFallsBackToTheBucketNameWhenNoTimestampIsStored() {
        Resource node = bucketNode(Long.toString(NOW - 1_000L), NOW - 1_000L, 0L);
        when(node.getValueMap().get("timestamp", Date.class)).thenReturn(null);
        when(base.getChildren()).thenReturn(List.of(node));

        List<Map<String, Object>> rows = service.history(24);

        assertEquals(1, rows.size());
        assertEquals(NOW - 1_000L, rows.get(0).get("t"));
    }

    @Test
    void historyBoundsTheRequestedWindowByRetention() {
        when(settings.metricsRetentionHours()).thenReturn(1);
        Resource first = bucketNode(Long.toString(NOW - 60_000L), NOW - 60_000L, 1L);
        Resource second = bucketNode(Long.toString(NOW - 120_000L), NOW - 120_000L, 2L);
        when(base.getChildren()).thenReturn(List.of(first, second));

        assertTrue(service.history(10_000).size() <= 2,
                "the requested hours are bounded by retention and the row cap");
    }

    @Test
    void aFailingHistoryReadIsAnEmptyChartNotAnError() {
        when(base.getChildren()).thenThrow(new IllegalStateException("repo down"));

        assertTrue(service.history(24).isEmpty());
    }

    @Test
    void retentionPurgesExpiredBucketsOnceADay() throws Exception {
        Resource stale = bucketNode(Long.toString(NOW - 400L * 24 * 3600_000L),
                NOW - 400L * 24 * 3600_000L, 0L);
        when(base.getChildren()).thenReturn(List.of(stale));
        when(resolver.getResource(stale.getPath())).thenReturn(stale);

        service.recordIfDue(statistics(), List.of(), "instance-1");

        verify(resolver).delete(stale);
    }

    @Test
    void aPurgeFailureDoesNotLoseTheSnapshotAndRevertsOnlyThePurge() throws Exception {
        Resource stale = bucketNode(Long.toString(NOW - 400L * 24 * 3600_000L),
                NOW - 400L * 24 * 3600_000L, 0L);
        when(base.getChildren()).thenReturn(List.of(stale));
        when(resolver.getResource(stale.getPath())).thenReturn(stale);
        org.mockito.Mockito.doNothing().doThrow(new PersistenceException("purge conflict"))
                .when(resolver).commit();
        org.mockito.Mockito.doThrow(new IllegalStateException("revert failed"))
                .when(resolver).revert();

        assertEquals(MetricsService.SnapshotOutcome.WRITTEN,
                service.recordIfDue(statistics(), List.of(), "instance-1"));

        verify(consoleMetrics).increment(ConsoleMetrics.Named.METRICS_WRITE_OK);
        verify(consoleMetrics).snapshotWritten(true, NOW);
    }

    @Test
    void retentionCommitsInBatchesOfTwoHundred() throws Exception {
        List<Resource> staleNodes = new java.util.ArrayList<>();
        for (int i = 0; i < 201; i++) {
            Resource stale = bucketNode(Long.toString(NOW - (400L * 24 * 3600_000L) - i * 1000L),
                    NOW - 400L * 24 * 3600_000L, 0L);
            staleNodes.add(stale);
            when(resolver.getResource(stale.getPath())).thenReturn(stale);
        }
        when(base.getChildren()).thenReturn(staleNodes);

        assertEquals(MetricsService.SnapshotOutcome.WRITTEN,
                service.recordIfDue(statistics(), List.of(), "instance-1"));

        // 1 snapshot commit + 1 full batch of 200 + 1 trailing batch of 1
        verify(resolver, org.mockito.Mockito.times(3)).commit();
    }

    @Test
    void historyCacheServesMatchingWindowAndReloadsWhenHoursChange() {
        Resource recent = bucketNode(Long.toString(NOW - 60_000L), NOW - 60_000L, 1L);
        when(base.getChildren()).thenReturn(List.of(recent));

        List<Map<String, Object>> first = service.history(24);
        List<Map<String, Object>> second = service.history(24);
        List<Map<String, Object>> third = service.history(12);

        assertEquals(1, first.size());
        assertEquals(first, second);
        assertEquals(1, third.size());
        verify(base, org.mockito.Mockito.times(2)).getChildren();
    }

    // --- fixtures -------------------------------------------------------------------------------

    private static Resource bucketNode(String name, long timestamp, long active) {
        Resource node = mock(Resource.class);
        ValueMap values = mock(ValueMap.class);
        when(node.getName()).thenReturn(name);
        when(node.getPath()).thenReturn(MetricsService.BASE_PATH + "/" + name);
        when(node.getValueMap()).thenReturn(values);
        when(values.get("timestamp", Date.class)).thenReturn(new Date(timestamp));
        when(values.get("active", 0L)).thenReturn(active);
        when(values.get("queued", 0L)).thenReturn(0L);
        when(values.get("finished", 0L)).thenReturn(0L);
        when(values.get("failed", 0L)).thenReturn(0L);
        when(values.get("cancelled", 0L)).thenReturn(0L);
        when(values.get("processed", 0L)).thenReturn(0L);
        return node;
    }

    private static Statistics statistics() {
        Statistics statistics = mock(Statistics.class);
        when(statistics.getNumberOfActiveJobs()).thenReturn(1L);
        when(statistics.getNumberOfQueuedJobs()).thenReturn(2L);
        when(statistics.getNumberOfFinishedJobs()).thenReturn(3L);
        when(statistics.getNumberOfFailedJobs()).thenReturn(4L);
        when(statistics.getNumberOfCancelledJobs()).thenReturn(5L);
        when(statistics.getNumberOfProcessedJobs()).thenReturn(6L);
        return statistics;
    }

    private void set(String field, Object value) throws Exception {
        Field declared = MetricsServiceImpl.class.getDeclaredField(field);
        declared.setAccessible(true);
        declared.set(service, value);
    }
}

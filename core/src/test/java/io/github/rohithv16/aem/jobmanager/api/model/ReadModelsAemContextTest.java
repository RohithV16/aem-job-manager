package io.github.rohithv16.aem.jobmanager.api.model;

import io.github.rohithv16.aem.jobmanager.api.ApiResources;
import io.github.rohithv16.aem.jobmanager.service.EnvironmentIdentityImpl;

import io.github.rohithv16.aem.jobmanager.api.service.ConsoleContext;
import io.github.rohithv16.aem.jobmanager.api.support.ChatOpsRelay;
import io.github.rohithv16.aem.jobmanager.api.support.RequestCorrelationFilter;

import io.github.rohithv16.aem.jobmanager.audit.AuditService;
import io.github.rohithv16.aem.jobmanager.audit.AuditUnavailableException;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.security.ElevationService;
import io.github.rohithv16.aem.jobmanager.security.RoleResolver;
import io.github.rohithv16.aem.jobmanager.service.ConsoleHealthService;
import io.github.rohithv16.aem.jobmanager.service.ConsoleMetrics;
import io.github.rohithv16.aem.jobmanager.service.DeploymentProfileService;
import io.github.rohithv16.aem.jobmanager.service.EnvironmentIdentity;
import io.github.rohithv16.aem.jobmanager.service.JobQueryService;
import io.github.rohithv16.aem.jobmanager.service.QueueHealthService;
import io.github.rohithv16.aem.jobmanager.service.ReadinessService;
import io.github.rohithv16.aem.jobmanager.service.TopicCatalog;
import io.wcm.testing.mock.aem.junit5.AemContext;
import io.wcm.testing.mock.aem.junit5.AemContextExtension;
import org.apache.sling.api.resource.Resource;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.settings.SlingSettingsService;
import org.apache.sling.testing.mock.sling.servlet.MockSlingHttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.AdditionalAnswers;

import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The read endpoints are Sling Models exporters, so the whole body of each model runs in its
 * {@code @PostConstruct}. Driving the model through a request is the only test that exercises the
 * envelope: the getters only replay a map that {@code initialize()} already built.
 *
 * <p>Each case asserts what the browser keys on - the HTTP status, the section names of the JSON
 * envelope, and the one value that would be wrong if the model mis-derived it.</p>
 */
@ExtendWith(AemContextExtension.class)
class ReadModelsAemContextTest {

    private final AemContext context = new AemContext();

    private JobManagerSettings settings;
    private ConsoleContext console;
    private RoleResolver roleResolver;
    private AuditService auditService;
    private ConsoleMetrics metrics;
    private ConsoleHealthService health;
    private QueueHealthService queues;
    private ReadinessService readiness;
    private JobQueryService queryService;
    private TopicCatalog catalog;
    private DeploymentProfileService deployment;
    private SlingSettingsService slingSettings;

    @BeforeEach
    void setUp() {
        settings = mock(JobManagerSettings.class);
        when(settings.consoleTitle()).thenReturn("Jobs");
        when(settings.defaultScope()).thenReturn("custom");
        when(settings.defaultLimit()).thenReturn(100);
        when(settings.maxLimit()).thenReturn(500);
        when(settings.maxExportRows()).thenReturn(5000);
        when(settings.minReasonLength()).thenReturn(3);
        when(settings.auditRetentionDays()).thenReturn(90);
        when(settings.maxElevationMinutes()).thenReturn(120);
        when(settings.auditSinks()).thenReturn(Set.of("jcr"));

        roleResolver = mock(RoleResolver.class);
        when(roleResolver.capabilities(any())).thenReturn(admin());
        when(roleResolver.capabilitiesFor(any(), any())).thenReturn(admin());
        when(roleResolver.groupPaths(any(), any())).thenReturn(List.of());
        when(roleResolver.roleOf(any(), any())).thenReturn(io.github.rohithv16.aem.jobmanager.security.Role.ADMIN);

        console = mock(ConsoleContext.class);
        when(console.settings()).thenReturn(settings);
        when(console.capabilities(any())).thenReturn(admin());
        when(console.tierName()).thenReturn("author");
        when(console.environment()).thenReturn(EnvironmentIdentity.of("Production"));
        ElevationService elevation = mock(ElevationService.class);
        when(console.elevation()).thenReturn(elevation);

        auditService = mock(AuditService.class);
        when(auditService.query(any())).thenReturn(new JobDtos.AuditPage(List.of(), 0, false));

        metrics = mock(ConsoleMetrics.class);
        when(metrics.snapshot()).thenReturn(List.of(Map.of("name", "api.requests", "count", 3)));

        health = mock(ConsoleHealthService.class);
        when(health.report()).thenReturn(new ConsoleHealthService.Report("PASS", 0, 0, 0,
                "2026-12-11T00:00:00Z", List.of()));

        queues = mock(QueueHealthService.class);
        when(queues.board()).thenReturn(board("PASS", false));

        readiness = mock(ReadinessService.class);

        queryService = mock(JobQueryService.class);
        when(queryService.statistics(any(), any(), any())).thenReturn(
                new JobDtos.Stats(Map.of("active", 2), List.of(), List.of(), Map.of("available", true),
                        admin(), "2026-12-11T00:00:00Z"));

        catalog = mock(TopicCatalog.class);
        when(catalog.topics()).thenReturn(List.of(new JobDtos.Topic("com/acme/import", "Import")));
        when(catalog.handlersKnown()).thenReturn(true);
        when(catalog.customTopicMap()).thenReturn(Map.of("com/acme/import", "Import"));

        deployment = mock(DeploymentProfileService.class);
        when(deployment.topology(any())).thenReturn(topology());
        when(deployment.tierName()).thenReturn("author");
        when(deployment.writesAllowedByTier()).thenReturn(true);

        slingSettings = mock(SlingSettingsService.class);
        when(slingSettings.getSlingId()).thenReturn("instance-1");

        context.registerService(JobManagerSettings.class, settings);
        context.registerService(RoleResolver.class, roleResolver);
        context.registerService(ConsoleContext.class, console);
        ChatOpsRelay relay = mock(ChatOpsRelay.class);
        when(relay.status()).thenReturn(Map.ofEntries(
                Map.entry("slackConfigured", true), Map.entry("teamsConfigured", false),
                Map.entry("emailConfigured", false),
                Map.entry("posted", 4), Map.entry("refused", 1), Map.entry("failed", 2),
                Map.entry("sentSlack", 3), Map.entry("sentTeams", 0), Map.entry("sentEmail", 1),
                Map.entry("queued", 0), Map.entry("cap", 30), Map.entry("remaining", 7),
                Map.entry("failureRemaining", 12),
                Map.entry("lastOutcome", "QUEUED"), Map.entry("lastErrorAt", 1_700_000_000_000L)));
        context.registerService(ChatOpsRelay.class, relay);
        context.registerService(AuditService.class, auditService);
        context.registerService(ConsoleMetrics.class, metrics);
        context.registerService(ConsoleHealthService.class, health);
        context.registerService(QueueHealthService.class, queues);
        context.registerService(ReadinessService.class, readiness);
        context.registerService(JobQueryService.class, queryService);
        context.registerService(TopicCatalog.class, catalog);
        context.registerService(DeploymentProfileService.class, deployment);
        context.registerService(SlingSettingsService.class, slingSettings);
        context.registerService(EnvironmentIdentity.class, environment());
        context.registerService(ElevationService.class, mock(ElevationService.class));

        context.addModelsForClasses(QueueModel.class, MetricsModel.class, StatsModel.class,
                AuditModel.class, HealthModel.class, MetaModel.class);
    }

    // --- queue board ---------------------------------------------------------------------------

    @Test
    void theQueueModelReportsTheSnapshotAgeAndNeverAPassForAnEmptyQueue() {
        when(queues.board()).thenReturn(board("NO_DATA", false));
        MockSlingHttpServletRequest request = request(ApiResources.QUEUE, Map.of());

        QueueModel model = request.adaptTo(QueueModel.class);

        assertNotNull(model, "the model must be registered for its resource type");
        assertEquals(200, context.response().getStatus());
        assertEquals("NO_DATA", model.getData().get("sloState"));
        assertEquals(0L, model.getData().get("ageMs"));
        assertEquals(Boolean.FALSE, model.getData().get("stale"));
        assertTrue(model.getData().get("what").toString().contains("NO_DATA"),
                "the model must state that an empty queue is not a pass");
    }

    @Test
    void theQueueModelFiltersTopicsAndQueuesByHiddenAndCallerScope() {
        when(catalog.isHidden("com/secret/hidden")).thenReturn(true);
        when(console.capabilities(any())).thenReturn(scopedViewer(List.of("com/payments/")));
        when(queues.board()).thenReturn(new QueueHealthService.Board("2026-12-11T00:00:00Z",
                "PASS", 300_000L, 50, false, List.of(
                        queueRow("payments-queue", List.of("com/payments/import",
                                "com/hr/import", "com/secret/hidden")),
                        queueRow("hr-queue", List.of("com/hr/import")),
                        queueRow("default", List.of("*"))),
                List.of(), false, 0L, 180_000L, 12L));
        MockSlingHttpServletRequest request = request(ApiResources.QUEUE, Map.of());

        QueueModel model = request.adaptTo(QueueModel.class);

        assertEquals(200, context.response().getStatus());
        @SuppressWarnings("unchecked")
        List<QueueHealthService.QueueRow> rows =
                (List<QueueHealthService.QueueRow>) model.getData().get("queues");
        assertEquals(1, rows.size());
        assertEquals("payments-queue", rows.get(0).name());
        assertEquals(List.of("com/payments/import"), rows.get(0).topics());
    }

    @Test
    void theQueueModelKeepsUnscopedQueuesAndOnlyRemovesHiddenTopics() {
        when(catalog.isHidden("com/secret/hidden")).thenReturn(true);
        when(queues.board()).thenReturn(new QueueHealthService.Board("2026-12-11T00:00:00Z",
                "PASS", 300_000L, 50, false, List.of(
                        queueRow("mixed", List.of("com/payments/import", "com/secret/hidden")),
                        queueRow("default", List.of("*"))),
                List.of(), false, 0L, 180_000L, 12L));
        MockSlingHttpServletRequest request = request(ApiResources.QUEUE, Map.of());

        QueueModel model = request.adaptTo(QueueModel.class);

        @SuppressWarnings("unchecked")
        List<QueueHealthService.QueueRow> rows =
                (List<QueueHealthService.QueueRow>) model.getData().get("queues");
        assertEquals(2, rows.size());
        assertEquals(List.of("com/payments/import"), rows.get(0).topics());
        assertEquals(List.of("*"), rows.get(1).topics(),
                "an unrestricted caller still sees the wildcard queue");
    }

    private static QueueHealthService.QueueRow queueRow(String name, List<String> topics) {
        QueueHealthService.Slo slo = new QueueHealthService.Slo(300_000L, "PASS", 1, 0,
                0.0, 0.0, 1, 1);
        return new QueueHealthService.QueueRow(name, 2, 1, topics, false, null, null, null, null,
                null, 1_000L, null, false, false, null, 2, slo, true);
    }

    @Test
    void aViewerWithoutAConsoleRoleGetsTheForbiddenEnvelopeFromTheQueueModel() {
        when(console.capabilities(any())).thenReturn(JobDtos.Capabilities.none());
        MockSlingHttpServletRequest request = request(ApiResources.QUEUE, Map.of());

        QueueModel model = request.adaptTo(QueueModel.class);

        assertEquals(403, context.response().getStatus());
        assertEquals("FORBIDDEN", errorCode(model.getData()));
    }

    // --- console metrics -----------------------------------------------------------------------

    @Test
    void theMetricsModelCarriesTheSeriesSamplerAndInfoBlocks() {
        when(metrics.samplerLastTick()).thenReturn(1_000L);
        when(metrics.snapshotLastWrite()).thenReturn(2_000L);
        MockSlingHttpServletRequest request = request(ApiResources.METRICS, Map.of());

        MetricsModel model = request.adaptTo(MetricsModel.class);

        assertEquals(200, context.response().getStatus());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> series = (List<Map<String, Object>>) model.getData().get("series");
        assertEquals(1, series.size());
        @SuppressWarnings("unchecked")
        Map<String, Object> sampler = (Map<String, Object>) model.getData().get("sampler");
        assertEquals(1_000L, sampler.get("lastTick"));
        @SuppressWarnings("unchecked")
        Map<String, Object> info = (Map<String, Object>) model.getData().get("info");
        assertEquals("author", info.get("tier"));
        assertNotNull(info.get("instanceId"), "the instance id is reported");
        assertNotNull(model.getData().get("apiCardinality"));
    }

    // --- statistics ----------------------------------------------------------------------------

    @Test
    void theStatsModelSerialisesTheServiceAnswerAndFallsBackToTheConfiguredScope() {
        MockSlingHttpServletRequest request = request(ApiResources.STATS, Map.of());

        StatsModel model = request.adaptTo(StatsModel.class);

        assertEquals(200, context.response().getStatus());
        assertEquals("2026-12-11T00:00:00Z", model.getData().get("generatedAt"));
        assertEquals(Set.of("overall", "topics", "history", "health", "capabilities", "generatedAt"),
                model.getData().keySet());
        assertEquals(2, ((Map<?, ?>) model.getData().get("overall")).get("active"));
    }

    @Test
    void aStatsServiceFailureReportsInternalErrorRatherThanAnEmptyPage() {
        when(queryService.statistics(any(), any(), any()))
                .thenThrow(new IllegalStateException("no job manager"));
        MockSlingHttpServletRequest request = request(ApiResources.STATS, Map.of());

        StatsModel model = request.adaptTo(StatsModel.class);

        assertEquals(500, context.response().getStatus());
        assertEquals("INTERNAL_ERROR", errorCode(model.getData()));
    }

    // --- audit trail ---------------------------------------------------------------------------

    @Test
    void theAuditModelCarriesThePageShapeAndNoChainState() {
        MockSlingHttpServletRequest request = request(ApiResources.AUDIT, Map.of());

        AuditModel model = request.adaptTo(AuditModel.class);

        assertEquals(200, context.response().getStatus());
        assertEquals(List.of(), model.getData().get("records"));
        assertEquals(0, model.getData().get("total"));
        assertEquals(Boolean.FALSE, model.getData().get("truncated"));
        assertFalse(model.getData().containsKey("chain"), "the chain is gone");
        assertFalse(model.getData().containsKey("receipts"), "purge receipts are gone");
        assertFalse(model.getData().containsKey("holds"), "legal holds are gone");
        assertNotNull(model.getData().get("generatedAt"));
    }

    @Test
    void theAuditModelAnswers503WhenTheStoreIsUnavailable() {
        when(auditService.query(any())).thenThrow(new AuditUnavailableException("store down"));
        MockSlingHttpServletRequest request = request(ApiResources.AUDIT, Map.of());

        AuditModel model = request.adaptTo(AuditModel.class);

        assertEquals(503, context.response().getStatus(), "an unavailable store is not an empty page");
        assertEquals("AUDIT_UNAVAILABLE", errorCode(model.getData()));
    }

    @Test
    void aNonAdminGetsA403FromTheAuditModel() {
        when(console.capabilities(any())).thenReturn(
                new JobDtos.Capabilities("operator", true, true, true, false, true, false, false,
                        false, true, null));
        MockSlingHttpServletRequest request = request(ApiResources.AUDIT, Map.of());

        AuditModel model = request.adaptTo(AuditModel.class);

        assertEquals(403, context.response().getStatus());
        assertEquals("FORBIDDEN", errorCode(model.getData()));
    }

    // --- health --------------------------------------------------------------------------------

    @Test
    void aConsoleFailMakesTheHealthModelDegradedAndTheBodySayWhy() {
        when(health.report()).thenReturn(new ConsoleHealthService.Report("FAIL", 1, 0, 0,
                "2026-12-11T00:00:00Z", List.of()));
        context.registerService(org.apache.sling.event.jobs.JobManager.class,
                mock(org.apache.sling.event.jobs.JobManager.class));
        MockSlingHttpServletRequest request = request(ApiResources.HEALTH, Map.of());

        HealthModel model = request.adaptTo(HealthModel.class);

        assertEquals(503, context.response().getStatus(), "a FAIL must not answer 200");
        assertEquals("DEGRADED", model.getData().get("status"));
        @SuppressWarnings("unchecked")
        Map<String, Object> monitor = (Map<String, Object>) model.getData().get("monitor");
        assertEquals("console health FAIL", monitor.get("reason"));
        assertEquals("author", model.getData().get("tier"));
    }

    @Test
    void aCleanConsoleWithoutAJobManagerIsStillDegradedAndSaysSo() {
        MockSlingHttpServletRequest request = request(ApiResources.HEALTH, Map.of());

        HealthModel model = request.adaptTo(HealthModel.class);

        assertEquals("DEGRADED", model.getData().get("status"),
                "without a JobManager the console is degraded even when its own checks pass");
        @SuppressWarnings("unchecked")
        Map<String, Object> monitor = (Map<String, Object>) model.getData().get("monitor");
        assertEquals("no JobManager service", monitor.get("reason"));
    }

    // --- meta ----------------------------------------------------------------------------------

    @Test
    void theMetaModelDescribesTheShellIncludingTheElevationAndFeatureBlocks() {
        MockSlingHttpServletRequest request = request(ApiResources.META, Map.of());

        MetaModel model = request.adaptTo(MetaModel.class);

        assertEquals(200, context.response().getStatus());
        assertEquals("Jobs", model.getData().get("title"));
        assertNotNull(model.getData().get("instanceId"), "the instance id is reported");
        @SuppressWarnings("unchecked")
        Map<String, Object> elevation = (Map<String, Object>) model.getData().get("elevation");
        assertEquals(Boolean.FALSE, elevation.get("active"));
        assertEquals(120, elevation.get("maxMinutes"));
        assertTrue(elevation.containsKey("ticketPattern"),
                "the dialog needs the rule to hint at a valid ticket");
        assertNull(elevation.get("ticketPattern"), "no pattern means no client-side rule");
        @SuppressWarnings("unchecked")
        Map<String, Object> features = (Map<String, Object>) model.getData().get("features");
        assertTrue(features.containsKey("stop"), features.keySet().toString());
        assertTrue(features.containsKey("quarantine"));
        @SuppressWarnings("unchecked")
        Map<String, Object> defaults = (Map<String, Object>) model.getData().get("defaults");
        assertEquals("custom", defaults.get("scope"));
        @SuppressWarnings("unchecked")
        Map<String, Object> environmentBlock = (Map<String, Object>) model.getData().get("environment");
        assertEquals("Production", environmentBlock.get("label"));
    }

    @Test
    void theMetaModelRelayBlockExposesCountersWithoutSecrets() {
        MockSlingHttpServletRequest request = request(ApiResources.META, Map.of());

        MetaModel model = request.adaptTo(MetaModel.class);

        assertEquals(200, context.response().getStatus());
        @SuppressWarnings("unchecked")
        Map<String, Object> relay = (Map<String, Object>) model.getData().get("relay");
        assertEquals(Boolean.FALSE, relay.get("enabled"));
        assertEquals(Boolean.TRUE, relay.get("slack"), "the transport flags come from the relay");
        assertEquals(Boolean.FALSE, relay.get("teams"));
        assertTrue(relay.containsKey("notifyFailures"));
        assertTrue(relay.containsKey("notifyOperations"));
        assertTrue(relay.containsKey("notifySuccesses"));
        assertTrue(relay.containsKey("successCron"));
        assertTrue(relay.containsKey("successCronValid"));
        assertFalse(relay.containsKey("emailAttachLogs"));
        // #11a: the Admin Notifications card gets the counters and last outcome from status(),
        // never a URL or a recipient.
        assertEquals(4, relay.get("posted"));
        assertEquals(1, relay.get("refused"));
        assertEquals(2, relay.get("failed"));
        assertEquals(3, relay.get("sentSlack"));
        assertEquals(0, relay.get("sentTeams"));
        assertEquals(1, relay.get("sentEmail"));
        assertEquals(30, relay.get("cap"));
        assertEquals(7, relay.get("remaining"));
        assertEquals(12, relay.get("failureRemaining"));
        assertEquals("QUEUED", relay.get("lastOutcome"));
        assertEquals(1_700_000_000_000L, relay.get("lastErrorAt"));
        assertTrue(relay.keySet().stream().noneMatch(key -> key.toLowerCase().contains("url")
                || key.toLowerCase().contains("webhook") || key.toLowerCase().contains("recipient")));
    }

    @Test
    void aLiveElevationIsDescribedFieldByFieldSoTheBannerCanNameIt() {
        ElevationService live = mock(ElevationService.class);
        when(live.active(any())).thenReturn(new ElevationService.State("1700000000000", "alice",
                "change window", "CHG-1", java.time.Instant.parse("2026-12-12T10:00:00Z"),
                java.time.Instant.parse("2026-12-12T12:00:00Z")));
        override(ElevationService.class, live);

        MetaModel model = request(ApiResources.META, Map.of()).adaptTo(MetaModel.class);

        @SuppressWarnings("unchecked")
        Map<String, Object> elevation = (Map<String, Object>) model.getData().get("elevation");
        assertEquals(Boolean.TRUE, elevation.get("active"));
        assertEquals("1700000000000", elevation.get("id"));
        assertEquals("alice", elevation.get("userId"), "the block names the caller, not the old actor");
        assertEquals("CHG-1", elevation.get("ticket"));
        assertEquals("2026-12-12T12:00:00Z", elevation.get("expiresAt"));
    }

    @Test
    void aGrantWithoutAnExpiryReportsNoExpiryRatherThanAnEmptyString() {
        ElevationService live = mock(ElevationService.class);
        when(live.active(any())).thenReturn(new ElevationService.State("1", "alice", "r", "t", null, null));
        override(ElevationService.class, live);

        MetaModel model = request(ApiResources.META, Map.of()).adaptTo(MetaModel.class);

        @SuppressWarnings("unchecked")
        Map<String, Object> elevation = (Map<String, Object>) model.getData().get("elevation");
        assertNull(elevation.get("expiresAt"), "no expiry is null, not the string 'null'");
    }

    @Test
    void aScopedViewerOnlySeesItsOwnTopicsInMeta() {
        when(console.capabilities(any())).thenReturn(scopedViewer(List.of("com/payments/")));
        when(catalog.topics()).thenReturn(List.of(
                new JobDtos.Topic("com/payments/import", "Payments import"),
                new JobDtos.Topic("com/hr/import", "HR import")));

        MetaModel model = request(ApiResources.META, Map.of()).adaptTo(MetaModel.class);

        assertEquals(200, context.response().getStatus());
        @SuppressWarnings("unchecked")
        List<JobDtos.Topic> topics = (List<JobDtos.Topic>) model.getData().get("topics");
        assertEquals(List.of("com/payments/import"),
                topics.stream().map(JobDtos.Topic::topic).toList(),
                "the shell metadata must not advertise another team's topics");
    }

    @Test
    void aModelExportThroughTheFilterCarriesTheCorrelationHeaderAndClearsTheMdc() throws Exception {
        MockSlingHttpServletRequest request = request(ApiResources.META, Map.of());
        request.setHeader("X-AJM-Request-Id", "model-trace-1");
        RequestCorrelationFilter filter = new RequestCorrelationFilter();
        java.util.concurrent.atomic.AtomicReference<MetaModel> adapted =
                new java.util.concurrent.atomic.AtomicReference<>();

        filter.doFilter(request, context.response(),
                (req, res) -> adapted.set(((org.apache.sling.api.SlingHttpServletRequest) req)
                        .adaptTo(MetaModel.class)));

        assertNotNull(adapted.get(), "the exporter must run through the filter chain");
        assertEquals("model-trace-1", context.response().getHeader("X-AJM-Request-Id"));
        assertNull(org.slf4j.MDC.get("ajmRequestId"), "the MDC must not leak after the model answered");
    }

    @Test
    void aMetadataSourceThatThrowsIsAnsweredWithA500EnvelopeNotAnEmptyShell() {
        when(deployment.topology(any())).thenThrow(new IllegalStateException("repository down"));

        MetaModel model = request(ApiResources.META, Map.of()).adaptTo(MetaModel.class);

        assertEquals(500, context.response().getStatus());
        assertEquals("INTERNAL_ERROR", errorCode(model.getData()));
    }

    @Test
    void aBlankOrUnreadableInstanceIdIsReportedAsUnknown() {
        SlingSettingsService blank = mock(SlingSettingsService.class);
        when(blank.getSlingId()).thenReturn("   ");
        override(SlingSettingsService.class, blank);
        assertEquals("unknown", request(ApiResources.META, Map.of())
                .adaptTo(MetaModel.class).getData().get("instanceId"));

        SlingSettingsService broken = mock(SlingSettingsService.class);
        when(broken.getSlingId()).thenThrow(new IllegalStateException("not an OSGi instance"));
        override(SlingSettingsService.class, broken);
        assertEquals("unknown", request(ApiResources.META, Map.of())
                .adaptTo(MetaModel.class).getData().get("instanceId"));
    }

    @Test
    void theVersionIsReadFromTheBundleWhenOneIsAvailable() throws Exception {
        org.osgi.framework.Bundle bundle = mock(org.osgi.framework.Bundle.class);
        when(bundle.getVersion()).thenReturn(new org.osgi.framework.Version(1, 2, 3));

        // The platform bundle is not resolvable outside OSGi, so the one call that reaches it is
        // answered here; everything else runs for real so the model registry still works.
        try (org.mockito.MockedStatic<org.osgi.framework.FrameworkUtil> framework =
                     org.mockito.Mockito.mockStatic(org.osgi.framework.FrameworkUtil.class,
                             org.mockito.Mockito.CALLS_REAL_METHODS)) {
            framework.when(() -> org.osgi.framework.FrameworkUtil.getBundle(MetaModel.class))
                    .thenReturn(bundle);

            assertEquals("1.2.3", call(new MetaModel(), "version"));
        }
    }

    @Test
    void runModesAreRenderedFromAStringAnUnsetPropertyAndAStoppedBundle() throws Exception {
        org.osgi.framework.Bundle bundle = mock(org.osgi.framework.Bundle.class);
        org.osgi.framework.BundleContext bundleContext = mock(org.osgi.framework.BundleContext.class);
        when(bundle.getBundleContext()).thenReturn(bundleContext);
        MetaModel model = new MetaModel();

        try (org.mockito.MockedStatic<org.osgi.framework.FrameworkUtil> framework =
                     org.mockito.Mockito.mockStatic(org.osgi.framework.FrameworkUtil.class,
                             org.mockito.Mockito.CALLS_REAL_METHODS)) {
            framework.when(() -> org.osgi.framework.FrameworkUtil.getBundle(MetaModel.class))
                    .thenReturn(bundle);

            when(bundleContext.getProperty("sling.run.modes")).thenReturn("author,dev");
            assertEquals("author,dev", call(model, "runModes"));

            when(bundleContext.getProperty("sling.run.modes")).thenReturn(null);
            assertEquals("", call(model, "runModes"),
                    "an unset run mode is an empty string, not the word null");

            when(bundle.getBundleContext()).thenReturn(null);
            assertEquals("", call(model, "runModes"),
                    "a bundle that is not started reports no run modes");
        }
    }

    @Test
    void readModelsTurnUnexpectedBackingFailuresInto500Envelopes() {
        when(auditService.query(any())).thenThrow(new IllegalStateException("audit down"));
        AuditModel audit = request(ApiResources.AUDIT, Map.of()).adaptTo(AuditModel.class);
        assertEquals(500, context.response().getStatus());
        assertEquals("INTERNAL_ERROR", errorCode(audit.getData()));

        when(metrics.snapshot()).thenThrow(new IllegalStateException("metrics down"));
        MetricsModel metricsModel = request(ApiResources.METRICS, Map.of()).adaptTo(MetricsModel.class);
        assertEquals(500, context.response().getStatus());
        assertEquals("INTERNAL_ERROR", errorCode(metricsModel.getData()));

        when(queues.board()).thenThrow(new IllegalStateException("queue down"));
        QueueModel queue = request(ApiResources.QUEUE, Map.of()).adaptTo(QueueModel.class);
        assertEquals(500, context.response().getStatus());
        assertEquals("INTERNAL_ERROR", errorCode(queue.getData()));

        when(health.report()).thenThrow(new IllegalStateException("health down"));
        HealthModel healthModel = request(ApiResources.HEALTH, Map.of()).adaptTo(HealthModel.class);
        assertEquals(500, context.response().getStatus());
        assertEquals("INTERNAL_ERROR", errorCode(healthModel.getData()));
    }

    @Test
    void aMissingQueueBoardIs503() {
        when(queues.board()).thenReturn(null);
        QueueModel model = request(ApiResources.QUEUE, Map.of()).adaptTo(QueueModel.class);
        assertEquals(503, context.response().getStatus());
        assertEquals("QUEUE_UNAVAILABLE", errorCode(model.getData()));
    }

    @Test
    void aHealthyConsoleWithAJobManagerReportsAllChecksPassed() {
        context.registerService(org.apache.sling.event.jobs.JobManager.class,
                mock(org.apache.sling.event.jobs.JobManager.class));
        HealthModel model = request(ApiResources.HEALTH, Map.of()).adaptTo(HealthModel.class);
        @SuppressWarnings("unchecked")
        Map<String, Object> monitor = (Map<String, Object>) model.getData().get("monitor");
        assertEquals("all console checks passed", monitor.get("reason"));
    }

    @Test
    void metaToleratesGroupAndRunModeLookupFailures() {
        when(roleResolver.groupsOf(any(), any())).thenThrow(new IllegalStateException("groups down"));
        when(slingSettings.getRunModes()).thenThrow(new IllegalStateException("modes down"));
        MetaModel model = request(ApiResources.META, Map.of()).adaptTo(MetaModel.class);
        assertEquals(200, context.response().getStatus());
        assertNotNull(model.getData().get("runModes"));
    }

    private static Object call(Object target, String method) throws Exception {
        java.lang.reflect.Method declared = target.getClass().getDeclaredMethod(method);
        declared.setAccessible(true);
        return declared.invoke(target);
    }

    // --- harness -------------------------------------------------------------------------------

    /**
     * Builds the request the console actually makes: the resource type under test, the caller's
     * resolver user, and the query parameters. AemContext's own request has no authenticated user,
     * and the API deliberately refuses an anonymous one, so the resolver is wrapped with one.
     */
    private MockSlingHttpServletRequest request(String resourceType, Map<String, String> parameters) {
        String path = "/content/api/rt-" + Math.abs(resourceType.hashCode());
        Resource resource = context.resourceResolver().getResource(path);
        if (resource == null) {
            resource = context.create().resource(path, "sling:resourceType", resourceType);
        }
        MockSlingHttpServletRequest original = context.request();
        ResourceResolver delegate = context.resourceResolver();
        ResourceResolver resolver = mock(ResourceResolver.class, AdditionalAnswers.delegatesTo(delegate));
        when(resolver.getUserID()).thenReturn("admin");

        MockSlingHttpServletRequest request = new MockSlingHttpServletRequest(resolver,
                context.bundleContext());
        Enumeration<String> attributes = original.getAttributeNames();
        while (attributes.hasMoreElements()) {
            String name = attributes.nextElement();
            request.setAttribute(name, original.getAttribute(name));
        }
        request.setResource(resource);
        Map<String, Object> params = new HashMap<>(parameters);
        request.setParameterMap(params);
        return request;
    }

    /** Replacing a service another test registered needs a higher ranking in the OSGi mock. */
    @SuppressWarnings({ "unchecked", "rawtypes" })
    private void override(Class type, Object service) {
        context.registerService(type, service, Map.of("service.ranking", 1000));
    }

    private static String errorCode(Map<String, Object> data) {
        @SuppressWarnings("unchecked")
        Map<String, Object> error = (Map<String, Object>) data.get("error");
        return error == null ? null : String.valueOf(error.get("code"));
    }

    private static JobDtos.Capabilities admin() {
        return new JobDtos.Capabilities("admin", true, true, true, true, true, true, true, false, true, null);
    }

    private static JobDtos.Capabilities scopedViewer(List<String> prefixes) {
        return new JobDtos.Capabilities("viewer", true, false, false, false, false, false, false,
                false, false, prefixes);
    }

    private static QueueHealthService.Board board(String sloState, boolean stale) {
        return new QueueHealthService.Board("2026-12-11T00:00:00Z", sloState, 300_000L, 50, stale,
                List.of(), List.of(), false, 0L, 180_000L, 12L);
    }

    private static DeploymentProfileService.Topology topology() {
        return new DeploymentProfileService.Topology("aemaacs", "author", false, true, false, false,
                true, false, true, false, false, "prod", Map.of());
    }

    private static EnvironmentIdentity environment() {
        return new EnvironmentIdentityImpl() {
            @Override
            public Identity current() {
                return EnvironmentIdentity.of("Production");
            }
        };
    }
}
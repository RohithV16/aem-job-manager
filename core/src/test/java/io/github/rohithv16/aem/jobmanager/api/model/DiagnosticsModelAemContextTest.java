package io.github.rohithv16.aem.jobmanager.api.model;

import io.github.rohithv16.aem.jobmanager.api.ApiResources;
import io.github.rohithv16.aem.jobmanager.service.impl.EnvironmentIdentityImpl;

import io.github.rohithv16.aem.jobmanager.api.service.ConsoleContext;
import io.github.rohithv16.aem.jobmanager.api.support.ApiException;

import io.github.rohithv16.aem.jobmanager.audit.AuditRetentionJobExecutor;
import io.github.rohithv16.aem.jobmanager.audit.AuditSinkService;
import io.github.rohithv16.aem.jobmanager.audit.AuditWriteHealth;
import io.github.rohithv16.aem.jobmanager.audit.RetentionStatus;
import io.github.rohithv16.aem.jobmanager.service.QuarantineService;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.security.ElevationService;
import io.github.rohithv16.aem.jobmanager.security.RoleResolver;
import io.github.rohithv16.aem.jobmanager.service.ConsoleHealthService;
import io.github.rohithv16.aem.jobmanager.service.DeploymentProfileService;
import io.github.rohithv16.aem.jobmanager.service.EnvironmentIdentity;
import io.github.rohithv16.aem.jobmanager.service.QueueHealthService;
import io.github.rohithv16.aem.jobmanager.service.ReadinessService;
import io.github.rohithv16.aem.jobmanager.service.TopicCatalog;
import io.wcm.testing.mock.aem.junit5.AemContext;
import io.wcm.testing.mock.aem.junit5.AemContextExtension;
import org.apache.jackrabbit.api.security.user.Authorizable;
import org.apache.jackrabbit.api.security.user.Group;
import org.apache.jackrabbit.api.security.user.UserManager;
import org.apache.sling.api.resource.LoginException;
import org.apache.sling.api.resource.Resource;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.apache.sling.event.jobs.JobManager;
import org.apache.sling.event.jobs.ScheduleInfo;
import org.apache.sling.event.jobs.ScheduledJobInfo;
import org.apache.sling.settings.SlingSettingsService;
import org.apache.sling.testing.mock.sling.servlet.MockSlingHttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.AdditionalAnswers;

import javax.jcr.RepositoryException;
import javax.jcr.Session;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The diagnostics report is the console explaining itself, so every refusal and every degraded
 * check has to be observable: a doctor that reports PASS because a probe could not run is worse
 * than no doctor at all.
 */
@ExtendWith(AemContextExtension.class)
class DiagnosticsModelAemContextTest {

    private final AemContext context = new AemContext();

    private JobManagerSettings settings;
    private ConsoleContext console;
    private RoleResolver roleResolver;
    private ResourceResolverFactory resolverFactory;
    private ConsoleHealthService health;
    private QueueHealthService queues;
    private TopicCatalog catalog;
    private DeploymentProfileService deployment;
    private SlingSettingsService slingSettings;
    private AuditSinkService sinks;
    private JobManager jobManager;
    private RetentionStatus retentionStatus;
    private AuditWriteHealth auditWriteHealth;
    private QuarantineService quarantine;

    private UserManager userManager;
    private Group adminGroup;
    private int pathCounter;

    @BeforeEach
    void setUp() throws Exception {
        settings = mock(JobManagerSettings.class);
        when(settings.adminGroups()).thenReturn(Set.of("jm-admins"));
        when(settings.operatorGroups()).thenReturn(Set.of());
        when(settings.viewerGroups()).thenReturn(Set.of());
        when(settings.hiddenTopics()).thenReturn(Set.of("hidden/topic"));
        when(settings.readSubservice()).thenReturn("read");
        when(settings.writeSubservice()).thenReturn("write");
        when(settings.auditSubservice()).thenReturn("audit");
        when(settings.retentionSubservice()).thenReturn("retention");
        when(settings.maxQueryLimit()).thenReturn(1000);
        when(settings.maxLimit()).thenReturn(500);
        when(settings.defaultLimit()).thenReturn(100);
        when(settings.maxExportRows()).thenReturn(5000);
        when(settings.maxElevationMinutes()).thenReturn(120);
        when(settings.queueWaitSloMs()).thenReturn(300_000L);
        when(settings.queueBoardStaleAfterSeconds()).thenReturn(180);
        when(settings.auditRetentionCron()).thenReturn("0 30 3 * * ?");
        when(settings.auditRetentionCronValid()).thenReturn(true);
        when(settings.auditSinks()).thenReturn(Set.of("jcr"));
        when(settings.defaultScope()).thenReturn("custom");

        roleResolver = mock(RoleResolver.class);
        when(roleResolver.capabilities(any())).thenReturn(admin());
        when(roleResolver.groupsOf(any(), any())).thenReturn(Set.of());

        console = mock(ConsoleContext.class);
        when(console.settings()).thenReturn(settings);
        when(console.capabilities(any())).thenReturn(admin());
        when(console.tierName()).thenReturn("author");
        when(console.elevation()).thenReturn(mock(ElevationService.class));
        when(console.environment()).thenReturn(EnvironmentIdentity.of("Production"));

        health = mock(ConsoleHealthService.class);
        when(health.report()).thenReturn(new ConsoleHealthService.Report("PASS", 0, 0, 0,
                "2026-12-11T00:00:00Z", List.of()));
        queues = mock(QueueHealthService.class);
        when(queues.board()).thenReturn(new QueueHealthService.Board("2026-12-11T00:00:00Z", "PASS",
                300_000L, 50, false, List.of(), List.of(), true, 5_000L, 180_000L, 12L));
        catalog = mock(TopicCatalog.class);
        when(catalog.topics()).thenReturn(List.of(new JobDtos.Topic("com/acme/import", "Import")));
        when(catalog.handlersKnown()).thenReturn(true);
        deployment = mock(DeploymentProfileService.class);
        when(deployment.topology(any())).thenReturn(new DeploymentProfileService.Topology("aemaacs",
                "author", false, true, false, false, true, false, true, false, false, "prod", Map.of()));
        when(deployment.tierName()).thenReturn("author");
        slingSettings = mock(SlingSettingsService.class);
        when(slingSettings.getSlingId()).thenReturn("instance-1");
        sinks = mock(AuditSinkService.class);
        when(sinks.health()).thenReturn(List.of(Map.of("name", "jcr", "status", "PASS")));
        jobManager = mock(JobManager.class);
        when(jobManager.getScheduledJobs(anyString(), anyLong(), any())).thenReturn(List.of());
        retentionStatus = mock(RetentionStatus.class);
        auditWriteHealth = new AuditWriteHealth();
        quarantine = mock(QuarantineService.class);
        when(quarantine.sizeBytes()).thenReturn(2L * 1024 * 1024);
        when(settings.quarantineRetentionDays()).thenReturn(14);
        when(settings.quarantineMaxMegabytes()).thenReturn(64);

        // The service resolver answer for both the split probes and the audit probe.
        resolverFactory = mock(ResourceResolverFactory.class);
        when(resolverFactory.getServiceResourceResolver(any())).thenAnswer(invocation ->
                serviceResolver(true, "service-user"));

        userManager = mock(UserManager.class);
        Authorizable user = mock(Authorizable.class);
        when(userManager.getAuthorizable("admin")).thenReturn(user);
        adminGroup = mock(Group.class);
        when(adminGroup.isMember(user)).thenReturn(true);
        when(userManager.getAuthorizable("jm-admins")).thenReturn(adminGroup);

        context.registerService(JobManagerSettings.class, settings);
        context.registerService(RoleResolver.class, roleResolver);
        context.registerService(ConsoleContext.class, console);
        context.registerService(ResourceResolverFactory.class, resolverFactory, Map.of("service.ranking", 1000));
        context.registerService(ConsoleHealthService.class, health);
        context.registerService(QueueHealthService.class, queues);
        context.registerService(ReadinessService.class, mock(ReadinessService.class));
        context.registerService(TopicCatalog.class, catalog);
        context.registerService(EnvironmentIdentity.class, environment());
        context.registerService(DeploymentProfileService.class, deployment);
        context.registerService(SlingSettingsService.class, slingSettings, Map.of("service.ranking", 1000));
        context.registerService(AuditSinkService.class, sinks);
        context.registerService(JobManager.class, jobManager);
        context.registerService(RetentionStatus.class, retentionStatus);
        context.registerService(AuditWriteHealth.class, auditWriteHealth);
        context.registerService(QuarantineService.class, quarantine);
        context.addModelsForClasses(DiagnosticsModel.class);
    }

    @Test
    void theReportNamesEverySectionAndTheRoleDerivation() throws Exception {
        when(roleResolver.groupsOf(any(), any())).thenReturn(Set.of("jm-admins"));
        MockSlingHttpServletRequest request = request();

        DiagnosticsModel model = request.adaptTo(DiagnosticsModel.class);

        assertNotNull(model);
        assertEquals(200, context.response().getStatus());
        Map<String, Object> data = model.getData();
        assertEquals(Set.of("generatedAt", "instanceId", "version", "user", "serviceUser", "csrf",
                        "jobManager", "topics", "audit", "sinks", "health", "queue", "retention",
                        "quarantine",
                        "settings", "settingsKeys", "redaction", "queryHints", "checks"),
                data.keySet());
        assertEquals("instance-1", data.get("instanceId"));

        @SuppressWarnings("unchecked")
        Map<String, Object> user = (Map<String, Object>) data.get("user");
        assertEquals("admin", user.get("role"));
        assertTrue(user.get("derivation").toString().contains("member of 'jm-admins'"),
                user.get("derivation").toString());

        @SuppressWarnings("unchecked")
        Map<String, Object> serviceUser = (Map<String, Object>) data.get("serviceUser");
        assertEquals(Boolean.TRUE, serviceUser.get("allResolved"));

        @SuppressWarnings("unchecked")
        Map<String, Object> audit = (Map<String, Object>) data.get("audit");
        @SuppressWarnings("unchecked")
        Map<String, Object> probe = (Map<String, Object>) audit.get("probe");
        assertEquals("PASS", probe.get("status"));
        assertEquals("session.hasPermission(ADD_NODE|SET_PROPERTY)", probe.get("method"));

        @SuppressWarnings("unchecked")
        Map<String, Object> queue = (Map<String, Object>) data.get("queue");
        assertEquals("PASS", queue.get("sloState"));
        assertEquals(0, queue.get("queues"));
        assertEquals(Boolean.TRUE, queue.get("stale"));
        assertEquals(5_000L, queue.get("ageMs"));

        @SuppressWarnings("unchecked")
        Map<String, Object> retention = (Map<String, Object>) data.get("retention");
        assertEquals("0 30 3 * * ?", retention.get("cron"));
        assertEquals(Boolean.TRUE, retention.get("cronValid"));
        assertEquals(Boolean.FALSE, retention.get("schedulePresent"));
        assertEquals(AuditRetentionJobExecutor.JOB_TOPIC, retention.get("topic"));
        assertTrue(((List<?>) data.get("settingsKeys")).contains("auditRetentionCron"));
        assertTrue(((List<?>) data.get("settingsKeys")).contains("quarantineRetentionDays"));
        assertTrue(((List<?>) data.get("settingsKeys")).contains("quarantineMaxMegabytes"));

        @SuppressWarnings("unchecked")
        Map<String, Object> quarantineBody = (Map<String, Object>) data.get("quarantine");
        assertEquals(14, quarantineBody.get("retentionDays"));
        assertEquals(64, quarantineBody.get("maxMegabytes"));
        assertEquals(64L * 1024 * 1024, quarantineBody.get("maxBytes"));
        assertEquals(2L * 1024 * 1024, quarantineBody.get("sizeBytes"));
        assertEquals(3.1, ((Number) quarantineBody.get("percentUsed")).doubleValue(), 0.0001);

        @SuppressWarnings("unchecked")
        Map<String, Object> settingsBody = (Map<String, Object>) data.get("settings");
        assertEquals("custom", settingsBody.get("defaultScope"));
        assertEquals(Boolean.TRUE, settingsBody.get("environment.configured"));
        assertEquals(14, settingsBody.get("quarantineRetentionDays"));
        assertEquals(64, settingsBody.get("quarantineMaxMegabytes"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> checks = (List<Map<String, Object>>) data.get("checks");
        assertTrue(checks.stream().anyMatch(row -> "csrf".equals(row.get("id"))
                && "SKIP".equals(row.get("status"))), "a check that verified nothing must not say PASS");
        assertTrue(checks.stream().anyMatch(row -> "topics".equals(row.get("id"))
                && "PASS".equals(row.get("status"))));
    }

    @Test
    void theReadServiceProbeChecksOwnershipNotTheDeniedConfRoot() throws Exception {
        when(resolverFactory.getServiceResourceResolver(any())).thenAnswer(invocation -> {
            Map<String, Object> auth = invocation.getArgument(0);
            return repoinitResolver(String.valueOf(auth.get(ResourceResolverFactory.SUBSERVICE)));
        });

        DiagnosticsModel model = request().adaptTo(DiagnosticsModel.class);

        @SuppressWarnings("unchecked")
        Map<String, Object> serviceUser = (Map<String, Object>) model.getData().get("serviceUser");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> probes = (List<Map<String, Object>>) serviceUser.get("probes");
        Map<String, Object> ownership = probes.stream()
                .filter(row -> "read".equals(row.get("role")) && "allow".equals(row.get("expected")))
                .findFirst().orElseThrow();
        assertEquals("/conf/aem-job-manager/ownership", ownership.get("path"),
                "repoinit allows read on ownership; everyone is denied read on the /conf root");
        assertTrue(probes.stream().noneMatch(row -> "/conf/aem-job-manager".equals(row.get("path"))),
                "no probe may expect a grant on the denied /conf/aem-job-manager root");
        Map<String, Object> quarantine = probes.stream()
                .filter(row -> "write".equals(row.get("role")) && "add_node".equals(row.get("action"))
                        && "allow".equals(row.get("expected")))
                .findFirst().orElseThrow();
        assertEquals("/var/aem-job-manager/quarantine/probe", quarantine.get("path"),
                "add_node on the parent path would test /var/aem-job-manager instead of quarantine");
        assertTrue(probes.stream().allMatch(row -> Boolean.TRUE.equals(row.get("ok"))),
                "every probe must match repoinit: " + probes);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> checks = (List<Map<String, Object>>) model.getData().get("checks");
        Map<String, Object> serviceUserCheck = checks.stream()
                .filter(row -> "serviceUser".equals(row.get("id"))).findFirst().orElseThrow();
        assertEquals("PASS", serviceUserCheck.get("status"));
    }

    @Test
    void theRetentionSectionCoversSuspendedMismatchedAndLastRunStates() {
        ScheduledJobInfo job = mock(ScheduledJobInfo.class);
        ScheduleInfo schedule = mock(ScheduleInfo.class);
        when(schedule.getExpression()).thenReturn("0 30 3 * * ?");
        when(job.getSchedules()).thenReturn(List.of(schedule));
        when(job.isSuspended()).thenReturn(false);
        when(job.getNextScheduledExecution()).thenReturn(new java.util.Date(1_800_000_000_000L));
        when(jobManager.getScheduledJobs(anyString(), anyLong(), any())).thenReturn(List.of(job));

        DiagnosticsModel model = request().adaptTo(DiagnosticsModel.class);
        Map<String, Object> retention = retentionOf(model);
        assertEquals(Boolean.TRUE, retention.get("schedulePresent"));
        assertEquals("0 30 3 * * ?", retention.get("scheduledCron"));
        assertEquals("2027-01-15T08:00:00Z", retention.get("nextScheduledExecution"));
        assertEquals("PASS", retentionStatusOf(model));

        when(retentionStatus.lastRun()).thenReturn(new RetentionStatus.Run(
                "RUNNING", "running", java.time.Instant.now().toString(), null));
        model = request().adaptTo(DiagnosticsModel.class);
        assertEquals("PASS", retentionStatusOf(model));
        assertTrue(String.valueOf(retentionDetailOf(model)).contains("in progress"));

        when(retentionStatus.lastRun()).thenReturn(
                new RetentionStatus.Run("PARTIAL", "sweep failed", "a", "b"));
        model = request().adaptTo(DiagnosticsModel.class);
        assertEquals("WARN", retentionStatusOf(model), "a partial run must not claim success");
        assertEquals("sweep failed", retentionOf(model).get("lastMessage"));

        when(job.isSuspended()).thenReturn(true);
        model = request().adaptTo(DiagnosticsModel.class);
        assertEquals("FAIL", retentionStatusOf(model));

        when(job.isSuspended()).thenReturn(false);
        when(schedule.getExpression()).thenReturn("0 0 1 * * ?");
        model = request().adaptTo(DiagnosticsModel.class);
        assertEquals("WARN", retentionStatusOf(model));

        when(jobManager.getScheduledJobs(anyString(), anyLong(), any())).thenReturn(List.of());
        model = request().adaptTo(DiagnosticsModel.class);
        assertEquals("FAIL", retentionStatusOf(model));
    }

    @Test
    void durableAuditWriteHealthIsReportedAndRecovers() {
        DiagnosticsModel fresh = request().adaptTo(DiagnosticsModel.class);
        assertEquals("UNKNOWN", writeHealthOf(fresh).get("outcome"),
                "a fresh instance is not green");
        assertEquals("UNKNOWN", checkStatus(fresh, "auditWrite"));

        auditWriteHealth.recordFailure(
                "AccessDeniedException: /var/aem-job-manager/audit password=secret");

        DiagnosticsModel failed = request().adaptTo(DiagnosticsModel.class);
        Map<String, Object> write = writeHealthOf(failed);
        assertEquals("FAIL", write.get("outcome"));
        assertFalse(String.valueOf(write.get("lastError")).contains("secret"));
        assertEquals("FAIL", checkStatus(failed, "auditWrite"));

        auditWriteHealth.recordSuccess();
        DiagnosticsModel recovered = request().adaptTo(DiagnosticsModel.class);
        assertEquals("PASS", writeHealthOf(recovered).get("outcome"));
        assertEquals("PASS", checkStatus(recovered, "auditWrite"));
    }

    @Test
    void aBrokenQuarantineStoreDegradesOnlyItsDiagnosticsBlock() {
        when(quarantine.sizeBytes()).thenThrow(new IllegalStateException("tree unreadable"));

        DiagnosticsModel model = request().adaptTo(DiagnosticsModel.class);

        assertEquals(200, context.response().getStatus());
        Map<String, Object> block = quarantineOf(model);
        assertNull(block.get("sizeBytes"));
        assertNull(block.get("percentUsed"));
        assertEquals(64L * 1024 * 1024, block.get("maxBytes"), "the ceiling still explains the block");
        assertEquals(14, block.get("retentionDays"));
        assertEquals("IllegalStateException", block.get("error"));
        assertNotNull(model.getData().get("health"), "the rest of the report still renders");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> writeHealthOf(DiagnosticsModel model) {
        Map<String, Object> audit = (Map<String, Object>) model.getData().get("audit");
        return (Map<String, Object>) audit.get("writeHealth");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> quarantineOf(DiagnosticsModel model) {
        return (Map<String, Object>) model.getData().get("quarantine");
    }

    private static String checkStatus(DiagnosticsModel model, String id) {
        return String.valueOf(retentionCheckFor(model, id).get("status"));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> retentionCheckFor(DiagnosticsModel model, String id) {
        List<Map<String, Object>> checks = (List<Map<String, Object>>) model.getData().get("checks");
        return checks.stream().filter(row -> id.equals(row.get("id"))).findFirst().orElseThrow();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> retentionOf(DiagnosticsModel model) {
        return (Map<String, Object>) model.getData().get("retention");
    }

    private static Map<String, Object> retentionCheck(DiagnosticsModel model) {
        return retentionCheckFor(model, "retention");
    }

    private static String retentionStatusOf(DiagnosticsModel model) {
        return String.valueOf(retentionCheck(model).get("status"));
    }

    private static Object retentionDetailOf(DiagnosticsModel model) {
        return retentionCheck(model).get("detail");
    }

    /** The effective repoinit ACLs for each subservice, so all probes can agree. */
    private static ResourceResolver repoinitResolver(String subservice) throws Exception {
        ResourceResolver resolver = mock(ResourceResolver.class);
        when(resolver.getUserID()).thenReturn("user-" + subservice);
        Session session = mock(Session.class);
        when(session.hasPermission(anyString(), anyString())).thenAnswer(invocation -> {
            String path = invocation.getArgument(0);
            String action = invocation.getArgument(1);
            boolean read = Session.ACTION_READ.equals(action);
            boolean auditTree = path.startsWith(ReadinessService.AUDIT_PATH);
            return switch (subservice) {
                case "read" -> read && "/conf/aem-job-manager/ownership".equals(path);
                case "write" -> (Session.ACTION_ADD_NODE.equals(action)
                        && path.startsWith("/var/aem-job-manager/quarantine/"))
                        || (Session.ACTION_SET_PROPERTY.equals(action)
                        && "/var/aem-job-manager/elevation".equals(path));
                case "audit" -> !Session.ACTION_REMOVE.equals(action) && auditTree;
                case "retention" -> Session.ACTION_REMOVE.equals(action) && auditTree;
                default -> false;
            };
        });
        when(resolver.adaptTo(Session.class)).thenReturn(session);
        return resolver;
    }

    @Test
    void aNonAdministratorIsRefusedWith403AndNoSections() throws Exception {
        when(console.capabilities(any())).thenReturn(
                new JobDtos.Capabilities("viewer", true, false, false, false, false, false,
                        true, false, null));

        DiagnosticsModel model = request().adaptTo(DiagnosticsModel.class);

        assertEquals(403, context.response().getStatus());
        assertEquals("FORBIDDEN", errorCode(model.getData()));
        verify(sinks, never()).health();
        verify(quarantine, never()).sizeBytes();
    }

    @Test
    void aDeniedAuditProbeFailsTheCheckAndNamesTheGrantItNeeds() throws Exception {
        when(resolverFactory.getServiceResourceResolver(any()))
                .thenAnswer(invocation -> serviceResolver(false, "audit-user"));

        DiagnosticsModel model = request().adaptTo(DiagnosticsModel.class);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> checks = (List<Map<String, Object>>) model.getData().get("checks");
        Map<String, Object> audit = checks.stream()
                .filter(row -> "auditProbe".equals(row.get("id"))).findFirst().orElseThrow();
        assertEquals("FAIL", audit.get("status"));
        assertTrue(audit.get("fix").toString().contains(ReadinessService.AUDIT_PATH));
    }

    @Test
    void aResolverThatCannotBeOpenedIsAFailedSubserviceRowNotASilentFallback() throws Exception {
        org.mockito.Mockito.doThrow(new LoginException("no mapping"))
                .when(resolverFactory).getServiceResourceResolver(any());

        DiagnosticsModel model = request().adaptTo(DiagnosticsModel.class);

        assertEquals(200, context.response().getStatus());
        @SuppressWarnings("unchecked")
        Map<String, Object> serviceUser = (Map<String, Object>) model.getData().get("serviceUser");
        assertEquals(Boolean.FALSE, serviceUser.get("allResolved"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> split = (List<Map<String, Object>>) serviceUser.get("split");
        assertEquals(Boolean.FALSE, split.get(0).get("resolved"));
        assertEquals("LoginException", split.get(0).get("error"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> probes = (List<Map<String, Object>>) serviceUser.get("probes");
        assertEquals(Boolean.FALSE, probes.get(0).get("ok"));
        assertEquals("LoginException", probes.get(0).get("error"));

        @SuppressWarnings("unchecked")
        Map<String, Object> audit = (Map<String, Object>) model.getData().get("audit");
        @SuppressWarnings("unchecked")
        Map<String, Object> probe = (Map<String, Object>) audit.get("probe");
        assertEquals("FAIL", probe.get("status"));
        assertTrue(probe.get("detail").toString().contains("LoginException"));
    }

    @Test
    void aFailingProbePermissionCheckIsReportedAsDenyWithTheExpectedRow() throws Exception {
        ResourceResolver resolver = mock(ResourceResolver.class);
        Session session = mock(Session.class);
        when(session.hasPermission(anyString(), anyString())).thenReturn(false);
        when(resolver.adaptTo(Session.class)).thenReturn(session);
        when(resolver.getUserID()).thenReturn("service-user");
        when(resolverFactory.getServiceResourceResolver(any())).thenReturn(resolver);

        DiagnosticsModel model = request().adaptTo(DiagnosticsModel.class);

        @SuppressWarnings("unchecked")
        Map<String, Object> serviceUser = (Map<String, Object>) model.getData().get("serviceUser");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> probes = (List<Map<String, Object>>) serviceUser.get("probes");
        Map<String, Object> readProbe = probes.stream()
                .filter(row -> "read".equals(row.get("role"))).findFirst().orElseThrow();
        assertEquals("deny", readProbe.get("actual"));
        assertEquals("deny", readProbe.get("expected"));
        assertTrue(readProbe.containsKey("ok"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> checks = (List<Map<String, Object>>) model.getData().get("checks");
        Map<String, Object> serviceUserCheck = checks.stream()
                .filter(row -> "serviceUser".equals(row.get("id"))).findFirst().orElseThrow();
        assertEquals("FAIL", serviceUserCheck.get("status"),
                "resolved subservices are not a PASS when the effective-permission probes fail");
    }

    @Test
    void aBrokenCatalogAndQueueBoardDegradeTheirSectionsWithoutFailingTheReport() throws Exception {
        when(catalog.topics()).thenThrow(new IllegalStateException("catalog down"));
        when(queues.board()).thenThrow(new IllegalStateException("queue api down"));

        DiagnosticsModel model = request().adaptTo(DiagnosticsModel.class);

        assertEquals(200, context.response().getStatus());
        @SuppressWarnings("unchecked")
        Map<String, Object> topics = (Map<String, Object>) model.getData().get("topics");
        assertEquals("IllegalStateException", topics.get("error"));
        assertEquals(0, topics.get("catalogSize"));
        @SuppressWarnings("unchecked")
        Map<String, Object> queue = (Map<String, Object>) model.getData().get("queue");
        assertEquals("UNKNOWN", queue.get("sloState"));
        assertEquals("IllegalStateException", queue.get("error"));
    }

    @Test
    void aJobManagerWhoseStatisticsThrowIsReportedInTheBlockWithoutFailingTheReport() throws Exception {
        when(jobManager.getStatistics()).thenThrow(new IllegalStateException("no statistics"));

        DiagnosticsModel model = request().adaptTo(DiagnosticsModel.class);

        @SuppressWarnings("unchecked")
        Map<String, Object> body = (Map<String, Object>) model.getData().get("jobManager");
        assertEquals(Boolean.TRUE, body.get("available"));
        assertEquals("IllegalStateException", body.get("statisticsError"));
    }

    @Test
    void anUnexpectedFailureInsideTheReportBecomesA500NotAHalfBuiltBody() throws Exception {
        when(health.report()).thenThrow(new IllegalStateException("health exploded"));

        DiagnosticsModel model = request().adaptTo(DiagnosticsModel.class);

        assertEquals(500, context.response().getStatus());
        assertEquals("INTERNAL_ERROR", errorCode(model.getData()));
    }

    @Test
    void aMissingSlingIdAndAnUnreadableBundleVersionFallBackToUnknown() throws Exception {
        when(slingSettings.getSlingId()).thenReturn("  ");

        DiagnosticsModel model = request().adaptTo(DiagnosticsModel.class);

        assertEquals("unknown", model.getData().get("instanceId"));
        assertEquals("unknown", model.getData().get("version"),
                "outside OSGi the bundle version cannot be read, and the report says so");
    }

    @Test
    void aGroupThatCannotBeResolvedIsNotAMembership() throws Exception {
        when(userManager.getAuthorizable(anyString())).thenThrow(new RepositoryException("denied"));

        DiagnosticsModel model = request().adaptTo(DiagnosticsModel.class);

        @SuppressWarnings("unchecked")
        Map<String, Object> user = (Map<String, Object>) model.getData().get("user");
        assertTrue(user.get("derivation").toString().contains("built-in admin user"),
                "the admin derivation is stated, not guessed: " + user.get("derivation"));
        @SuppressWarnings("unchecked")
        Map<String, Object> groups = (Map<String, Object>) user.get("groups");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> adminRows = (List<Map<String, Object>>) groups.get("admin");
        assertEquals(Boolean.FALSE, adminRows.get(0).get("member"));
    }

    @Test
    void theAdminGateNamesWhatTheReportWouldHaveDisclosed() {
        ApiException failure = org.junit.jupiter.api.Assertions.assertThrows(ApiException.class,
                () -> DiagnosticsModel.requireAdmin(
                        new JobDtos.Capabilities("operator", true, true, true, false, true, false, true, true, null)));
        assertEquals(403, failure.status());
        assertTrue(failure.getMessage().contains("administrator role"), failure.getMessage());
        assertTrue(failure.getMessage().contains("service user"), failure.getMessage());
        assertTrue(failure.getMessage().contains("audit path"), failure.getMessage());

        assertEquals(403, org.junit.jupiter.api.Assertions.assertThrows(ApiException.class,
                () -> DiagnosticsModel.requireAdmin(null)).status(),
                "no capabilities is nobody, and nobody may read the diagnostics");
    }

    // --- the remaining membership and probe arms -------------------------------------------------

    @Test
    void aUserWhoIsNotTheBuiltInAdminIsNamedAndTheirMissingMembershipIsAReason() throws Exception {
        when(settings.viewerGroups()).thenReturn(Set.of("jm-viewers"));
        Authorizable bob = mock(Authorizable.class);
        when(userManager.getAuthorizable("bob")).thenReturn(bob);
        Authorizable viewers = mock(Authorizable.class);
        when(userManager.getAuthorizable("jm-viewers")).thenReturn(viewers);
        when(bob.memberOf()).thenReturn(java.util.Collections.emptyIterator());

        DiagnosticsModel model = request("bob").adaptTo(DiagnosticsModel.class);

        assertEquals(200, context.response().getStatus());
        @SuppressWarnings("unchecked")
        Map<String, Object> user = (Map<String, Object>) model.getData().get("user");
        assertEquals("bob", user.get("id"));
        assertTrue(user.get("derivation").toString().contains("no configured group matched"),
                "an empty derivation must say why it is empty: " + user.get("derivation"));
        @SuppressWarnings("unchecked")
        Map<String, Object> groups = (Map<String, Object>) user.get("groups");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> viewerRows = (List<Map<String, Object>>) groups.get("viewer");
        assertEquals(Boolean.FALSE, viewerRows.get(0).get("member"),
                "a group that is not actually a Group is not a membership");
    }

    @Test
    void membershipIsAlsoFoundThroughAParentGroup() throws Exception {
        when(settings.operatorGroups()).thenReturn(Set.of("jm-operators"));
        when(roleResolver.groupsOf(any(), any())).thenReturn(Set.of("jm-operators"));
        Authorizable bob = mock(Authorizable.class);
        when(userManager.getAuthorizable("bob")).thenReturn(bob);
        Group operators = mock(Group.class);
        when(userManager.getAuthorizable("jm-operators")).thenReturn(operators);
        Group parent = mock(Group.class);
        when(bob.memberOf()).thenAnswer(invocation -> List.of(parent).iterator());
        when(operators.isMember(bob)).thenReturn(false);
        when(operators.isMember(parent)).thenReturn(true);

        DiagnosticsModel model = request("bob").adaptTo(DiagnosticsModel.class);

        @SuppressWarnings("unchecked")
        Map<String, Object> user = (Map<String, Object>) model.getData().get("user");
        @SuppressWarnings("unchecked")
        Map<String, Object> groups = (Map<String, Object>) user.get("groups");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) groups.get("operator");
        assertEquals(Boolean.TRUE, rows.get(0).get("member"),
                "a nested group membership is still a membership");
        assertTrue(user.get("derivation").toString().contains("jm-operators"), user.get("derivation").toString());
    }

    @Test
    void anUnknownEffectiveUserIsNotAMemberOfAnything() throws Exception {
        Authorizable bob = mock(Authorizable.class);
        when(bob.memberOf()).thenReturn(java.util.Collections.emptyIterator());
        String user = "admin";
        when(userManager.getAuthorizable(user)).thenReturn(null);

        DiagnosticsModel model = request().adaptTo(DiagnosticsModel.class);

        @SuppressWarnings("unchecked")
        Map<String, Object> body = (Map<String, Object>) model.getData().get("user");
        @SuppressWarnings("unchecked")
        Map<String, Object> groups = (Map<String, Object>) body.get("groups");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) groups.get("admin");
        assertEquals(Boolean.FALSE, rows.get(0).get("member"));
    }

    @Test
    void aBlankOrMissingGroupNameIsNotAMembership() throws Exception {
        when(settings.adminGroups()).thenReturn(new java.util.HashSet<>(
                java.util.Arrays.asList("jm-admins", "", null)));

        DiagnosticsModel model = request().adaptTo(DiagnosticsModel.class);

        @SuppressWarnings("unchecked")
        Map<String, Object> user = (Map<String, Object>) model.getData().get("user");
        @SuppressWarnings("unchecked")
        Map<String, Object> groups = (Map<String, Object>) user.get("groups");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) groups.get("admin");
        assertEquals(3, rows.size(), "every configured name is reported, even an unusable one");
        assertEquals(Boolean.FALSE, rows.get(0).get("member"),
                "a blank group name must not resolve to a membership");
    }

    @Test
    void aMissingUserManagerMeansNoMembershipIsClaimed() throws Exception {
        Resource resource = context.create().resource("/content/api/diagnostics-resolverless",
                "sling:resourceType", ApiResources.DIAGNOSTICS);
        // A resolver that cannot adapt to a UserManager must not make every group look unreadable.
        ResourceResolver resolver = mock(ResourceResolver.class, AdditionalAnswers.delegatesTo(
                context.resourceResolver()));
        when(resolver.getUserID()).thenReturn("admin");
        when(resolver.adaptTo(UserManager.class)).thenReturn(null);

        DiagnosticsModel model = request(resolver, resource).adaptTo(DiagnosticsModel.class);

        assertEquals(200, context.response().getStatus());
        @SuppressWarnings("unchecked")
        Map<String, Object> user = (Map<String, Object>) model.getData().get("user");
        @SuppressWarnings("unchecked")
        Map<String, Object> groups = (Map<String, Object>) user.get("groups");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) groups.get("admin");
        assertEquals(Boolean.FALSE, rows.get(0).get("member"));
    }

    @Test
    void aSessionThatCannotBeReadIsADeniedProbeWithNoPermissionClaimed() throws Exception {
        ResourceResolver resolver = mock(ResourceResolver.class);
        when(resolver.getUserID()).thenReturn("service-user");
        when(resolver.adaptTo(Session.class)).thenReturn(null);
        when(resolverFactory.getServiceResourceResolver(any())).thenReturn(resolver);

        DiagnosticsModel model = request().adaptTo(DiagnosticsModel.class);

        @SuppressWarnings("unchecked")
        Map<String, Object> serviceUser = (Map<String, Object>) model.getData().get("serviceUser");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> probes = (List<Map<String, Object>>) serviceUser.get("probes");
        assertTrue(probes.stream().allMatch(row -> "deny".equals(row.get("actual"))),
                "no session is no permission: " + probes);

        @SuppressWarnings("unchecked")
        Map<String, Object> audit = (Map<String, Object>) model.getData().get("audit");
        @SuppressWarnings("unchecked")
        Map<String, Object> probe = (Map<String, Object>) audit.get("probe");
        assertEquals("FAIL", probe.get("status"), "a probe that could not run cannot claim a PASS");
    }

    @Test
    void theAuditProbeNeedsBothTheAddNodeAndTheSetPropertyGrant() throws Exception {
        ResourceResolver resolver = mock(ResourceResolver.class);
        when(resolver.getUserID()).thenReturn("audit-user");
        Session session = mock(Session.class);
        when(session.hasPermission(ReadinessService.AUDIT_PATH + "/probe",
                Session.ACTION_ADD_NODE)).thenReturn(true);
        when(session.hasPermission(ReadinessService.AUDIT_PATH,
                Session.ACTION_SET_PROPERTY)).thenReturn(false);
        when(resolver.adaptTo(Session.class)).thenReturn(session);
        when(resolverFactory.getServiceResourceResolver(any())).thenReturn(resolver);

        DiagnosticsModel model = request().adaptTo(DiagnosticsModel.class);

        @SuppressWarnings("unchecked")
        Map<String, Object> audit = (Map<String, Object>) model.getData().get("audit");
        @SuppressWarnings("unchecked")
        Map<String, Object> probe = (Map<String, Object>) audit.get("probe");
        assertEquals("FAIL", probe.get("status"),
                "add_node without set_property cannot append a record, so the probe must fail");
    }

    @Test
    void aQueueBoardWithNoAgeReportsNoAgeRatherThanANegativeOne() throws Exception {
        when(queues.board()).thenReturn(new QueueHealthService.Board("2026-12-11T00:00:00Z", "NO_DATA",
                300_000L, 0, false, List.of(), List.of(), false, -1L, 180_000L, 0L));

        DiagnosticsModel model = request().adaptTo(DiagnosticsModel.class);

        @SuppressWarnings("unchecked")
        Map<String, Object> queue = (Map<String, Object>) model.getData().get("queue");
        assertEquals(null, queue.get("ageMs"), "an unknown age is null, not a negative number");
    }

    @Test
    void aJobManagerWithoutStatisticsReportsEmptyCountersInsteadOfZeros() throws Exception {
        when(jobManager.getStatistics()).thenReturn(null);

        DiagnosticsModel model = request().adaptTo(DiagnosticsModel.class);

        @SuppressWarnings("unchecked")
        Map<String, Object> body = (Map<String, Object>) model.getData().get("jobManager");
        assertEquals(Boolean.TRUE, body.get("available"));
        assertEquals(null, body.get("queued"), "no statistics is unknown, not zero queued");
        assertEquals(null, body.get("active"));
        assertEquals(null, body.get("startTime"));
    }

    @Test
    void theVersionIsReadFromTheBundleWhenOneIsAvailable() throws Exception {
        org.osgi.framework.Bundle bundle = mock(org.osgi.framework.Bundle.class);
        when(bundle.getVersion()).thenReturn(new org.osgi.framework.Version(2, 0, 0));

        try (org.mockito.MockedStatic<org.osgi.framework.FrameworkUtil> framework =
                     org.mockito.Mockito.mockStatic(org.osgi.framework.FrameworkUtil.class,
                             org.mockito.Mockito.CALLS_REAL_METHODS)) {
            framework.when(() -> org.osgi.framework.FrameworkUtil.getBundle(DiagnosticsModel.class))
                    .thenReturn(bundle);

            java.lang.reflect.Method version = DiagnosticsModel.class
                    .getDeclaredMethod("version");
            version.setAccessible(true);
            assertEquals("2.0.0", version.invoke(new DiagnosticsModel()));
        }
    }

    // --- harness --------------------------------------------------------------------------------

    private MockSlingHttpServletRequest request() {
        return request("admin");
    }

    private MockSlingHttpServletRequest request(String userId) {
        String path = "/content/api/diagnostics-" + (pathCounter++);
        Resource resource = context.create().resource(path,
                "sling:resourceType", ApiResources.DIAGNOSTICS);
        ResourceResolver delegate = context.resourceResolver();
        ResourceResolver resolver = mock(ResourceResolver.class, AdditionalAnswers.delegatesTo(delegate));
        when(resolver.getUserID()).thenReturn(userId);
        when(resolver.adaptTo(UserManager.class)).thenReturn(userManager);
        return request(resolver, resource);
    }

    /** A request over the given resolver, carrying the script-variable attributes Sling binds. */
    private MockSlingHttpServletRequest request(ResourceResolver resolver, Resource resource) {
        MockSlingHttpServletRequest original = context.request();
        MockSlingHttpServletRequest request = new MockSlingHttpServletRequest(resolver,
                context.bundleContext());
        Enumeration<String> attributes = original.getAttributeNames();
        while (attributes.hasMoreElements()) {
            String name = attributes.nextElement();
            request.setAttribute(name, original.getAttribute(name));
        }
        request.setResource(resource);
        return request;
    }

    /** A service resolver whose JCR session answers the permission probes. */
    private static ResourceResolver serviceResolver(boolean allowed, String userId) throws Exception {
        ResourceResolver resolver = mock(ResourceResolver.class);
        when(resolver.getUserID()).thenReturn(userId);
        Session session = mock(Session.class);
        when(session.hasPermission(anyString(), anyString())).thenReturn(allowed);
        when(resolver.adaptTo(Session.class)).thenReturn(session);
        return resolver;
    }

    private static String errorCode(Map<String, Object> data) {
        @SuppressWarnings("unchecked")
        Map<String, Object> error = (Map<String, Object>) data.get("error");
        return error == null ? null : String.valueOf(error.get("code"));
    }

    private static JobDtos.Capabilities admin() {
        return new JobDtos.Capabilities("admin", true, true, true, true, true, true, false, true, null);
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

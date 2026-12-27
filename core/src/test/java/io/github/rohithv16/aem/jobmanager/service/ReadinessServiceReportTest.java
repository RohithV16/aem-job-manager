package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.service.impl.ReadinessServiceImpl;
import io.github.rohithv16.aem.jobmanager.audit.AuditRetentionJobExecutor;
import io.github.rohithv16.aem.jobmanager.audit.AuditSinkService;
import io.github.rohithv16.aem.jobmanager.audit.RetentionStatus;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.apache.jackrabbit.api.security.user.Authorizable;
import org.apache.jackrabbit.api.security.user.Group;
import org.apache.jackrabbit.api.security.user.UserManager;
import org.apache.sling.api.resource.LoginException;
import org.apache.sling.api.resource.Resource;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.apache.sling.api.resource.ValueMap;
import org.apache.sling.event.jobs.JobManager;
import org.apache.sling.event.jobs.ScheduleInfo;
import org.apache.sling.event.jobs.ScheduledJobInfo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.jcr.RepositoryException;
import javax.jcr.Session;
import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The readiness doctor's verdicts. Each check must be able to say FAIL, WARN, SKIP and PASS, and
 * the report's own status is the worst row - a doctor that cannot fail is decoration.
 */
class ReadinessServiceReportTest {

    private ReadinessService service;
    private JobManagerSettings settings;
    private EnvironmentIdentity environment;
    private DeploymentProfileService deployment;
    private TopicCatalog catalog;
    private OwnershipRegistry ownership;
    private ResourceResolverFactory resolverFactory;
    private ResourceResolver resolver;

    @BeforeEach
    void setUp() throws Exception {
        settings = mock(JobManagerSettings.class);
        when(settings.readSubservice()).thenReturn("read");
        when(settings.auditSubservice()).thenReturn("audit");
        when(settings.topicPrefixes()).thenReturn(Set.of("com/acme"));
        when(settings.topicPrefixesAbsent()).thenReturn(false);
        when(settings.auditRetentionCron()).thenReturn("0 30 3 * * ?");
        when(settings.auditRetentionCronValid()).thenReturn(true);

        environment = mock(EnvironmentIdentity.class);
        when(environment.current()).thenReturn(EnvironmentIdentity.of("Production"));

        deployment = mock(DeploymentProfileService.class);
        when(deployment.tierName()).thenReturn("author");
        when(deployment.topology(any())).thenReturn(new DeploymentProfileService.Topology("aemaacs",
                "author", false, true, false, false, true, false, true, false, false, "prod", Map.of()));

        catalog = mock(TopicCatalog.class);
        when(catalog.allCustomTopics()).thenReturn(List.of("com/acme/import"));
        when(catalog.handlersKnown()).thenReturn(false);
        when(catalog.handlerTopics()).thenReturn(Set.of());

        ownership = mock(OwnershipRegistry.class);
        when(ownership.conflicts()).thenReturn(List.of());
        when(ownership.unsupportedPatterns()).thenReturn(List.of());
        when(ownership.rules()).thenReturn(List.of());

        UserManager userManager = mock(UserManager.class);
        Authorizable group = mock(Group.class);
        when(userManager.getAuthorizable("viewers")).thenReturn(group);

        Session session = mock(Session.class);
        when(session.hasPermission(anyString(), anyString())).thenReturn(true);

        resolver = mock(ResourceResolver.class);
        when(resolver.adaptTo(UserManager.class)).thenReturn(userManager);
        when(resolver.adaptTo(Session.class)).thenReturn(session);
        when(resolver.getUserID()).thenReturn("service-user");

        resolverFactory = mock(ResourceResolverFactory.class);
        when(resolverFactory.getServiceResourceResolver(any())).thenReturn(resolver);

        service = new ReadinessServiceImpl();
        set("settings", settings);
        set("environment", environment);
        set("deployment", deployment);
        set("catalog", catalog);
        set("ownership", ownership);
        set("resolverFactory", resolverFactory);
    }

    @Test
    void anAuthorConsoleWithNoViewerGroupFailsAndSaysSo() {
        ReadinessService.Report report = service.report(null);

        assertEquals("FAIL", report.status());
        assertTrue(report.fail() > 0);
        ReadinessService.Check groups = check(report, "groups");
        assertEquals("FAIL", groups.status());
        assertTrue(groups.detail().contains("viewerGroups"), groups.detail());
    }

    @Test
    void aResolvableConfiguredGroupIsAVerifiablePass() {
        when(settings.viewerGroups()).thenReturn(Set.of("viewers"));
        when(settings.operatorGroups()).thenReturn(Set.of("viewers"));
        when(settings.adminGroups()).thenReturn(Set.of("viewers"));

        ReadinessService.Report report = service.report(null);

        ReadinessService.Check groups = check(report, "groups");
        assertEquals("PASS", groups.status());
        assertTrue(groups.detail().contains("configured group(s) resolve"), groups.detail());
        assertTrue(groups.detail().contains("creates none"), groups.detail());
    }

    @Test
    void anOperatorOnlyConfigurationIsAWarnNotTheAllEmptyFailure() throws Exception {
        when(settings.operatorGroups()).thenReturn(Set.of("operators"));
        UserManager userManager = mock(UserManager.class);
        when(userManager.getAuthorizable("operators")).thenReturn(mock(Group.class));
        when(resolver.adaptTo(UserManager.class)).thenReturn(userManager);

        ReadinessService.Check groups = check(service.report(null), "groups");

        assertEquals("WARN", groups.status());
        assertTrue(groups.detail().contains("no viewer group"), groups.detail());
        assertTrue(groups.detail().contains("operators and administrators can still read"),
                groups.detail());
    }

    @Test
    void malformedTopicRulesMakeTheGroupCheckFail() {
        when(settings.invalidTopicOperatorGroups()).thenReturn(List.of("com/acme:team-a"));

        ReadinessService.Check groups = check(service.report(null), "groups");

        assertEquals("FAIL", groups.status());
        assertTrue(groups.detail().contains("malformed"), groups.detail());
    }

    @Test
    void aMissingTopicOperatorGroupIsNamedAsAFailure() throws Exception {
        when(settings.viewerGroups()).thenReturn(Set.of("viewers"));
        when(settings.topicOperatorGroups()).thenReturn(
                Map.of("com/acme", Set.of("ghost-team")));
        UserManager userManager = mock(UserManager.class);
        when(userManager.getAuthorizable("viewers")).thenReturn(mock(Group.class));
        when(userManager.getAuthorizable("ghost-team")).thenReturn(null);
        when(resolver.adaptTo(UserManager.class)).thenReturn(userManager);

        ReadinessService.Check groups = check(service.report(null), "groups");

        assertEquals("FAIL", groups.status());
        assertTrue(groups.detail().contains("ghost-team"), groups.detail());
        assertTrue(groups.detail().contains("topicOperatorGroups"), groups.detail());
    }

    @Test
    void aConfiguredGroupThatDoesNotExistIsAFailNamingEveryMissingName() {
        when(settings.viewerGroups()).thenReturn(Set.of("viewers", "ghosts"));
        when(settings.operatorGroups()).thenReturn(Set.of("operators"));

        ReadinessService.Report report = service.report(null);

        ReadinessService.Check groups = check(report, "groups");
        assertEquals("FAIL", groups.status());
        assertTrue(groups.detail().contains("'ghosts'"), groups.detail());
        assertTrue(groups.detail().contains("'operators'"), groups.detail());
        assertTrue(groups.fix().contains("docs/security/access-control.md"), groups.fix());
    }

    @Test
    void aGroupThatCannotBeResolvedIsReportedWithItsExceptionType() throws Exception {
        when(settings.viewerGroups()).thenReturn(Set.of("viewers"));
        UserManager userManager = mock(UserManager.class);
        when(userManager.getAuthorizable(anyString())).thenThrow(new RepositoryException("denied"));
        when(resolver.adaptTo(UserManager.class)).thenReturn(userManager);

        ReadinessService.Check groups = check(service.report(null), "groups");

        assertEquals("FAIL", groups.status());
        assertTrue(groups.detail().contains("could not be resolved"), groups.detail());
    }

    @Test
    void anEmptyOperatorAndAdminListWithViewersConfiguredIsAWarnNotAFail() {
        when(settings.viewerGroups()).thenReturn(Set.of("viewers"));

        ReadinessService.Check groups = check(service.report(null), "groups");

        assertEquals("WARN", groups.status());
        assertTrue(groups.detail().contains("no operator group"), groups.detail());
        assertTrue(groups.detail().contains("no admin group"), groups.detail());
        assertTrue(groups.detail().contains("no role can stop"), groups.detail());
    }

    @Test
    void aPublishTierWithNoConfiguredGroupsIsSkippedRatherThanPassed() {
        when(deployment.tierName()).thenReturn("publish");

        ReadinessService.Check groups = check(service.report(null), "groups");

        assertEquals("SKIP", groups.status());
        assertTrue(groups.detail().contains("publish"), groups.detail());
        assertTrue(groups.detail().contains("admin, operator, viewer"), groups.detail());
    }

    @Test
    void aMissingUserManagerSkipsTheGroupCheckInsteadOfCountingNames() {
        when(settings.viewerGroups()).thenReturn(Set.of("viewers"));
        when(resolver.adaptTo(UserManager.class)).thenReturn(null);

        ReadinessService.Check groups = check(service.report(null), "groups");

        assertEquals("SKIP", groups.status());
        assertTrue(groups.detail().contains("UserManager is unavailable"), groups.detail());
    }

    @Test
    void anAuditUserThatCannotAddOrModifyIsAFail() throws Exception {
        Session session = mock(Session.class);
        when(session.hasPermission(eq(ReadinessService.AUDIT_PATH + "/probe"), anyString()))
                .thenReturn(false);
        when(resolver.adaptTo(Session.class)).thenReturn(session);

        ReadinessService.Check audit = check(service.report(null), "audit");

        assertEquals("FAIL", audit.status());
        assertTrue(audit.detail().contains(ReadinessService.AUDIT_PATH), audit.detail());
        assertTrue(audit.fix().contains("jcr:addChildNodes"), audit.fix());
        assertTrue(audit.fix().contains("jcr:modifyProperties"), audit.fix());
        assertFalse(audit.fix().contains("jcr:setProperties"), audit.fix());
    }

    @Test
    void aRepositoryExceptionDuringTheAuditProbeIsAFailNotAThrow() throws Exception {
        Session session = mock(Session.class);
        when(session.hasPermission(anyString(), anyString()))
                .thenThrow(new RepositoryException("no session"));
        when(resolver.adaptTo(Session.class)).thenReturn(session);

        assertEquals("FAIL", check(service.report(null), "audit").status());
    }

    @Test
    void aReadResolverThatCannotBeOpenedFailsTheServiceUserRowAndDegradesTheReport() throws Exception {
        when(resolverFactory.getServiceResourceResolver(any())).thenReturn(null);

        ReadinessService.Report report = service.report(null);

        ReadinessService.Check serviceUser = check(report, "serviceUser");
        assertEquals("FAIL", serviceUser.status());
        assertTrue(serviceUser.detail().contains("No service resolver"), serviceUser.detail());
        assertEquals("FAIL", check(report, "audit").status());
    }

    @Test
    void aServiceUserResolverThatResolvesIsAPassThatNamesTheLogin() {
        ReadinessService.Check serviceUser = check(service.report(null), "serviceUser");

        assertEquals("PASS", serviceUser.status());
        assertTrue(serviceUser.detail().contains("service-user"), serviceUser.detail());
    }

    @Test
    void anOwnershipConflictIsAFailAndAnUnsupportedPatternIsAWarn() {
        when(ownership.conflicts()).thenReturn(List.of("com/acme/* (a) vs com/acme/* (b)"));

        ReadinessService.Check conflict = check(service.report(null), "ownership");
        assertEquals("FAIL", conflict.status());
        assertTrue(conflict.detail().contains("com/acme/*"), conflict.detail());

        when(ownership.conflicts()).thenReturn(List.of());
        when(ownership.unsupportedPatterns()).thenReturn(List.of("com/acme/*/job (a)"));
        ReadinessService.Check unsupported = check(service.report(null), "ownership");
        assertEquals("WARN", unsupported.status());
        assertTrue(unsupported.detail().contains("not the last character"), unsupported.detail());

        when(ownership.unsupportedPatterns()).thenReturn(List.of());
        assertEquals("PASS", check(service.report(null), "ownership").status());
    }

    @Test
    void theEnvironmentRowDistinguishesUnresolvedUnconfiguredAndConfigured() {
        when(environment.current()).thenReturn(
                EnvironmentIdentity.of("$[env:AJM_ENV]"));
        ReadinessService.Check unresolved = check(service.report(null), "environment");
        assertEquals("FAIL", unresolved.status());
        assertTrue(unresolved.detail().contains("placeholder"), unresolved.detail());

        when(environment.current()).thenReturn(EnvironmentIdentity.of(""));
        ReadinessService.Check unconfigured = check(service.report(null), "environment");
        assertEquals("SKIP", unconfigured.status());
        assertTrue(unconfigured.detail().contains("No environment label"), unconfigured.detail());

        when(environment.current()).thenReturn(EnvironmentIdentity.of("Production"));
        assertEquals("PASS", check(service.report(null), "environment").status());
    }

    @Test
    void anUnprovableTopologyIsAWarnSoInstanceAdminLinksStayHidden() {
        when(deployment.topology(any())).thenReturn(new DeploymentProfileService.Topology("unknown",
                "author", false, false, false, false, false, false, false, false, false, "", Map.of()));

        ReadinessService.Check topology = check(service.report(null), "topology");

        assertEquals("WARN", topology.status());
        assertTrue(topology.detail().contains("unknown"), topology.detail());
    }

    @Test
    void aPrefixThatMatchesNoKnownTopicIsAWarnAndAFullMatchIsAPass() {
        when(catalog.allCustomTopics()).thenReturn(List.of("com/other/import"));

        ReadinessService.Check unmatched = check(service.report(null), "prefixes");
        assertEquals("WARN", unmatched.status());
        assertTrue(unmatched.detail().contains("com/acme"), unmatched.detail());

        when(catalog.allCustomTopics()).thenReturn(List.of("com/acme/import"));
        assertEquals("PASS", check(service.report(null), "prefixes").status());
    }

    @Test
    void aValidOrAbsentTopicMappingsConfigurationIsPassOrSkip() {
        when(settings.invalidTopicMappings()).thenReturn(List.of());
        when(settings.topicMappings()).thenReturn(new String[0]);
        assertEquals("SKIP", check(service.report(null), "topicMappings").status());

        when(settings.topicMappings()).thenReturn(new String[] {
                "com/acme/import|Import", "com/acme/alpha" });
        ReadinessService.Check valid = check(service.report(null), "topicMappings");
        assertEquals("PASS", valid.status());
        assertTrue(valid.detail().contains("2"), valid.detail());
    }

    @Test
    void aMalformedTopicMappingIsWarnedWithItsRawEntryAndAFixHint() {
        when(settings.invalidTopicMappings()).thenReturn(List.of("com/acme/import|Import|extra"));
        when(settings.topicMappings()).thenReturn(new String[] { "com/acme/alpha" });

        ReadinessService.Check mappings = check(service.report(null), "topicMappings");

        assertEquals("WARN", mappings.status());
        assertTrue(mappings.detail().contains("topicMappings"), mappings.detail());
        assertTrue(mappings.detail().contains("com/acme/import|Import|extra"), mappings.detail());
        assertTrue(mappings.fix().contains("topic|Label"), mappings.fix());
    }

    @Test
    void anAbsentPrefixKeyIsAWarnThatNamesTheKeyEvenWhenTopicsMatch() {
        when(settings.topicPrefixesAbsent()).thenReturn(true);

        ReadinessService.Check prefixes = check(service.report(null), "prefixes");

        assertEquals("WARN", prefixes.status());
        assertTrue(prefixes.detail().contains("topicPrefixes is not set"), prefixes.detail());
        assertTrue(prefixes.fix().contains("explicitly"), prefixes.fix());
    }

    @Test
    void aProbeThatCannotRunAtAllFailsAsOneReadinessRowInsteadOfThrowing() {
        when(deployment.tierName()).thenThrow(new IllegalStateException("bundle wiring is broken"));

        ReadinessService.Report report = service.report(null);

        assertEquals("FAIL", report.status());
        assertEquals(1, report.checks().size());
        assertEquals("readiness", report.checks().get(0).id());
        assertTrue(report.checks().get(0).detail().contains("bundle wiring is broken"));
        assertTrue(report.checks().get(0).fix().contains("AEM error log"));
    }

    @Test
    void theReportStatusIsTheWorstRowAndTheCountsAgreeWithIt() {
        when(settings.viewerGroups()).thenReturn(Set.of("viewers"));
        when(environment.current()).thenReturn(EnvironmentIdentity.of(""));

        ReadinessService.Report report = service.report(null);

        assertEquals("WARN", report.status(), "no FAIL row, one WARN row: the worst row wins");
        assertEquals(0, report.fail());
        assertTrue(report.warn() > 0);
        assertEquals(report.fail() == 0, report.healthy());
        assertTrue(report.checks().size() > 5);
    }

    @Test
    void theChecksCarryNoFixWhenNothingNeedsFixing() {
        when(settings.viewerGroups()).thenReturn(Set.of("viewers"));
        when(settings.operatorGroups()).thenReturn(Set.of("viewers"));
        when(settings.adminGroups()).thenReturn(Set.of("viewers"));

        ReadinessService.Report report = service.report(null);

        ReadinessService.Check groups = check(report, "groups");
        assertEquals("PASS", groups.status());
        assertNull(groups.fix());
    }

    // --- fixtures -------------------------------------------------------------------------------

    /**
     * The audit probe must fail, not NPE, when the audit service user cannot log in. This is the
     * branch Sonar's symbolic execution reads as unreachable; here it is a two-line fact.
     */
    @Test
    void aFailedAuditLoginIsReportedAsAFailedCheck() throws Exception {
        when(resolverFactory.getServiceResourceResolver(any())).thenAnswer(invocation -> {
            Map<String, Object> params = invocation.getArgument(0);
            if ("audit".equals(params.get(ResourceResolverFactory.SUBSERVICE))) {
                throw new LoginException("no service user mapping for the audit subservice");
            }
            return resolver;
        });

        ReadinessService.Report report = service.report(null);

        ReadinessService.Check audit = check(report, "audit");
        assertEquals("FAIL", audit.status());
        assertTrue(audit.detail().contains("No service resolver could be created"), audit.detail());
        assertEquals("FAIL", report.status());
    }

    // --- the ticket-pattern and relay-link readiness checks ------------------------------------

    @Test
    void anInvalidConfiguredTicketPatternFailsClosedAndNamesOnlyItsLength() {
        when(settings.elevationTicketPatternRaw()).thenReturn("^(INC");
        when(settings.elevationTicketPattern()).thenReturn(null);

        ReadinessService.Check check = check(service.report(null), "ticketPattern");

        assertEquals("FAIL", check.status());
        assertTrue(check.detail().contains("5 characters"), check.detail());
        assertTrue(check.detail().contains("fails closed"), check.detail());
        assertFalse(check.detail().contains("^(INC"), "the message must not echo the pattern itself");
    }

    @Test
    void aValidOrAbsentTicketPatternIsPassOrSkip() {
        when(settings.elevationTicketPatternRaw()).thenReturn("");
        assertEquals("SKIP", check(service.report(null), "ticketPattern").status());

        when(settings.elevationTicketPatternRaw()).thenReturn("^(INC|CHG)-[0-9]+$");
        when(settings.elevationTicketPattern()).thenReturn(java.util.regex.Pattern.compile("^(INC|CHG)-[0-9]+$"));
        assertEquals("PASS", check(service.report(null), "ticketPattern").status());
    }

    @Test
    void relayEnabledWithoutAConsoleUrlIsAWarn() {
        when(settings.relayEnabled()).thenReturn(true);
        when(settings.environmentAuthorDomain()).thenReturn("");
        ReadinessService.Check check = check(service.report(null), "relayLinks");
        assertEquals("WARN", check.status());
        assertTrue(check.detail().contains("environmentAuthorDomain"), check.detail());

        when(settings.environmentAuthorDomain()).thenReturn("https://console.example/");
        assertEquals("PASS", check(service.report(null), "relayLinks").status());
    }

    @Test
    void anInvalidSuccessDigestCronIsAFail() {
        when(settings.relayEnabled()).thenReturn(true);
        when(settings.relayNotifySuccesses()).thenReturn(true);
        when(settings.relaySuccessCron()).thenReturn("");
        when(settings.relaySuccessCronValid()).thenReturn(false);
        ReadinessService.Check blank = check(service.report(null), "relaySuccessCron");
        assertEquals("FAIL", blank.status());
        assertTrue(blank.detail().contains("blank"), blank.detail());

        when(settings.relaySuccessCron()).thenReturn("not a cron");
        ReadinessService.Check failed = check(service.report(null), "relaySuccessCron");
        assertEquals("FAIL", failed.status());
        assertTrue(failed.detail().contains("relaySuccessCron"), failed.detail());

        when(settings.relaySuccessCron()).thenReturn("0 0 8 * * ?");
        when(settings.relaySuccessCronValid()).thenReturn(true);
        assertEquals("PASS", check(service.report(null), "relaySuccessCron").status());

        when(settings.relayNotifySuccesses()).thenReturn(false);
        assertEquals("SKIP", check(service.report(null), "relaySuccessCron").status());

        when(settings.relayNotifySuccesses()).thenReturn(true);
        when(settings.relayEnabled()).thenReturn(false);
        ReadinessService.Check masterOff = check(service.report(null), "relaySuccessCron");
        assertEquals("SKIP", masterOff.status());
        assertTrue(masterOff.detail().contains("relayEnabled"), masterOff.detail());
    }

    @Test
    void auditSinkConfigurationIsJudgedFromTheDispatcher() throws Exception {
        assertEquals("SKIP", check(service.report(null), "auditSinks").status(),
                "no dispatcher means the sinks cannot be judged");
        AuditSinkService sinks = mock(AuditSinkService.class);
        set("auditSinks", sinks);

        when(sinks.configuredSinkIds()).thenReturn(Set.of());
        ReadinessService.Check empty = check(service.report(null), "auditSinks");
        assertEquals("FAIL", empty.status());
        assertTrue(empty.fix().contains("jcr"), empty.fix());

        when(sinks.configuredSinkIds()).thenReturn(Set.of("loger"));
        assertEquals("FAIL", check(service.report(null), "auditSinks").status(),
                "a typo with no valid sink must fail, not pass");

        when(sinks.configuredSinkIds()).thenReturn(Set.of("jcr", "loger"));
        when(sinks.unregisteredSinkIds()).thenReturn(Set.of("loger"));
        when(sinks.jcrEnabled()).thenReturn(true);
        ReadinessService.Check unknown = check(service.report(null), "auditSinks");
        assertEquals("WARN", unknown.status());
        assertTrue(unknown.detail().contains("loger"), unknown.detail());

        when(sinks.unregisteredSinkIds()).thenReturn(Set.of());
        assertEquals("PASS", check(service.report(null), "auditSinks").status());

        when(sinks.configuredSinkIds()).thenReturn(Set.of("logger"));
        when(sinks.jcrEnabled()).thenReturn(false);
        when(sinks.anyEnabledSideSink()).thenReturn(true);
        ReadinessService.Check sideOnly = check(service.report(null), "auditSinks");
        assertEquals("WARN", sideOnly.status(), "sink-only is supported but has no durable record");
        assertTrue(sideOnly.detail().contains("durable"), sideOnly.detail());

        when(sinks.anyEnabledSideSink()).thenReturn(false);
        assertEquals("FAIL", check(service.report(null), "auditSinks").status(),
                "a disabled side sink leaves every write refused");
    }

    @Test
    void theRetentionScheduleAndLastRunAreReported() throws Exception {
        JobManager jobManager = mock(JobManager.class);
        RetentionStatus status = mock(RetentionStatus.class);
        ScheduledJobInfo scheduled = mock(ScheduledJobInfo.class);
        ScheduleInfo schedule = mock(ScheduleInfo.class);
        when(schedule.getExpression()).thenReturn("0 30 3 * * ?");
        when(scheduled.getSchedules()).thenReturn(List.of(schedule));
        when(scheduled.isSuspended()).thenReturn(false);
        when(scheduled.getNextScheduledExecution()).thenReturn(new java.util.Date(1_800_000_000_000L));
        set("jobManager", jobManager);
        set("retentionStatus", status);
        when(settings.auditRetentionCron()).thenReturn("0 30 3 * * ?");
        when(settings.auditRetentionCronValid()).thenReturn(true);
        when(jobManager.getScheduledJobs(eq(AuditRetentionJobExecutor.JOB_TOPIC), anyLong(), any()))
                .thenReturn(List.of(scheduled));

        ReadinessService.Check pass = check(service.report(null), "retention");
        assertEquals("PASS", pass.status());
        assertTrue(pass.detail().contains("Next run:"), pass.detail());

        when(status.lastRun()).thenReturn(new RetentionStatus.Run("OK", "done", "a", "b"));
        assertEquals("PASS", check(service.report(null), "retention").status());

        when(status.lastRun()).thenReturn(
                new RetentionStatus.Run("PARTIAL", "the sweep failed", "a", "b"));
        ReadinessService.Check partial = check(service.report(null), "retention");
        assertEquals("WARN", partial.status());
        assertTrue(partial.detail().contains("the sweep failed"), partial.detail());

        when(status.lastRun()).thenReturn(
                new RetentionStatus.Run("RUNNING", "running", "2020-01-01T00:00:00Z", null));
        assertEquals("WARN", check(service.report(null), "retention").status(),
                "a RUNNING state older than a day is reported as possibly interrupted");

        when(status.lastRun()).thenReturn(new RetentionStatus.Run(
                "RUNNING", "running", java.time.Instant.now().toString(), null));
        assertEquals("PASS", check(service.report(null), "retention").status());

        when(status.lastRun()).thenReturn(
                new RetentionStatus.Run("RUNNING", "running", "not-a-date", null));
        assertEquals("PASS", check(service.report(null), "retention").status(),
                "an unparseable start is not treated as stale");

        when(scheduled.isSuspended()).thenReturn(true);
        assertEquals("FAIL", check(service.report(null), "retention").status(),
                "a suspended schedule never runs");

        when(scheduled.isSuspended()).thenReturn(false);
        when(schedule.getExpression()).thenReturn("0 0 1 * * ?");
        assertEquals("WARN", check(service.report(null), "retention").status(),
                "a schedule with another cron does not match the configuration");

        when(jobManager.getScheduledJobs(eq(AuditRetentionJobExecutor.JOB_TOPIC), anyLong(), any()))
                .thenReturn(List.of());
        assertEquals("FAIL", check(service.report(null), "retention").status());

        when(jobManager.getScheduledJobs(eq(AuditRetentionJobExecutor.JOB_TOPIC), anyLong(), any()))
                .thenThrow(new IllegalStateException("history down"));
        assertEquals("WARN", check(service.report(null), "retention").status());

        when(settings.auditRetentionCronValid()).thenReturn(false);
        assertEquals("FAIL", check(service.report(null), "retention").status());

        set("jobManager", null);
        when(settings.auditRetentionCronValid()).thenReturn(true);
        assertEquals("SKIP", check(service.report(null), "retention").status());
    }

    private static ReadinessService.Check check(ReadinessService.Report report, String id) {
        return report.checks().stream().filter(row -> id.equals(row.id())).findFirst()
                .orElseThrow(() -> new AssertionError("no check " + id + " in " + report.checks()));
    }

    private static Resource instance(String version, String tier) {
        return instance(version, tier, System.currentTimeMillis() - 1_000L);
    }

    private static Resource instance(String version, String tier, long lastSeen) {
        Resource resource = mock(Resource.class);
        ValueMap values = mock(ValueMap.class);
        when(values.get("version", String.class)).thenReturn(version);
        when(values.get("tier", String.class)).thenReturn(tier);
        when(values.get("lastSeen")).thenReturn(lastSeen);
        when(resource.getValueMap()).thenReturn(values);
        return resource;
    }

    private void set(String field, Object value) throws Exception {
        Field declared = ReadinessServiceImpl.class.getDeclaredField(field);
        declared.setAccessible(true);
        declared.set(service, value);
    }
}

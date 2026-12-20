package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.apache.jackrabbit.api.security.user.Authorizable;
import org.apache.jackrabbit.api.security.user.Group;
import org.apache.jackrabbit.api.security.user.UserManager;
import org.apache.sling.api.resource.LoginException;
import org.apache.sling.api.resource.Resource;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.apache.sling.api.resource.ValueMap;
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
        when(resolver.getResource(ReadinessService.INSTANCES_PATH)).thenReturn(null);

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
        assertEquals("SKIP", check(report, "versions").status());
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
    void versionSkewBetweenRegisteredInstancesIsAWarn() {
        Resource root = mock(Resource.class);
        Resource one = instance("1.0.0", "author");
        Resource two = instance("1.1.0", "publish");
        when(resolver.getResource(ReadinessService.INSTANCES_PATH)).thenReturn(root);
        when(root.getChildren()).thenReturn(List.of(one, two));

        ReadinessService.Check versions = check(service.report(null), "versions");

        assertEquals("WARN", versions.status());
        assertTrue(versions.detail().contains("different bundle versions"), versions.detail());
    }

    @Test
    void oneRegisteredVersionIsAPassAndNoneIsASkip() {
        Resource root = mock(Resource.class);
        Resource one = instance("1.0.0", null);
        Resource noVersion = instance(null, "author");
        when(resolver.getResource(ReadinessService.INSTANCES_PATH)).thenReturn(root);
        when(root.getChildren()).thenReturn(List.of(one, noVersion));

        ReadinessService.Check versions = check(service.report(null), "versions");
        assertEquals("PASS", versions.status());
        assertTrue(versions.detail().contains("1.0.0"), versions.detail());

        when(root.getChildren()).thenReturn(List.of(noVersion));
        ReadinessService.Check empty = check(service.report(null), "versions");
        assertEquals("SKIP", empty.status());
        assertTrue(empty.detail().contains("No instance has registered"), empty.detail());
    }

    @Test
    void staleInstanceHeartbeatsAreIgnoredByTheVersionSkewCheck() {
        Resource root = mock(Resource.class);
        Resource live = instance("1.0.0", "author");
        Resource stale = instance("0.9.0", "publish",
                System.currentTimeMillis() - 2 * ReadinessService.ORPHAN_WINDOW_MS);
        when(resolver.getResource(ReadinessService.INSTANCES_PATH)).thenReturn(root);
        when(root.getChildren()).thenReturn(List.of(live, stale));

        ReadinessService.Check versions = check(service.report(null), "versions");

        assertEquals("PASS", versions.status(), "an old heartbeat must not create false skew");
        assertTrue(versions.detail().contains("1.0.0"), versions.detail());
        assertFalse(versions.detail().contains("0.9.0"), versions.detail());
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
    void theBundleVersionFallsBackToUnknownOutsideOsgi() {
        assertEquals("unknown", service.version());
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
        when(settings.relayConsoleUrl()).thenReturn("");
        ReadinessService.Check check = check(service.report(null), "relayLinks");
        assertEquals("WARN", check.status());
        assertTrue(check.detail().contains("relayConsoleUrl"), check.detail());

        when(settings.relayConsoleUrl()).thenReturn("https://console.example/");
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

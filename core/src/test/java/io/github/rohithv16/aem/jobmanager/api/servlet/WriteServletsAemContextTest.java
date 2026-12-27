package io.github.rohithv16.aem.jobmanager.api.servlet;

import io.github.rohithv16.aem.jobmanager.api.ApiResources;

import io.github.rohithv16.aem.jobmanager.api.service.ConsoleContext;
import io.github.rohithv16.aem.jobmanager.api.support.ApiServlet;
import io.github.rohithv16.aem.jobmanager.api.support.ChatOpsRelay;
import io.github.rohithv16.aem.jobmanager.api.support.JobActionPolicy;

import com.fasterxml.jackson.core.type.TypeReference;
import io.github.rohithv16.aem.jobmanager.audit.AuditEvent;
import io.github.rohithv16.aem.jobmanager.audit.AuditService;
import io.github.rohithv16.aem.jobmanager.audit.AuditUnavailableException;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.security.ElevationService;
import io.github.rohithv16.aem.jobmanager.security.Role;
import io.github.rohithv16.aem.jobmanager.security.RoleResolver;
import io.github.rohithv16.aem.jobmanager.service.DeploymentProfileService;
import io.github.rohithv16.aem.jobmanager.service.JobQueryService;
import io.github.rohithv16.aem.jobmanager.service.QuarantineService;
import io.github.rohithv16.aem.jobmanager.service.TopicCatalog;
import io.github.rohithv16.aem.jobmanager.util.Json;
import io.wcm.testing.mock.aem.junit5.AemContext;
import io.wcm.testing.mock.aem.junit5.AemContextExtension;
import org.apache.jackrabbit.api.security.user.Authorizable;
import org.apache.jackrabbit.api.security.user.Group;
import org.apache.jackrabbit.api.security.user.User;
import org.apache.jackrabbit.api.security.user.UserManager;
import org.apache.sling.api.resource.Resource;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.apache.sling.settings.SlingSettingsService;
import org.apache.sling.testing.mock.sling.servlet.MockRequestPathInfo;
import org.apache.sling.testing.mock.sling.servlet.MockSlingHttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.AdditionalAnswers;

import javax.jcr.Value;
import java.lang.reflect.Field;
import java.time.Instant;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The write endpoints are resource-type servlets. Each test drives the real {@code service()}
 * dispatch, so the guards run in the order they run in production: view check, tier, CSRF/origin,
 * role, reason, then the store.
 *
 * <p>The refusals are the product here - a redaction or a purge that is not audited must
 * not happen - so the fail-closed cases assert the status and the code the UI switches on.</p>
 */
@ExtendWith(AemContextExtension.class)
class WriteServletsAemContextTest {

    private final AemContext context = new AemContext();

    private JobManagerSettings settings;
    private ConsoleContext console;
    private AuditService auditService;
    private QuarantineService quarantine;
    private ElevationService elevation;
    private JobQueryService queryService;
    private TopicCatalog catalog;
    private ChatOpsRelay relay;
    private int requestCount;
    private boolean auditAccepted = true;

    @BeforeEach
    void setUp() {
        settings = mock(JobManagerSettings.class);
        when(settings.defaultScope()).thenReturn("custom");
        when(settings.defaultLimit()).thenReturn(100);
        when(settings.maxLimit()).thenReturn(500);
        when(settings.maxExportRows()).thenReturn(5000);
        when(settings.requireReason()).thenReturn(true);
        when(settings.minReasonLength()).thenReturn(3);
        when(settings.auditRetentionDays()).thenReturn(90);
        when(settings.maxElevationMinutes()).thenReturn(120);
        when(settings.readOnlyMode()).thenReturn(false);
        when(settings.auditExports()).thenReturn(true);
        when(settings.auditSinks()).thenReturn(Set.of("jcr"));
        when(settings.adminGroups()).thenReturn(Set.of("admins"));
        when(settings.operatorGroups()).thenReturn(Set.of("operators"));
        when(settings.viewerGroups()).thenReturn(Set.of("viewers"));

        console = mock(ConsoleContext.class);
        when(console.settings()).thenReturn(settings);
        when(console.capabilities(any())).thenReturn(admin());
        when(console.audit(any())).thenAnswer(invocation -> auditAccepted);
        when(console.tierName()).thenReturn("author");
        when(console.environment()).thenReturn(
                io.github.rohithv16.aem.jobmanager.service.EnvironmentIdentity.of("Production"));

        auditService = mock(AuditService.class);

        quarantine = mock(QuarantineService.class);
        when(quarantine.list(any(), any(Integer.class).intValue())).thenReturn(page());
        when(quarantine.read(anyString())).thenReturn(quarantineRecord());
        when(quarantine.readForRedaction(anyString())).thenReturn(quarantineRecord());
        when(quarantine.redrive(anyString(), any())).thenReturn(
                new JobDtos.RedriveResponse("abcdef012345/instance_1", "job-2", "com/acme/import",
                        "REDRIVEN", "A new job was created from the quarantined payload."));
        when(quarantine.redact(anyString(), any(), any())).thenReturn(redaction());

        elevation = mock(ElevationService.class);
        when(elevation.grant(any(), any(), any(), any(Integer.class).intValue()))
                .thenReturn(new ElevationService.State("17", "admin", "incident", "INC-1",
                        Instant.now().minusSeconds(60), Instant.now().plusSeconds(3600)));
        when(elevation.revoke(any())).thenReturn(true);
        when(elevation.active(any())).thenReturn(null);
        when(console.elevation()).thenReturn(elevation);

        relay = mock(ChatOpsRelay.class);

        queryService = mock(JobQueryService.class);
        when(queryService.list(any(), any())).thenReturn(listResponse());
        // The CSV export declares itself: the service picks maxExportRows for it.
        when(queryService.list(any(), any(), eq(true))).thenReturn(listResponse());

        context.registerService(JobManagerSettings.class, settings);
        context.registerService(ConsoleContext.class, console);
        context.registerService(AuditService.class, auditService);
        context.registerService(QuarantineService.class, quarantine);
        context.registerService(ElevationService.class, elevation);
        context.registerService(JobQueryService.class, queryService);
        context.registerService(RoleResolver.class, roleResolver());
        catalog = catalog();
        context.registerService(TopicCatalog.class, catalog);
        context.registerService(DeploymentProfileService.class, deployment());
        context.registerService(SlingSettingsService.class, slingSettings());
    }

    // --- quarantine ----------------------------------------------------------------------------

    @Test
    void theQuarantineListReportsCanRedriveFromTheSameGateThePostUses() throws Exception {
        QuarantineServlet servlet = inject(new QuarantineServlet());

        var response = invoke(servlet, "GET", Map.of(), null, null, null);

        assertEquals(200, response.getStatus());
        Map<String, Object> body = body(response);
        assertEquals(Boolean.TRUE, body.get("canRedrive"));
        assertEquals(1, body.get("total"));
        verify(console, never()).audit(any());
    }

    @Test
    void aViewerCannotReadParkedPayloads() throws Exception {
        when(console.capabilities(any())).thenReturn(viewer());
        QuarantineServlet servlet = inject(new QuarantineServlet());

        var response = invoke(servlet, "GET", Map.of(), null, null, null);

        assertEquals(403, response.getStatus());
        assertEquals("FORBIDDEN", errorCode(response));
    }

    @Test
    void anInvalidQuarantineIdIsRefusedBeforeTheStoreIsRead() throws Exception {
        QuarantineServlet servlet = inject(new QuarantineServlet());

        var response = invoke(servlet, "GET", Map.of("id", "../etc/passwd"), null, null, null);

        assertEquals(400, response.getStatus());
        assertEquals("BAD_REQUEST", errorCode(response));
    }

    @Test
    void readingOneParkedFailureIsAllowedWithoutAuditingTheRead() throws Exception {
        QuarantineServlet servlet = inject(new QuarantineServlet());

        var response = invoke(servlet, "GET", Map.of("id", "abcdef012345/instance_1"), null, null, null);

        assertEquals(200, response.getStatus());
        assertEquals("job-1", body(response).get("jobId"));
        verify(console, never()).audit(any());
    }

    @Test
    void aRedriveCreatesANewJobAndReportsItsId() throws Exception {
        QuarantineServlet servlet = inject(new QuarantineServlet());

        var response = invoke(servlet, "POST", Map.of(), "application/json",
                "{\"id\":\"abcdef012345/instance_1\",\"reason\":\"fixed upstream\"}",
                Map.of("CSRF-Token", "token"));

        assertEquals(200, response.getStatus());
        assertEquals("REDRIVEN", body(response).get("outcome"));
        assertEquals("job-2", body(response).get("jobId"));
    }

    @Test
    void aRedriveOfAPlatformTopicIsRefusedUnlessOotbOperationsAreAllowed() throws Exception {
        when(catalog.isCustom(anyString())).thenReturn(false);
        QuarantineServlet servlet = inject(new QuarantineServlet());

        var response = invoke(servlet, "POST", Map.of(), "application/json",
                "{\"id\":\"abcdef012345/instance_1\",\"reason\":\"fixed upstream\"}",
                Map.of("CSRF-Token", "token"));

        assertEquals(403, response.getStatus());
        assertEquals(JobActionPolicy.OOTB_PROTECTED, errorCode(response));
    }

    @Test
    void aRedriveWithoutAReasonIsRefusedWhenTheConsoleRequiresOne() throws Exception {
        QuarantineServlet servlet = inject(new QuarantineServlet());

        var response = invoke(servlet, "POST", Map.of(), "application/json",
                "{\"id\":\"abcdef012345/instance_1\"}", Map.of("CSRF-Token", "token"));

        assertEquals(400, response.getStatus());
        assertTrue(message(response).contains("reason"), message(response));
    }

    @Test
    void redactingAParkedFailureClearsFieldsAndReportsTheBeforeAfterCounts() throws Exception {
        when(quarantine.readForRedaction(anyString())).thenReturn(quarantineRecord(), redactedRecord());
        QuarantineServlet servlet = inject(new QuarantineServlet());

        var response = invoke(servlet, "POST", Map.of(), "application/json",
                "{\"id\":\"abcdef012345/instance_1\",\"action\":\"redact\",\"reason\":\"PII\"}",
                Map.of("CSRF-Token", "token"));

        assertEquals(200, response.getStatus());
        Map<String, Object> body = body(response);
        assertTrue(body.containsKey("redaction"));
        @SuppressWarnings("unchecked")
        Map<String, Object> before = (Map<String, Object>) body.get("before");
        assertTrue((Integer) before.get("messageLength") > 0);
        @SuppressWarnings("unchecked")
        Map<String, Object> after = (Map<String, Object>) body.get("after");
        assertEquals(Boolean.FALSE, after.get("messagePresent"));
        assertTrue(body.get("irreversibilityCaveat").toString().contains("irreversible"));
    }

    @Test
    void aRedriveWhoseIntentCannotBeAuditedIsRefusedWith503() throws Exception {
        auditAccepted = false;
        QuarantineServlet servlet = inject(new QuarantineServlet());

        var response = invoke(servlet, "POST", Map.of(), "application/json",
                "{\"id\":\"abcdef012345/instance_1\",\"reason\":\"fixed upstream\"}",
                Map.of("CSRF-Token", "token"));

        assertEquals(503, response.getStatus());
        assertEquals("AUDIT_UNAVAILABLE", errorCode(response));
        verify(quarantine, never()).redrive(anyString(), any());
    }

    @Test
    void aWriteRequestGetsACorrelationIdHeaderAndTheAuditRowCarriesIt() throws Exception {
        QuarantineServlet servlet = inject(new QuarantineServlet());

        var response = invoke(servlet, "POST", Map.of(), "application/json",
                "{\"id\":\"abcdef012345/instance_1\",\"reason\":\"fixed upstream\"}",
                Map.of("CSRF-Token", "token", "X-AJM-Request-Id", "trace-123"));

        String serverId = response.getHeader("X-AJM-Request-Id");
        assertTrue(serverId != null && serverId.matches(
                "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$"),
                "the response header carries the server-generated id");
        org.mockito.ArgumentCaptor<io.github.rohithv16.aem.jobmanager.audit.AuditEvent> events =
                org.mockito.ArgumentCaptor.forClass(
                        io.github.rohithv16.aem.jobmanager.audit.AuditEvent.class);
        verify(console, org.mockito.Mockito.atLeastOnce()).audit(events.capture());
        assertEquals(serverId, events.getAllValues()
                .get(events.getAllValues().size() - 1).metadata().get("requestId"));
        assertEquals("trace-123", events.getAllValues()
                .get(events.getAllValues().size() - 1).metadata().get("clientRequestId"));
    }

    @Test
    void aReadOnlyConsoleRefusesARedriveWithTheReadOnlyCode() throws Exception {
        when(console.capabilities(any())).thenReturn(readOnlyAdmin());
        QuarantineServlet servlet = inject(new QuarantineServlet());

        var response = invoke(servlet, "POST", Map.of(), "application/json",
                "{\"id\":\"abcdef012345/instance_1\",\"reason\":\"fixed upstream\"}",
                Map.of("CSRF-Token", "token"));

        assertEquals(403, response.getStatus());
        assertEquals(JobActionPolicy.READ_ONLY, errorCode(response));
    }

    // --- attestation ---------------------------------------------------------------------------

    @Test
    void theAttestationListsEveryMemberAndTheGroupPathThatGrantsTheRole() throws Exception {
        AttestationServlet servlet = inject(new AttestationServlet());

        var response = invoke(servlet, "GET", Map.of(), null, null, null);

        assertEquals(200, response.getStatus());
        Map<String, Object> body = body(response);
        assertEquals(Boolean.TRUE, body.get("snapshot"));
        assertNotNull(body.get("configHash"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> users = (List<Map<String, Object>>) body.get("users");
        assertEquals(2, users.size());
        Map<String, Object> user = users.stream()
                .filter(row -> "user".equals(row.get("principalType"))).findFirst().orElseThrow();
        assertEquals("alice", user.get("user"));
        assertEquals("alice@acme.com", user.get("email"));
        assertEquals("admin", user.get("role"));
        assertTrue(user.get("path").toString().contains("alice"),
                "the attestation names the path that grants the role");
        assertEquals(1, users.stream().filter(row -> "group".equals(row.get("principalType")))
                .count(), "a nested group is itself a grant and must be listed");
    }

    @Test
    void theAttestationCsvIsDeterministicSoTwoExportsCanBeCompared() throws Exception {
        AttestationServlet servlet = inject(new AttestationServlet());

        String first = configHashLine(invoke(servlet, "GET", Map.of("format", "csv"), null, null, null));
        String second = configHashLine(invoke(servlet, "GET", Map.of("format", "csv"), null, null, null));

        assertEquals(first, second, "the same configuration must hash to the same value");
        var response = invoke(servlet, "GET", Map.of("format", "csv"), null, null, null);
        assertTrue(response.getContentType().startsWith("text/csv"));
        String csv = response.getOutputAsString();
        assertTrue(csv.startsWith("# aem-job-manager access attestation"), csv);
        assertTrue(csv.contains("principalType,user,email,role,groups,path,lastActivity"), csv);
        assertTrue(csv.contains("alice"), csv);
        assertTrue(csv.contains("alice@acme.com"), csv);
    }

    private static String configHashLine(
            org.apache.sling.testing.mock.sling.servlet.MockSlingHttpServletResponse response) {
        return response.getOutputAsString().lines().filter(line -> line.startsWith("# configHash="))
                .findFirst().orElse("");
    }

    @Test
    void anAttestationWhoseAuditTrailIsUnavailableAnswers503() throws Exception {
        when(auditService.lastActivity(any(), anyInt()))
                .thenThrow(new AuditUnavailableException("audit store down"));
        AttestationServlet servlet = inject(new AttestationServlet());

        var response = invoke(servlet, "GET", Map.of(), null, null, null);

        assertEquals(503, response.getStatus());
        assertEquals("AUDIT_UNAVAILABLE", errorCode(response));
    }

    @Test
    void anAttestationRefusesExportWhenAuditAppendReturnsFalse() throws Exception {
        auditAccepted = false;
        AttestationServlet servlet = inject(new AttestationServlet());

        var response = invoke(servlet, "GET", Map.of(), null, null, null);

        assertEquals(503, response.getStatus());
        assertEquals("AUDIT_UNAVAILABLE", errorCode(response));
    }

    @Test
    void attestationRequiresTheAuditRole() throws Exception {
        when(console.capabilities(any())).thenReturn(operator());
        AttestationServlet servlet = inject(new AttestationServlet());

        var response = invoke(servlet, "GET", Map.of(), null, null, null);

        assertEquals(403, response.getStatus());
        assertEquals("FORBIDDEN", errorCode(response));
    }

    @Test
    void theAttestationScansThroughTheReadServiceResolverAndClosesIt() throws Exception {
        when(settings.readSubservice()).thenReturn("read");
        UserManager serviceManager = userManager();
        ResourceResolver serviceResolver = mock(ResourceResolver.class);
        when(serviceResolver.adaptTo(UserManager.class)).thenReturn(serviceManager);
        ResourceResolverFactory factory = mock(ResourceResolverFactory.class);
        when(factory.getServiceResourceResolver(
                Map.of(ResourceResolverFactory.SUBSERVICE, "read"))).thenReturn(serviceResolver);
        AttestationServlet servlet = inject(new AttestationServlet());
        set(servlet, "resolverFactory", factory);

        var response = invoke(servlet, "GET", Map.of(), null, null, null);

        assertEquals(200, response.getStatus());
        assertTrue(body(response).get("count").toString().equals("2"));
        verify(serviceResolver).close();
    }

    @Test
    void theAttestationFallsBackToThePrincipalNameWhenTheProfileHasNoEmail() throws Exception {
        when(settings.readSubservice()).thenReturn("read");
        User bob = mock(User.class);
        when(bob.getID()).thenReturn("bob");
        when(bob.hasProperty("profile/email")).thenReturn(false);
        when(bob.hasProperty("rep:principalName")).thenReturn(true);
        Value principal = mock(Value.class);
        when(principal.getString()).thenReturn("bob@acme.com");
        when(bob.getProperty("rep:principalName")).thenReturn(new Value[] { principal });
        Group admins = mock(Group.class);
        when(admins.getID()).thenReturn("admins");
        when(admins.getDeclaredMembers()).thenReturn(List.<Authorizable>of(bob).iterator());
        when(bob.memberOf()).thenReturn(List.<Group>of(admins).iterator());
        UserManager serviceManager = mock(UserManager.class);
        when(serviceManager.getAuthorizable("admins")).thenReturn(admins);
        when(serviceManager.getAuthorizable("bob")).thenReturn(bob);
        when(serviceManager.getAuthorizable("operators")).thenReturn(null);
        when(serviceManager.getAuthorizable("viewers")).thenReturn(null);
        ResourceResolver serviceResolver = mock(ResourceResolver.class);
        when(serviceResolver.adaptTo(UserManager.class)).thenReturn(serviceManager);
        ResourceResolverFactory factory = mock(ResourceResolverFactory.class);
        when(factory.getServiceResourceResolver(
                Map.of(ResourceResolverFactory.SUBSERVICE, "read"))).thenReturn(serviceResolver);
        AttestationServlet servlet = inject(new AttestationServlet());
        set(servlet, "resolverFactory", factory);

        var response = invoke(servlet, "GET", Map.of(), null, null, null);

        assertEquals(200, response.getStatus());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> users = (List<Map<String, Object>>) body(response).get("users");
        assertEquals("bob@acme.com", users.stream().filter(row -> "bob".equals(row.get("user")))
                .findFirst().orElseThrow().get("email"));
    }

    @Test
    void theAttestationIncludesTopicGroupsAndHashesMalformedRulesDistinctly() throws Exception {
        when(settings.topicOperatorGroups()).thenReturn(
                Map.of("com/acme", Set.of("team-b", "team-a")));
        when(settings.invalidTopicOperatorGroups()).thenReturn(List.of("malformed"));
        when(settings.topicOperatorGroupsConfigured()).thenReturn(true);
        AttestationServlet servlet = inject(new AttestationServlet());

        var response = invoke(servlet, "GET", Map.of(), null, null, null);

        assertEquals(200, response.getStatus());
        @SuppressWarnings("unchecked")
        List<String> groups = (List<String>) body(response).get("groups");
        assertTrue(groups.contains("team-a"));
        assertTrue(groups.contains("team-b"));
        String configuredHash = AttestationServlet.configHash(settings);

        when(settings.topicOperatorGroups()).thenReturn(Map.of());
        when(settings.invalidTopicOperatorGroups()).thenReturn(List.of());
        when(settings.topicOperatorGroupsConfigured()).thenReturn(false);
        String emptyHash = AttestationServlet.configHash(settings);
        assertNotEquals(configuredHash, emptyHash);

        when(settings.topicOperatorGroupsConfigured()).thenReturn(true);
        when(settings.invalidTopicOperatorGroups()).thenReturn(List.of("malformed"));
        assertNotEquals(emptyHash, AttestationServlet.configHash(settings));
    }

    @Test
    void theAttestationConfigHashCoversTopicScopeAndDiscoverySettings() {
        String base = AttestationServlet.configHash(settings);

        when(settings.topicPrefixes()).thenReturn(Set.of("com/acme/"));
        String prefixes = AttestationServlet.configHash(settings);
        assertNotEquals(base, prefixes);

        when(settings.topicMappings()).thenReturn(new String[] {"com/acme/=com/acme/import"});
        String mappings = AttestationServlet.configHash(settings);
        assertNotEquals(prefixes, mappings);

        when(settings.hiddenTopics()).thenReturn(Set.of("com/acme/hidden"));
        String hidden = AttestationServlet.configHash(settings);
        assertNotEquals(mappings, hidden);

        when(settings.dynamicDiscovery()).thenReturn(true);
        String dynamic = AttestationServlet.configHash(settings);
        assertNotEquals(hidden, dynamic);
    }

    @Test
    void theAttestationFiltersNullConfiguredGroupNames() throws Exception {
        when(settings.adminGroups()).thenReturn(new java.util.LinkedHashSet<>(
                java.util.Arrays.asList("admins", null)));
        AttestationServlet servlet = inject(new AttestationServlet());

        var response = invoke(servlet, "GET", Map.of(), null, null, null);

        assertEquals(200, response.getStatus());
        @SuppressWarnings("unchecked")
        List<String> groups = (List<String>) body(response).get("groups");
        assertFalse(groups.contains(null));
    }

    // --- elevation -----------------------------------------------------------------------------

    @Test
    void grantingElevationRecordsTheWindowAndReturnsTheCapabilities() throws Exception {
        ElevationServlet servlet = inject(new ElevationServlet());

        var response = invoke(servlet, "POST", Map.of(), "application/json",
                "{\"reason\":\"incident\",\"ticket\":\"INC-1\",\"minutes\":30}",
                Map.of("CSRF-Token", "token"));

        assertEquals(200, response.getStatus());
        Map<String, Object> body = body(response);
        assertEquals(Boolean.TRUE, body.get("changed"));
        @SuppressWarnings("unchecked")
        Map<String, Object> state = (Map<String, Object>) body.get("elevation");
        assertEquals("17", state.get("id"));
        assertEquals(Boolean.TRUE, state.get("active"));
        assertEquals("admin", state.get("userId"), "the grant is written for the caller, and says so");
        verify(elevation).grant("admin", "incident", "INC-1", 30);
    }

    @Test
    void reGrantingOverALapsedRecordAuditsTheExpiryBeforeOverwritingIt() throws Exception {
        Instant now = Instant.now();
        when(elevation.lapsedFor("admin")).thenReturn(new ElevationService.State("16", "admin",
                "old incident", null, now.minusSeconds(3600), now.minusSeconds(60)));
        ElevationServlet servlet = inject(new ElevationServlet());

        var response = invoke(servlet, "POST", Map.of(), "application/json",
                "{\"reason\":\"incident\",\"ticket\":\"INC-1\",\"minutes\":30}",
                Map.of("CSRF-Token", "token"));

        assertEquals(200, response.getStatus());
        org.mockito.InOrder order = inOrder(console, elevation);
        order.verify(console).audit(argThat((AuditEvent event) ->
                "ELEVATION".equals(event.action()) && "INTENT".equals(event.outcome())));
        order.verify(console).audit(argThat((AuditEvent event) ->
                "ELEVATION".equals(event.action()) && "EXPIRED".equals(event.outcome())
                        && "admin".equals(event.user())));
        order.verify(elevation).grant("admin", "incident", "INC-1", 30);
        order.verify(console).audit(argThat((AuditEvent event) ->
                "ELEVATION".equals(event.action()) && "OK".equals(event.outcome())));
    }

    @Test
    void reGrantingRefusesToOverwriteALapsedRecordWhenItsExpiryCannotBeAudited()
            throws Exception {
        when(elevation.lapsedFor("admin")).thenReturn(new ElevationService.State("16", "admin",
                "old incident", null, Instant.now().minusSeconds(3600),
                Instant.now().minusSeconds(60)));
        when(console.audit(any())).thenAnswer(invocation -> {
            AuditEvent event = invocation.getArgument(0);
            return !"EXPIRED".equals(event.outcome());
        });
        ElevationServlet servlet = inject(new ElevationServlet());

        var response = invoke(servlet, "POST", Map.of(), "application/json",
                "{\"reason\":\"incident\",\"minutes\":30}", Map.of("CSRF-Token", "token"));

        assertEquals(503, response.getStatus());
        assertEquals("AUDIT_UNAVAILABLE", errorCode(response));
        verify(elevation, never()).grant(any(), any(), any(), any(Integer.class).intValue());
    }

    @Test
    void theGrantNotificationReportsTheClampedGrantedMinutes() throws Exception {
        Instant now = Instant.now();
        when(elevation.grant(any(), any(), any(), any(Integer.class).intValue()))
                .thenReturn(new ElevationService.State("18", "admin", "incident", "INC-1",
                        now, now.plusSeconds(120 * 60)));
        ElevationServlet servlet = inject(new ElevationServlet());

        var response = invoke(servlet, "POST", Map.of(), "application/json",
                "{\"reason\":\"incident\",\"minutes\":999}", Map.of("CSRF-Token", "token"));

        assertEquals(200, response.getStatus());
        verify(relay).afterOperation(org.mockito.ArgumentMatchers.argThat(parameters ->
                parameters.summary().contains("for 120 minutes")
                        && !parameters.summary().contains("for 999 minutes")));
    }

    @Test
    void aGrantRefusesToRunWhenTheIntentCannotBeAudited() throws Exception {
        auditAccepted = false;
        ElevationServlet servlet = inject(new ElevationServlet());

        var response = invoke(servlet, "POST", Map.of(), "application/json",
                "{\"reason\":\"incident\",\"minutes\":30}", Map.of("CSRF-Token", "token"));

        assertEquals(503, response.getStatus());
        assertEquals("AUDIT_UNAVAILABLE", errorCode(response));
        verify(elevation, never()).grant(any(), any(), any(), any(Integer.class).intValue());
    }

    @Test
    void elevationMinutesMustBeAnIntegralNumberWithinIntRange() throws Exception {
        ElevationServlet servlet = inject(new ElevationServlet());
        for (String minutes : List.of("\"30\"", "1.5", "99999999999999999999", "true")) {
            var response = invoke(servlet, "POST", Map.of(), "application/json",
                    "{\"reason\":\"incident\",\"minutes\":" + minutes + "}",
                    Map.of("CSRF-Token", "token"));
            assertEquals(400, response.getStatus(), minutes);
            assertEquals("BAD_REQUEST", errorCode(response), minutes);
        }
    }

    @Test
    void aTicketThatDoesNotMatchTheConfiguredPatternIsA400() throws Exception {
        when(elevation.grant(any(), any(), any(), any(Integer.class).intValue()))
                .thenThrow(new IllegalArgumentException("TICKET_INVALID"));
        ElevationServlet servlet = inject(new ElevationServlet());

        var response = invoke(servlet, "POST", Map.of(), "application/json",
                "{\"reason\":\"incident\",\"ticket\":\"oops\"}", Map.of("CSRF-Token", "token"));

        assertEquals(400, response.getStatus());
        assertEquals("TICKET_INVALID", errorCode(response));
    }

    @Test
    void elevationIsRefusedForANonAdministrator() throws Exception {
        when(console.capabilities(any())).thenReturn(operator());
        ElevationServlet servlet = inject(new ElevationServlet());

        var response = invoke(servlet, "POST", Map.of(), "application/json",
                "{\"reason\":\"incident\"}", Map.of("CSRF-Token", "token"));

        assertEquals(403, response.getStatus());
        assertEquals("FORBIDDEN", errorCode(response));
        verify(elevation, never()).grant(any(), any(), any(), any(Integer.class).intValue());
    }

    @Test
    void anElevationThatCannotBePersistedIsA503AndWritesStayOff() throws Exception {
        when(elevation.grant(any(), any(), any(), any(Integer.class).intValue()))
                .thenThrow(new IllegalStateException("no resolver"));
        ElevationServlet servlet = inject(new ElevationServlet());

        var response = invoke(servlet, "POST", Map.of(), "application/json",
                "{\"reason\":\"incident\"}", Map.of("CSRF-Token", "token"));

        assertEquals(503, response.getStatus());
        assertEquals("ELEVATION_UNAVAILABLE", errorCode(response));
    }

    @Test
    void aNonAdministratorMayCancelTheirOwnGrantButNotAnotherUsers() throws Exception {
        when(console.capabilities(any())).thenReturn(operator());
        ElevationServlet servlet = inject(new ElevationServlet());

        var own = invoke(servlet, "DELETE", Map.of(), null, null,
                Map.of("CSRF-Token", "token"));

        assertEquals(200, own.getStatus());
        verify(elevation).revoke("admin");

        context.response().reset();
        var other = invoke(servlet, "DELETE", Map.of("user", "bob"), null, null,
                Map.of("CSRF-Token", "token"));

        assertEquals(403, other.getStatus());
        assertEquals("FORBIDDEN", errorCode(other));
        verify(elevation, never()).revoke("bob");
    }

    @Test
    void revokingElevationReportsWhetherAnythingChanged() throws Exception {
        ElevationServlet servlet = inject(new ElevationServlet());

        var response = invoke(servlet, "DELETE", Map.of(), null, null, Map.of("CSRF-Token", "token"));

        assertEquals(200, response.getStatus());
        assertEquals(Boolean.TRUE, body(response).get("changed"));
        assertEquals(null, body(response).get("elevation"));
        verify(elevation).revoke("admin");
    }

    @Test
    void aRevokeFailureIs503NotChangedFalse() throws Exception {
        when(elevation.revoke("admin")).thenThrow(new IllegalStateException("store down"));
        ElevationServlet servlet = inject(new ElevationServlet());

        var response = invoke(servlet, "DELETE", Map.of(), null, null,
                Map.of("CSRF-Token", "token"));

        assertEquals(503, response.getStatus());
        assertEquals("ELEVATION_UNAVAILABLE", errorCode(response));
        org.mockito.ArgumentCaptor<AuditEvent> events =
                org.mockito.ArgumentCaptor.forClass(AuditEvent.class);
        verify(console, times(2)).audit(events.capture());
        assertEquals(List.of("INTENT", "ERROR"), events.getAllValues().stream()
                .map(AuditEvent::outcome).toList());
        assertEquals("ELEVATION_UNAVAILABLE",
                events.getAllValues().get(1).metadata().get("errorCode"));
    }

    @Test
    void aQuarantineRedriveFailureClosesItsIntentRow() throws Exception {
        when(quarantine.redrive(anyString(), any()))
                .thenThrow(new IllegalStateException("store down"));
        QuarantineServlet servlet = inject(new QuarantineServlet());

        var response = invoke(servlet, "POST", Map.of(), "application/json",
                "{\"id\":\"abcdef012345/instance_1\",\"reason\":\"fixed upstream\"}",
                Map.of("CSRF-Token", "token"));

        assertEquals(500, response.getStatus());
        org.mockito.ArgumentCaptor<AuditEvent> events =
                org.mockito.ArgumentCaptor.forClass(AuditEvent.class);
        verify(console, times(2)).audit(events.capture());
        assertEquals("REDRIVE", events.getAllValues().get(0).action());
        assertEquals(List.of("INTENT", "ERROR"), events.getAllValues().stream()
                .map(AuditEvent::outcome).toList());
        assertEquals("IllegalStateException",
                events.getAllValues().get(1).metadata().get("errorCode"));
    }

    @Test
    void aQuarantineRedactFailureClosesItsIntentRow() throws Exception {
        when(quarantine.redact(anyString(), any(), any()))
                .thenThrow(new IllegalStateException("store down"));
        QuarantineServlet servlet = inject(new QuarantineServlet());

        var response = invoke(servlet, "POST", Map.of(), "application/json",
                "{\"id\":\"abcdef012345/instance_1\",\"action\":\"redact\",\"reason\":\"PII\"}",
                Map.of("CSRF-Token", "token"));

        assertEquals(500, response.getStatus());
        org.mockito.ArgumentCaptor<AuditEvent> events =
                org.mockito.ArgumentCaptor.forClass(AuditEvent.class);
        verify(console, times(2)).audit(events.capture());
        assertEquals("REDACT", events.getAllValues().get(0).action());
        assertEquals(List.of("INTENT", "ERROR"), events.getAllValues().stream()
                .map(AuditEvent::outcome).toList());
        assertEquals("IllegalStateException",
                events.getAllValues().get(1).metadata().get("errorCode"));
    }

    @Test
    void aFailedElevationGrantClosesItsIntentRow() throws Exception {
        when(elevation.grant(any(), any(), any(), any(Integer.class).intValue()))
                .thenThrow(new IllegalStateException("no resolver"));
        ElevationServlet servlet = inject(new ElevationServlet());

        var response = invoke(servlet, "POST", Map.of(), "application/json",
                "{\"reason\":\"incident\"}", Map.of("CSRF-Token", "token"));

        assertEquals(503, response.getStatus());
        org.mockito.ArgumentCaptor<AuditEvent> events =
                org.mockito.ArgumentCaptor.forClass(AuditEvent.class);
        verify(console, times(2)).audit(events.capture());
        assertEquals(List.of("INTENT", "ERROR"), events.getAllValues().stream()
                .map(AuditEvent::outcome).toList());
        assertEquals("ELEVATION_UNAVAILABLE",
                events.getAllValues().get(1).metadata().get("errorCode"));
    }

    @Test
    void aRevokeRefusesToRunWhenTheIntentCannotBeAudited() throws Exception {
        auditAccepted = false;
        ElevationServlet servlet = inject(new ElevationServlet());

        var response = invoke(servlet, "DELETE", Map.of(), null, null,
                Map.of("CSRF-Token", "token"));

        assertEquals(503, response.getStatus());
        assertEquals("AUDIT_UNAVAILABLE", errorCode(response));
        verify(elevation, never()).revoke(any());
    }

    @Test
    void anAdministratorMayRevokeAnotherUsersElevation() throws Exception {
        ElevationServlet servlet = inject(new ElevationServlet());

        var response = invoke(servlet, "DELETE", Map.of("user", "bob"), null, null,
                Map.of("CSRF-Token", "token"));

        assertEquals(200, response.getStatus());
        verify(elevation).revoke("bob");
        verify(elevation, never()).revoke("admin");
    }

    // --- exports and cancellations -------------------------------------------------------------

    @Test
    void theListExportWritesAHeaderRowAndNeutralisesAFormulaPrefix() throws Exception {
        ListCsvServlet servlet = inject(new ListCsvServlet());

        var response = invoke(servlet, "GET", Map.of(), null, null, null);

        assertEquals(200, response.getStatus());
        assertTrue(response.getContentType().startsWith("text/csv"));
        String csv = response.getOutputAsString();
        assertTrue(csv.startsWith("id,topic,topicLabel,state"), csv);
        assertTrue(csv.contains("'=cmd"), "a formula prefix is neutralised, not executed: " + csv);
        assertEquals("1", response.getHeader("X-Jobs-Returned"));
        assertEquals("false", response.getHeader("X-Jobs-Truncated"));
    }

    @Test
    void listCsvReportsScanWindowTruncationEvenWhenCountsMatch() throws Exception {
        when(queryService.list(any(), any(), eq(true))).thenReturn(listResponse(
                new JobDtos.Pagination(1, 1, false, true, "2026-12-11T00:00:00Z", null,
                        false, 1)));
        ListCsvServlet servlet = inject(new ListCsvServlet());

        var response = invoke(servlet, "GET", Map.of(), null, null, null);

        assertEquals(200, response.getStatus());
        assertEquals("true", response.getHeader("X-Jobs-Truncated"));
        assertEquals("1", response.getHeader("X-Jobs-Returned"));
        assertEquals("1", response.getHeader("X-Jobs-Available"));
    }

    @Test
    void listCsvReportsRowCapTruncationWhenAvailableExceedsReturned() throws Exception {
        when(queryService.list(any(), any(), eq(true))).thenReturn(listResponse(
                new JobDtos.Pagination(1, 5, true, false, "2026-12-11T00:00:00Z", null,
                        false, 1)));
        ListCsvServlet servlet = inject(new ListCsvServlet());

        var response = invoke(servlet, "GET", Map.of(), null, null, null);

        assertEquals(200, response.getStatus());
        assertEquals("true", response.getHeader("X-Jobs-Truncated"));
        assertEquals("1", response.getHeader("X-Jobs-Returned"));
        assertEquals("5", response.getHeader("X-Jobs-Available"));
    }

    @Test
    void listCsvRefusesANonIntegerLimitWith400() throws Exception {
        ListCsvServlet servlet = inject(new ListCsvServlet());

        var response = invoke(servlet, "GET", Map.of("limit", "not-a-number"), null, null, null);

        assertEquals(400, response.getStatus());
        assertEquals("BAD_REQUEST", errorCode(response));
        verify(queryService, never()).list(any(), any(), eq(true));
    }

    @Test
    void elevationAuditStampsRequestedMinutesOnIntentAndEffectiveMinutesOnOk() throws Exception {
        Instant granted = Instant.parse("2026-06-01T10:00:00Z");
        when(elevation.grant(any(), any(), any(), any(Integer.class).intValue()))
                .thenReturn(new ElevationService.State("17", "admin", "incident", "INC-1",
                        granted, granted.plusSeconds(120 * 60L)));

        var response = invoke(inject(new ElevationServlet()), "POST", Map.of(), "application/json",
                "{\"reason\":\"incident\",\"ticket\":\"INC-1\",\"minutes\":9999}",
                Map.of("CSRF-Token", "token"));

        assertEquals(200, response.getStatus());
        org.mockito.ArgumentCaptor<io.github.rohithv16.aem.jobmanager.audit.AuditEvent> captor =
                org.mockito.ArgumentCaptor.forClass(
                        io.github.rohithv16.aem.jobmanager.audit.AuditEvent.class);
        verify(console, org.mockito.Mockito.atLeastOnce()).audit(captor.capture());
        List<io.github.rohithv16.aem.jobmanager.audit.AuditEvent> events = captor.getAllValues();
        io.github.rohithv16.aem.jobmanager.audit.AuditEvent intent = events.stream()
                .filter(event -> "INTENT".equals(event.outcome())).findFirst().orElseThrow();
        io.github.rohithv16.aem.jobmanager.audit.AuditEvent ok = events.stream()
                .filter(event -> "OK".equals(event.outcome())).findFirst().orElseThrow();
        assertEquals("9999", intent.metadata().get("requestedMinutes"));
        assertEquals("120", ok.metadata().get("minutes"));
    }

    @Test
    void writeOperationsNotifyTheRelayWithTheirCorrelationId() throws Exception {
        var grant = invoke(inject(new ElevationServlet()), "POST", Map.of(), "application/json",
                "{\"reason\":\"incident\",\"ticket\":\"INC-1\",\"minutes\":30}",
                Map.of("CSRF-Token", "token", "X-AJM-Request-Id", "trace-grant"));
        assertEquals(200, grant.getStatus());
        verify(relay).afterOperation(org.mockito.ArgumentMatchers.argThat(parameters ->
                "ELEVATION".equals(parameters.action())
                        && "admin".equals(parameters.user())
                        && "admin".equals(parameters.role())
                        && "incident".equals(parameters.reason())
                        && parameters.summary().contains("Write mode enabled")
                        && parameters.items() != null
        // the server-generated correlation id is authoritative.
                        && grant.getHeader("X-AJM-Request-Id").equals(parameters.requestId())));

        var revoke = invoke(inject(new ElevationServlet()), "DELETE", Map.of(), null, null,
                Map.of("CSRF-Token", "token", "X-AJM-Request-Id", "trace-revoke"));
        assertEquals(200, revoke.getStatus());
        verify(relay).afterOperation(org.mockito.ArgumentMatchers.argThat(parameters ->
                "ELEVATION_REVOKE".equals(parameters.action())
                        && "admin".equals(parameters.user())
                        && "admin".equals(parameters.role())
                        && parameters.reason() == null
                        && parameters.summary().contains("disabled early")
                        && parameters.items() != null
                        && revoke.getHeader("X-AJM-Request-Id").equals(parameters.requestId())));

    }

    @Test
    void quarantineRedriveAndRedactNotifyTheRelayWithTheirCorrelationId() throws Exception {
        var redrive = invoke(inject(new QuarantineServlet()), "POST", Map.of(), "application/json",
                "{\"id\":\"abcdef012345/instance_1\",\"reason\":\"fixed upstream\"}",
                Map.of("CSRF-Token", "token", "X-AJM-Request-Id", "trace-redrive"));
        assertEquals(200, redrive.getStatus());
        verify(relay).afterOperation(org.mockito.ArgumentMatchers.argThat(parameters ->
                "REDRIVE".equals(parameters.action())
                        && "admin".equals(parameters.user())
                        && "admin".equals(parameters.role())
                        && "fixed upstream".equals(parameters.reason())
                        && parameters.summary().contains("new job")
                        && parameters.items() != null
                        && redrive.getHeader("X-AJM-Request-Id").equals(parameters.requestId())));

        when(quarantine.readForRedaction(anyString())).thenReturn(quarantineRecord(), redactedRecord());
        var redact = invoke(inject(new QuarantineServlet()), "POST", Map.of(), "application/json",
                "{\"id\":\"abcdef012345/instance_1\",\"action\":\"redact\",\"reason\":\"PII\"}",
                Map.of("CSRF-Token", "token", "X-AJM-Request-Id", "trace-redact"));
        assertEquals(200, redact.getStatus());
        verify(relay).afterOperation(org.mockito.ArgumentMatchers.argThat(parameters ->
                "QUARANTINE_REDACT".equals(parameters.action())
                        && "admin".equals(parameters.user())
                        && "admin".equals(parameters.role())
                        && "PII".equals(parameters.reason())
                        && parameters.summary().contains("Cleared")
                        && parameters.items() != null
                        && redact.getHeader("X-AJM-Request-Id").equals(parameters.requestId())));
    }

    // --- harness -------------------------------------------------------------------------------

    /** The request the console makes, with the guard-relevant headers and body. */
    private org.apache.sling.testing.mock.sling.servlet.MockSlingHttpServletResponse invoke(
            ApiServlet servlet, String method, Map<String, String> parameters, String contentType,
            String body, Map<String, String> headers) throws Exception {
        context.response().reset();
        Resource resource = context.create().resource("/content/api/test-" + (requestCount++),
                "sling:resourceType", ApiResources.AUDIT);
        MockSlingHttpServletRequest request = new MockSlingHttpServletRequest(
                adminResolver(), context.bundleContext());
        java.util.Enumeration<String> attributes = context.request().getAttributeNames();
        while (attributes.hasMoreElements()) {
            String name = attributes.nextElement();
            request.setAttribute(name, context.request().getAttribute(name));
        }
        request.setResource(resource);
        request.setMethod(method);
        java.util.Map<String, Object> params = new java.util.HashMap<>(parameters);
        request.setParameterMap(params);
        ((MockRequestPathInfo) request.getRequestPathInfo()).setExtension("json");
        if (contentType != null) {
            request.setContentType(contentType);
        }
        if (body != null) {
            request.setContent(body.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        if (headers != null) {
            headers.forEach(request::setHeader);
        }
        servlet.service(request, context.response());
        return context.response();
    }

    /** A request resolver that reports the authenticated user the API expects. */
    private ResourceResolver adminResolver() {
        ResourceResolver delegate = context.resourceResolver();
        ResourceResolver resolver = mock(ResourceResolver.class, AdditionalAnswers.delegatesTo(delegate));
        when(resolver.getUserID()).thenReturn("admin");
        try {
            UserManager userManager = userManager();
            when(resolver.adaptTo(UserManager.class)).thenReturn(userManager);
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
        return resolver;
    }

    private static Map<String, Object> body(
            org.apache.sling.testing.mock.sling.servlet.MockSlingHttpServletResponse response)
            throws Exception {
        return Json.MAPPER.readValue(response.getOutputAsString(), new TypeReference<>() { });
    }

    private static String errorCode(
            org.apache.sling.testing.mock.sling.servlet.MockSlingHttpServletResponse response)
            throws Exception {
        @SuppressWarnings("unchecked")
        Map<String, Object> error = (Map<String, Object>) body(response).get("error");
        return error == null ? null : String.valueOf(error.get("code"));
    }

    private static String message(
            org.apache.sling.testing.mock.sling.servlet.MockSlingHttpServletResponse response)
            throws Exception {
        @SuppressWarnings("unchecked")
        Map<String, Object> error = (Map<String, Object>) body(response).get("error");
        return error == null ? "" : String.valueOf(error.get("message"));
    }

    private <T extends ApiServlet> T inject(T servlet) throws Exception {
        set(servlet, "context", console);
        set(servlet, "auditService", auditService);
        set(servlet, "quarantine", quarantine);
        set(servlet, "catalog", catalog);
        set(servlet, "roleResolver", roleResolver());
        set(servlet, "elevation", elevation);
        set(servlet, "queryService", queryService);
        set(servlet, "deployment", deployment());
        set(servlet, "slingSettings", slingSettings());
        set(servlet, "relay", relay);
        return servlet;
    }

    /** Injects the references a given servlet actually declares; the rest are skipped. */
    private static void set(Object target, String field, Object value) throws Exception {
        for (Class<?> type = target.getClass(); type != null; type = type.getSuperclass()) {
            try {
                Field declared = type.getDeclaredField(field);
                declared.setAccessible(true);
                declared.set(target, value);
                return;
            } catch (NoSuchFieldException exception) {
                // not this class: keep walking up
            }
        }
    }

    // --- fixtures ------------------------------------------------------------------------------

    private static JobDtos.QuarantineRecord quarantineRecord() {
        return new JobDtos.QuarantineRecord("abcdef012345/instance_1", "job-1", "abcdef012345",
                "com/acme/import", "Import", "default", "FAILED", "ERROR", "boom",
                Map.of("path", "/content/dam/a.jpg"), false, "stack", "log", false, false,
                "2026-12-11T00:00:00Z", null, null, 42L, null, null);
    }

    private static JobDtos.QuarantineRecord redactedRecord() {
        return new JobDtos.QuarantineRecord("abcdef012345/instance_1", "job-1", "abcdef012345",
                "com/acme/import", "Import", "default", "FAILED", "ERROR", null, Map.of(), true,
                null, null, false, false, "2026-12-11T00:00:00Z", null, null, 42L, null, null);
    }

    private static JobDtos.QuarantinePage page() {
        return new JobDtos.QuarantinePage(List.of(quarantineRecord()), 1, false, List.of("abcdef012345"),
                "2026-12-11T00:00:00Z", false, 0);
    }

    private static JobDtos.RedactionResult redaction() {
        return new JobDtos.RedactionResult("abcdef012345/instance_1", "admin", "PII",
                List.of("resultMessage", "stack", "logTail"), false, false,
                "not versionable", "irreversible for the live repository only", 
                "2026-12-11T00:00:00Z");
    }

    private static JobDtos.Capabilities admin() {
        return new JobDtos.Capabilities("admin", true, true, true, true, true, true, false, true, null);
    }

    private static JobDtos.Capabilities operator() {
        return new JobDtos.Capabilities("operator", true, true, true, false, true, false,
                false, true, null);
    }

    private static JobDtos.Capabilities viewer() {
        return new JobDtos.Capabilities("viewer", true, false, false, false, false, false,
                false, false, null);
    }

    private static JobDtos.Capabilities readOnlyAdmin() {
        return new JobDtos.Capabilities("admin", true, false, false, false, false, true, true,
                false, null);
    }

    private static RoleResolver roleResolver() {
        RoleResolver resolver = mock(RoleResolver.class);
        when(resolver.capabilities(any())).thenReturn(admin());
        when(resolver.roleOf(any(), any())).thenReturn(Role.ADMIN);
        when(resolver.groupPaths(any(), any())).thenReturn(List.of(
                new RoleResolver.MembershipPath("admins", "admin", List.of("alice", "admins"))));
        return resolver;
    }

    private static TopicCatalog catalog() {
        TopicCatalog catalog = mock(TopicCatalog.class);
        when(catalog.isCustom(anyString())).thenReturn(true);
        when(catalog.label(anyString())).thenReturn("Import");
        return catalog;
    }

    private static DeploymentProfileService deployment() {
        DeploymentProfileService deployment = mock(DeploymentProfileService.class);
        when(deployment.tierName()).thenReturn("author");
        when(deployment.writesAllowedByTier()).thenReturn(true);
        return deployment;
    }

    private static SlingSettingsService slingSettings() {
        SlingSettingsService settings = mock(SlingSettingsService.class);
        when(settings.getSlingId()).thenReturn("instance-1");
        return settings;
    }

    /**
     * A user tree with one configured group, one direct member and one nested group - the shape an
     * attestation has to walk without under-reporting inherited access.
     */
    private UserManager userManager() throws Exception {
        User alice = mock(User.class);
        when(alice.getID()).thenReturn("alice");
        when(alice.hasProperty("profile/email")).thenReturn(true);
        Value email = mock(Value.class);
        when(email.getString()).thenReturn("alice@acme.com");
        when(alice.getProperty("profile/email")).thenReturn(new Value[] { email });

        Group nested = mock(Group.class);
        when(nested.getID()).thenReturn("nested");

        Group admins = mock(Group.class);
        when(admins.getID()).thenReturn("admins");
        Iterator<Authorizable> members = List.<Authorizable>of(alice, nested).iterator();
        when(admins.getDeclaredMembers()).thenReturn(members);
        when(nested.getDeclaredMembers()).thenReturn(List.<Authorizable>of().iterator());
        when(nested.memberOf()).thenReturn(List.<Group>of(admins).iterator());
        when(alice.memberOf()).thenReturn(List.<Group>of(admins).iterator());

        UserManager userManager = mock(UserManager.class);
        when(userManager.getAuthorizable("admins")).thenReturn(admins);
        when(userManager.getAuthorizable("alice")).thenReturn(alice);
        when(userManager.getAuthorizable("nested")).thenReturn(nested);
        when(userManager.getAuthorizable("operators")).thenReturn(null);
        when(userManager.getAuthorizable("viewers")).thenReturn(null);
        return userManager;
    }

    private static JobDtos.ListResponse listResponse() {
        return listResponse(new JobDtos.Pagination(1, 1, false, false,
                "2026-12-11T00:00:00Z", null, false, 1));
    }

    private static JobDtos.ListResponse listResponse(JobDtos.Pagination pagination) {
        JobDtos.Job job = new JobDtos.Job("=cmd", "com/acme/import", "Import", "SUCCEEDED",
                "SUCCEEDED", "2026-12-11T00:00:00Z", "2026-12-11T00:00:01Z",
                "2026-12-11T00:01:00Z", 12L, "12 ms", 0, 0, null, null, "default", null, 0, 0,
                true, List.of(), List.of(), Map.of(), List.of(),
                Map.of(), null, null, null, null, null, null, null, null, null, null, false);
        return new JobDtos.ListResponse(List.of(job), new JobDtos.Summary(1, 0, 0, 1, 0, 0),
                Map.of(), List.of(), List.of(),
                pagination,
                List.of(), false, List.of("SUCCEEDED"), admin(), "2026-12-11T00:00:00Z", List.of(),
                null, null, JobDtos.Summary.empty());
    }

}

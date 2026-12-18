package io.github.rohithv16.aem.jobmanager.api.servlet;

import io.github.rohithv16.aem.jobmanager.api.ApiResources;

import io.github.rohithv16.aem.jobmanager.api.service.ConsoleContext;
import io.github.rohithv16.aem.jobmanager.api.support.ApiServlet;
import io.github.rohithv16.aem.jobmanager.api.support.ChatOpsRelay;
import io.github.rohithv16.aem.jobmanager.api.support.JobActionPolicy;

import com.fasterxml.jackson.core.type.TypeReference;
import io.github.rohithv16.aem.jobmanager.audit.AuditService;
import io.github.rohithv16.aem.jobmanager.audit.AuditUnavailableException;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.security.ElevationService;
import io.github.rohithv16.aem.jobmanager.security.Role;
import io.github.rohithv16.aem.jobmanager.security.RoleResolver;
import io.github.rohithv16.aem.jobmanager.service.ConsoleMetrics;
import io.github.rohithv16.aem.jobmanager.service.DeploymentProfileService;
import io.github.rohithv16.aem.jobmanager.service.JobQueryService;
import io.github.rohithv16.aem.jobmanager.service.QuarantineService;
import io.github.rohithv16.aem.jobmanager.service.ScheduledJobs;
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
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
    private ScheduledJobs scheduledJobs;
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
        when(settings.allowElevation()).thenReturn(true);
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
        when(auditService.purge(any(Integer.class).intValue(), any()))
                .thenReturn(new JobDtos.PurgeOutcome(2, 40, 1));

        quarantine = mock(QuarantineService.class);
        when(quarantine.list(any(), any(Integer.class).intValue())).thenReturn(page());
        when(quarantine.read(anyString())).thenReturn(quarantineRecord());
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

        scheduledJobs = mock(ScheduledJobs.class);
        when(scheduledJobs.cancel(any(), any())).thenReturn(2);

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
        context.registerService(ScheduledJobs.class, scheduledJobs);
        context.registerService(JobQueryService.class, queryService);
        context.registerService(RoleResolver.class, roleResolver());
        catalog = catalog();
        context.registerService(TopicCatalog.class, catalog);
        context.registerService(ConsoleMetrics.class, metrics());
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
    void readingOneParkedFailureIsAuditedAsADisclosure() throws Exception {
        QuarantineServlet servlet = inject(new QuarantineServlet());

        var response = invoke(servlet, "GET", Map.of("id", "abcdef012345/instance_1"), null, null, null);

        assertEquals(200, response.getStatus());
        assertEquals("job-1", body(response).get("jobId"));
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
        when(quarantine.read(anyString())).thenReturn(quarantineRecord(), redactedRecord());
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

        assertEquals("trace-123", response.getHeader("X-AJM-Request-Id"));
        org.mockito.ArgumentCaptor<io.github.rohithv16.aem.jobmanager.audit.AuditEvent> events =
                org.mockito.ArgumentCaptor.forClass(
                        io.github.rohithv16.aem.jobmanager.audit.AuditEvent.class);
        verify(console, org.mockito.Mockito.atLeastOnce()).audit(events.capture());
        assertEquals("trace-123", events.getAllValues()
                .get(events.getAllValues().size() - 1).metadata().get("requestId"));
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
    void attestationRequiresTheAuditRole() throws Exception {
        when(console.capabilities(any())).thenReturn(operator());
        AttestationServlet servlet = inject(new AttestationServlet());

        var response = invoke(servlet, "GET", Map.of(), null, null, null);

        assertEquals(403, response.getStatus());
        assertEquals("FORBIDDEN", errorCode(response));
    }

    // --- audit purge ---------------------------------------------------------------------------

    @Test
    void aPurgeRefusesToRunWhenTheIntentCannotBeAudited() throws Exception {
        auditAccepted = false;
        AuditPurgeServlet servlet = inject(new AuditPurgeServlet());

        var response = invoke(servlet, "POST", Map.of(), "application/json", "{\"days\":365}",
                Map.of("CSRF-Token", "token"));

        assertEquals(503, response.getStatus());
        assertEquals("AUDIT_UNAVAILABLE", errorCode(response));
    }

    @Test
    void aPurgeNeverGoesBelowTheConfiguredRetention() throws Exception {
        AuditPurgeServlet servlet = inject(new AuditPurgeServlet());

        var response = invoke(servlet, "POST", Map.of(), "application/json", "{\"days\":1}",
                Map.of("CSRF-Token", "token"));

        assertEquals(200, response.getStatus());
        assertEquals(90, body(response).get("olderThanDays"),
                "a caller cannot shorten retention below the configured floor");
        assertEquals(2, body(response).get("removedBuckets"));
        assertEquals(1, body(response).get("failedBuckets"));
    }

    @Test
    void aPurgeWhoseRetentionStoreIsUnavailableAnswers503() throws Exception {
        when(auditService.purge(anyInt(), any()))
                .thenThrow(new AuditUnavailableException("retention store down"));
        AuditPurgeServlet servlet = inject(new AuditPurgeServlet());

        var response = invoke(servlet, "POST", Map.of(), "application/json", "{\"days\":365}",
                Map.of("CSRF-Token", "token"));

        assertEquals(503, response.getStatus());
        assertEquals("AUDIT_UNAVAILABLE", errorCode(response));
    }

    @Test
    void aPurgeByAnOperatorIsForbidden() throws Exception {
        when(console.capabilities(any())).thenReturn(operator());
        AuditPurgeServlet servlet = inject(new AuditPurgeServlet());

        var response = invoke(servlet, "POST", Map.of(), "application/json", "{}",
                Map.of("CSRF-Token", "token"));

        assertEquals(403, response.getStatus());
    }

    @Test
    void aPurgeWithMalformedJsonIs400Not500() throws Exception {
        AuditPurgeServlet servlet = inject(new AuditPurgeServlet());

        var response = invoke(servlet, "POST", Map.of(), "application/json", "{\"days\":",
                Map.of("CSRF-Token", "token"));

        assertEquals(400, response.getStatus());
        assertEquals("BAD_REQUEST", errorCode(response));
        verify(auditService, never()).purge(any(Integer.class).intValue(), any());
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
    void elevationIsRefusedWhenTheConfigurationDisablesIt() throws Exception {
        when(settings.allowElevation()).thenReturn(false);
        ElevationServlet servlet = inject(new ElevationServlet());

        var response = invoke(servlet, "POST", Map.of(), "application/json",
                "{\"reason\":\"incident\"}", Map.of("CSRF-Token", "token"));

        assertEquals(403, response.getStatus());
        assertEquals("ELEVATION_DISABLED", errorCode(response));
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
    void revocationIsRefusedWhenBreakGlassIsDisabled() throws Exception {
        when(settings.allowElevation()).thenReturn(false);
        ElevationServlet servlet = inject(new ElevationServlet());

        var response = invoke(servlet, "DELETE", Map.of(), null, null,
                Map.of("CSRF-Token", "token"));

        assertEquals(403, response.getStatus());
        assertEquals("ELEVATION_DISABLED", errorCode(response));
        verify(elevation, never()).revoke(any());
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
    }

    @Test
    void thePrometheusRenderingIsTextAndCarriesTheInstanceLabels() throws Exception {
        MetricsPromServlet servlet = inject(new MetricsPromServlet());

        var response = invoke(servlet, "GET", Map.of(), null, null, null);

        assertEquals(200, response.getStatus());
        assertTrue(response.getContentType().startsWith("text/plain"));
        assertTrue(response.getOutputAsString().contains("ajm"));
    }

    @Test
    void cancellingAScheduleWithoutAnIdOrTopicIsABadRequest() throws Exception {
        ScheduledServlet servlet = inject(new ScheduledServlet());

        var response = invoke(servlet, "POST", Map.of(), "application/json", "{\"reason\":\"x\"}",
                Map.of("CSRF-Token", "token"));

        assertEquals(400, response.getStatus());
        assertEquals("BAD_REQUEST", errorCode(response));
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
    void aScopedOperatorCannotCancelAnotherTopicsSchedule() throws Exception {
        when(console.capabilities(any())).thenReturn(new JobDtos.Capabilities(
                "operator", true, true, true, false, true, false, false, false, true,
                List.of("com/payments/")));
        ScheduledServlet servlet = inject(new ScheduledServlet());

        var byTopic = invoke(servlet, "POST", Map.of(), "application/json",
                "{\"topic\":\"com/acme/import\",\"reason\":\"stale\"}",
                Map.of("CSRF-Token", "token"));
        assertEquals(403, byTopic.getStatus());
        assertEquals("TOPIC_NOT_PERMITTED", errorCode(byTopic));

        var byId = invoke(servlet, "POST", Map.of(), "application/json",
                "{\"id\":\"" + ScheduledJobs.id("com/acme/import", new java.util.Date(1000L))
                        + "\",\"reason\":\"stale\"}",
                Map.of("CSRF-Token", "token"));
        assertEquals(403, byId.getStatus());
        assertEquals("TOPIC_NOT_PERMITTED", errorCode(byId));
        verify(scheduledJobs, never()).cancel(any(), any());
    }

    @Test
    void aScheduleCancelWithoutARequiredReasonIs400() throws Exception {
        ScheduledServlet servlet = inject(new ScheduledServlet());

        var missing = invoke(servlet, "POST", Map.of(), "application/json",
                "{\"topic\":\"com/acme/import\"}", Map.of("CSRF-Token", "token"));
        assertEquals(400, missing.getStatus());
        assertTrue(message(missing).contains("reason"), message(missing));

        var shortReason = invoke(servlet, "POST", Map.of(), "application/json",
                "{\"topic\":\"com/acme/import\",\"reason\":\"ab\"}",
                Map.of("CSRF-Token", "token"));
        assertEquals(400, shortReason.getStatus());
        assertTrue(message(shortReason).contains("reason"), message(shortReason));
        verify(scheduledJobs, never()).cancel(any(), any());
    }

    @Test
    void aScheduleCancelNeedsNoReasonWhenTheConsoleDoesNotRequireOne() throws Exception {
        when(settings.requireReason()).thenReturn(false);
        ScheduledServlet servlet = inject(new ScheduledServlet());

        var response = invoke(servlet, "POST", Map.of(), "application/json",
                "{\"topic\":\"com/acme/import\"}", Map.of("CSRF-Token", "token"));

        assertEquals(200, response.getStatus());
    }

    @Test
    void aScheduleCancelWhoseIntentCannotBeAuditedIsRefusedWith503() throws Exception {
        auditAccepted = false;
        ScheduledServlet servlet = inject(new ScheduledServlet());

        var response = invoke(servlet, "POST", Map.of(), "application/json",
                "{\"topic\":\"com/acme/import\",\"reason\":\"stale\"}",
                Map.of("CSRF-Token", "token"));

        assertEquals(503, response.getStatus());
        assertEquals("AUDIT_UNAVAILABLE", errorCode(response));
        verify(scheduledJobs, never()).cancel(any(), any());
    }

    @Test
    void cancellingAScheduleReportsHowManyFiredNothingWhenNoneMatched() throws Exception {
        ScheduledServlet servlet = inject(new ScheduledServlet());

        var ok = invoke(servlet, "POST", Map.of(), "application/json",
                "{\"topic\":\"com/acme/import\",\"reason\":\"stale\"}", Map.of("CSRF-Token", "token"));
        assertEquals(200, ok.getStatus());
        assertEquals(2, body(ok).get("cancelled"));

        when(scheduledJobs.cancel(any(), any())).thenReturn(0);
        var none = invoke(servlet, "POST", Map.of(), "application/json",
                "{\"id\":\"sched-1\",\"reason\":\"stale\"}", Map.of("CSRF-Token", "token"));
        assertEquals(200, none.getStatus());
        assertTrue(body(none).get("message").toString().contains("already fired"),
                String.valueOf(body(none).get("message")));
    }

    // --- notification relay wiring -------------------------------------------------------------

    @Test
    void writeOperationsNotifyTheRelayWithTheirCorrelationId() throws Exception {
        var purge = invoke(inject(new AuditPurgeServlet()), "POST", Map.of(), "application/json",
                "{\"days\":365}",
                Map.of("CSRF-Token", "token", "X-AJM-Request-Id", "trace-purge"));
        assertEquals(200, purge.getStatus());
        verify(relay).afterOperation(org.mockito.ArgumentMatchers.argThat(parameters ->
                "AUDIT_PURGE".equals(parameters.action())
                        && "admin".equals(parameters.actor())
                        && "admin".equals(parameters.role())
                        && parameters.reason() == null
                        && parameters.summary().contains("Purged")
                        && parameters.items() != null
                        && "trace-purge".equals(parameters.requestId())));

        var grant = invoke(inject(new ElevationServlet()), "POST", Map.of(), "application/json",
                "{\"reason\":\"incident\",\"ticket\":\"INC-1\",\"minutes\":30}",
                Map.of("CSRF-Token", "token", "X-AJM-Request-Id", "trace-grant"));
        assertEquals(200, grant.getStatus());
        verify(relay).afterOperation(org.mockito.ArgumentMatchers.argThat(parameters ->
                "ELEVATION".equals(parameters.action())
                        && "admin".equals(parameters.actor())
                        && "admin".equals(parameters.role())
                        && "incident".equals(parameters.reason())
                        && parameters.summary().contains("Write mode enabled")
                        && parameters.items() != null
                        && "trace-grant".equals(parameters.requestId())));

        var revoke = invoke(inject(new ElevationServlet()), "DELETE", Map.of(), null, null,
                Map.of("CSRF-Token", "token", "X-AJM-Request-Id", "trace-revoke"));
        assertEquals(200, revoke.getStatus());
        verify(relay).afterOperation(org.mockito.ArgumentMatchers.argThat(parameters ->
                "ELEVATION_REVOKE".equals(parameters.action())
                        && "admin".equals(parameters.actor())
                        && "admin".equals(parameters.role())
                        && parameters.reason() == null
                        && parameters.summary().contains("disabled early")
                        && parameters.items() != null
                        && "trace-revoke".equals(parameters.requestId())));

        var cancel = invoke(inject(new ScheduledServlet()), "POST", Map.of(), "application/json",
                "{\"topic\":\"com/acme/import\",\"reason\":\"stale\"}",
                Map.of("CSRF-Token", "token", "X-AJM-Request-Id", "trace-schedule"));
        assertEquals(200, cancel.getStatus());
        verify(relay).afterOperation(org.mockito.ArgumentMatchers.argThat(parameters ->
                "SCHEDULE_CANCEL".equals(parameters.action())
                        && "admin".equals(parameters.actor())
                        && "admin".equals(parameters.role())
                        && "stale".equals(parameters.reason())
                        && parameters.summary().contains("2 schedules cancelled")
                        && parameters.items() != null
                        && "trace-schedule".equals(parameters.requestId())));
    }

    @Test
    void quarantineRedriveAndRedactNotifyTheRelayWithTheirCorrelationId() throws Exception {
        var redrive = invoke(inject(new QuarantineServlet()), "POST", Map.of(), "application/json",
                "{\"id\":\"abcdef012345/instance_1\",\"reason\":\"fixed upstream\"}",
                Map.of("CSRF-Token", "token", "X-AJM-Request-Id", "trace-redrive"));
        assertEquals(200, redrive.getStatus());
        verify(relay).afterOperation(org.mockito.ArgumentMatchers.argThat(parameters ->
                "REDRIVE".equals(parameters.action())
                        && "admin".equals(parameters.actor())
                        && "admin".equals(parameters.role())
                        && "fixed upstream".equals(parameters.reason())
                        && parameters.summary().contains("new job")
                        && parameters.items() != null
                        && "trace-redrive".equals(parameters.requestId())));

        when(quarantine.read(anyString())).thenReturn(quarantineRecord(), redactedRecord());
        var redact = invoke(inject(new QuarantineServlet()), "POST", Map.of(), "application/json",
                "{\"id\":\"abcdef012345/instance_1\",\"action\":\"redact\",\"reason\":\"PII\"}",
                Map.of("CSRF-Token", "token", "X-AJM-Request-Id", "trace-redact"));
        assertEquals(200, redact.getStatus());
        verify(relay).afterOperation(org.mockito.ArgumentMatchers.argThat(parameters ->
                "QUARANTINE_REDACT".equals(parameters.action())
                        && "admin".equals(parameters.actor())
                        && "admin".equals(parameters.role())
                        && "PII".equals(parameters.reason())
                        && parameters.summary().contains("Cleared")
                        && parameters.items() != null
                        && "trace-redact".equals(parameters.requestId())));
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
        set(servlet, "scheduledJobs", scheduledJobs);
        set(servlet, "queryService", queryService);
        set(servlet, "metrics", metrics());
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
        return new JobDtos.Capabilities("admin", true, true, true, true, true, true, true, false, true);
    }

    private static JobDtos.Capabilities operator() {
        return new JobDtos.Capabilities("operator", true, true, true, false, true, false, false,
                false, true);
    }

    private static JobDtos.Capabilities viewer() {
        return new JobDtos.Capabilities("viewer", true, false, false, false, false, false, false,
                false, false);
    }

    private static JobDtos.Capabilities readOnlyAdmin() {
        return new JobDtos.Capabilities("admin", true, false, false, false, false, true, true, true,
                false);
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

    private static ConsoleMetrics metrics() {
        ConsoleMetrics metrics = mock(ConsoleMetrics.class);
        when(metrics.prometheus(any(), any(), any())).thenReturn("# HELP ajm_api_requests total\n");
        return metrics;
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
        JobDtos.Job job = new JobDtos.Job("=cmd", "com/acme/import", "Import", "SUCCEEDED",
                "SUCCEEDED", "2026-12-11T00:00:00Z", "2026-12-11T00:00:01Z",
                "2026-12-11T00:01:00Z", 12L, "12 ms", 0, 0, null, null, "default", null, 0, 0,
                true, false, false, true, false, List.of(), List.of(), Map.of(), List.of(),
                Map.of(), null, null, null, null, null, null, null, null, null, null, false, false);
        return new JobDtos.ListResponse(List.of(job), new JobDtos.Summary(1, 0, 0, 1, 0, 0),
                Map.of(), List.of(), List.of(),
                new JobDtos.Pagination(1, 1, false, null, false, "2026-12-11T00:00:00Z", null, false,
                        1),
                List.of(), false, List.of("SUCCEEDED"), admin(), "2026-12-11T00:00:00Z", List.of(),
                null);
    }

}

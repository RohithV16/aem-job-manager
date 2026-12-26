package io.github.rohithv16.aem.jobmanager.api.model;

import io.github.rohithv16.aem.jobmanager.api.ApiResources;
import io.github.rohithv16.aem.jobmanager.api.service.impl.ConsoleContextImpl;

import io.github.rohithv16.aem.jobmanager.api.service.ConsoleContext;
import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.api.support.JobActionPolicy;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.security.ElevationService;
import io.github.rohithv16.aem.jobmanager.security.RoleResolver;
import io.github.rohithv16.aem.jobmanager.service.DeploymentProfileService;
import io.github.rohithv16.aem.jobmanager.service.EnvironmentIdentity;
import io.github.rohithv16.aem.jobmanager.service.JobControlService;
import io.wcm.testing.mock.aem.junit5.AemContext;
import io.wcm.testing.mock.aem.junit5.AemContextExtension;
import org.apache.sling.api.resource.Resource;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.testing.mock.sling.servlet.MockSlingHttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.AdditionalAnswers;

import java.util.Enumeration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The explainer states facts and runs the real gate; it must never invent a verdict. Each case
 * asserts which of the three answers came back - a derived verdict, {@code factsOnly}, or a coded
 * refusal - because "no answer" and "allowed" must not look alike.
 */
@ExtendWith(AemContextExtension.class)
class ExplainModelAemContextTest {

    private final AemContext context = new AemContext();

    private JobManagerSettings settings;
    private ConsoleContext console;
    private RoleResolver roleResolver;
    private JobControlService controlService;
    private ElevationService elevation;
    private int pathCounter;

    @BeforeEach
    void setUp() {
        settings = mock(JobManagerSettings.class);
        when(settings.readOnlyMode()).thenReturn(true);

        roleResolver = mock(RoleResolver.class);
        when(roleResolver.capabilities(any())).thenReturn(admin());
        when(roleResolver.capabilitiesFor(any(), any())).thenReturn(operator());
        when(roleResolver.groupPaths(any(), any())).thenReturn(List.of(
                new RoleResolver.MembershipPath("jm-operators", "operator",
                        List.of("alice", "jm-operators"))));

        elevation = mock(ElevationService.class);

        console = mock(ConsoleContext.class);
        when(console.settings()).thenReturn(settings);
        when(console.capabilities(any())).thenReturn(admin());
        when(console.capabilitiesFor(any(), any())).thenReturn(operator());
        when(console.tierName()).thenReturn("author");
        when(console.elevation()).thenReturn(elevation);

        controlService = mock(JobControlService.class);
        when(controlService.plan(any(), any())).thenReturn(new JobDtos.ActionPlan("STOP", true,
                List.of(new JobDtos.ActionPlanItem("job-1", "STOP", true, "OK", "ACTIVE", "ACTIVE")),
                1, 0));

        context.registerService(JobManagerSettings.class, settings);
        context.registerService(RoleResolver.class, roleResolver);
        context.registerService(ConsoleContext.class, console);
        context.registerService(JobControlService.class, controlService);
        context.registerService(ElevationService.class, elevation);
        context.addModelsForClasses(ExplainModel.class);
    }

    @Test
    void theVerdictIsTheGatesOwnAnswer() {
        ExplainModel model = request(Map.of("action", "STOP", "jobId", "job-1"))
                .adaptTo(ExplainModel.class);

        assertEquals(200, context.response().getStatus());
        @SuppressWarnings("unchecked")
        Map<String, Object> verdict = (Map<String, Object>) model.getData().get("verdict");
        assertEquals(Boolean.FALSE, verdict.get("factsOnly"));
        assertEquals(Boolean.TRUE, verdict.get("allowed"));
        assertNull(verdict.get("failingCheck"));
        assertEquals("ACTIVE", verdict.get("previousState"));
        assertTrue(verdict.get("source").toString().contains("JobControlService.plan"));
    }

    @Test
    void aRefusalNamesTheFactThatProducedIt() {
        when(controlService.plan(any(), any())).thenReturn(new JobDtos.ActionPlan("STOP", true,
                List.of(new JobDtos.ActionPlanItem("job-1", "STOP", false,
                        JobActionPolicy.READ_ONLY, "ACTIVE", "ACTIVE")), 0, 1));

        ExplainModel model = request(Map.of("action", "STOP", "jobId", "job-1"))
                .adaptTo(ExplainModel.class);

        @SuppressWarnings("unchecked")
        Map<String, Object> verdict = (Map<String, Object>) model.getData().get("verdict");
        assertEquals(Boolean.FALSE, verdict.get("allowed"));
        assertEquals(JobActionPolicy.READ_ONLY, verdict.get("reason"));
        assertEquals("readOnlyMode (and no live elevation)", verdict.get("failingCheck"));
        assertTrue(verdict.get("message").toString().contains("read-only mode"),
                verdict.get("message").toString());
    }

    @Test
    void withoutAnActionOrAJobIdTheAnswerIsFactsOnly() {
        ExplainModel noAction = request(Map.of("jobId", "job-1")).adaptTo(ExplainModel.class);
        @SuppressWarnings("unchecked")
        Map<String, Object> first = (Map<String, Object>) noAction.getData().get("verdict");
        assertEquals(Boolean.TRUE, first.get("factsOnly"));
        assertNull(first.get("allowed"));
        // Name what is missing. Telling a caller who supplied jobId to supply jobId reads as a bug.
        assertTrue(first.get("message").toString().contains("Supply action to derive a verdict for job job-1"),
                first.get("message").toString());

        ExplainModel noJob = request(Map.of("action", "STOP")).adaptTo(ExplainModel.class);
        @SuppressWarnings("unchecked")
        Map<String, Object> second = (Map<String, Object>) noJob.getData().get("verdict");
        assertEquals(Boolean.TRUE, second.get("factsOnly"));
        assertTrue(second.get("message").toString().contains("Supply jobId to derive a verdict for action STOP"),
                second.get("message").toString());
    }

    @Test
    void theIdParameterIsAcceptedLikeTheDetailEndpoint() {
        ExplainModel model = request(Map.of("id", "2026/12/13/job-9", "action", "STOP"))
                .adaptTo(ExplainModel.class);
        @SuppressWarnings("unchecked")
        Map<String, Object> verdict = (Map<String, Object>) model.getData().get("verdict");
        assertEquals("2026/12/13/job-9", verdict.get("jobId"));
        assertEquals(Boolean.FALSE, verdict.get("factsOnly"));
    }

    @Test
    void anUnsafeJobIdIsRefusedWith400BeforeCallingTheGate() {
        ExplainModel model = request(Map.of("action", "STOP", "jobId", "1' or '1'='1"))
                .adaptTo(ExplainModel.class);

        assertEquals(400, context.response().getStatus());
        assertEquals("INVALID_JOB_ID", ((Map<?, ?>) model.getData().get("error")).get("code"));
        org.mockito.Mockito.verify(controlService, org.mockito.Mockito.never()).plan(any(), any());
    }

    @Test
    void aGateThatRefusesTheRequestItselfIsReportedNotGuessed() {
        when(controlService.plan(any(), any()))
                .thenThrow(ApiException.badRequest("Unsupported action: EXPLODE"));

        ExplainModel model = request(Map.of("action", "EXPLODE", "jobId", "job-1"))
                .adaptTo(ExplainModel.class);

        @SuppressWarnings("unchecked")
        Map<String, Object> verdict = (Map<String, Object>) model.getData().get("verdict");
        assertEquals("INVALID_REQUEST", verdict.get("failingCheck"));
        assertEquals("none", verdict.get("source"));
        assertTrue(verdict.get("message").toString().contains("Unsupported action"));
    }

    @Test
    void aGateThatCannotRunAtAllSaysSoInsteadOfStatingAVerdict() {
        when(controlService.plan(any(), any())).thenThrow(new IllegalStateException("no job manager"));

        ExplainModel model = request(Map.of("action", "STOP", "jobId", "job-1"))
                .adaptTo(ExplainModel.class);

        assertEquals(200, context.response().getStatus());
        @SuppressWarnings("unchecked")
        Map<String, Object> verdict = (Map<String, Object>) model.getData().get("verdict");
        assertEquals("GATE_UNAVAILABLE", verdict.get("failingCheck"));
        assertEquals(Boolean.TRUE, verdict.get("factsOnly"));
        assertTrue(verdict.get("message").toString().contains("IllegalStateException"));
    }

    @Test
    void anImpersonatedCallerGetsReadOnlyCapabilitiesAndTheGateSeesThem() {
        when(settings.impersonatorHeader()).thenReturn("x-ims-impersonator");
        MockSlingHttpServletRequest request = request(Map.of("action", "STOP", "jobId", "job-1"));
        request.setHeader("x-ims-impersonator", "support@adobe.com");

        ExplainModel model = request.adaptTo(ExplainModel.class);

        @SuppressWarnings("unchecked")
        Map<String, Object> subject = (Map<String, Object>) model.getData().get("subject");
        JobDtos.Capabilities capabilities = (JobDtos.Capabilities) subject.get("capabilities");
        assertFalse(capabilities.writable());
        assertFalse(capabilities.canStop());
        verify(controlService).plan(any(), org.mockito.ArgumentMatchers.argThat(
                seen -> !seen.writable() && !seen.canStop()));
    }

    @Test
    void namingAnotherUserRequiresTheAuditCapability() {
        when(console.capabilities(any())).thenReturn(
                new JobDtos.Capabilities("operator", true, true, true, false, true, false,
                        true, true, null));

        ExplainModel model = request(Map.of("user", "alice")).adaptTo(ExplainModel.class);

        assertEquals(403, context.response().getStatus());
        assertEquals("FORBIDDEN", errorCode(model.getData()));
    }

    @Test
    void namingAnotherUserDerivesTheirCapabilitiesAndSaysSo() {
        ExplainModel model = request(Map.of("user", "alice")).adaptTo(ExplainModel.class);

        assertEquals(200, context.response().getStatus());
        @SuppressWarnings("unchecked")
        Map<String, Object> subject = (Map<String, Object>) model.getData().get("subject");
        assertEquals("alice", subject.get("user"));
        assertEquals(Boolean.FALSE, subject.get("self"));
        assertEquals("operator", subject.get("role"));
        assertTrue(subject.get("note").toString().contains("Derived for a named user"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> paths = (List<Map<String, Object>>) subject.get("paths");
        assertEquals("jm-operators", paths.get(0).get("group"));
        assertEquals("alice -> jm-operators", paths.get(0).get("describe"));
        assertEquals("alice -> jm-operators", subject.get("grantedBy"),
                "the first granted path is the answer, not the whole list");
    }

    @Test
    void theBuiltInAdminIsGrantedByTheUserItselfAndNotByAGroup() {
        when(roleResolver.groupPaths(any(), any())).thenReturn(List.of());

        ExplainModel model = request(Map.of()).adaptTo(ExplainModel.class);

        @SuppressWarnings("unchecked")
        Map<String, Object> subject = (Map<String, Object>) model.getData().get("subject");
        assertEquals(Boolean.TRUE, subject.get("self"));
        assertEquals("the built-in admin user (not a group membership)", subject.get("grantedBy"));
        assertEquals("none: no configured console group is reachable from this user, directly or "
                + "through a parent group.", subject.get("derivation"));
        assertEquals(List.of(), subject.get("paths"));
    }

    @Test
    void aUserWithNoConfiguredGroupIsGrantedByNothing() {
        when(roleResolver.groupPaths(any(), any())).thenReturn(List.of(
                new RoleResolver.MembershipPath("jm-viewers", "none", List.of("bob", "jm-viewers"))));

        ExplainModel model = request(Map.of("user", "bob")).adaptTo(ExplainModel.class);

        @SuppressWarnings("unchecked")
        Map<String, Object> subject = (Map<String, Object>) model.getData().get("subject");
        assertEquals("none", subject.get("grantedBy"),
                "a path that grants no role is not the reason access was allowed");
    }

    @Test
    void theContextBlockReportsReadOnlyElevationAndImpersonation() {
        when(elevation.active(any())).thenReturn(new ElevationService.State("grant-1", "admin", "incident",
                null, java.time.Instant.now(), java.time.Instant.now().plusSeconds(600)));

        ExplainModel model = request(Map.of()).adaptTo(ExplainModel.class);

        @SuppressWarnings("unchecked")
        Map<String, Object> body = (Map<String, Object>) model.getData().get("context");
        assertEquals("author", body.get("tier"));
        assertEquals(Boolean.TRUE, body.get("readOnlyMode"));
        assertFalse(body.containsKey("allowElevation"),
                "the removed global elevation switch is no longer reported");
        assertEquals(Boolean.TRUE, body.get("elevationActive"),
                "a live grant is what lifts read-only mode, and the answer must show it");
        assertEquals(Boolean.FALSE, body.get("impersonating"));
    }

    @Test
    void aNonAdministratorsGrantIsNotReportedAsActive() {
        when(console.capabilities(any())).thenReturn(operator());
        when(elevation.active(any())).thenReturn(new ElevationService.State("grant-1", "admin", "incident",
                null, java.time.Instant.now(), java.time.Instant.now().plusSeconds(600)));

        ExplainModel model = request(Map.of()).adaptTo(ExplainModel.class);

        @SuppressWarnings("unchecked")
        Map<String, Object> body = (Map<String, Object>) model.getData().get("context");
        assertEquals(Boolean.FALSE, body.get("elevationActive"),
                "elevation belongs to administrators; a lower role cannot be elevated");
    }

    /**
     * The named-user branch must ask the same tier-clamped holder a live request asks. Otherwise a
     * publish tier answers {@code 403 TIER_READ_ONLY} to every write while the explainer - the one
     * endpoint an administrator uses to find out why - reports the subject as writable.
     */
    @Test
    void aNamedUserOnAReadOnlyTierIsClampedLikeTheRequestPath() throws Exception {
        ConsoleContext real = new ConsoleContextImpl();
        DeploymentProfileService deployment = mock(DeploymentProfileService.class);
        when(deployment.writesAllowedByTier()).thenReturn(false);
        when(deployment.tierName()).thenReturn("publish");
        EnvironmentIdentity environment = mock(EnvironmentIdentity.class);
        when(environment.current()).thenReturn(EnvironmentIdentity.of("publish"));
        inject(real, "roleResolver", roleResolver);
        inject(real, "settings", settings);
        inject(real, "elevation", elevation);
        inject(real, "deployment", deployment);
        inject(real, "environmentIdentity", environment);
        context.registerService(ConsoleContext.class, real, Map.of("service.ranking", 1000));

        ExplainModel model = request(Map.of("action", "STOP", "jobId", "job-1", "user", "alice"))
                .adaptTo(ExplainModel.class);

        assertEquals(200, context.response().getStatus());
        @SuppressWarnings("unchecked")
        Map<String, Object> subject = (Map<String, Object>) model.getData().get("subject");
        JobDtos.Capabilities subjectCapabilities = (JobDtos.Capabilities) subject.get("capabilities");
        assertEquals("operator", subjectCapabilities.role());
        assertFalse(subjectCapabilities.writable(),
                "a named user on a publish tier is not writable: the write gate refuses every write");
        assertFalse(subjectCapabilities.canStop(),
                "the per-action flags must not advertise a write the endpoint refuses");
        @SuppressWarnings("unchecked")
        Map<String, Object> body = (Map<String, Object>) model.getData().get("context");
        assertEquals("publish", body.get("tier"));
        assertEquals(Boolean.FALSE, body.get("writable"),
                "the context block and the subject matrix describe the same instance");
    }

    @Test
    void aCallerOutsideEveryConsoleGroupGets403() {
        when(console.capabilities(any())).thenReturn(JobDtos.Capabilities.none());

        ExplainModel model = request(Map.of()).adaptTo(ExplainModel.class);

        assertEquals(403, context.response().getStatus());
        assertEquals("FORBIDDEN", errorCode(model.getData()));
    }

    @Test
    void everyReasonCodeMapsToTheInputThatProducedIt() {
        assertEquals("readOnlyMode (and no live elevation)",
                ExplainModel.failingCheck(JobActionPolicy.READ_ONLY, admin()));
        assertEquals("role operator is below the role this action needs",
                ExplainModel.failingCheck(JobActionPolicy.ROLE_TOO_LOW, operator()));
        assertEquals("the per-action switch for this action is off",
                ExplainModel.failingCheck(JobActionPolicy.ACTION_DISABLED, admin()));
        assertEquals("allowOotbOperations=false and the topic is not custom",
                ExplainModel.failingCheck(JobActionPolicy.OOTB_PROTECTED, admin()));
        assertEquals("the job's own state / queue",
                ExplainModel.failingCheck(JobActionPolicy.STATE_NOT_STOPPABLE, admin()));
        assertEquals("the job's own state / queue",
                ExplainModel.failingCheck(JobActionPolicy.QUEUE_SUSPENDED, admin()));
        assertEquals("the job id does not resolve on this instance",
                ExplainModel.failingCheck(JobActionPolicy.NOT_FOUND, admin()));
        assertEquals("the action policy returned SOMETHING_NEW",
                ExplainModel.failingCheck("SOMETHING_NEW", admin()));
        assertNull(ExplainModel.failingCheck(null, admin()));
    }

    @Test
    void aNullPlanFromTheGateIsReportedAsUnavailableRatherThanCrashing() {
        when(controlService.plan(any(), any())).thenReturn(null);
        ExplainModel model = request(Map.of("action", "STOP", "jobId", "job-1"))
                .adaptTo(ExplainModel.class);
        @SuppressWarnings("unchecked")
        Map<String, Object> verdict = (Map<String, Object>) model.getData().get("verdict");
        assertEquals("GATE_UNAVAILABLE", verdict.get("failingCheck"));
        assertEquals(Boolean.TRUE, verdict.get("factsOnly"));
    }

    @Test
    void aRoleLookupFailureBecomesA500Envelope() {
        when(roleResolver.groupPaths(any(), any())).thenThrow(new IllegalStateException("lookup down"));
        ExplainModel model = request(Map.of()).adaptTo(ExplainModel.class);
        assertEquals(500, context.response().getStatus());
        assertEquals("INTERNAL_ERROR", errorCode(model.getData()));
    }

    @Test
    void theUserFacingMessageNamesTheUnknownActionInsteadOfAnotherVerb() {
        assertNull(ExplainModel.message(null, "STOP"));
        String message = ExplainModel.message(JobActionPolicy.TERMINAL, "EXPLODE");
        assertTrue(message.contains("EXPLODE"), message);
        assertFalse(message.contains("Only finished jobs can be requeued"),
                "an unparseable action must not produce a message about a different verb");
    }

    // --- harness --------------------------------------------------------------------------------

    private MockSlingHttpServletRequest request(Map<String, String> parameters) {
        Resource resource = context.create().resource("/content/api/explain-" + (pathCounter++),
                "sling:resourceType", ApiResources.EXPLAIN);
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
        request.setParameterMap(new java.util.HashMap<>(parameters));
        return request;
    }

    private static String errorCode(Map<String, Object> data) {
        @SuppressWarnings("unchecked")
        Map<String, Object> error = (Map<String, Object>) data.get("error");
        return error == null ? null : String.valueOf(error.get("code"));
    }

    private static void inject(Object target, String field, Object value) throws Exception {
        java.lang.reflect.Field declared = target.getClass().getDeclaredField(field);
        declared.setAccessible(true);
        declared.set(target, value);
    }

    private static JobDtos.Capabilities admin() {
        return new JobDtos.Capabilities("admin", true, true, true, true, true, true, false, true, null);
    }

    private static JobDtos.Capabilities operator() {
        return new JobDtos.Capabilities("operator", true, true, true, false, true, false,
                true, true, null);
    }
}

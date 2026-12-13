package io.github.rohithv16.aem.jobmanager.api.service;

import io.github.rohithv16.aem.jobmanager.api.service.impl.ConsoleContextImpl;

import io.github.rohithv16.aem.jobmanager.api.support.ApiException;

import io.github.rohithv16.aem.jobmanager.audit.AuditEvent;
import io.github.rohithv16.aem.jobmanager.audit.AuditService;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.security.ElevationService;
import io.github.rohithv16.aem.jobmanager.security.RoleResolver;
import io.github.rohithv16.aem.jobmanager.service.DeploymentProfileService;
import io.github.rohithv16.aem.jobmanager.service.EnvironmentIdentity;
import org.apache.sling.api.resource.ResourceResolver;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The servlet layer's dependency holder: a publish instance must narrow the advertised capability
 * matrix, or {@code /meta} advertises STOP on an instance that answers 403.
 */
class ConsoleContextTest {

    @Test
    void aResolverThatYieldsNoRoleGetsNoCapabilities() throws Exception {
        ConsoleContext context = new ConsoleContextImpl();
        ResourceResolver caller = mock(ResourceResolver.class);
        RoleResolver resolver = mock(RoleResolver.class);
        when(resolver.capabilities(caller)).thenReturn(null);
        inject(context, "roleResolver", resolver);

        JobDtos.Capabilities capabilities = context.capabilities(caller);

        assertEquals("none", capabilities.role());
        assertFalse(capabilities.canView());
    }

    @Test
    void aReadOnlyTierStripsEveryWriteCapabilityButKeepsTheView() throws Exception {
        ConsoleContext context = new ConsoleContextImpl();
        ResourceResolver caller = mock(ResourceResolver.class);
        RoleResolver resolver = mock(RoleResolver.class);
        when(resolver.capabilities(caller)).thenReturn(
                new JobDtos.Capabilities("operator", true, true, true, true, true, true, true, false, true));
        DeploymentProfileService deployment = mock(DeploymentProfileService.class);
        when(deployment.writesAllowedByTier()).thenReturn(false);
        inject(context, "roleResolver", resolver);
        inject(context, "deployment", deployment);

        JobDtos.Capabilities capabilities = context.capabilities(caller);

        assertEquals("operator", capabilities.role());
        assertTrue(capabilities.canView());
        assertTrue(capabilities.canViewAudit(), "reading the audit trail is not a write");
        assertFalse(capabilities.canStop());
        assertFalse(capabilities.canRetry());
        assertFalse(capabilities.canRemove());
        assertFalse(capabilities.writable(), "the effective write mode must agree with the gate");
    }

    @Test
    void aViewerOnAReadOnlyTierKeepsTheMatrixItAlreadyHad() throws Exception {
        ConsoleContext context = new ConsoleContextImpl();
        ResourceResolver caller = mock(ResourceResolver.class);
        RoleResolver resolver = mock(RoleResolver.class);
        JobDtos.Capabilities viewer = new JobDtos.Capabilities("viewer", false, false, false, false,
                false, true, false, true, false);
        when(resolver.capabilities(caller)).thenReturn(viewer);
        DeploymentProfileService deployment = mock(DeploymentProfileService.class);
        when(deployment.writesAllowedByTier()).thenReturn(false);
        inject(context, "roleResolver", resolver);
        inject(context, "deployment", deployment);

        assertSame(viewer, context.capabilities(caller),
                "a caller who cannot view keeps the empty matrix, not a narrowed copy");
    }

    @Test
    void anAuthorTierPassesTheMatrixThroughUnchanged() throws Exception {
        ConsoleContext context = new ConsoleContextImpl();
        ResourceResolver caller = mock(ResourceResolver.class);
        RoleResolver resolver = mock(RoleResolver.class);
        JobDtos.Capabilities admin = new JobDtos.Capabilities("admin", true, true, true, true, true,
                true, true, true, true);
        when(resolver.capabilities(caller)).thenReturn(admin);
        DeploymentProfileService deployment = mock(DeploymentProfileService.class);
        when(deployment.writesAllowedByTier()).thenReturn(true);
        inject(context, "roleResolver", resolver);
        inject(context, "deployment", deployment);

        assertSame(admin, context.capabilities(caller));
    }

    @Test
    void aNamedUserOnAReadOnlyTierIsClampedByTheSameRule() throws Exception {
        ConsoleContext context = new ConsoleContextImpl();
        ResourceResolver caller = mock(ResourceResolver.class);
        RoleResolver resolver = mock(RoleResolver.class);
        when(resolver.capabilitiesFor(caller, "alice")).thenReturn(
                new JobDtos.Capabilities("operator", true, true, true, false, true, false, false,
                        false, true));
        DeploymentProfileService deployment = mock(DeploymentProfileService.class);
        when(deployment.writesAllowedByTier()).thenReturn(false);
        inject(context, "roleResolver", resolver);
        inject(context, "deployment", deployment);

        JobDtos.Capabilities capabilities = context.capabilitiesFor(caller, "alice");

        assertEquals("operator", capabilities.role());
        assertTrue(capabilities.canView(), "a derived caller still sees the console");
        assertFalse(capabilities.canStop(),
                "the explainer must not advertise a write the write gate refuses");
        assertFalse(capabilities.canRequeue());
        assertFalse(capabilities.writable(), "the tier is a property of the instance, not the caller");
    }

    @Test
    void aMissingDeploymentServiceIsTreatedAsWritableAndUnknown() {
        ConsoleContext context = new ConsoleContextImpl();

        assertEquals("unknown", context.tierName());
        context.requireWriteTier();
        assertNotNull(context.environment(), "an absent identity is an empty stamp, not a null");
    }

    @Test
    void aPublishTierRefusesTheWriteGateButNAmesItself() throws Exception {
        ConsoleContext context = new ConsoleContextImpl();
        DeploymentProfileService deployment = mock(DeploymentProfileService.class);
        when(deployment.writesAllowedByTier()).thenReturn(false);
        when(deployment.tierName()).thenReturn("publish");
        inject(context, "deployment", deployment);

        assertEquals("publish", context.tierName());
        ApiException refusal = assertThrows(ApiException.class, context::requireWriteTier);
        assertEquals(403, refusal.status());
        assertEquals("TIER_READ_ONLY", refusal.code());
    }

    @Test
    void theHolderExposesTheCollaboratorsTheServletsNeed() throws Exception {
        ConsoleContext context = new ConsoleContextImpl();
        AuditService audit = mock(AuditService.class);
        AuditEvent event = mock(AuditEvent.class);
        when(audit.record(event)).thenReturn(true);
        JobManagerSettings settings = mock(JobManagerSettings.class);
        ElevationService elevation = mock(ElevationService.class);
        EnvironmentIdentity identity = mock(EnvironmentIdentity.class);
        when(identity.current()).thenReturn(EnvironmentIdentity.of("prod", "us-east-1", "author"));
        inject(context, "auditService", audit);
        inject(context, "settings", settings);
        inject(context, "elevation", elevation);
        inject(context, "environmentIdentity", identity);

        assertTrue(context.record(event));
        assertSame(settings, context.settings());
        assertSame(elevation, context.elevation());
        assertEquals("us-east-1", context.environment().region());
    }

    private static ResourceResolver anyResolver() {
        return mock(ResourceResolver.class);
    }

    private static void inject(Object target, String field, Object value) throws Exception {
        Field declared = target.getClass().getDeclaredField(field);
        declared.setAccessible(true);
        declared.set(target, value);
    }
}

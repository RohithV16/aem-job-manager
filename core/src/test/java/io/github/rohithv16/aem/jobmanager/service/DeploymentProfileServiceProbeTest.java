package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.service.impl.DeploymentProfileServiceImpl;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.apache.sling.api.resource.LoginException;
import org.apache.sling.api.resource.Resource;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.apache.sling.settings.SlingSettingsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.jcr.RepositoryException;
import javax.jcr.Session;
import java.lang.reflect.Field;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The topology probe is what decides whether the console offers instance-admin links and whether a
 * write is allowed on this tier. Both directions are asserted: what it proves, and what it refuses
 * to claim when the probe cannot run.
 */
class DeploymentProfileServiceProbeTest {

    private DeploymentProfileService service;
    private JobManagerSettings settings;
    private SlingSettingsService slingSettings;
    private ResourceResolverFactory factory;
    private ResourceResolver resolver;

    @BeforeEach
    void setUp() throws Exception {
        settings = mock(JobManagerSettings.class);
        slingSettings = mock(SlingSettingsService.class);
        factory = mock(ResourceResolverFactory.class);
        resolver = mock(ResourceResolver.class);

        when(settings.revision()).thenReturn(1L);
        when(settings.readSubservice()).thenReturn("read");
        when(settings.topologyOverride()).thenReturn("");
        when(slingSettings.getRunModes()).thenReturn(Set.of("author"));
        when(factory.getServiceResourceResolver(any())).thenReturn(resolver);

        service = new DeploymentProfileServiceImpl();
        set("settings", settings);
        set("slingSettings", slingSettings);
        set("resolverFactory", factory);
    }

    @Test
    void aPublishInstanceIsReadOnlyAndSaysSoByTier() {
        when(slingSettings.getRunModes()).thenReturn(Set.of("publish"));

        assertTrue(service.isPublish());
        assertEquals("publish", service.tierName());
        assertFalse(service.writesAllowedByTier(),
                "a write on a publish instance is refused whatever the configuration says");
    }

    @Test
    void aTopologyOverrideToPublishLocksWritesWithoutChangingTheRunModes() {
        when(settings.topologyOverride()).thenReturn(" PUBLISH ");

        assertFalse(service.writesAllowedByTier());
        assertEquals("publish", service.tierName());
        assertTrue(service.probe().detail().contains("tier forced to publish"),
                service.probe().detail());
    }

    @Test
    void anAuthorInstanceAllowsWrites() {
        assertFalse(service.isPublish());
        assertEquals("author", service.tierName());
        assertTrue(service.writesAllowedByTier());
    }

    @Test
    void anUnreadableRunModeSetIsTreatedAsNoRunMode() {
        when(slingSettings.getRunModes()).thenThrow(new IllegalStateException("settings gone"));

        assertNotNull(service.probe());
        assertEquals("unknown", service.tierName());
        assertTrue(service.probe().detail().contains("(none)"), service.probe().detail());
        assertTrue(service.writesAllowedByTier(),
                "an unreadable run mode cannot prove publish, and read-only mode stays the gate");
    }

    @Test
    void theProbeIsCachedUntilTheConfigurationRevisionChanges() {
        when(slingSettings.getRunModes()).thenReturn(Set.of("author"));
        DeploymentProfileService.Probe first = service.probe();
        DeploymentProfileService.Probe second = service.probe();

        assertEquals(first, second);

        when(settings.revision()).thenReturn(2L);
        when(slingSettings.getRunModes()).thenReturn(Set.of("publish"));
        assertEquals("publish", service.probe().tier(),
                "a configuration change must be re-probed, or a tier change is missed");
    }

    @Test
    void activateForgetsTheCachedProbe() {
        DeploymentProfileService.Probe first = service.probe();
        service.activate();
        when(slingSettings.getRunModes()).thenReturn(Set.of("publish"));

        assertEquals("publish", service.probe().tier());
        assertEquals("author", first.tier());
    }

    @Test
    void anInstallPermissionWithoutAMarkerIsAmsAndMutable() throws Exception {
        Session session = mock(Session.class);
        when(session.hasPermission(anyString(), anyString())).thenReturn(true);
        when(resolver.adaptTo(Session.class)).thenReturn(session);

        DeploymentProfileService.Probe probe = service.probe();

        assertEquals("ams", probe.profile());
        assertTrue(probe.mutableApps(), "an AMS instance may install packages");
        assertTrue(probe.detail().contains("run modes author"), probe.detail());
    }

    @Test
    void cloudConfigsWithoutInstallPermissionProvesAManagedPlatform() throws Exception {
        Session session = mock(Session.class);
        when(session.hasPermission(anyString(), anyString())).thenReturn(false);
        when(resolver.adaptTo(Session.class)).thenReturn(session);
        Resource cloudConfigs = mock(Resource.class);
        when(resolver.getResource("/libs/settings/cloudconfigs")).thenReturn(cloudConfigs);

        DeploymentProfileService.Probe probe = service.probe();

        assertEquals("aemaacs", probe.profile());
        assertFalse(probe.mutableApps(), "a managed platform ships no mutable /apps");
        assertTrue(probe.cloud());
    }

    @Test
    void anOverrideProvesAProfileTheProbeCouldNot() {
        when(settings.topologyOverride()).thenReturn("aemaacs");

        DeploymentProfileService.Probe probe = service.probe();

        assertEquals("aemaacs", probe.profile());
        assertTrue(probe.detail().contains("profile forced to aemaacs by topologyOverride"),
                probe.detail());
        assertFalse(probe.mutableApps());
    }

    @Test
    void aProbeThatThrowsReportsUnknownAndAdvertisesNothing() throws Exception {
        Session session = mock(Session.class);
        when(session.hasPermission(anyString(), anyString()))
                .thenThrow(new RepositoryException("no session"));
        when(resolver.adaptTo(Session.class)).thenReturn(session);

        DeploymentProfileService.Probe probe = service.probe();

        assertEquals("unknown", probe.profile());
        assertTrue(probe.probeFailed());
        assertFalse(probe.mutableApps());
        assertFalse(probe.packageManagerPresent());
        assertTrue(probe.detail().contains("probe failed (RepositoryException)"), probe.detail());
    }

    @Test
    void anUnopenableServiceResolverStillAnswers() throws Exception {
        when(factory.getServiceResourceResolver(any())).thenThrow(new LoginException("no mapping"));

        DeploymentProfileService.Probe probe = service.probe();

        assertEquals("unknown", probe.profile());
        assertFalse(probe.probeFailed(), "a missing resolver is not a failed probe");
        assertEquals("author", probe.tier(), "the tier comes from the run modes, not the probe");
    }

    @Test
    void theCallerLinkProfileIsBuiltFromThatCallersOwnResolver() throws Exception {
        Session session = mock(Session.class);
        when(session.hasPermission(eq("/etc/packages"), anyString())).thenReturn(true);
        when(session.hasPermission(eq("/system/console"), anyString())).thenReturn(true);
        when(session.hasPermission(eq("/system/console/configMgr"), anyString())).thenReturn(false);
        when(session.hasPermission(eq("/crx/de"), anyString())).thenReturn(true);
        when(resolver.adaptTo(Session.class)).thenReturn(session);

        DeploymentProfileService.Topology topology = service.topology(resolver);

        assertEquals("ams", topology.profile(), "install permission with no cloud marker is AMS");
        assertTrue(topology.links().get("osgiConsole").enabled());
        assertNull(topology.links().get("osgiConsole").reason());
        assertFalse(topology.links().get("configMgr").enabled());
        assertEquals("needs console admin", topology.links().get("configMgr").reason());
        assertTrue(topology.links().get("crxDe").enabled());
        assertFalse(topology.links().get("packageManager").enabled());
        assertEquals("the package manager is not registered",
                topology.links().get("packageManager").reason(),
                "outside OSGi the PackageManager bundle cannot be proven, so the link stays closed");
        assertFalse(topology.selfServiceConfig(),
                "the caller cannot open the config manager, so the console does not claim it can");
    }

    @Test
    void anUnreadableCallerResolverGetsNoLinksAtAll() throws Exception {
        Session session = mock(Session.class);
        when(session.hasPermission(anyString(), anyString()))
                .thenThrow(new RepositoryException("denied"));
        ResourceResolver caller = mock(ResourceResolver.class);
        when(caller.adaptTo(Session.class)).thenReturn(session);

        DeploymentProfileService.Topology topology = service.topology(caller);

        topology.links().values().forEach(link ->
                assertFalse(link.enabled(), "a link that might 403 must not be offered"));
    }

    @Test
    void aCallerResolverWithoutASessionOrWithoutAResolverGetsNoLinks() {
        assertFalse(service.topology(null).links().get("osgiConsole").enabled());

        ResourceResolver noSession = mock(ResourceResolver.class);
        when(noSession.adaptTo(Session.class)).thenReturn(null);
        assertFalse(service.topology(noSession).links().get("osgiConsole").enabled());
    }

    @Test
    void aMissingPackageManagerIsNamedAsTheBlocker() throws Exception {
        when(settings.topologyOverride()).thenReturn("ams");
        Session session = mock(Session.class);
        when(session.hasPermission(anyString(), anyString())).thenReturn(true);
        when(resolver.adaptTo(Session.class)).thenReturn(session);

        DeploymentProfileService.Topology topology = service.topology(resolver);

        assertEquals("the package manager is not registered",
                topology.links().get("packageManager").reason(),
                "without the bundle there is nowhere for the link to go");
    }

    @Test
    void thePureDescriptorsNameThePlatformOrThePlatformTier() {
        DeploymentProfileService.Probe publish = new DeploymentProfileService.Probe("ams", "publish",
                true, true, false, false, false, true, false, "detail");
        assertEquals("not available on the publish tier",
                DeploymentProfileService.describe(publish, null).links().get("osgiConsole").reason());

        DeploymentProfileService.Probe managed = new DeploymentProfileService.Probe("aemaacs", "author",
                false, true, true, false, true, false, false, "detail");
        assertEquals("not available on AEM as a Cloud Service",
                DeploymentProfileService.describe(managed, null).links().get("osgiConsole").reason());
        assertEquals("configuration is managed through Cloud Manager",
                DeploymentProfileService.describe(managed, null).links().get("configMgr").reason());
        assertEquals("CRX/DE is not available on AEM as a Cloud Service",
                DeploymentProfileService.describe(managed, null).links().get("crxDe").reason());
        assertEquals("packages are deployed through Cloud Manager",
                DeploymentProfileService.describe(managed, null).links().get("packageManager").reason());

        DeploymentProfileService.Probe failed = new DeploymentProfileService.Probe("unknown", "author",
                false, false, false, false, true, false, true, "detail");
        assertEquals("the platform could not be detected",
                DeploymentProfileService.describe(failed, null).links().get("osgiConsole").reason());

        DeploymentProfileService.Probe plain = new DeploymentProfileService.Probe("unknown", "author",
                false, false, false, false, true, false, false, "detail");
        assertEquals("the instance does not expose an admin console",
                DeploymentProfileService.describe(plain, null).links().get("osgiConsole").reason());
    }

    @Test
    void aCallerWithPackageAdminGetsAnEnabledPackageManagerOnAMutableInstance() {
        DeploymentProfileService.Probe ams = new DeploymentProfileService.Probe("ams", "author",
                true, true, false, false, true, false, false, "detail");

        DeploymentProfileService.Topology topology = DeploymentProfileService.describe(ams,
                new DeploymentProfileService.CallerAccess(true, true, true, true));

        assertTrue(topology.links().get("packageManager").enabled());
        assertTrue(topology.selfServiceConfig());
        assertEquals(true, topology.installPermitted());
        assertEquals(true, topology.packageManager());
    }

    private void set(String field, Object value) throws Exception {
        Field declared = DeploymentProfileServiceImpl.class.getDeclaredField(field);
        declared.setAccessible(true);
        declared.set(service, value);
    }
}

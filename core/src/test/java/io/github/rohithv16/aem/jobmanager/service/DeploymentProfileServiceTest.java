package io.github.rohithv16.aem.jobmanager.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * F5.2: the probe may not lie upward. aemaacs needs positive evidence; sdk needs the sdk run
 * mode; with neither proof and no install permission the answer is unknown, not a guess.
 *
 * <p>C1: the links are a property of the caller, not of the cached instance snapshot, so two
 * roles asking about the same probe must get different descriptors.</p>
 */
class DeploymentProfileServiceTest {

    private static DeploymentProfileService.Probe sdkProbe() {
        return new DeploymentProfileService.Probe("sdk", "author", true, true, false, true, true,
                false, false, "run modes author,sdk");
    }

    @Test
    void cloudRunModeIsAemaacs() {
        assertEquals("aemaacs", DeploymentProfileService.classify(true, false, true, false));
    }

    @Test
    void cloudConfigsWithoutInstallPermissionIsAemaacs() {
        assertEquals("aemaacs", DeploymentProfileService.classify(false, true, false, false));
    }

    @Test
    void sdkRunModeIsSdkEvenWhenTheCloudConfigsFolderExists() {
        // The SDK ships an empty /libs/settings/cloudconfigs, so its presence alone proves nothing.
        assertEquals("sdk", DeploymentProfileService.classify(false, true, true, true));
    }

    @Test
    void installPermissionWithoutAnyMarkerIsAms() {
        assertEquals("ams", DeploymentProfileService.classify(false, false, true, false));
    }

    @Test
    void noEvidenceAtAllIsUnknownNeverCloud() {
        assertEquals("unknown", DeploymentProfileService.classify(false, false, false, false));
        // Cloud configs with install permission is an SDK-shaped instance, not proof of cloud.
        assertEquals("ams", DeploymentProfileService.classify(false, true, true, false));
    }

    @Test
    void publishTierIsAlwaysPublish() {
        assertEquals("publish", DeploymentProfileService.tier(true, true));
        assertEquals("publish", DeploymentProfileService.tier(true, false));
        assertEquals("author", DeploymentProfileService.tier(false, true));
        assertEquals("unknown", DeploymentProfileService.tier(false, false));
    }

    @Test
    void twoRolesNeverShareAPermissionProfileFromOneSnapshot() {
        DeploymentProfileService.Probe probe = sdkProbe();
        DeploymentProfileService.Topology admin = DeploymentProfileService.describe(probe,
                new DeploymentProfileService.CallerAccess(true, true, true, true));
        DeploymentProfileService.Topology viewer = DeploymentProfileService.describe(probe,
                DeploymentProfileService.CallerAccess.none());

        // Same cached instance facts...
        assertEquals(admin.profile(), viewer.profile());
        assertEquals(admin.mutableApps(), viewer.mutableApps());
        // ...different caller-derived links.
        assertTrue(admin.links().get("osgiConsole").enabled());
        assertTrue(admin.links().get("configMgr").enabled());
        assertTrue(admin.links().get("crxDe").enabled());
        assertTrue(admin.links().get("packageManager").enabled());
        assertFalse(viewer.links().get("osgiConsole").enabled());
        assertFalse(viewer.links().get("configMgr").enabled());
        assertFalse(viewer.links().get("crxDe").enabled());
        assertFalse(viewer.links().get("packageManager").enabled());
        // The reason names the blocker: the caller, not the platform.
        assertEquals("needs console admin", viewer.links().get("osgiConsole").reason());
        assertFalse(viewer.selfServiceConfig());
        assertFalse(viewer.installPermitted());
        assertNull(admin.links().get("osgiConsole").reason());
    }

    @Test
    void thePublishTierOffersNoInstanceAdminLinksEvenToAnAdministrator() {
        DeploymentProfileService.Probe probe = new DeploymentProfileService.Probe("sdk", "publish",
                true, true, false, true, true, false, false, "run modes author,sdk; tier forced by topologyOverride");
        DeploymentProfileService.Topology admin = DeploymentProfileService.describe(probe,
                new DeploymentProfileService.CallerAccess(true, true, true, true));
        for (String key : java.util.List.of("osgiConsole", "configMgr", "crxDe", "packageManager")) {
            assertFalse(admin.links().get(key).enabled(), key);
            assertEquals("not available on the publish tier", admin.links().get(key).reason(), key);
        }
        assertFalse(admin.mutableApps());
        assertFalse(admin.selfServiceConfig());
    }

    @Test
    void aManagedPlatformNamesThePlatformAsTheBlocker() {
        DeploymentProfileService.Probe probe = new DeploymentProfileService.Probe("aemaacs", "author",
                false, false, true, false, true, false, false, "run modes author,cloud");
        DeploymentProfileService.Topology admin = DeploymentProfileService.describe(probe,
                new DeploymentProfileService.CallerAccess(true, true, true, true));
        assertFalse(admin.links().get("osgiConsole").enabled());
        assertEquals("not available on AEM as a Cloud Service",
                admin.links().get("osgiConsole").reason());
        assertEquals("configuration is managed through Cloud Manager",
                admin.links().get("configMgr").reason());
        assertEquals("packages are deployed through Cloud Manager",
                admin.links().get("packageManager").reason());
    }
}

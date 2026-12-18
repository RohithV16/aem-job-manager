package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.config.AemRepositoryPaths;
import org.apache.sling.api.resource.ResourceResolver;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * F5.2: what kind of instance the console is running on, and what this caller may open.
 *
 * <p>The probe is deliberately conservative in one direction only: it never claims a more
 * managed platform than it can prove. AEMaaCS is reported only on positive evidence (a
 * {@code cloud} run mode, or cloud configuration that cannot be self-installed); the SDK is
 * reported only when the {@code sdk} run mode is actually present; anything else is
 * {@code ams} when packages can be installed, otherwise {@code unknown}. An exception while
 * probing degrades to {@code unknown} and never fails the request that asked.</p>
 *
 * <p><strong>Nothing permission-derived is cached.</strong> The 60 s snapshot holds only facts
 * about the instance (run modes, package-manager registration, whether the <em>service user</em>
 * may install packages). The {@code links} map is rebuilt for every request from the caller's own
 * resolver, so two people looking at the same instance can never receive each other's permission
 * profile. A viewer gets {@code enabled:false} with a reason that names the blocker: the platform
 * ("not available on AEM as a Cloud Service") or the caller ("needs console admin").</p>
 *
 * <p>{@code topologyOverride} exists for diagnostics (and for the acceptance test that forces
 * the profile to {@code aemaacs} without a cloud instance). It never upgrades the detected
 * tier silently: the descriptor's {@code detail} always names the override.</p>
 */
public interface DeploymentProfileService {

    String CLOUD_CONFIGS = "/libs/settings/cloudconfigs";
    String PACKAGES_PATH = AemRepositoryPaths.PACKAGES_TOOL_PATH;
    String CONSOLE_PATH = AemRepositoryPaths.CONSOLE_TOOL_PATH;
    String CONFIG_MGR_PATH = AemRepositoryPaths.CONFIG_MANAGER_TOOL_PATH;
    String CRX_DE_PATH = AemRepositoryPaths.CRX_DE_TOOL_PATH;
    String PACKMGR_PATH = AemRepositoryPaths.PACKAGE_MANAGER_TOOL_PATH;

    /** One console affordance: {@code enabled} is the only thing the SPA may render from. */
    record Link(boolean enabled, String href, String reason) {
    }

    /** The descriptor the shell reads before it offers a single link. */
    record Topology(String profile,
                    String tier,
                    boolean mutableApps,
                    boolean selfServiceConfig,
                    boolean installPermitted,
                    boolean packageManager,
                    boolean cloud,
                    boolean sdk,
                    boolean author,
                    boolean publish,
                    boolean probeFailed,
                    String detail,
                    Map<String, Link> links) {
    }

    /**
     * Instance-wide facts only. This is the record that may be cached across callers; it holds no
     * permission of the person asking. {@code serviceInstallPermitted} is the service user's
     * ability to install packages, used to classify the platform and never shown as the caller's.
     */
    record Probe(String profile, String tier, boolean mutableApps, boolean packageManagerPresent,
                 boolean cloud, boolean sdk, boolean author, boolean publish, boolean probeFailed,
                 String detail) {
    }

    /**
     * Facts read from one caller's resolver on every request. Never cached: a shared cache keyed
     * on anything less than the user would hand one caller another caller's permissions.
     */
    record CallerAccess(boolean console, boolean configManager, boolean crxDe, boolean packages) {

        public static CallerAccess none() {
            return new CallerAccess(false, false, false, false);
        }
    }

    /** Scheduler lifecycle: the probe runs on a timer, and the tests drive it directly. */
    void activate();

    void deactivate();

    /**
     * Builds the per-caller descriptor from cached instance facts. Pure, so "two roles never share
     * a permission profile" is a unit test rather than an integration hope.
     */
    static Topology describe(Probe probe, CallerAccess access) {
        CallerAccess caller = access == null ? CallerAccess.none() : access;
        boolean publishTier = "publish".equals(probe.tier());
        // The publish tier has no instance-admin console at all; the SDK/AMS links that work on
        // author would 404 there, so the tier is part of "can this caller use the target".
        boolean platformMutable = probe.mutableApps() && !publishTier;
        boolean managed = aemAsACloudServiceProfile().equals(probe.profile());
        String platformBlocker = platformBlocker(probe, publishTier, managed);
        Map<String, Link> links = new LinkedHashMap<>();
        links.put("osgiConsole", link(platformMutable && caller.console(),
                CONSOLE_PATH, consoleReason(platformMutable, platformBlocker)));
        links.put("configMgr", link(platformMutable && caller.configManager(),
                CONFIG_MGR_PATH,
                configManagerReason(platformMutable, managed, platformBlocker)));
        links.put("crxDe", link(platformMutable && caller.crxDe(),
                CRX_DE_PATH, crxDeReason(platformMutable, managed, platformBlocker)));
        String packageReason = packageReason(probe, platformMutable, managed, platformBlocker);
        links.put("packageManager", link(platformMutable && probe.packageManagerPresent() && caller.packages(),
                PACKMGR_PATH, packageReason));
        return new Topology(probe.profile(), probe.tier(), platformMutable,
                platformMutable && caller.configManager(), caller.packages(),
                probe.packageManagerPresent(), probe.cloud(), probe.sdk(), probe.author(),
                probe.publish(), probe.probeFailed(), probe.detail(), links);
    }

    private static String aemAsACloudServiceProfile() {
        return "aemaacs";
    }

    private static String needsConsoleAdmin() {
        return "needs console admin";
    }

    private static String platformBlocker(Probe probe, boolean publishTier, boolean managed) {
        if (publishTier) {
            return "not available on the publish tier";
        }
        if (managed) {
            return "not available on AEM as a Cloud Service";
        }
        if (probe.probeFailed()) {
            return "the platform could not be detected";
        }
        return "the instance does not expose an admin console";
    }

    private static String consoleReason(boolean platformMutable, String platformBlocker) {
        return platformMutable ? needsConsoleAdmin() : platformBlocker;
    }

    private static String configManagerReason(boolean platformMutable, boolean managed,
                                              String platformBlocker) {
        if (platformMutable) {
            return needsConsoleAdmin();
        }
        if (managed) {
            return "configuration is managed through Cloud Manager";
        }
        return platformBlocker;
    }

    private static String crxDeReason(boolean platformMutable, boolean managed,
                                      String platformBlocker) {
        if (platformMutable) {
            return needsConsoleAdmin();
        }
        if (managed) {
            return "CRX/DE is not available on AEM as a Cloud Service";
        }
        return platformBlocker;
    }

    private static String packageReason(Probe probe, boolean platformMutable, boolean managed,
                                        String platformBlocker) {
        if (managed) {
            return "packages are deployed through Cloud Manager";
        }
        if (!probe.packageManagerPresent()) {
            return "the package manager is not registered";
        }
        if (platformMutable) {
            return "needs package-manager admin";
        }
        return platformBlocker;
    }

    /**
     * Pure classification, so the "never lie upward" rule is testable without a repository.
     */
    static String classify(boolean cloudMarker, boolean cloudConfigs, boolean installPermitted,
                           boolean sdkMarker) {
        if (cloudMarker) {
            return aemAsACloudServiceProfile();
        }
        // Cloud configuration that the instance cannot install into is proof of a managed
        // platform. Without that proof, cloudconfigs alone proves nothing: the SDK ships the
        // same (empty) folder.
        if (cloudConfigs && !installPermitted && !sdkMarker) {
            return aemAsACloudServiceProfile();
        }
        if (sdkMarker) {
            return "sdk";
        }
        if (installPermitted) {
            return "ams";
        }
        return "unknown";
    }

    /** Pure tier classification: a publish instance is always read-only. */
    static String tier(boolean publish, boolean author) {
        if (publish) {
            return "publish";
        }
        if (author) {
            return "author";
        }
        return "unknown";
    }

    private static Link link(boolean enabled, String href, String reason) {
        return new Link(enabled, href, enabled ? null : reason);
    }

    Topology topology(ResourceResolver resolver);

    /** True when this JVM is a publish instance, whatever else the probe could not read. */
    boolean isPublish();

    /**
     * The write gate every write servlet consults before touching a job. On a publish instance
     * (or with the diagnostic override forcing the publish tier) this is false even when the
     * OSGi configuration forgot to switch writes off.
     */
    boolean writesAllowedByTier();

    String tierName();

    /** The cached instance facts, refreshed when the configuration revision changes. */
    Probe probe();
}

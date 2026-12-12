package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.apache.sling.settings.SlingSettingsService;
import org.osgi.framework.FrameworkUtil;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Modified;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.jcr.Session;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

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
@Component(service = DeploymentProfileService.class, immediate = true)
public class DeploymentProfileService {

    private static final Logger LOG = LoggerFactory.getLogger(DeploymentProfileService.class);
    private static final String CLOUD_CONFIGS = "/libs/settings/cloudconfigs";
    private static final String PACKAGES_PATH = "/etc/packages";
    private static final String CONSOLE_PATH = "/system/console";
    private static final String CONFIG_MGR_PATH = "/system/console/configMgr";
    private static final String CRX_DE_PATH = "/crx/de";
    private static final String PACKMGR_PATH = "/crx/packmgr";

    @Reference
    private JobManagerSettings settings;

    @Reference
    private SlingSettingsService slingSettings;

    @Reference
    private ResourceResolverFactory resolverFactory;

    private volatile Probe cached;
    private volatile long cachedRevision = Long.MIN_VALUE;

    @Activate
    @Modified
    void activate() {
        cached = null;
        cachedRevision = Long.MIN_VALUE;
    }

    /** One console affordance: {@code enabled} is the only thing the SPA may render from. */
    public record Link(boolean enabled, String href, String reason) {
    }

    /** The descriptor the shell reads before it offers a single link. */
    public record Topology(String profile,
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

        static CallerAccess none() {
            return new CallerAccess(false, false, false, false);
        }
    }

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
        boolean managed = "aemaacs".equals(probe.profile());
        String platformBlocker = publishTier ? "not available on the publish tier"
                : managed ? "not available on AEM as a Cloud Service"
                : probe.probeFailed() ? "the platform could not be detected"
                : "the instance does not expose an admin console";
        Map<String, Link> links = new LinkedHashMap<>();
        links.put("osgiConsole", link(platformMutable && caller.console(),
                CONSOLE_PATH, platformMutable ? "needs console admin" : platformBlocker));
        links.put("configMgr", link(platformMutable && caller.configManager(),
                CONFIG_MGR_PATH,
                platformMutable ? "needs console admin" : managed
                        ? "configuration is managed through Cloud Manager" : platformBlocker));
        links.put("crxDe", link(platformMutable && caller.crxDe(),
                CRX_DE_PATH, platformMutable ? "needs console admin" : managed
                        ? "CRX/DE is not available on AEM as a Cloud Service" : platformBlocker));
        String packageReason = managed ? "packages are deployed through Cloud Manager"
                : !probe.packageManagerPresent() ? "the package manager is not registered"
                : platformMutable ? "needs package-manager admin" : platformBlocker;
        links.put("packageManager", link(platformMutable && probe.packageManagerPresent() && caller.packages(),
                PACKMGR_PATH, packageReason));
        return new Topology(probe.profile(), probe.tier(), platformMutable,
                platformMutable && caller.configManager(), caller.packages(),
                probe.packageManagerPresent(), probe.cloud(), probe.sdk(), probe.author(),
                probe.publish(), probe.probeFailed(), probe.detail(), links);
    }

    public Topology topology(ResourceResolver resolver) {
        return describe(probe(), callerAccess(resolver));
    }

    /** True when this JVM is a publish instance, whatever else the probe could not read. */
    public boolean isPublish() {
        return runModes().contains("publish");
    }

    /**
     * The write gate every write servlet consults before touching a job. On a publish instance
     * (or with the diagnostic override forcing the publish tier) this is false even when the
     * OSGi configuration forgot to switch writes off.
     */
    public boolean writesAllowedByTier() {
        String override = override();
        if ("publish".equals(override)) {
            return false;
        }
        return !runModes().contains("publish");
    }

    public String tierName() {
        return tier(isPublish() || "publish".equals(override()), runModes().contains("author"));
    }

    /** The cached instance facts, refreshed when the configuration revision changes. */
    Probe probe() {
        long revision = settings.revision();
        Probe snapshot = cached;
        if (snapshot != null && cachedRevision == revision) {
            return snapshot;
        }
        Probe built = buildProbe();
        cached = built;
        cachedRevision = revision;
        return built;
    }

    private Probe buildProbe() {
        Set<String> runModes = runModes();
        String override = override();
        boolean author = runModes.contains("author");
        boolean publish = runModes.contains("publish");
        boolean cloudMarker = runModes.contains("cloud");
        boolean sdkMarker = runModes.contains("sdk");
        boolean serviceInstallPermitted = false;
        boolean cloudConfigs = false;
        boolean packageManager = false;
        boolean probeFailed = false;
        String failure = null;
        // The instance facts are read with the service resolver: the platform is the same for
        // everyone, and the answer must not depend on who happened to warm the cache.
        ResourceResolver service = ServiceResolvers.open(resolverFactory, settings.readSubservice());
        try {
            Session session = service == null ? null : service.adaptTo(Session.class);
            serviceInstallPermitted = session != null
                    && session.hasPermission(PACKAGES_PATH, Session.ACTION_ADD_NODE);
            cloudConfigs = service != null && service.getResource(CLOUD_CONFIGS) != null;
            packageManager = hasPackageManager();
        } catch (RuntimeException | javax.jcr.RepositoryException exception) {
            probeFailed = true;
            failure = exception.getClass().getSimpleName();
            LOG.debug("Deployment topology probe degraded to unknown", exception);
        } finally {
            if (service != null) {
                service.close();
            }
        }
        String profile = probeFailed ? "unknown"
                : classify(cloudMarker, cloudConfigs, serviceInstallPermitted, sdkMarker);
        if (probeFailed) {
            // An unreadable probe must not advertise console links either.
            packageManager = false;
            cloudConfigs = false;
        }
        String detail = "run modes " + (runModes.isEmpty() ? "(none)" : String.join(",", runModes));
        if (probeFailed) {
            detail += "; probe failed (" + failure + "), reporting unknown";
        }
        if (!override.isBlank()) {
            if ("publish".equals(override)) {
                detail += "; tier forced to publish by topologyOverride";
            } else {
                profile = override;
                detail += "; profile forced to " + override + " by topologyOverride";
            }
        }
        String tier = tier(publish || "publish".equals(override), author);
        boolean managed = "aemaacs".equals(profile);
        boolean mutable = !managed && !probeFailed && ("sdk".equals(profile) || "ams".equals(profile));
        return new Probe(profile, tier, mutable, packageManager, cloudMarker || managed, sdkMarker,
                author, publish, probeFailed, detail);
    }

    /**
     * Reads only this caller's capabilities. An unreadable resolver yields no links rather than
     * an optimistic answer: a link that might 403 is the failure this phase exists to remove.
     */
    private CallerAccess callerAccess(ResourceResolver resolver) {
        if (resolver == null) {
            return CallerAccess.none();
        }
        try {
            Session session = resolver.adaptTo(Session.class);
            if (session == null) {
                return CallerAccess.none();
            }
            return new CallerAccess(
                    session.hasPermission(CONSOLE_PATH, Session.ACTION_READ),
                    session.hasPermission(CONFIG_MGR_PATH, Session.ACTION_READ),
                    session.hasPermission(CRX_DE_PATH, Session.ACTION_READ),
                    session.hasPermission(PACKAGES_PATH, Session.ACTION_ADD_NODE));
        } catch (RuntimeException | javax.jcr.RepositoryException exception) {
            LOG.debug("Unable to read caller console permissions", exception);
            return CallerAccess.none();
        }
    }

    private static Link link(boolean enabled, String href, String reason) {
        return new Link(enabled, href, enabled ? null : reason);
    }

    private boolean hasPackageManager() {
        try {
            var context = FrameworkUtil.getBundle(DeploymentProfileService.class).getBundleContext();
            return context != null
                    && context.getServiceReference("com.day.cq.wcm.api.packages.PackageManager") != null;
        } catch (RuntimeException exception) {
            return false;
        }
    }

    private String override() {
        String value = settings.topologyOverride();
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }

    private Set<String> runModes() {
        try {
            Set<String> modes = slingSettings.getRunModes();
            return modes == null ? Set.of() : modes;
        } catch (RuntimeException exception) {
            return Set.of();
        }
    }

    /**
     * Pure classification, so the "never lie upward" rule is testable without a repository.
     */
    static String classify(boolean cloudMarker, boolean cloudConfigs, boolean installPermitted,
                           boolean sdkMarker) {
        if (cloudMarker) {
            return "aemaacs";
        }
        // Cloud configuration that the instance cannot install into is proof of a managed
        // platform. Without that proof, cloudconfigs alone proves nothing: the SDK ships the
        // same (empty) folder.
        if (cloudConfigs && !installPermitted && !sdkMarker) {
            return "aemaacs";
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
        return publish ? "publish" : (author ? "author" : "unknown");
    }
}

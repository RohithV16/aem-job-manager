package io.github.rohithv16.aem.jobmanager.service.impl;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.service.DeploymentProfileService;
import org.apache.sling.api.resource.LoginException;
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
public class DeploymentProfileServiceImpl implements DeploymentProfileService {

    private static final Logger LOG = LoggerFactory.getLogger(DeploymentProfileService.class);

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
    @Override
    public void activate() {
        cached = null;
        cachedRevision = Long.MIN_VALUE;
    }

    @Override
    public void deactivate() {
        cached = null;
        cachedRevision = Long.MIN_VALUE;
    }

    @Override
    public Topology topology(ResourceResolver resolver) {
        return DeploymentProfileService.describe(probe(), callerAccess(resolver));
    }

    @Override
    public boolean isPublish() {
        return runModes().contains("publish");
    }

    @Override
    public boolean writesAllowedByTier() {
        String override = override();
        if ("publish".equals(override)) {
            return false;
        }
        return !runModes().contains("publish");
    }

    @Override
    public String tierName() {
        return DeploymentProfileService.tier(isPublish() || "publish".equals(override()),
                runModes().contains("author"));
    }

    @Override
    public Probe probe() {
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
        ResourceResolver service = serviceResolver(settings.readSubservice());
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
                : DeploymentProfileService.classify(cloudMarker, cloudConfigs, serviceInstallPermitted, sdkMarker);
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
        String tier = DeploymentProfileService.tier(publish || "publish".equals(override), author);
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
     * Local copy of the console's resolver seam. {@code ServiceResolvers} is package-private in
     * {@code ...jobmanager.service} and this component lives in {@code ...service.impl}, so the
     * same service-user rules are restated here rather than widening that type's visibility.
     */
    private ResourceResolver serviceResolver(String subservice) {
        if (resolverFactory == null) {
            return null;
        }
        String name = subservice == null || subservice.isBlank()
                ? "aem-job-manager-service" : subservice.trim();
        try {
            return resolverFactory.getServiceResourceResolver(
                    Map.of(ResourceResolverFactory.SUBSERVICE, name));
        } catch (LoginException | RuntimeException exception) {
            return null;
        }
    }
}

package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.config.InstanceId;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.apache.sling.api.resource.ModifiableValueMap;
import org.apache.sling.api.resource.PersistenceException;
import org.apache.sling.api.resource.Resource;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.apache.sling.commons.scheduler.Scheduler;
import org.apache.sling.settings.SlingSettingsService;
import org.osgi.framework.FrameworkUtil;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.Optional;

/**
 * Records this instance's bundle version and tier under
 * {@code /var/aem-job-manager/instances/<slingId>}.
 *
 * <p>The readiness doctor compares those records: the only way an author can notice that publish
 * is running an older bundle is if both instances wrote down what they are running. This is
 * console metadata, not a job action, so it is written regardless of read-only mode.</p>
 *
 * <p>Registration is also a scheduled task, because the bundle usually starts before the config
 * package has created {@code /var/aem-job-manager/instances}; a single activation-time attempt
 * would silently miss on a fresh install and only a configuration change would retry it.</p>
 */
@Component(service = InstanceRegistration.class, immediate = true)
public class InstanceRegistrationImpl implements InstanceRegistration {

    private static final int PERIOD_SECONDS = 900;

    /** A registry entry that has not reported for 30 days is a dead pod, not a slow one. */
    private static final long STALE_AFTER_MS = 30L * 24 * 3600 * 1000;

    private static final Logger LOG = LoggerFactory.getLogger(InstanceRegistrationImpl.class);

    @Reference
    private JobManagerSettings settings;

    @Reference
    private ResourceResolverFactory resolverFactory;

    @Reference
    private DeploymentProfileService deployment;

    @Reference
    private Scheduler scheduler;

    @Reference
    private SlingSettingsService slingSettings;

    @Override
    @Activate
    public void activate() {
        register();
        try {
            boolean scheduled = scheduler.schedule(this, scheduler.NOW(-1, PERIOD_SECONDS)
                    .name(JOB_NAME)
                    .canRunConcurrently(false));
            if (!scheduled) {
                LOG.warn("Instance registration was not scheduled; this instance will not refresh "
                        + "its registry entry on a timer");
            }
        } catch (RuntimeException exception) {
            LOG.debug("Instance registration will not repeat on a timer", exception);
        }
    }

    @Override
    @Deactivate
    public void deactivate() {
        try {
            scheduler.unschedule(JOB_NAME);
        } catch (RuntimeException exception) {
            LOG.debug("Could not unschedule instance registration", exception);
        }
    }

    @Override
    public void run() {
        register();
    }

    void register() {
        String slingId = slingId();
        if (slingId == null) {
            return;
        }
        try (ResourceResolver resolver = serviceResolver(settings.writeSubservice())) {
            if (resolver == null) {
                return;
            }
            Resource root = resolver.getResource(io.github.rohithv16.aem.jobmanager.config.AemRepositoryPaths.INSTANCES_PATH);
            if (root == null) {
                Resource parent = resolver.getResource(
                        io.github.rohithv16.aem.jobmanager.config.AemRepositoryPaths.JOB_MANAGER_VAR_ROOT);
                if (parent == null) {
                    return;
                }
                root = resolver.create(parent, "instances", Map.of("jcr:primaryType", "sling:Folder"));
            }
            Resource instance = root.getChild(slingId);
            if (instance == null) {
                instance = resolver.create(root, slingId, Map.of("jcr:primaryType", "nt:unstructured"));
            }
            ModifiableValueMap values = instance.adaptTo(ModifiableValueMap.class);
            if (values != null) {
                values.put("version", version());
                values.put("tier", deployment.tierName());
                values.put("lastSeen", System.currentTimeMillis());
                evictStale(resolver, root, slingId);
                resolver.commit();
            }
        } catch (PersistenceException | RuntimeException exception) {
            // Expected on a fresh install until the config package has created the path.
            LOG.debug("Unable to record this instance's version", exception);
        }
    }

    private String slingId() {
        return InstanceId.orNull(slingSettings);
    }

    /**
     * Drops registry entries that have not reported for {@link #STALE_AFTER_MS}. A recycled pod never
     * comes back to remove its own node, so without this the registry grows for the life of the
     * repository; readers already ignore stale entries, this stops the tree growing.
     */
    private void evictStale(ResourceResolver resolver, Resource root, String self)
            throws PersistenceException {
        long cutoff = System.currentTimeMillis() - STALE_AFTER_MS;
        // Two phases: deleting inside a live getChildren() iterator can invalidate the iterator.
        java.util.List<Resource> stale = new java.util.ArrayList<>();
        for (Resource child : root.getChildren()) {
            if (self.equals(child.getName())) {
                continue;
            }
            Long lastSeen = child.getValueMap().get("lastSeen", Long.class);
            if (lastSeen != null && lastSeen < cutoff) {
                stale.add(child);
            }
        }
        for (Resource child : stale) {
            resolver.delete(child);
        }
    }

    private String version() {
        try {
            return FrameworkUtil.getBundle(InstanceRegistration.class).getVersion().toString();
        } catch (RuntimeException exception) {
            return "unknown";
        }
    }

    private ResourceResolver serviceResolver(String subservice) {
        Optional<ResourceResolver> opened = ServiceResolvers.tryOpen(resolverFactory, subservice);
        return opened.orElse(null);
    }
}

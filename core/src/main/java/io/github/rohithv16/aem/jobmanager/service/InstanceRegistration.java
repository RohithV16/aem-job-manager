package io.github.rohithv16.aem.jobmanager.service;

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
@Component(service = {}, immediate = true)
public class InstanceRegistration implements Runnable {

    static final String JOB_NAME = "io.github.rohithv16.aem.jobmanager.instance-registration";
    private static final int PERIOD_SECONDS = 900;

    private static final Logger LOG = LoggerFactory.getLogger(InstanceRegistration.class);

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

    @Activate
    protected void activate() {
        register();
        try {
            scheduler.schedule(this, scheduler.NOW(5, PERIOD_SECONDS)
                    .name(JOB_NAME)
                    .canRunConcurrently(false));
        } catch (RuntimeException exception) {
            LOG.debug("Instance registration will not repeat on a timer", exception);
        }
    }

    @Deactivate
    protected void deactivate() {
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
        try (ResourceResolver resolver = ServiceResolvers.open(resolverFactory, settings.writeSubservice())) {
            if (resolver == null) {
                return;
            }
            Resource root = resolver.getResource(ReadinessService.INSTANCES_PATH);
            if (root == null) {
                Resource parent = resolver.getResource("/var/aem-job-manager");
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
                resolver.commit();
            }
        } catch (PersistenceException | RuntimeException exception) {
            // Expected on a fresh install until the config package has created the path.
            LOG.debug("Unable to record this instance's version", exception);
        }
    }

    private String slingId() {
        try {
            String id = slingSettings.getSlingId();
            if (id != null && !id.isBlank()) {
                return id;
            }
        } catch (RuntimeException exception) {
            // Fall through to the framework property below.
        }
        try {
            var context = FrameworkUtil.getBundle(InstanceRegistration.class).getBundleContext();
            Object id = context == null ? null : context.getProperty("sling.id");
            return id instanceof String text && !text.isBlank() ? text : null;
        } catch (RuntimeException exception) {
            return null;
        }
    }

    private String version() {
        try {
            return FrameworkUtil.getBundle(InstanceRegistration.class).getVersion().toString();
        } catch (RuntimeException exception) {
            return "unknown";
        }
    }
}

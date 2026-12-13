package io.github.rohithv16.aem.jobmanager.service.impl;

import io.github.rohithv16.aem.jobmanager.config.InstanceId;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.service.DeploymentProfileService;
import io.github.rohithv16.aem.jobmanager.service.InstanceRegistration;
import io.github.rohithv16.aem.jobmanager.service.ReadinessService;
import org.apache.sling.api.resource.LoginException;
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
@Component(service = InstanceRegistration.class, immediate = true)
public class InstanceRegistrationImpl implements InstanceRegistration {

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

    @Override
    @Activate
    public void activate() {
        register();
        try {
            scheduler.schedule(this, scheduler.NOW(5, PERIOD_SECONDS)
                    .name(JOB_NAME)
                    .canRunConcurrently(false));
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
        return InstanceId.orNull(slingSettings);
    }

    private String version() {
        try {
            return FrameworkUtil.getBundle(InstanceRegistration.class).getVersion().toString();
        } catch (RuntimeException exception) {
            return "unknown";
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

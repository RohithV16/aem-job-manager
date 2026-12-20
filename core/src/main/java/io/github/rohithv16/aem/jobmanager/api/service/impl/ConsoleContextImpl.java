package io.github.rohithv16.aem.jobmanager.api.service.impl;

import io.github.rohithv16.aem.jobmanager.api.service.ConsoleContext;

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
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

/**
 * The one implementation of {@link ConsoleContext}: it holds the references the servlet layer
 * needs and applies the two policies that belong to the instance rather than to an endpoint —
 * the tier clamp on the capability matrix and the read-only write gate.
 */
@Component(service = ConsoleContext.class, immediate = true)
public class ConsoleContextImpl implements ConsoleContext {

    @Reference
    private RoleResolver roleResolver;

    @Reference
    private AuditService auditService;

    @Reference
    private JobManagerSettings settings;

    @Reference
    private ElevationService elevation;

    @Reference
    private DeploymentProfileService deployment;

    @Reference
    private EnvironmentIdentity environmentIdentity;

    @Override
    public JobDtos.Capabilities capabilities(ResourceResolver resolver) {
        return clampTier(roleResolver.capabilities(resolver));
    }

    @Override
    public JobDtos.Capabilities capabilitiesFor(ResourceResolver resolver, String userId) {
        return clampTier(roleResolver.capabilitiesFor(resolver, userId));
    }

    /**
     * Whatever the derivation said, a read-only tier narrows it. The capability matrix (and every
     * job's allowedActions, which derive from it) must agree with the write gate, otherwise the
     * descriptor advertises STOP and the endpoint answers 403 TIER_READ_ONLY.
     */
    private JobDtos.Capabilities clampTier(JobDtos.Capabilities capabilities) {
        if (capabilities == null) {
            return JobDtos.Capabilities.none();
        }
        if (deployment != null && !deployment.writesAllowedByTier() && capabilities.canView()) {
            return new JobDtos.Capabilities(capabilities.role(), true,
                    false, false, false, false,
                    capabilities.canViewAudit(),
                    capabilities.readOnlyMode(), false,
                    // The scope is not a write permission: a read-only tier narrows the actions,
                    // never the topics, and dropping it here would read as "unrestricted".
                    capabilities.topicPrefixes());
        }
        return capabilities;
    }

    @Override
    public boolean audit(AuditEvent event) {
        return auditService.append(event);
    }

    @Override
    public JobManagerSettings settings() {
        return settings;
    }

    @Override
    public ElevationService elevation() {
        return elevation;
    }

    @Override
    public void requireWriteTier() {
        if (deployment != null && !deployment.writesAllowedByTier()) {
            throw new ApiException(403, "TIER_READ_ONLY",
                    "This instance is read-only (publish tier): job actions are not available here.");
        }
    }

    @Override
    public String tierName() {
        return deployment == null ? "unknown" : deployment.tierName();
    }

    @Override
    public EnvironmentIdentity.Identity environment() {
        return environmentIdentity == null ? EnvironmentIdentity.of("") : environmentIdentity.current();
    }
}

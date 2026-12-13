package io.github.rohithv16.aem.jobmanager.api;

import io.github.rohithv16.aem.jobmanager.security.ElevationService;

import io.github.rohithv16.aem.jobmanager.audit.AuditEvent;
import io.github.rohithv16.aem.jobmanager.audit.AuditService;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.security.RoleResolver;
import io.github.rohithv16.aem.jobmanager.service.DeploymentProfileService;
import io.github.rohithv16.aem.jobmanager.service.EnvironmentIdentity;
import org.apache.sling.api.resource.ResourceResolver;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

/**
 * Explicit dependency holder for the servlet layer.
 *
 * <p>OSGi DS does not inject {@code @Reference} fields declared in a non-component
 * superclass, so the servlets reference this component directly instead of inheriting
 * references from {@link ApiServlet}.</p>
 */
@Component(service = ConsoleContext.class, immediate = true)
public class ConsoleContext {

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

    public JobDtos.Capabilities capabilities(ResourceResolver resolver) {
        return clampTier(roleResolver.capabilities(resolver));
    }

    /**
     * F7.4: the matrix for a <em>named</em> user, through the same tier clamp a live request runs.
     *
     * <p>The explainer derives another operator's answer from {@link RoleResolver} rather than from
     * their request, so it must not reach past this holder: the write gate ({@link #requireWriteTier})
     * is a property of the instance, and a derivation that skipped it would advertise writes that
     * every endpoint refuses with {@code TIER_READ_ONLY}.</p>
     */
    public JobDtos.Capabilities capabilitiesFor(ResourceResolver resolver, String userId) {
        return clampTier(roleResolver.capabilitiesFor(resolver, userId));
    }

    /**
     * M5: whatever the derivation said, a read-only tier narrows it. The capability matrix (and every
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
                    capabilities.canViewAudit(), false,
                    capabilities.readOnlyMode(), false);
        }
        return capabilities;
    }

    public boolean record(AuditEvent event) {
        return auditService.record(event);
    }

    public JobManagerSettings settings() {
        return settings;
    }

    /** The live break-glass grant, if any, so audit metadata can name it (H3). */
    public ElevationService elevation() {
        return elevation;
    }

    /**
     * F5.4: the tier gate every write runs before it resolves a job. A publish instance (or the
     * diagnostic publish override) is read-only regardless of what the OSGi configuration says,
     * so no write can be attempted on an instance that must not perform it.
     */
    public void requireWriteTier() {
        if (deployment != null && !deployment.writesAllowedByTier()) {
            throw new ApiException(403, "TIER_READ_ONLY",
                    "This instance is read-only (publish tier): job actions are not available here.");
        }
    }

    /** The tier name the console is actually running as, for the descriptor and audit rows. */
    public String tierName() {
        return deployment == null ? "unknown" : deployment.tierName();
    }

    /** F5.3: the environment stamp every audit row carries. */
    public EnvironmentIdentity.Identity environment() {
        return environmentIdentity == null ? EnvironmentIdentity.of("", "", "") : environmentIdentity.current();
    }
}

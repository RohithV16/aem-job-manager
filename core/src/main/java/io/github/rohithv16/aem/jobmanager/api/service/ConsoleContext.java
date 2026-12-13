package io.github.rohithv16.aem.jobmanager.api.service;

import io.github.rohithv16.aem.jobmanager.audit.AuditEvent;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.security.ElevationService;
import io.github.rohithv16.aem.jobmanager.service.EnvironmentIdentity;
import org.apache.sling.api.resource.ResourceResolver;

/**
 * Explicit dependency holder for the servlet layer.
 *
 * <p>OSGi DS does not inject {@code @Reference} fields declared in a non-component
 * superclass, so the servlets reference this component directly instead of inheriting
 * references from {@code ApiServlet}.</p>
 *
 * <p>The interface exists so the endpoints depend on a contract rather than on the component:
 * {@link io.github.rohithv16.aem.jobmanager.api.service.impl.ConsoleContextImpl} is the only
 * implementation, and it is the only place that knows which services the context holds.</p>
 */
public interface ConsoleContext {

    JobDtos.Capabilities capabilities(ResourceResolver resolver);

    /**
     * F7.4: the matrix for a <em>named</em> user, through the same tier clamp a live request runs.
     *
     * <p>The explainer derives another operator's answer from {@code RoleResolver} rather than from
     * their request, so it must not reach past this holder: the write gate
     * ({@link #requireWriteTier}) is a property of the instance, and a derivation that skipped it
     * would advertise writes that every endpoint refuses with {@code TIER_READ_ONLY}.</p>
     */
    JobDtos.Capabilities capabilitiesFor(ResourceResolver resolver, String userId);

    boolean record(AuditEvent event);

    JobManagerSettings settings();

    /** The live break-glass grant, if any, so audit metadata can name it (H3). */
    ElevationService elevation();

    /**
     * F5.4: the tier gate every write runs before it resolves a job. A publish instance (or the
     * diagnostic publish override) is read-only regardless of what the OSGi configuration says,
     * so no write can be attempted on an instance that must not perform it.
     */
    void requireWriteTier();

    /** The tier name the console is actually running as, for the descriptor and audit rows. */
    String tierName();

    /** F5.3: the environment stamp every audit row carries. */
    EnvironmentIdentity.Identity environment();
}

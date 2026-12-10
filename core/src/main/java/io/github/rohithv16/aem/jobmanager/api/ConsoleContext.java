package io.github.rohithv16.aem.jobmanager.api;

import io.github.rohithv16.aem.jobmanager.audit.AuditEvent;
import io.github.rohithv16.aem.jobmanager.audit.AuditService;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.security.RoleResolver;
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

    public JobDtos.Capabilities capabilities(ResourceResolver resolver) {
        return roleResolver.capabilities(resolver);
    }

    public void record(AuditEvent event) {
        auditService.record(event);
    }

    public JobManagerSettings settings() {
        return settings;
    }
}

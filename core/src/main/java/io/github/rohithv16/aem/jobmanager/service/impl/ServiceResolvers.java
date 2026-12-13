package io.github.rohithv16.aem.jobmanager.service.impl;

import org.apache.sling.api.resource.LoginException;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;

import java.util.Map;

/**
 * One place that knows how to obtain the console's service resolver.
 *
 * <p>The single copy: it lives here, beside its callers, because only implementations open a
 * service resolver. The dedicated service subservice is used, never the request resolver, and a
 * failed login yields {@code null} so the caller degrades instead of throwing.</p>
 */
final class ServiceResolvers {

    private ServiceResolvers() {
    }

    static ResourceResolver open(ResourceResolverFactory factory, String subservice) {
        if (factory == null) {
            return null;
        }
        String name = subservice == null || subservice.isBlank()
                ? "aem-job-manager-service" : subservice.trim();
        try {
            return factory.getServiceResourceResolver(
                    Map.of(ResourceResolverFactory.SUBSERVICE, name));
        } catch (LoginException | RuntimeException exception) {
            return null;
        }
    }
}

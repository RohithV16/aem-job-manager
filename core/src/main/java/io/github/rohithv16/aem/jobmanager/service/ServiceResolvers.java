package io.github.rohithv16.aem.jobmanager.service;

import org.apache.sling.api.resource.LoginException;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;

import java.util.Map;

/**
 * One place that knows how to obtain the console's service resolver.
 *
 * <p>Every read that is not on behalf of the caller (ownership rules, the
 * readiness probe of {@code /var}) uses the dedicated service subservice, never the request
 * resolver, so a caller cannot see more of {@code /conf} than the console itself can.</p>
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

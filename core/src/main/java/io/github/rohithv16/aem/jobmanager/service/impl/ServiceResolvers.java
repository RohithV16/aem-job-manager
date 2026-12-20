package io.github.rohithv16.aem.jobmanager.service.impl;

import org.apache.sling.api.resource.LoginException;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;

import java.util.Map;
import java.util.Optional;

/**
 * One place that knows how to obtain the console's service resolver.
 *
 * <p>The single copy: it lives here, beside its callers, because only implementations open a
 * service resolver. The dedicated service subservice is used, never the request resolver, and a
 * failed login yields {@code null} so the caller degrades instead of throwing.</p>
 *
 * <p>There is deliberately no fallback to the broad {@code aem-job-manager-service} mapping: a
 * blank subservice is a configuration fault, and answering it with a resolver that may read and
 * write every {@code /var/aem-job-manager} subtree would silently undo the read/write/audit/
 * retention split. Failing closed makes the caller report the missing mapping instead.</p>
 */
public final class ServiceResolvers {

    private ServiceResolvers() {
    }

    public static ResourceResolver open(ResourceResolverFactory factory, String subservice) {
        if (factory == null || subservice == null || subservice.isBlank()) {
            return null;
        }
        try {
            return factory.getServiceResourceResolver(
                    Map.of(ResourceResolverFactory.SUBSERVICE, subservice.trim()));
        } catch (LoginException | RuntimeException exception) {
            return null;
        }
    }

    /**
     * The same attempt, with the two outcomes made explicit.
     *
     * <p>Use this where the caller has to branch — report a failed login, skip a check — because a
     * nullable return invites a null comparison that a static analyser can then read as
     * unreachable. {@link #open} stays for the callers that pass the resolver straight into
     * try-with-resources, where a null resource is simply closed.</p>
     */
    public static Optional<ResourceResolver> tryOpen(ResourceResolverFactory factory, String subservice) {
        return Optional.ofNullable(open(factory, subservice));
    }
}

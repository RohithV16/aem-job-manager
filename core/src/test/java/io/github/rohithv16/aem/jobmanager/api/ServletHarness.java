package io.github.rohithv16.aem.jobmanager.api;

import io.wcm.testing.mock.aem.junit5.AemContext;
import org.apache.sling.api.SlingHttpServletRequest;
import org.apache.sling.api.resource.Resource;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.testing.mock.sling.servlet.MockSlingHttpServletResponse;
import org.osgi.framework.ServiceReference;

import javax.servlet.Servlet;
import javax.servlet.ServletException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * F8.2: a tiny servlet resolver for tests.
 *
 * <p>Sling's own {@code ServletResolver} is part of the Sling engine, which AemContext + Sling Mocks
 * do not run. This harness deliberately resolves a servlet the way Sling wires it: from the OSGi
 * registry, matching {@code sling.servlet.resourceTypes}, {@code sling.servlet.methods} and
 * {@code sling.servlet.extensions}, against the request's <em>resource type</em>. A bundle whose
 * servlet is registered under a path instead, or under the wrong type, does not resolve here - which
 * is the failure the harness exists to catch.</p>
 */
public final class ServletHarness {

    private ServletHarness() {
    }

    /** The service that Sling would pick for this resource type + method + extension, or null. */
    public static Servlet resolve(AemContext context, Resource resource, String method, String extension) {
        String resourceType = resource.getResourceType();
        Collection<ServiceReference<Servlet>> references;
        try {
            references = context.bundleContext().getServiceReferences(Servlet.class,
                    "(sling.servlet.resourceTypes=" + resourceType + ")");
        } catch (Exception exception) {
            throw new IllegalStateException("Could not query Servlet services", exception);
        }
        List<Servlet> candidates = new ArrayList<>();
        for (ServiceReference<Servlet> reference : references) {
            if (!matches(reference.getProperty("sling.servlet.methods"), method)) {
                continue;
            }
            // Sling's rule: a servlet that declares no extensions is bound to every extension. The
            // harness has to apply the same rule or an extension-less servlet is unresolvable here.
            if (reference.getProperty("sling.servlet.extensions") != null
                    && !matches(reference.getProperty("sling.servlet.extensions"), extension)) {
                continue;
            }
            candidates.add(context.bundleContext().getService(reference));
        }
        if (candidates.size() > 1) {
            throw new IllegalStateException("Ambiguous servlet resolution for " + resourceType
                    + " " + method + " ." + extension + ": " + candidates.size() + " candidates");
        }
        return candidates.isEmpty() ? null : candidates.get(0);
    }

    /** Resolve through the resource type, then invoke the servlet exactly as Sling would. */
    public static MockSlingHttpServletResponse invoke(AemContext context, Resource resource, String method,
                                               String extension) throws ServletException, IOException {
        Servlet servlet = resolve(context, resource, method, extension);
        if (servlet == null) {
            throw new AssertionError("No servlet is bound to resource type '"
                    + resource.getResourceType() + "' for " + method + " ." + extension);
        }
        context.currentResource(resource);
        context.requestPathInfo().setExtension(extension);
        // Sling Mocks' resolver has no authenticated user by default, while every real API request
        // has one. Stub only that boundary: the servlet still runs with the request's resource and
        // path info, and resolution above already proved the OSGi resource-type wiring.
        ResourceResolver resolver = mock(ResourceResolver.class);
        when(resolver.getUserID()).thenReturn("admin");
        SlingHttpServletRequest request = mock(SlingHttpServletRequest.class);
        when(request.getResourceResolver()).thenReturn(resolver);
        when(request.getResource()).thenReturn(resource);
        when(request.getRequestPathInfo()).thenReturn(context.requestPathInfo());
        when(request.getMethod()).thenReturn(method);
        MockSlingHttpServletResponse response = context.response();
        servlet.service(request, response);
        return response;
    }

    private static boolean matches(Object property, String value) {
        if (property == null) {
            return false;
        }
        if (property instanceof String[] array) {
            return Arrays.asList(array).contains(value);
        }
        // Sling reads the property as a String[], and DS turns a single string into a one-element
        // array. Splitting on commas here would make `"sling.servlet.methods=POST,DELETE"` look like
        // two verbs in the harness while the container registers neither — which is exactly how the
        // elevation endpoint shipped unreachable. One entry per verb, and the harness matches it.
        if (property instanceof String text) {
            return text.equals(value);
        }
        return false;
    }
}

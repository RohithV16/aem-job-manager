package io.github.rohithv16.aem.jobmanager.api.support;

import io.github.rohithv16.aem.jobmanager.api.ApiResources;
import io.github.rohithv16.aem.jobmanager.api.service.ConsoleContext;
import io.wcm.testing.mock.aem.junit5.AemContext;
import io.wcm.testing.mock.aem.junit5.AemContextExtension;
import org.apache.sling.api.SlingHttpServletResponse;
import org.apache.sling.api.resource.Resource;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.testing.mock.sling.servlet.MockRequestPathInfo;
import org.apache.sling.testing.mock.sling.servlet.MockSlingHttpServletRequest;
import org.apache.sling.testing.mock.sling.servlet.MockSlingHttpServletResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.MDC;

import javax.servlet.ServletException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The request filter owns the correlation lifecycle for the console API tree - header,
 * request attribute, MDC and the one access-log line - and leaves unrelated requests alone.
 */
@ExtendWith(AemContextExtension.class)
class RequestCorrelationFilterTest {

    private final AemContext context = new AemContext();

    private RequestCorrelationFilter filter;

    @BeforeEach
    void setUp() {
        MDC.clear();
        filter = new RequestCorrelationFilter();
    }

    @Test
    void anApiRequestGetsTheCorrelationHeaderMdcAndCleanupAfterTheChain() throws Exception {
        MockSlingHttpServletRequest request = apiRequest("trace-filter-1");
        MockSlingHttpServletResponse response = new MockSlingHttpServletResponse();
        AtomicReference<String> during = new AtomicReference<>();

        filter.doFilter(request, response, (req, res) -> {
            during.set(MDC.get("ajmRequestId"));
            ((SlingHttpServletResponse) res).setStatus(200);
        });

        String serverId = response.getHeader("X-AJM-Request-Id");
        assertTrue(serverId != null && serverId.matches(
                "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$"),
                "the response header carries the server-generated UUID, never the client trace");
        assertEquals(serverId, during.get(), "the server id is in the MDC while the chain runs");
        assertEquals("trace-filter-1", request.getAttribute(RequestCorrelation.CLIENT_ATTRIBUTE),
                "the valid client trace is preserved separately");
        assertNull(MDC.get("ajmRequestId"), "the MDC must not leak after the request");
        assertNull(MDC.get("ajmOperation"));
    }

    @Test
    void aChainFailureStillEmitsTheHeaderAndClearsTheMdc() {
        MockSlingHttpServletRequest request = apiRequest("trace-failure-1");
        MockSlingHttpServletResponse response = new MockSlingHttpServletResponse();

        assertThrows(ServletException.class, () -> filter.doFilter(request, response, (req, res) -> {
            throw new ServletException("chain failed");
        }));

        assertTrue(response.getHeader("X-AJM-Request-Id").matches(
                "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$"));
        assertNull(MDC.get("ajmRequestId"));
        assertNull(MDC.get("ajmOperation"));
    }

    @Test
    void aRequestOutsideTheConsoleApiIsPassedThroughUntouched() throws Exception {
        ResourceResolver resolver = mock(ResourceResolver.class);
        when(resolver.getUserID()).thenReturn("alice");
        MockSlingHttpServletRequest request =
                new MockSlingHttpServletRequest(resolver, context.bundleContext());
        request.setHeader("X-AJM-Request-Id", "must-not-echo");
        MockSlingHttpServletResponse response = new MockSlingHttpServletResponse();
        AtomicBoolean called = new AtomicBoolean();

        filter.doFilter(request, response, (req, res) -> called.set(true));

        assertTrue(called.get(), "the chain must still run");
        assertNull(response.getHeader("X-AJM-Request-Id"));
        assertNull(MDC.get("ajmRequestId"));
    }

    @Test
    void aConsoleApiMountedAtACustomPathStillGetsTheCorrelationLifecycle() throws Exception {
        String resourcePath = "/content/custom-console/jcr:content/api/meta";
        Resource resource = context.create().resource(resourcePath,
                "sling:resourceType", ApiResources.META);
        ResourceResolver resolver = mock(ResourceResolver.class);
        when(resolver.getUserID()).thenReturn("alice");
        MockSlingHttpServletRequest request =
                new MockSlingHttpServletRequest(resolver, context.bundleContext());
        request.setResource(resource);
        ((MockRequestPathInfo) request.getRequestPathInfo()).setResourcePath(resourcePath);
        request.setHeader("X-AJM-Request-Id", "custom-mount-trace");
        MockSlingHttpServletResponse response = new MockSlingHttpServletResponse();
        AtomicReference<String> during = new AtomicReference<>();

        filter.doFilter(request, response, (req, res) -> during.set(MDC.get("ajmRequestId")));

        String serverId = response.getHeader("X-AJM-Request-Id");
        assertTrue(serverId.matches(
                "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$"));
        assertEquals(serverId, during.get());
        assertEquals("custom-mount-trace", request.getAttribute(RequestCorrelation.CLIENT_ATTRIBUTE));
        assertNull(MDC.get("ajmRequestId"));
    }

    @Test
    void aRateLimitedRequestGets429AndAComputedRetryAfterHeader() throws Exception {
        String resourcePath = "/apps/aem-job-manager/content/dashboard/jcr:content/api/action";
        Resource resource = context.create().resource(resourcePath,
                "sling:resourceType", ApiResources.ACTION);
        ResourceResolver resolver = mock(ResourceResolver.class);
        when(resolver.getUserID()).thenReturn("rate-filter-user");
        MockSlingHttpServletRequest request =
                new MockSlingHttpServletRequest(resolver, context.bundleContext());
        request.setResource(resource);
        ((MockRequestPathInfo) request.getRequestPathInfo()).setResourcePath(resourcePath);
        request.setMethod("POST");
        MockSlingHttpServletResponse last = null;
        for (int attempt = 0; attempt < 31; attempt++) {
            last = new MockSlingHttpServletResponse();
            filter.doFilter(request, last, (req, res) -> { });
        }

        assertTrue(last != null);
        assertEquals(429, last.getStatus());
        String retryAfter = last.getHeader("Retry-After");
        assertTrue(retryAfter != null && retryAfter.matches("\\d+"),
                "Retry-After must be the computed seconds: " + retryAfter);
        int seconds = Integer.parseInt(retryAfter);
        assertTrue(seconds >= 1 && seconds <= 60, "Retry-After out of range: " + seconds);
    }

    private MockSlingHttpServletRequest apiRequest(String requestId) {
        String resourcePath = "/apps/aem-job-manager/content/dashboard/jcr:content/api/meta";
        Resource resource = context.create().resource(resourcePath,
                "sling:resourceType", ApiResources.META);
        ResourceResolver resolver = mock(ResourceResolver.class);
        when(resolver.getUserID()).thenReturn("alice");
        MockSlingHttpServletRequest request =
                new MockSlingHttpServletRequest(resolver, context.bundleContext());
        request.setResource(resource);
        ((MockRequestPathInfo) request.getRequestPathInfo()).setResourcePath(resourcePath);
        request.setHeader("X-AJM-Request-Id", requestId);
        return request;
    }

}

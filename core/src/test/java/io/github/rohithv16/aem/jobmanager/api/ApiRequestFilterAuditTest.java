package io.github.rohithv16.aem.jobmanager.api;

import io.github.rohithv16.aem.jobmanager.audit.AuditEvent;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.service.ConsoleMetrics;
import org.apache.sling.api.SlingHttpServletRequest;
import org.apache.sling.api.SlingHttpServletResponse;
import org.apache.sling.api.resource.ResourceResolver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.servlet.FilterChain;
import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Refusals are the half of the audit trail that must survive the move to writes-only: a 401/403 is
 * recorded whatever the verb, while a successful read writes no row. This is the one place that
 * sees the status of every API request, so it is where the decision is tested.
 */
class ApiRequestFilterAuditTest {

    private ApiRequestFilter filter;
    private ConsoleContext context;
    private SlingHttpServletRequest request;
    private SlingHttpServletResponse response;

    @BeforeEach
    void setUp() throws Exception {
        filter = new ApiRequestFilter();
        context = mock(ConsoleContext.class);
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(context.settings()).thenReturn(settings);
        when(context.capabilities(any())).thenReturn(JobDtos.Capabilities.none());
        when(context.record(any())).thenReturn(true);

        ResourceResolver resolver = mock(ResourceResolver.class);
        when(resolver.getUserID()).thenReturn("bob");
        request = mock(SlingHttpServletRequest.class);
        when(request.getResourceResolver()).thenReturn(resolver);
        when(request.getMethod()).thenReturn("GET");
        when(request.getRemoteAddr()).thenReturn("127.0.0.1");
        response = mock(SlingHttpServletResponse.class);

        inject("metrics", mock(ConsoleMetrics.class));
        inject("context", context);
    }

    private void run(int status) throws Exception {
        when(response.getStatus()).thenReturn(status);
        FilterChain chain = (req, res) -> { /* the endpoint already answered */ };
        filter.doFilter(request, response, chain);
    }

    @Test
    void a403WritesOneRefusalRow() throws Exception {
        run(403);
        verify(context).record(argThat(event ->
                "REFUSED".equals(event.action()) && "DENIED".equals(event.outcome())));
    }

    @Test
    void a401WritesOneRefusalRow() throws Exception {
        run(401);
        verify(context).record(argThat(event -> "REFUSED".equals(event.action())));
    }

    @Test
    void aSuccessfulReadWritesNoAuditRow() throws Exception {
        run(200);
        verify(context, never()).record(any(AuditEvent.class));
    }

    @Test
    void aServerErrorIsNotARefusal() throws Exception {
        run(500);
        verify(context, never()).record(any(AuditEvent.class));
    }

    @Test
    void theRefusalRowNamesTheOperationAndStatus() throws Exception {
        run(403);
        verify(context).record(argThat(event -> {
            assertEquals("403", event.metadata().get("status"));
            assertEquals("GET", event.metadata().get("method"));
            return true;
        }));
    }

    private void inject(String field, Object value) throws Exception {
        Field declared = ApiRequestFilter.class.getDeclaredField(field);
        declared.setAccessible(true);
        declared.set(filter, value);
    }
}

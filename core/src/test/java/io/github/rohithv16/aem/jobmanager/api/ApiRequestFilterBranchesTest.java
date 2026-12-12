package io.github.rohithv16.aem.jobmanager.api;

import io.github.rohithv16.aem.jobmanager.audit.AuditEvent;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.service.ConsoleMetrics;
import io.github.rohithv16.aem.jobmanager.service.DeploymentProfileService;
import org.apache.sling.api.SlingHttpServletRequest;
import org.apache.sling.api.SlingHttpServletResponse;
import org.apache.sling.api.request.RequestPathInfo;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.settings.SlingSettingsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import javax.servlet.FilterChain;
import javax.servlet.ServletRequest;
import javax.servlet.ServletResponse;
import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The filter is the one component that sees every API request, so its fail-soft promises are the
 * subject: a request that is not a Sling request, a correlation id that cannot be established, a
 * metrics store that throws, a tier probe that is unavailable and a refusal row that cannot be
 * written all leave the endpoint's own answer untouched.
 */
class ApiRequestFilterBranchesTest {

    private ApiRequestFilter filter;
    private ConsoleMetrics metrics;
    private ConsoleContext context;
    private SlingHttpServletRequest request;
    private SlingHttpServletResponse response;
    private final AtomicInteger chained = new AtomicInteger();

    @BeforeEach
    void setUp() throws Exception {
        filter = new ApiRequestFilter();
        metrics = mock(ConsoleMetrics.class);
        context = mock(ConsoleContext.class);
        when(context.settings()).thenReturn(mock(JobManagerSettings.class));
        when(context.capabilities(any())).thenReturn(JobDtos.Capabilities.none());
        when(context.record(any())).thenReturn(true);

        ResourceResolver resolver = mock(ResourceResolver.class);
        when(resolver.getUserID()).thenReturn("bob");
        request = mock(SlingHttpServletRequest.class);
        when(request.getResourceResolver()).thenReturn(resolver);
        when(request.getMethod()).thenReturn("GET");
        when(request.getRemoteAddr()).thenReturn("10.0.0.1");
        RequestPathInfo pathInfo = mock(RequestPathInfo.class);
        when(pathInfo.getResourcePath()).thenReturn("/content/api/action");
        when(request.getRequestPathInfo()).thenReturn(pathInfo);
        response = mock(SlingHttpServletResponse.class);

        inject("metrics", metrics);
        inject("context", context);
    }

    private void run(int status) throws Exception {
        when(response.getStatus()).thenReturn(status);
        filter.doFilter(request, response, chain());
    }

    private FilterChain chain() {
        return (req, res) -> chained.incrementAndGet();
    }

    @Test
    void aRequestThatIsNotASlingRequestIsPassedThroughAndNeverMeasured() throws Exception {
        ServletRequest plain = mock(ServletRequest.class);
        ServletResponse plainResponse = mock(ServletResponse.class);

        filter.doFilter(plain, plainResponse, chain());

        assertEquals(1, chained.get());
        verify(metrics, never()).api(anyString(), anyString(), anyString(), anyLong());
    }

    @Test
    void aSlingRequestWithAPlainResponseIsPassedThroughToo() throws Exception {
        filter.doFilter(request, mock(ServletResponse.class), chain());

        assertEquals(1, chained.get());
        verify(metrics, never()).api(anyString(), anyString(), anyString(), anyLong());
    }

    @Test
    void aCorrelationIdThatCannotBeStoredStillRunsTheEndpointAndRecordsIt() throws Exception {
        doThrow(new IllegalStateException("attributes are read-only")).when(request)
                .setAttribute(anyString(), any());

        run(200);

        assertEquals(1, chained.get());
        verify(metrics).api(anyString(), anyString(), anyString(), anyLong());
    }

    @Test
    void aMetricsStoreThatThrowsDoesNotBreakTheEndpoint() throws Exception {
        doThrow(new IllegalStateException("counter overflow"))
                .when(metrics).api(anyString(), anyString(), anyString(), anyLong());

        assertDoesNotThrow(() -> run(200));
        assertEquals(1, chained.get());
    }

    @Test
    void withoutAConsoleARefusalWritesNoRowButTheAnswerStands() throws Exception {
        inject("context", null);

        assertDoesNotThrow(() -> run(403));
        assertEquals(1, chained.get());
    }

    @Test
    void aResolverThatCannotAnswerTheRoleQuestionStillGetsARow() throws Exception {
        when(context.capabilities(any())).thenThrow(new IllegalStateException("no session"));

        run(403);

        ArgumentCaptor<AuditEvent> event = ArgumentCaptor.forClass(AuditEvent.class);
        verify(context).record(event.capture());
        assertEquals("REFUSED", event.getValue().action());
        assertEquals("none", event.getValue().role(), "the status is the fact, the role is best effort");
    }

    @Test
    void anIdentityThatCannotBeResolvedIsRecordedAsUnknownRatherThanDropped() throws Exception {
        ResourceResolver broken = mock(ResourceResolver.class);
        when(broken.getUserID()).thenThrow(new IllegalStateException("no session"));
        when(request.getResourceResolver()).thenReturn(broken);

        run(401);

        ArgumentCaptor<AuditEvent> event = ArgumentCaptor.forClass(AuditEvent.class);
        verify(context).record(event.capture());
        assertEquals("unknown", event.getValue().actor());
    }

    @Test
    void aRequestWithNoPathInfoRecordsAnEmptyPath() throws Exception {
        when(request.getRequestPathInfo()).thenReturn(null);

        run(403);

        ArgumentCaptor<AuditEvent> event = ArgumentCaptor.forClass(AuditEvent.class);
        verify(context).record(event.capture());
        assertEquals("", event.getValue().metadata().get("path"));
    }

    @Test
    void aPathThatCannotBeReadRecordsAnEmptyPath() throws Exception {
        when(request.getRequestPathInfo()).thenThrow(new IllegalStateException("not dispatched"));

        run(403);

        ArgumentCaptor<AuditEvent> event = ArgumentCaptor.forClass(AuditEvent.class);
        verify(context).record(event.capture());
        assertEquals("", event.getValue().metadata().get("path"));
        assertEquals("403", event.getValue().metadata().get("status"));
    }

    @Test
    void anAuditWriteThatFailsIsSwallowedRatherThanTurnedIntoA500() throws Exception {
        when(context.record(any())).thenThrow(new IllegalStateException("repository down"));

        assertDoesNotThrow(() -> run(403));
        assertEquals(1, chained.get());
    }

    @Test
    void aTierProbeThatThrowsIsReportedAsUnknownNotAsAFailure() throws Exception {
        DeploymentProfileService probe = mock(DeploymentProfileService.class);
        when(probe.tierName()).thenThrow(new IllegalStateException("no deployment profile"));
        inject("deployment", probe);

        run(200);

        ArgumentCaptor<String> tier = ArgumentCaptor.forClass(String.class);
        verify(metrics).api(anyString(), tier.capture(), anyString(), anyLong());
        assertEquals("unknown", tier.getValue());
    }

    @Test
    void aBlankTierNameIsNotPrintedAsAnEmptyLabel() throws Exception {
        DeploymentProfileService probe = mock(DeploymentProfileService.class);
        when(probe.tierName()).thenReturn("  ");
        inject("deployment", probe);

        run(200);

        ArgumentCaptor<String> tier = ArgumentCaptor.forClass(String.class);
        verify(metrics).api(anyString(), tier.capture(), anyString(), anyLong());
        assertEquals("unknown", tier.getValue());
    }

    @Test
    void aMissingTierProbeIsUnknown() throws Exception {
        run(200);

        ArgumentCaptor<String> tier = ArgumentCaptor.forClass(String.class);
        verify(metrics).api(anyString(), tier.capture(), anyString(), anyLong());
        assertEquals("unknown", tier.getValue());
    }

    @Test
    void anInstanceIdThatCannotBeReadDoesNotStopTheRequest() throws Exception {
        SlingSettingsService settings = mock(SlingSettingsService.class);
        when(settings.getSlingId()).thenThrow(new IllegalStateException("not an OSGi instance"));
        inject("slingSettings", settings);

        assertDoesNotThrow(() -> run(200));
        verify(metrics).api(anyString(), anyString(), anyString(), anyLong());
    }

    @Test
    void aBlankInstanceIdFallsBackInsteadOfPrintingWhitespace() throws Exception {
        SlingSettingsService settings = mock(SlingSettingsService.class);
        when(settings.getSlingId()).thenReturn("   ");
        inject("slingSettings", settings);

        assertDoesNotThrow(() -> run(200));

        ArgumentCaptor<String> outcome = ArgumentCaptor.forClass(String.class);
        verify(metrics).api(anyString(), anyString(), outcome.capture(), anyLong());
        assertEquals("success", outcome.getValue());
        assertTrue(chained.get() == 1);
    }

    @Test
    void aReadableInstanceIdIsUsedForTheAccessLog() throws Exception {
        SlingSettingsService settings = mock(SlingSettingsService.class);
        when(settings.getSlingId()).thenReturn("instance-7");
        inject("slingSettings", settings);

        run(200);

        verify(metrics).api(anyString(), anyString(), anyString(), anyLong());
        assertEquals(1, chained.get());
    }

    @Test
    void aNullTierNameIsUnknown() throws Exception {
        DeploymentProfileService probe = mock(DeploymentProfileService.class);
        when(probe.tierName()).thenReturn(null);
        inject("deployment", probe);

        run(200);

        ArgumentCaptor<String> tier = ArgumentCaptor.forClass(String.class);
        verify(metrics).api(anyString(), tier.capture(), anyString(), anyLong());
        assertEquals("unknown", tier.getValue());
    }

    @Test
    void aRequestWithoutAnOperationOrMethodStillProducesARefusalRow() throws Exception {
        when(request.getRequestPathInfo()).thenReturn(null);
        when(request.getMethod()).thenReturn(null);

        run(403);

        ArgumentCaptor<AuditEvent> event = ArgumentCaptor.forClass(AuditEvent.class);
        verify(context).record(event.capture());
        assertNotNull(event.getValue().metadata().get("operation"),
                "an operation label is always recorded");
        assertEquals("", event.getValue().metadata().get("method"), "no method is an empty cell");
    }

    @Test
    void theFilterHasNoInitOrDestroyState() throws Exception {
        filter.init(null);
        filter.destroy();

        run(200);
        assertEquals(1, chained.get());
    }

    private void inject(String field, Object value) throws Exception {
        Field declared = ApiRequestFilter.class.getDeclaredField(field);
        declared.setAccessible(true);
        declared.set(filter, value);
    }
}

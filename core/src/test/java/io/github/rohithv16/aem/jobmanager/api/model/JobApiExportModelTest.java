package io.github.rohithv16.aem.jobmanager.api.model;

import io.github.rohithv16.aem.jobmanager.api.service.ConsoleContext;
import io.github.rohithv16.aem.jobmanager.api.support.ApiException;

import io.github.rohithv16.aem.jobmanager.audit.AuditEvent;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.security.RoleResolver;
import io.github.rohithv16.aem.jobmanager.service.JobQuery;
import io.github.rohithv16.aem.jobmanager.service.JobQueryService;
import io.wcm.testing.mock.aem.junit5.AemContext;
import io.wcm.testing.mock.aem.junit5.AemContextExtension;
import org.apache.sling.api.resource.Resource;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.testing.mock.sling.servlet.MockSlingHttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.AdditionalAnswers;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The list/detail exporter builds the query from the request and then hands it to the service. The
 * assertions are on that query and on the envelope, because a silently dropped filter is the bug
 * that makes an operator believe a page is empty.
 */
@ExtendWith(AemContextExtension.class)
class JobApiExportModelTest {

    private final AemContext context = new AemContext();

    private JobQueryService queryService;
    private RoleResolver roleResolver;
    private JobManagerSettings settings;
    private ConsoleContext console;
    private int pathCounter;

    @BeforeEach
    void setUp() {
        settings = mock(JobManagerSettings.class);
        when(settings.defaultScope()).thenReturn("custom");
        when(settings.defaultLimit()).thenReturn(100);
        when(settings.maxLimit()).thenReturn(500);
        when(settings.auditReadOperations()).thenReturn(false);

        roleResolver = mock(RoleResolver.class);
        when(roleResolver.capabilities(any())).thenReturn(admin());

        console = mock(ConsoleContext.class);
        when(console.settings()).thenReturn(settings);
        when(console.capabilities(any())).thenReturn(admin());
        when(console.audit(any())).thenReturn(true);
        when(console.environment()).thenReturn(
                io.github.rohithv16.aem.jobmanager.service.EnvironmentIdentity.of("Production"));

        queryService = mock(JobQueryService.class);
        when(queryService.list(any(), any())).thenReturn(emptyPage());
        when(queryService.detail(any(), any())).thenReturn(job());

        context.registerService(JobQueryService.class, queryService);
        context.registerService(RoleResolver.class, roleResolver);
        context.registerService(JobManagerSettings.class, settings);
        context.registerService(ConsoleContext.class, console);
        context.addModelsForClasses(JobApiExportModel.class);
    }

    @Test
    void aCallerWhoCannotViewGets403AndNoQueryIsIssued() {
        when(console.capabilities(any())).thenReturn(JobDtos.Capabilities.none());

        JobApiExportModel model = request(JobApiExportModel.RESOURCE_TYPE_LIST, Map.of())
                .adaptTo(JobApiExportModel.class);

        assertEquals(403, context.response().getStatus());
        assertEquals("FORBIDDEN", errorCode(model.getData()));
        verify(queryService, never()).list(any(), any());
    }

    @Test
    void everyListParameterReachesTheQuery() {
        Instant from = Instant.parse("2026-12-01T00:00:00Z");
        Instant to = Instant.parse("2026-12-11T00:00:00Z");
        Map<String, String> params = new java.util.HashMap<>();
        params.put("scope", "all");
        params.put("queue", "queue-1");
        params.put("q", "timeout");
        params.put("sort", "duration");
        params.put("order", "asc");
        params.put("cursor", "abc");
        params.put("includeDetails", "true");
        params.put("group", "fingerprint");
        params.put("fingerprint", "fp-1");
        params.put("limit", "25");
        params.put("topic", "com/acme/import");
        params.put("state", "FAILED");
        params.put("from", from.toString());
        params.put("to", to.toString());

        request(JobApiExportModel.RESOURCE_TYPE_LIST, params).adaptTo(JobApiExportModel.class);

        ArgumentCaptor<JobQuery> captor = ArgumentCaptor.forClass(JobQuery.class);
        verify(queryService).list(captor.capture(), any());
        JobQuery query = captor.getValue();
        assertEquals("all", query.scope());
        assertEquals("queue-1", query.queue());
        assertEquals("timeout", query.search());
        assertEquals("duration", query.sort());
        assertEquals("asc", query.order());
        assertEquals("abc", query.cursor());
        assertTrue(query.includeDetails());
        assertEquals("fingerprint", query.group());
        assertEquals("fp-1", query.fingerprint());
        assertEquals(25, query.limit());
        assertEquals(java.util.Set.of("com/acme/import"), query.topics());
        assertEquals(java.util.Set.of("FAILED"), query.states());
        assertEquals(from, query.from());
        assertEquals(to, query.to());
    }

    @Test
    void anOmittedParameterFallsBackToTheConfiguredDefault() {
        request(JobApiExportModel.RESOURCE_TYPE_LIST, Map.of()).adaptTo(JobApiExportModel.class);

        ArgumentCaptor<JobQuery> captor = ArgumentCaptor.forClass(JobQuery.class);
        verify(queryService).list(captor.capture(), any());
        assertEquals("custom", captor.getValue().scope());
        assertEquals(100, captor.getValue().limit());
        assertEquals("created", captor.getValue().sort());
        assertEquals("desc", captor.getValue().order());
        assertFalse(captor.getValue().includeDetails());
    }

    @Test
    void rawStatesAreCarriedSeparatelyFromTheBucket() {
        request(JobApiExportModel.RESOURCE_TYPE_LIST, Map.of("state", "GIVEN_UP"))
                .adaptTo(JobApiExportModel.class);

        ArgumentCaptor<JobQuery> captor = ArgumentCaptor.forClass(JobQuery.class);
        verify(queryService).list(captor.capture(), any());
        assertEquals(java.util.Set.of(), captor.getValue().states(),
                "a raw state must not widen to the whole FAILED bucket");
        assertEquals(java.util.Set.of("GIVEN_UP"), captor.getValue().rawStates());
    }

    @Test
    void anUnknownStateIsRefusedRatherThanServedUnfiltered() {
        JobApiExportModel model = request(JobApiExportModel.RESOURCE_TYPE_LIST,
                Map.of("state", "SOMETHING_NEW")).adaptTo(JobApiExportModel.class);

        assertEquals(400, context.response().getStatus());
        assertEquals("BAD_REQUEST", errorCode(model.getData()));
        assertTrue(String.valueOf(((Map<?, ?>) model.getData().get("error")).get("message"))
                .contains("SOMETHING_NEW"));
        verify(queryService, never()).list(any(), any());
    }

    @Test
    void aLimitThatIsNotANumberIsRefused() {
        JobApiExportModel model = request(JobApiExportModel.RESOURCE_TYPE_LIST,
                Map.of("limit", "many")).adaptTo(JobApiExportModel.class);

        assertEquals(400, context.response().getStatus());
        assertTrue(String.valueOf(((Map<?, ?>) model.getData().get("error")).get("message"))
                .contains("limit must be an integer"));
    }

    @Test
    void aBooleanParameterMustBeTrueOrFalse() {
        JobApiExportModel model = request(JobApiExportModel.RESOURCE_TYPE_LIST,
                Map.of("includeDetails", "yes")).adaptTo(JobApiExportModel.class);
        assertEquals(400, context.response().getStatus());
        assertTrue(String.valueOf(((Map<?, ?>) model.getData().get("error")).get("message"))
                .contains("must be true or false"));

        JobApiExportModel accepted = request(JobApiExportModel.RESOURCE_TYPE_LIST,
                Map.of("includeDetails", "false")).adaptTo(JobApiExportModel.class);
        assertEquals(200, context.response().getStatus());
        assertNull(errorCode(accepted.getData()));
    }

    @Test
    void anInstantThatIsNotIsoIsRefused() {
        JobApiExportModel model = request(JobApiExportModel.RESOURCE_TYPE_LIST,
                Map.of("from", "yesterday")).adaptTo(JobApiExportModel.class);

        assertEquals(400, context.response().getStatus());
        assertTrue(String.valueOf(((Map<?, ?>) model.getData().get("error")).get("message"))
                .contains("ISO-8601"));
    }

    @Test
    void anIdParameterDoesNotTurnTheListResourceTypeIntoTheDetailPath() {
        JobApiExportModel model = request(JobApiExportModel.RESOURCE_TYPE_LIST, Map.of("id", "job-1"))
                .adaptTo(JobApiExportModel.class);

        assertEquals(200, context.response().getStatus());
        verify(queryService).list(any(), any());
        verify(queryService, never()).detail(any(), any());
        assertTrue(model.getData() != null);
    }

    @Test
    void theDetailResourceTypeIsTheDetailPathEvenWithoutAnId() {
        request(JobApiExportModel.RESOURCE_TYPE_DETAIL, Map.of()).adaptTo(JobApiExportModel.class);

        verify(queryService).detail(null, admin());
    }

    @Test
    void anUnsafeDetailIdIsRefusedBeforeReachingTheJobManager() {
        JobApiExportModel model = request(JobApiExportModel.RESOURCE_TYPE_DETAIL,
                Map.of("id", "' or 1=1 --")).adaptTo(JobApiExportModel.class);

        assertEquals(400, context.response().getStatus());
        assertEquals("INVALID_JOB_ID", errorCode(model.getData()));
        verify(queryService, never()).detail(any(), any());
    }

    @Test
    void aServiceRefusalKeepsItsStatusAndCode() {
        when(queryService.list(any(), any())).thenThrow(ApiException.forbidden("nope"));

        JobApiExportModel model = request(JobApiExportModel.RESOURCE_TYPE_LIST, Map.of())
                .adaptTo(JobApiExportModel.class);

        assertEquals(403, context.response().getStatus());
        assertEquals("FORBIDDEN", errorCode(model.getData()));
    }

    @Test
    void anUnexpectedFailureIsA500WithAGenericSentence() {
        when(queryService.list(any(), any())).thenThrow(new IllegalStateException("boom"));

        JobApiExportModel model = request(JobApiExportModel.RESOURCE_TYPE_LIST, Map.of())
                .adaptTo(JobApiExportModel.class);

        assertEquals(500, context.response().getStatus());
        assertEquals("INTERNAL_ERROR", errorCode(model.getData()));
        assertEquals("The jobs query could not be completed.",
                ((Map<?, ?>) model.getData().get("error")).get("message"));
    }

    @Test
    void readAuditingIsOffByDefaultSoAPageViewWritesNothing() {
        request(JobApiExportModel.RESOURCE_TYPE_LIST, Map.of()).adaptTo(JobApiExportModel.class);

        verify(console, never()).audit(any());
    }

    @Test
    void anEnabledReadAuditRecordsWhatWasListed() {
        when(settings.auditReadOperations()).thenReturn(true);

        request(JobApiExportModel.RESOURCE_TYPE_LIST, Map.of()).adaptTo(JobApiExportModel.class);

        ArgumentCaptor<AuditEvent> captor = ArgumentCaptor.forClass(AuditEvent.class);
        verify(console).audit(captor.capture());
        assertEquals("LIST", captor.getValue().action());
        assertEquals("OK", captor.getValue().outcome());
        assertEquals("3", captor.getValue().metadata().get("returned"));
        assertEquals("7", captor.getValue().metadata().get("available"));
    }

    @Test
    void anEnabledReadAuditRecordsTheOpenedJob() {
        when(settings.auditReadOperations()).thenReturn(true);

        request(JobApiExportModel.RESOURCE_TYPE_DETAIL, Map.of("id", "job-1"))
                .adaptTo(JobApiExportModel.class);

        ArgumentCaptor<AuditEvent> captor = ArgumentCaptor.forClass(AuditEvent.class);
        verify(console).audit(captor.capture());
        assertEquals("VIEW", captor.getValue().action());
        assertEquals("job-1", captor.getValue().jobId());
        assertEquals("FAILED", captor.getValue().metadata().get("state"));
    }

    @Test
    void aFailedReadAuditDoesNotBreakTheRead() {
        when(settings.auditReadOperations()).thenReturn(true);
        when(console.audit(any())).thenThrow(new IllegalStateException("audit down"));

        JobApiExportModel model = request(JobApiExportModel.RESOURCE_TYPE_LIST, Map.of())
                .adaptTo(JobApiExportModel.class);

        assertEquals(200, context.response().getStatus());
        assertNull(errorCode(model.getData()));
    }

    // --- harness --------------------------------------------------------------------------------

    private MockSlingHttpServletRequest request(String resourceType, Map<String, String> parameters) {
        Resource resource = context.create().resource("/content/api/jobs-" + (pathCounter++),
                "sling:resourceType", resourceType);
        MockSlingHttpServletRequest original = context.request();
        ResourceResolver delegate = context.resourceResolver();
        ResourceResolver resolver = mock(ResourceResolver.class, AdditionalAnswers.delegatesTo(delegate));
        when(resolver.getUserID()).thenReturn("admin");

        MockSlingHttpServletRequest request = new MockSlingHttpServletRequest(resolver,
                context.bundleContext());
        Enumeration<String> attributes = original.getAttributeNames();
        while (attributes.hasMoreElements()) {
            String name = attributes.nextElement();
            request.setAttribute(name, original.getAttribute(name));
        }
        request.setResource(resource);
        java.util.Map<String, Object> params = new java.util.HashMap<>(parameters);
        request.setParameterMap(params);
        return request;
    }

    private static String errorCode(Map<String, Object> data) {
        @SuppressWarnings("unchecked")
        Map<String, Object> error = data == null ? null : (Map<String, Object>) data.get("error");
        return error == null ? null : String.valueOf(error.get("code"));
    }

    private static JobDtos.Capabilities admin() {
        return new JobDtos.Capabilities("admin", true, true, true, true, true, true, false, true, null);
    }

    private static JobDtos.Job job() {
        return new JobDtos.Job("job-1", "com/acme/import", "Import", "FAILED", "ERROR",
                null, null, null, null, null, 0, 0, null, null, "queue", "boom", 0, 3, true,
                List.of(), null, null, List.of(), Map.of(),
                null, null, null, null, null, null, null, null, null, null, false);
    }

    private static JobDtos.ListResponse emptyPage() {
        return new JobDtos.ListResponse(List.of(), JobDtos.Summary.empty(), Map.of(), List.of(),
                List.of(),
                new JobDtos.Pagination(3, 7, true, false, "2026-12-11T00:00:00Z", "token", false,
                        10),
                List.of(), false, List.of(), admin(), "2026-12-11T00:00:00Z", List.of(), null, null, JobDtos.Summary.empty());
    }
}

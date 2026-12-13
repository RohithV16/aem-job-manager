package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.service.impl.JobQueryServiceImpl;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import org.apache.sling.event.jobs.JobManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Scope honesty: {@code scope=custom} is this application's jobs, defined by the catalogue. When
 * the catalogue is empty the scope is empty and says so - it must never fall through to an
 * unscoped scan of the whole instance. {@code scope=all} is the explicit "everything" scope and
 * keeps scanning.
 */
class JobQueryScopeTest {

    private JobQueryServiceImpl service;
    private JobManager jobManager;
    private TopicCatalog catalog;
    private VendorRegistry vendors;
    private JobManagerSettings settings;

    @BeforeEach
    void setUp() throws Exception {
        service = new JobQueryServiceImpl();
        jobManager = mock(JobManager.class);
        catalog = mock(TopicCatalog.class);
        vendors = mock(VendorRegistry.class);
        settings = mock(JobManagerSettings.class);
        inject(service, "jobManager", jobManager);
        inject(service, "catalog", catalog);
        inject(service, "vendors", vendors);
        inject(service, "settings", settings);
        // An empty catalogue: no prefixes, no mappings, no vendor topics.
        when(catalog.resolveTopics(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(List.of());
        when(catalog.topics()).thenReturn(List.of());
        when(vendors.list()).thenReturn(List.of());
        when(settings.maxLimit()).thenReturn(500);
        when(settings.defaultLimit()).thenReturn(100);
        when(settings.queryCacheSeconds()).thenReturn(0);
    }

    private static JobDtos.Capabilities capabilities() {
        return new JobDtos.Capabilities("admin", true, false, false, false, false, true, false,
                true, false);
    }

    private static JobQuery query(String scope) {
        return new JobQuery(scope, Set.of(), Set.of(), Set.of(), null, null, "", null, null, 10,
                null, "created", "desc", false, null, null);
    }

    @Test
    void emptyCatalogueMakesCustomScopeEmptyWithANotice() {
        JobDtos.ListResponse response = service.list(query("custom"), capabilities());

        assertEquals(0, response.jobs().size(), "scope=custom with no configured topics has no rows");
        assertEquals(0, response.pagination().available());
        assertNotNull(response.notice(), "the empty scope must explain itself");
        assertEquals("NO_TOPICS_CONFIGURED", response.notice().code());
        assertTrue(response.notice().message().contains("topicPrefixes"),
                response.notice().message());
        assertTrue(response.notice().message().contains("All topics"),
                response.notice().message());
        assertTrue(response.warnings().contains(response.notice().message()),
                "an older client that only reads warnings must still see the reason");

        // The whole point: no unscoped scan happened.
        assertTrue(findJobsInvocations() == 0,
                "scope=custom with an empty catalogue must not scan every topic on the instance");
        verify(jobManager, never()).findJobs(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.<java.util.Map<String, Object>[]>any());
    }

    @Test
    void allScopeStillScansEveryTopicAndCarriesNoNotice() {
        JobDtos.ListResponse response = service.list(query("all"), capabilities());

        assertNull(response.notice(), "scope=all is explicit and has nothing to explain");
        assertEquals(0, response.jobs().size());
        verify(jobManager, atLeastOnce()).findJobs(
                org.mockito.ArgumentMatchers.any(JobManager.QueryType.class),
                org.mockito.ArgumentMatchers.isNull(),
                org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.<java.util.Map<String, Object>[]>any());
        assertTrue(findJobsInvocations() > 0, "scope=all must issue the unscoped queries");
    }

    private int findJobsInvocations() {
        return (int) mockingDetails(jobManager).getInvocations().stream()
                .filter(invocation -> "findJobs".equals(invocation.getMethod().getName()))
                .count();
    }

    private static void inject(Object target, String field, Object value) throws Exception {
        Field declared = target.getClass().getDeclaredField(field);
        declared.setAccessible(true);
        declared.set(target, value);
    }
}

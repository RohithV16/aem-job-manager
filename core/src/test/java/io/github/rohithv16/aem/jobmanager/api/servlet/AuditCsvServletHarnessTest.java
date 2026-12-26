package io.github.rohithv16.aem.jobmanager.api.servlet;
import io.github.rohithv16.aem.jobmanager.api.ServletHarness;

import io.github.rohithv16.aem.jobmanager.api.ApiResources;

import io.github.rohithv16.aem.jobmanager.api.service.ConsoleContext;

import io.github.rohithv16.aem.jobmanager.audit.AuditQuery;
import io.github.rohithv16.aem.jobmanager.audit.AuditService;
import io.github.rohithv16.aem.jobmanager.audit.AuditUnavailableException;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.service.EnvironmentIdentity;
import io.wcm.testing.mock.aem.junit5.AemContext;
import io.wcm.testing.mock.aem.junit5.AemContextExtension;
import org.apache.sling.api.resource.Resource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The audit CSV is evidence, so its headers must say whether the file is complete: a silently
 * truncated export is worse than a refused one.
 */
@ExtendWith(AemContextExtension.class)
class AuditCsvServletHarnessTest {

    private final AemContext context = new AemContext();

    private ConsoleContext console;
    private AuditService audit;

    @BeforeEach
    void setUp() {
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.maxExportRows()).thenReturn(5_000);
        when(settings.auditExports()).thenReturn(true);
        EnvironmentIdentity identity = mock(EnvironmentIdentity.class);
        EnvironmentIdentity.Identity stamp = EnvironmentIdentity.of("author");
        when(identity.current()).thenReturn(stamp);

        console = mock(ConsoleContext.class);
        when(console.settings()).thenReturn(settings);
        when(console.environment()).thenReturn(stamp);
        when(console.capabilities(any())).thenReturn(new JobDtos.Capabilities("admin", true,
                true, true, true, true, true, false, true, null));
        context.registerService(ConsoleContext.class, console);

        audit = mock(AuditService.class);
        when(audit.query(any(AuditQuery.class)))
                .thenReturn(new JobDtos.AuditPage(List.of(), 0, false));
        context.registerService(AuditService.class, audit);

        context.registerInjectActivateService(new AuditCsvServlet());
    }

    @Test
    void theCsvIsStreamedWithItsCompletenessHeaders() throws Exception {
        Resource resource = context.create().resource(
                "/apps/aem-job-manager/content/dashboard/jcr:content/api/audit-export",
                "sling:resourceType", ApiResources.AUDIT);

        var response = ServletHarness.invoke(context, resource, "GET", "csv");

        assertEquals(200, response.getStatus());
        assertTrue(response.getContentType().startsWith("text/csv"), response.getContentType());
        assertEquals("false", response.getHeader("X-Audit-Truncated"));
        assertEquals("0", response.getHeader("X-Audit-Total-Records"));
        assertEquals("0", response.getHeader("X-Audit-Returned-Records"));
        assertEquals("created,action,actor,role,jobId,topic,outcome,message,remoteIp,"
                        + "durationMs,environment,authenticatedAs,effectiveUser,requestId,userAgent\n",
                response.getOutputAsString());
        assertTrue(response.getHeader("Cache-Control").contains("no-store"),
                response.getHeader("Cache-Control"));
    }

    @Test
    void aTruncatedExportSaysSoInTheHeader() throws Exception {
        when(audit.query(any(AuditQuery.class)))
                .thenReturn(new JobDtos.AuditPage(List.of(), 12_000, true));
        Resource resource = context.create().resource(
                "/apps/aem-job-manager/content/dashboard/jcr:content/api/audit-truncated",
                "sling:resourceType", ApiResources.AUDIT);

        var response = ServletHarness.invoke(context, resource, "GET", "csv");

        assertEquals("true", response.getHeader("X-Audit-Truncated"));
        assertEquals("12000", response.getHeader("X-Audit-Total-Records"));
    }

    @Test
    void aStoreFailureAnswers503WithTheEnvelope() throws Exception {
        when(audit.query(any(AuditQuery.class)))
                .thenThrow(new AuditUnavailableException("store down"));
        Resource resource = context.create().resource(
                "/apps/aem-job-manager/content/dashboard/jcr:content/api/audit-failed",
                "sling:resourceType", ApiResources.AUDIT);

        var response = ServletHarness.invoke(context, resource, "GET", "csv");

        assertEquals(503, response.getStatus());
        assertTrue(response.getOutputAsString().contains("AUDIT_UNAVAILABLE"),
                response.getOutputAsString());
        assertTrue(response.getHeader("Cache-Control").contains("no-store"));
    }

    @Test
    void aCallerWithoutTheAuditCapabilityIsForbidden() throws Exception {
        when(console.capabilities(any())).thenReturn(new JobDtos.Capabilities("viewer", true,
                false, false, false, false, false, false, false, null));
        Resource resource = context.create().resource(
                "/apps/aem-job-manager/content/dashboard/jcr:content/api/audit-denied",
                "sling:resourceType", ApiResources.AUDIT);

        var response = ServletHarness.invoke(context, resource, "GET", "csv");

        assertEquals(403, response.getStatus());
        assertTrue(response.getOutputAsString().contains("administrator role"),
                response.getOutputAsString());
    }
}

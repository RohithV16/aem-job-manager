package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.service.impl.PlatformHealthCheckImpl;
import io.github.rohithv16.aem.jobmanager.service.impl.ReadinessHealthCheckImpl;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.apache.sling.hc.api.Result;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.List;
import java.util.stream.StreamSupport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The two AEM-facing health checks: the platform check can never be CRITICAL, and the readiness
 * check turns a FAIL row into CRITICAL because a broken configuration is the console's own fault.
 */
class HealthChecksTest {

    @Test
    void thePlatformCheckReportsOkWhenNothingIsWrong() throws Exception {
        PlatformHealthCheck check = platform(List.of(row("queues", "PASS", "platform")));

        Result result = check.execute();

        assertEquals(Result.Status.OK, result.getStatus());
        assertTrue(message(result).contains("No platform-side finding"), message(result));
    }

    @Test
    void thePlatformCheckIsAWarnAndNeverCritical() throws Exception {
        PlatformHealthCheck check = platform(List.of(
                row("queues", "FAIL", "platform"),
                row("readiness", "UNKNOWN", "platform")));

        Result result = check.execute();

        assertEquals(Result.Status.WARN, result.getStatus(),
                "AEM being slow is never the console's CRITICAL");
        assertTrue(message(result).contains("FAIL Queue wait SLO"), message(result));
        assertTrue(message(result).contains("UNKNOWN"), message(result));
    }

    @Test
    void thePlatformCheckIgnoresConsoleScopeRows() throws Exception {
        PlatformHealthCheck check = platform(List.of(row("jobManager", "FAIL", "console")));

        assertEquals(Result.Status.OK, check.execute().getStatus());
    }

    @Test
    void aPlatformReportThatThrowsIsAHealthCheckError() throws Exception {
        PlatformHealthCheck check = new PlatformHealthCheckImpl();
        ConsoleHealthService health = mock(ConsoleHealthService.class);
        when(health.report()).thenThrow(new IllegalStateException("bundle stopping"));
        inject(check, "health", health);

        Result result = check.execute();

        assertEquals(Result.Status.HEALTH_CHECK_ERROR, result.getStatus());
        assertTrue(message(result).contains("bundle stopping"), message(result));
    }

    @Test
    void theReadinessCheckIsOkWhenNothingFailedOrWarned() throws Exception {
        ReadinessHealthCheck check = readiness(new ReadinessService.Report("PASS", 0, 0, 2,
                "2026-12-11T00:00:00Z", List.of(
                ReadinessService.Check.pass("groups", "Console groups", "fine"),
                ReadinessService.Check.skip("tenants", "Tenant profiles", "nothing configured"))));

        Result result = check.execute();

        assertEquals(Result.Status.OK, result.getStatus());
        assertTrue(message(result).contains("(2 skipped and not verified)"), message(result));
    }

    @Test
    void aReadinessFailIsCriticalAndAWarnIsOnlyAWarn() throws Exception {
        ReadinessHealthCheck critical = readiness(new ReadinessService.Report("FAIL", 1, 0, 0,
                "2026-12-11T00:00:00Z", List.of(
                ReadinessService.Check.fail("groups", "Console groups", "no viewer group", "set it"))));
        assertEquals(Result.Status.CRITICAL, critical.execute().getStatus());
        assertTrue(message(critical.execute()).contains("Fix: set it"), message(critical.execute()));

        ReadinessHealthCheck warn = readiness(new ReadinessService.Report("WARN", 0, 1, 0,
                "2026-12-11T00:00:00Z", List.of(
                ReadinessService.Check.warn("prefixes", "Topic prefixes", "unmatched", null))));
        assertEquals(Result.Status.WARN, warn.execute().getStatus());
    }

    @Test
    void aReadinessCheckThatCannotRunIsAHealthCheckError() throws Exception {
        ReadinessHealthCheck check = new ReadinessHealthCheckImpl();
        ReadinessService readiness = mock(ReadinessService.class);
        when(readiness.report(any())).thenThrow(new IllegalStateException("no resolver"));
        inject(check, "readiness", readiness);
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.readSubservice()).thenReturn("read");
        inject(check, "settings", settings);
        inject(check, "resolverFactory", mock(ResourceResolverFactory.class));

        Result result = check.execute();

        assertEquals(Result.Status.HEALTH_CHECK_ERROR, result.getStatus());
        assertTrue(message(result).contains("no resolver"), message(result));
    }

    @Test
    void theReadinessCheckOpensItsResolverThroughTheReadSubservice() throws Exception {
        ReadinessHealthCheck check = new ReadinessHealthCheckImpl();
        ReadinessService readiness = mock(ReadinessService.class);
        when(readiness.report(any())).thenReturn(new ReadinessService.Report("PASS", 0, 0, 0,
                "2026-12-11T00:00:00Z", List.of()));
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.readSubservice()).thenReturn("read");
        ResourceResolverFactory factory = mock(ResourceResolverFactory.class);
        ResourceResolver resolver = mock(ResourceResolver.class);
        when(factory.getServiceResourceResolver(any())).thenReturn(resolver);
        inject(check, "readiness", readiness);
        inject(check, "settings", settings);
        inject(check, "resolverFactory", factory);

        assertEquals(Result.Status.OK, check.execute().getStatus());
        org.mockito.Mockito.verify(resolver).close();
    }

    // --- fixtures -------------------------------------------------------------------------------

    private static PlatformHealthCheck platform(List<ConsoleHealthService.Row> rows) throws Exception {
        PlatformHealthCheck check = new PlatformHealthCheckImpl();
        ConsoleHealthService health = mock(ConsoleHealthService.class);
        when(health.report()).thenReturn(new ConsoleHealthService.Report("FAIL", 0, 1, 0,
                "2026-12-11T00:00:00Z", rows));
        inject(check, "health", health);
        return check;
    }

    private static ReadinessHealthCheck readiness(ReadinessService.Report report) throws Exception {
        ReadinessHealthCheck check = new ReadinessHealthCheckImpl();
        ReadinessService readiness = mock(ReadinessService.class);
        when(readiness.report(any())).thenReturn(report);
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.readSubservice()).thenReturn("read");
        ResourceResolverFactory factory = mock(ResourceResolverFactory.class);
        when(factory.getServiceResourceResolver(any())).thenReturn(mock(ResourceResolver.class));
        inject(check, "readiness", readiness);
        inject(check, "settings", settings);
        inject(check, "resolverFactory", factory);
        return check;
    }

    private static ConsoleHealthService.Row row(String id, String status, String scope) {
        return new ConsoleHealthService.Row(id, "Queue wait SLO", status, "detail", null, scope);
    }

    private static String message(Result result) {
        return StreamSupport.stream(result.spliterator(), false)
                .map(entry -> String.valueOf(entry.getMessage()))
                .reduce("", (left, right) -> left + " | " + right);
    }

    private static void inject(Object target, String field, Object value) throws Exception {
        Field declared = target.getClass().getDeclaredField(field);
        declared.setAccessible(true);
        declared.set(target, value);
    }
}

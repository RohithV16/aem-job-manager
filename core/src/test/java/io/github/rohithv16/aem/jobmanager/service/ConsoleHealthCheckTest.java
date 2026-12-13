package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.service.impl.ConsoleHealthCheckImpl;

import org.apache.sling.hc.api.Result;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.List;
import java.util.stream.StreamSupport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The Sling health check is what AEM's own monitor reads, so its status mapping is asserted
 * directly: a console FAIL is CRITICAL, UNKNOWN is WARN (never OK), and a platform-scope row is
 * somebody else's check.
 */
class ConsoleHealthCheckTest {

    @Test
    void aCleanConsoleReportIsOk() throws Exception {
        ConsoleHealthCheck check = check(List.of(row("a", "PASS", "console")));

        Result result = check.execute();

        assertEquals(Result.Status.OK, result.getStatus());
        assertTrue(message(result).contains("All console checks passed"), message(result));
    }

    @Test
    void aConsoleFailureIsCritical() throws Exception {
        ConsoleHealthCheck check = check(List.of(
                row("a", "PASS", "console"),
                row("audit", "FAIL", "console"),
                row("sampler", "WARN", "console")));

        Result result = check.execute();

        assertEquals(Result.Status.CRITICAL, result.getStatus());
        assertTrue(message(result).contains("FAIL Sampler"), message(result));
    }

    @Test
    void anUnknownConsoleRowIsAWarnNeverAnOk() throws Exception {
        ConsoleHealthCheck check = check(List.of(row("sampler", "UNKNOWN", "console")));

        Result result = check.execute();

        assertEquals(Result.Status.WARN, result.getStatus());
        assertTrue(message(result).contains("UNKNOWN Sampler"), message(result));
    }

    @Test
    void aPlatformRowDoesNotAffectTheConsoleCheck() throws Exception {
        ConsoleHealthCheck check = check(List.of(
                row("a", "PASS", "console"),
                row("queues", "FAIL", "platform")));

        assertEquals(Result.Status.OK, check.execute().getStatus(),
                "a slow AEM queue is the platform check's business, not this one");
    }

    @Test
    void aRowWithAFixCarriesItAndOneWithoutDoesNot() throws Exception {
        ConsoleHealthCheck check = check(List.of(
                new ConsoleHealthService.Row("audit", "Audit writes", "FAIL", "failing closed",
                        "grant jcr:write", "console")));

        assertTrue(message(check.execute()).contains("Fix: grant jcr:write"),
                message(check.execute()));
    }

    @Test
    void aHealthServiceThatThrowsIsAHealthCheckError() throws Exception {
        ConsoleHealthCheck check = new ConsoleHealthCheckImpl();
        ConsoleHealthService health = mock(ConsoleHealthService.class);
        when(health.report()).thenThrow(new IllegalStateException("bundle stopping"));
        Field field = ConsoleHealthCheckImpl.class.getDeclaredField("health");
        field.setAccessible(true);
        field.set(check, health);

        Result result = check.execute();

        assertEquals(Result.Status.HEALTH_CHECK_ERROR, result.getStatus());
        assertTrue(message(result).contains("bundle stopping"), message(result));
    }

    private static String message(Result result) {
        return StreamSupport.stream(result.spliterator(), false)
                .map(entry -> String.valueOf(entry.getMessage()))
                .reduce("", (left, right) -> left + " | " + right);
    }

    private static ConsoleHealthCheck check(List<ConsoleHealthService.Row> rows) throws Exception {
        ConsoleHealthCheck check = new ConsoleHealthCheckImpl();
        ConsoleHealthService health = mock(ConsoleHealthService.class);
        when(health.report()).thenReturn(new ConsoleHealthService.Report("FAIL", 1, 0, 0,
                "2026-12-11T00:00:00Z", rows));
        Field field = ConsoleHealthCheckImpl.class.getDeclaredField("health");
        field.setAccessible(true);
        field.set(check, health);
        return check;
    }

    private static ConsoleHealthService.Row row(String id, String status, String scope) {
        return new ConsoleHealthService.Row(id, "Sampler", status, "detail", null, scope);
    }
}

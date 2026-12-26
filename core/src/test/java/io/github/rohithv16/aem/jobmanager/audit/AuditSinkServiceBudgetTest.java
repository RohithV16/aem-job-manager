package io.github.rohithv16.aem.jobmanager.audit;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

    /** one overall timeout budget, queue depth in health, redacted sink errors. */
class AuditSinkServiceBudgetTest {

    @Test
    void aBlockingSinkConsumesOneSharedBudgetNotPerSinkTimeouts() {
        AuditSinkService service = service(List.of(new BlockingSink("first"), new BlockingSink("second")),
                250);
        long started = System.currentTimeMillis();

        assertFalse(service.deliver(record()));
        long elapsed = System.currentTimeMillis() - started;

        assertTrue(elapsed < 900L, "two blocking sinks must share one caller budget: " + elapsed + " ms");
        assertTrue(String.valueOf(row(service, "second").get("dispatcherLastError"))
                .contains("overall delivery budget"), "a skipped sink is reported as failed");
        assertEquals(Set.of("first", "second"), service.failedSinkIds());
        assertTrue(service.lastFailureSummary().contains("TimeoutException"));
    }

    @Test
    void healthExposesDispatcherQueueDepth() {
        AuditSinkService service = service(List.of(), Set.of("jcr"), 250);
        assertEquals(0, row(service, "jcr").get("queueDepth"));
    }

    @Test
    void sinkExceptionMessagesAreRedactedBeforeTheyReachHealth() {
        AuditSinkService service = service(List.of(new SecretThrowingSink()),
                Set.of("jcr", "syslog"), 250);

        assertFalse(service.deliver(record()));
        String reported = String.valueOf(row(service, "syslog").get("dispatcherLastError"));
        assertFalse(reported.contains("super-secret"), reported);
        assertTrue(reported.contains("[redacted]"), reported);
    }

    private static Map<String, Object> row(AuditSinkService service, String id) {
        for (Map<String, Object> row : service.health()) {
            if (id.equals(row.get("id"))) {
                return row;
            }
        }
        throw new AssertionError("no health row for " + id);
    }

    private static SinkRecord record() {
        return SinkRecord.of(AuditEvent.of("STOP", "admin", "admin", "job-1", "com/acme/x",
                "OK", "Stopped."), "author");
    }

    private static AuditSinkService service(List<AuditSink> sinks, Set<String> configured, int timeout) {
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.auditSinks()).thenReturn(configured);
        when(settings.auditSinkTimeoutMs()).thenReturn(timeout);
        AuditSinkService service = new AuditSinkService();
        field(service, "sinks", sinks);
        field(service, "settings", settings);
        return service;
    }

    private static AuditSinkService service(List<AuditSink> sinks, int timeout) {
        return service(sinks, Set.of("jcr"), timeout);
    }

    private static void field(Object target, String name, Object value) {
        try {
            Field handle = AuditSinkService.class.getDeclaredField(name);
            handle.setAccessible(true);
            handle.set(target, value);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static final class BlockingSink implements AuditSink {
        private final String id;

        private BlockingSink(String id) {
            this.id = id;
        }

        @Override public String id() { return id; }
        @Override public boolean enabled() { return true; }
        @Override public Map<String, Object> health() { return Map.of(); }

        @Override
        public boolean accept(SinkRecord record) {
            try {
                Thread.sleep(10_000L);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
            return true;
        }
    }

    private static final class SecretThrowingSink implements AuditSink {
        @Override public String id() { return "syslog"; }
        @Override public boolean enabled() { return true; }
        @Override public Map<String, Object> health() { return Map.of(); }

        @Override
        public boolean accept(SinkRecord record) {
            throw new IllegalStateException("password=super-secret");
        }
    }
}

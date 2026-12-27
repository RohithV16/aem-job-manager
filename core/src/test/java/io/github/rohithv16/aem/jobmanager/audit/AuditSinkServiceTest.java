package io.github.rohithv16.aem.jobmanager.audit;


import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * A sink that throws must not fail the caller, must not stop the next sink, and must be
 * visible in console health.
 */
class AuditSinkServiceTest {

    @Test
    void everyEnabledSinkMustAcknowledgeAndTheNextSinkStillRuns() {
        AuditSinkService service = service(List.of(new ThrowingSink(), new GoodSink()), Set.of("jcr", "logger"));

        boolean acknowledged = service.deliver(record());

 assertFalse(acknowledged, ": a failing sink is not masked by a healthy one");
        assertNotNull(row(service, "syslog").get("dispatcherLastError"),
                "the throwing sink's failure is still reported");
        assertNull(row(service, "logger").get("dispatcherLastError"),
                "dispatcher errors are attributed to the failing sink only");
        assertTrue(service.anyFailure());
    }

    @Test
    void onlyThrowingSinksMeansNoAcknowledgementButStillNoException() {
        AuditSinkService service = service(List.of(new ThrowingSink()), Set.of("logger"));

        assertFalse(service.deliver(record()));
        assertFalse(service.jcrEnabled());
    }

    @Test
    void aDisabledSinkIsNotCalled() {
        CountingSink disabled = new CountingSink(false);
        AuditSinkService service = service(List.of(disabled), Set.of("jcr"));

        assertFalse(service.deliver(record()));
        assertEquals(0, disabled.calls);
    }

    @Test
    void anyEnabledSideSinkReflectsRegisteredSinkState() {
        assertFalse(service(List.of(), Set.of("jcr")).anyEnabledSideSink(),
                "the durable JCR store is not a side sink");
        assertTrue(service(List.of(new GoodSink()), Set.of("jcr")).anyEnabledSideSink());
        assertFalse(service(List.of(new CountingSink(false)), Set.of("jcr")).anyEnabledSideSink());

        AuditSink broken = mock(AuditSink.class);
        when(broken.id()).thenReturn("broken");
        when(broken.enabled()).thenThrow(new IllegalStateException("bad sink"));
        assertFalse(service(List.of(broken), Set.of("jcr")).anyEnabledSideSink(),
                "a sink whose enabled() throws is not enabled");

        AuditSink brokenId = mock(AuditSink.class);
        when(brokenId.id()).thenThrow(new IllegalStateException("bad id"));
        assertFalse(service(List.of(brokenId), Set.of("jcr")).anyEnabledSideSink(),
                "a sink whose id() throws is not enabled");
    }

    @Test
    void theJcrSinkIsTheDurableDefault() {
        AuditSinkService service = service(List.of(), Set.of("jcr"));
        assertTrue(service.jcrEnabled());
    }

    @Test
    void theDurableStoreIsAlwaysReportedEvenWhenNoSinkHasThatId() {
        AuditSinkService service = service(List.of(), Set.of("jcr"));

        Map<String, Object> jcr = row(service, "jcr");
        assertEquals(Boolean.TRUE, jcr.get("enabled"));
        assertEquals(Boolean.TRUE, jcr.get("durable"));
    }

    @Test
    void aConfiguredSinkIdNoSinkAnswersToIsReportedAsUnknown() {
        AuditSinkService service = service(List.of(new GoodSink()), Set.of("jcr", "JCR", "loger"));

        assertEquals(Set.of("JCR", "loger"), service.unregisteredSinkIds());
    }

    @Test
    void aSinkThatBlocksIsCutOffAtTheConfiguredTimeout() {
        AuditSinkService service = service(List.of(new SlowSink()), Set.of("jcr", "slow"));
        long started = System.currentTimeMillis();

        boolean acknowledged = service.deliver(record());

        long elapsed = System.currentTimeMillis() - started;
        assertFalse(acknowledged);
        assertTrue(elapsed < 2_000L, "the dispatcher must not wait for a blocking sink: " + elapsed + " ms");
        assertTrue(service.anyFailure());
        assertTrue(String.valueOf(row(service, "slow").get("dispatcherLastError")).contains("Timeout"));
    }

    private static Map<String, Object> row(AuditSinkService service, String id) {
        for (Map<String, Object> row : service.health()) {
            if (id.equals(row.get("id"))) {
                return row;
            }
        }
        throw new AssertionError("no health row for " + id);
    }

    private AuditSinkService service(List<AuditSink> sinks, Set<String> configured) {
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.auditSinks()).thenReturn(configured);
        when(settings.auditSinkTimeoutMs()).thenReturn(250);
        AuditSinkService service = new AuditSinkService();
        inject(service, "sinks", sinks);
        inject(service, "settings", settings);
        return service;
    }

    private static SinkRecord record() {
        return SinkRecord.of(AuditEvent.of("STOP", "admin", "admin", "job-1", "com/acme/import",
                "OK", "Stopped."), "author");
    }

    private static void inject(Object target, String field, Object value) {
        try {
            Field handle = AuditSinkService.class.getDeclaredField(field);
            handle.setAccessible(true);
            handle.set(target, value);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("Cannot inject " + field, exception);
        }
    }

    private static final class ThrowingSink implements AuditSink {
        @Override
        public String id() {
            return "syslog";
        }

        @Override
        public boolean enabled() {
            return true;
        }

        @Override
        public boolean accept(SinkRecord record) {
            throw new IllegalStateException("the endpoint is down");
        }

        @Override
        public Map<String, Object> health() {
            return new LinkedHashMap<>();
        }
    }

    private static final class GoodSink implements AuditSink {
        @Override
        public String id() {
            return "logger";
        }

        @Override
        public boolean enabled() {
            return true;
        }

        @Override
        public boolean accept(SinkRecord record) {
            return true;
        }

        @Override
        public Map<String, Object> health() {
            return new LinkedHashMap<>();
        }
    }

    private static final class CountingSink implements AuditSink {
        private final boolean enabled;
        private int calls;

        private CountingSink(boolean enabled) {
            this.enabled = enabled;
        }

        @Override
        public String id() {
            return "logger";
        }

        @Override
        public boolean enabled() {
            return enabled;
        }

        @Override
        public boolean accept(SinkRecord record) {
            calls++;
            return true;
        }

        @Override
        public Map<String, Object> health() {
            return Map.of();
        }
    }

    private static final class SlowSink implements AuditSink {
        @Override
        public String id() {
            return "slow";
        }

        @Override
        public boolean enabled() {
            return true;
        }

        @Override
        public boolean accept(SinkRecord record) {
            try {
                Thread.sleep(5_000L);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
            return true;
        }

        @Override
        public Map<String, Object> health() {
            return Map.of();
        }
    }
}

package io.github.rohithv16.aem.jobmanager.audit;

import io.github.rohithv16.aem.jobmanager.service.impl.ConsoleMetricsImpl;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.service.ConsoleMetrics;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.ArrayList;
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
 * The dispatcher's contract is "a sink may fail in any way and the caller still completes", so the
 * failure modes are enumerated: a null record, a sink that throws while answering {@code enabled()},
 * a sink that refuses the record, a sink whose health call throws, a dispatcher that has been shut
 * down, an interrupted caller, and an error table that must stay bounded.
 */
class AuditSinkServiceBranchesTest {

    @Test
    void aNullRecordIsNeverDeliveredToAnySink() {
        CountingSink sink = new CountingSink("logger", true);
        AuditSinkService service = service(List.of(sink), Set.of("jcr"), 250);

        assertFalse(service.deliver(null));
        assertEquals(0, sink.calls);
    }

    @Test
    void theJcrPseudoSinkAndNullEntriesAreSkipped() {
        CountingSink logger = new CountingSink("logger", true);
        List<AuditSink> sinks = new ArrayList<>();
        sinks.add(null);
        sinks.add(new CountingSink(AuditSinkService.JCR_SINK_ID, true));
        sinks.add(logger);
        AuditSinkService service = service(sinks, Set.of("jcr", "logger", "webhook"), 250);

        assertTrue(service.deliver(record()));
        assertEquals(1, logger.calls, "the durable store is not fanned out to itself");
        assertEquals(3, service.health().size(),
                "durable row, the registered pseudo-JCR sink and the real sink; the null is dropped");
    }

    @Test
    void aSinkWhoseEnabledCallThrowsIsSkippedAndItsFailureIsReported() {
        AuditSinkService service = service(List.of(new EnabledThrowsSink()), Set.of("jcr", "webhook"),
                250);

        assertFalse(service.deliver(record()));
        Map<String, Object> row = row(service, "webhook");
        assertNotNull(row.get("dispatcherLastError"));
        assertEquals(Boolean.FALSE, row.get("enabled"));
    }

    @Test
    void aSinkThatRefusesTheRecordIsAFailureEvenWithoutAnException() {
        AuditSinkService service = service(List.of(new CountingSink("logger", false)),
                Set.of("jcr", "logger"), 250);

        assertFalse(service.deliver(record()));
        assertTrue(String.valueOf(row(service, "logger").get("dispatcherLastError"))
                .contains("not accepted"));
        assertTrue(service.unregisteredSinkIds().isEmpty());
    }

    @Test
    void aDeliveryAfterDeactivationIsRejectedInsteadOfThrowing() {
        CountingSink sink = new CountingSink("logger", true);
        AuditSinkService service = service(List.of(sink), Set.of("jcr", "logger"), 250);
        service.deactivate();

        assertFalse(service.deliver(record()));
        assertEquals(0, sink.calls);
        assertTrue(String.valueOf(row(service, "logger").get("dispatcherLastError"))
                .contains("RejectedExecution"));
    }

    @Test
    void anInterruptedCallerIsNotLeftWaitingForABlockingSink() {
        SlowSink slow = new SlowSink();
        AuditSinkService service = service(List.of(slow), Set.of("jcr", "slow"), 5_000);
        Thread.currentThread().interrupt();
        try {
            long started = System.currentTimeMillis();
            assertFalse(service.deliver(record()));
            assertTrue(System.currentTimeMillis() - started < 2_000L, "the wait is cut short");
            assertTrue(Thread.currentThread().isInterrupted(), "the interrupt is restored");
        } finally {
            Thread.interrupted();
        }
        assertNotNull(row(service, "slow").get("dispatcherLastError"));
    }

    @Test
    void anUnreadableConfigurationFallsBackToTheDurableDefaults() {
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.auditSinks()).thenThrow(new IllegalStateException("config gone"));
        when(settings.auditSinkTimeoutMs()).thenThrow(new IllegalStateException("config gone"));
        AuditSinkService service = new AuditSinkService();
        inject(service, "sinks", List.of(new CountingSink("logger", true)));
        inject(service, "settings", settings);
        inject(service, "metrics", new ConsoleMetricsImpl());

        assertTrue(service.deliver(record()), "a config read failure must not stop delivery");
        assertTrue(service.jcrEnabled(), "the durable store is the default when config is unreadable");
        assertEquals(Set.of(), service.configuredSinkIds());
        assertEquals(Set.of(), service.unregisteredSinkIds());
    }

    @Test
    void aNonPositiveTimeoutStillDelivers() {
        AuditSinkService service = service(List.of(new CountingSink("logger", true)),
                Set.of("jcr", "logger"), 0);

        assertTrue(service.deliver(record()));
    }

    @Test
    void configuredSinkIdsAreSortedAndUnknownConfiguredIdsAreReported() {
        AuditSinkService service = service(List.of(new CountingSink("logger", true)),
                Set.of("webhook", "jcr", "logger", "unheard-of"), 250);

        assertEquals(List.of("jcr", "logger", "unheard-of", "webhook"),
                List.copyOf(service.configuredSinkIds()));
        assertEquals(Set.of("webhook", "unheard-of"), service.unregisteredSinkIds());
    }

    @Test
    void aHealthCallThatThrowsIsReportedAsADisabledRowNotALostSink() {
        AuditSinkService service = service(List.of(new HealthThrowsSink()), Set.of("jcr", "webhook"),
                250);

        Map<String, Object> row = row(service, "webhook");
        assertEquals(Boolean.FALSE, row.get("enabled"));
        assertEquals("IllegalStateException", row.get("lastError"));
    }

    @Test
    void theDurableRowSaysWhenTheStoreIsNotConfigured() {
        AuditSinkService service = service(List.of(), Set.of("logger"), 250);

        Map<String, Object> jcr = row(service, "jcr");
        assertEquals(Boolean.FALSE, jcr.get("enabled"));
        assertTrue(String.valueOf(jcr.get("detail")).contains("no durable audit store"),
                String.valueOf(jcr.get("detail")));
    }

    @Test
    void anyFailureIgnoresTheDurableStoreAHealthySinkAndNullRows() {
        AuditSinkService service = service(List.of(new CountingSink("logger", true)),
                Set.of("jcr", "logger"), 250);
        assertFalse(service.anyFailure());

        AuditSinkService nulls = service(null, Set.of("jcr"), 250);
        assertFalse(nulls.anyFailure());
        assertEquals(1, nulls.health().size(), "only the durable row, because no sink is registered");
    }

    @Test
    void aSinkThatThrowsWhileBeingAskedWhetherItIsEnabledCountsAsAFailure() {
        AuditSinkService service = service(List.of(new EnabledThrowsSink()), Set.of("jcr"), 250);

        assertTrue(service.anyFailure());
    }

    @Test
    void theErrorTableStaysBoundedAndStillReportsTheOldestSink() {
        List<AuditSink> sinks = new ArrayList<>();
        for (int index = 0; index < 20; index++) {
            sinks.add(new FailingSink("sink-" + index));
        }
        AuditSinkService service = service(sinks, Set.of("jcr"), 250);

        assertFalse(service.deliver(record()));

        List<Map<String, Object>> rows = service.health();
        long reported = rows.stream().filter(row -> row.get("dispatcherLastError") != null).count();
        assertEquals(16L, reported, "the table is capped at 16 entries, not one per failing sink");
    }

    @Test
    void aLongFailureMessageIsTruncatedSoHealthCannotBecomeALogDump() {
        String message = "x".repeat(400);
        AuditSinkService service = service(List.of(new FailingSink("webhook", message)),
                Set.of("jcr", "webhook"), 250);

        assertFalse(service.deliver(record()));
        String reported = String.valueOf(row(service, "webhook").get("dispatcherLastError"));
        assertEquals(300, reported.length());
    }

    @Test
    void aMissingMetricsStoreDoesNotStopTheFailureFromBeingRecorded() {
        AuditSinkService service = service(List.of(new FailingSink("webhook")),
                Set.of("jcr", "webhook"), 250);
        inject(service, "metrics", null);

        assertFalse(service.deliver(record()));
        assertNotNull(row(service, "webhook").get("dispatcherLastError"));
    }

    @Test
    void aConfiguredNullIdIsNotReportedAsAnUnknownSink() {
        java.util.Set<String> configured = new java.util.HashSet<>();
        configured.add(null);
        configured.add("jcr");
        AuditSinkService service = service(List.of(), configured, 250);

        assertEquals(Set.of(), service.unregisteredSinkIds(),
                "a null configured id is not a sink id anybody could register");
        assertEquals(Set.of(), service.configuredSinkIds());
    }

    @Test
    void aSinkWhoseHealthIsNullStillGetsARow() {
        AuditSinkService service = service(List.of(new NullHealthSink()), Set.of("jcr"), 250);

        Map<String, Object> row = row(service, "logger");
        assertEquals(Boolean.TRUE, row.get("enabled"));
        assertNull(row.get("lastError"));
    }

    // --- fixtures -------------------------------------------------------------------------------

    private static Map<String, Object> row(AuditSinkService service, String id) {
        for (Map<String, Object> row : service.health()) {
            if (id.equals(row.get("id"))) {
                return row;
            }
        }
        throw new AssertionError("no health row for " + id);
    }

    private AuditSinkService service(List<AuditSink> sinks, Set<String> configured, int timeout) {
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.auditSinks()).thenReturn(configured);
        when(settings.auditSinkTimeoutMs()).thenReturn(timeout);
        AuditSinkService service = new AuditSinkService();
        inject(service, "sinks", sinks);
        inject(service, "settings", settings);
        inject(service, "metrics", new ConsoleMetricsImpl());
        return service;
    }

    private static SinkRecord record() {
        return SinkRecord.of(AuditEvent.of("STOP", "admin", "admin", "job-1", "com/acme/import",
                "OK", "Stopped."), "author", "eu-west");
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

    private static final class CountingSink implements AuditSink {
        private final String id;
        private final boolean answer;
        private int calls;

        private CountingSink(String id, boolean answer) {
            this.id = id;
            this.answer = answer;
        }

        @Override
        public String id() {
            return id;
        }

        @Override
        public boolean enabled() {
            return true;
        }

        @Override
        public boolean accept(SinkRecord record) {
            calls++;
            return answer;
        }

        @Override
        public Map<String, Object> health() {
            return new LinkedHashMap<>();
        }
    }

    private static final class EnabledThrowsSink implements AuditSink {
        @Override
        public String id() {
            return "webhook";
        }

        @Override
        public boolean enabled() {
            throw new IllegalStateException("configuration is unreadable");
        }

        @Override
        public boolean accept(SinkRecord record) {
            throw new AssertionError("a sink that cannot say it is enabled must not be called");
        }

        @Override
        public Map<String, Object> health() {
            return Map.of();
        }
    }

    private static final class HealthThrowsSink implements AuditSink {
        @Override
        public String id() {
            return "webhook";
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
            throw new IllegalStateException("health is broken");
        }
    }

    private static final class FailingSink implements AuditSink {
        private final String id;
        private final String message;

        private FailingSink(String id) {
            this(id, null);
        }

        private FailingSink(String id, String message) {
            this.id = id;
            this.message = message;
        }

        @Override
        public String id() {
            return id;
        }

        @Override
        public boolean enabled() {
            return true;
        }

        @Override
        public boolean accept(SinkRecord record) {
            throw new IllegalStateException(message == null ? "down" : message);
        }

        @Override
        public Map<String, Object> health() {
            return Map.of();
        }
    }

    private static final class NullHealthSink implements AuditSink {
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
            return null;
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
                Thread.sleep(30_000L);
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

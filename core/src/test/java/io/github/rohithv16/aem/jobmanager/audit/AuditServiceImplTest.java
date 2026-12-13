package io.github.rohithv16.aem.jobmanager.audit;

import io.github.rohithv16.aem.jobmanager.service.impl.ConsoleMetricsImpl;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.service.ConsoleMetrics;
import org.apache.sling.api.resource.Resource;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.junit.jupiter.api.Test;

import org.apache.sling.api.resource.PersistenceException;
import java.lang.reflect.Field;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * P6-01: the durable JCR commit is the only thing that may satisfy the fail-closed gate. A sink
 * acknowledgement must not turn a refused write into an accepted one, and a failing sink must not
 * refuse a write that was durably recorded.
 */
class AuditServiceImplTest {

    @Test
    void aFailedJcrCommitRefusesTheActionEvenWhenALoggerSinkSucceeds() throws Exception {
        CountingSink logger = new CountingSink("logger");
        ConsoleMetrics metrics = new ConsoleMetricsImpl();
        AuditServiceImpl service = service(true, List.of(logger), metrics);

        boolean recorded = service.record(event());

        assertFalse(recorded, "JCR is the record of truth: a logger ack cannot satisfy the gate");
        assertEquals(0, logger.calls.get(), "sinks are a fan-out after a successful commit, not a substitute");
        assertEquals(1L, metrics.count(ConsoleMetrics.Named.AUDIT_WRITE_FAILED));
    }

    @Test
    void aSuccessfulJcrCommitProceedsEvenWhenTheSinkThrows() throws Exception {
        ConsoleMetrics metrics = new ConsoleMetricsImpl();
        AuditServiceImpl service = service(false, List.of(new ThrowingSink()), metrics);

        boolean recorded = service.record(event());

        assertTrue(recorded, "the durable row exists, so the action proceeds");
        assertEquals(1L, metrics.count(ConsoleMetrics.Named.AUDIT_WRITE_OK));
        long failed = metrics.snapshot().stream()
                .filter(row -> "webhook".equals(row.get("sink")) && "failed".equals(row.get("result")))
                .mapToLong(row -> (Long) row.get("count"))
                .sum();
        assertEquals(1L, failed, "the sink error is counted, not swallowed");
    }

    // --- fixtures -------------------------------------------------------------------------------

    private AuditServiceImpl service(boolean commitFails, List<AuditSink> sinks,
                                     ConsoleMetrics metrics) throws Exception {
        ResourceResolver resolver = mock(ResourceResolver.class);
        Resource parent = mock(Resource.class);
        when(parent.getPath()).thenReturn("/var/aem-job-manager/audit/2026/12/11");
        when(resolver.getResource(anyString())).thenReturn(parent);
        when(resolver.create(any(), anyString(), anyMap())).thenReturn(mock(Resource.class));
        if (commitFails) {
            org.mockito.Mockito.doThrow(new PersistenceException("commit refused"))
                    .when(resolver).commit();
        }
        ResourceResolverFactory factory = mock(ResourceResolverFactory.class);
        when(factory.getServiceResourceResolver(any())).thenReturn(resolver);

        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.regionId()).thenReturn("eu-west");
        when(settings.auditSubservice()).thenReturn("aem-job-manager-audit");
        when(settings.retentionSubservice()).thenReturn("aem-job-manager-retention");
        when(settings.auditSinks()).thenReturn(Set.of("jcr", "logger", "webhook"));
        when(settings.auditSinkTimeoutMs()).thenReturn(250);

        AuditSinkService dispatcher = new AuditSinkService();
        inject(dispatcher, "sinks", sinks);
        inject(dispatcher, "settings", settings);
        inject(dispatcher, "metrics", metrics);

        AuditServiceImpl service = new AuditServiceImpl();
        inject(service, "resolverFactory", factory);
        inject(service, "settings", settings);
        inject(service, "metrics", metrics);
        inject(service, "sinks", dispatcher);
        return service;
    }

    private static AuditEvent event() {
        return AuditEvent.of("STOP", "admin", "admin", "job-1", "com/acme/import",
                "INTENT", "Action accepted for execution.");
    }

    private static void inject(Object target, String field, Object value) throws Exception {
        Field handle = target.getClass().getDeclaredField(field);
        handle.setAccessible(true);
        handle.set(target, value);
    }

    private static final class CountingSink implements AuditSink {
        private final String id;
        private final AtomicInteger calls = new AtomicInteger();

        private CountingSink(String id) {
            this.id = id;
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
            calls.incrementAndGet();
            return true;
        }

        @Override
        public Map<String, Object> health() {
            return new LinkedHashMap<>();
        }
    }

    private static final class ThrowingSink implements AuditSink {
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
            throw new IllegalStateException("the endpoint is down");
        }

        @Override
        public Map<String, Object> health() {
            return Map.of();
        }
    }
}

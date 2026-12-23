package io.github.rohithv16.aem.jobmanager.audit;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.osgi.framework.ServiceReference;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;
import org.osgi.service.component.annotations.ReferencePolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * F6.6: fans one audit record out to every enabled non-JCR sink, and never lets a sink break the
 * caller.
 *
 * <p>The JCR store stays in {@link io.github.rohithv16.aem.jobmanager.audit.impl.AuditServiceImpl}
 * because it is the durable default and its
 * commit is the only acknowledgement that gates a write (P6-01). This dispatcher handles the side
 * sinks (NDJSON logger). The rule is the same for all of them: a sink may return false, may throw,
 * and may block - and the console action still completes.</p>
 *
 * <p>P6-11: {@code accept()} runs on a bounded pool with a timeout, so the SPI's "may block for at
 * most its own timeout" promise is enforced instead of trusted. A sink that times out is counted
 * as failed and its thread is interrupted; the caller is never held past the budget.</p>
 */
@Component(service = AuditSinkService.class, immediate = true)
public class AuditSinkService {

    /** The durable store is not an {@link AuditSink}, but it is reported as one. */
    public static final String JCR_SINK_ID = "jcr";

    private static final Logger LOG = LoggerFactory.getLogger(AuditSinkService.class);
    private static final int MAX_ERRORS = 16;
    private static final int MAX_CONCURRENT_DELIVERIES = 4;
    private static final int DELIVERY_QUEUE_SIZE = 64;
    private static final int DEFAULT_TIMEOUT_MS = 2_000;
    private static final String ENABLED = "enabled";

    private final Map<ServiceReference<AuditSink>, AuditSink> registrations = new LinkedHashMap<>();
    private List<AuditSink> sinks = List.of();

    @Reference
    private JobManagerSettings settings;

    private final Map<String, String> lastErrors = new LinkedHashMap<>();

    private final ThreadPoolExecutor dispatcher = new ThreadPoolExecutor(
            MAX_CONCURRENT_DELIVERIES, MAX_CONCURRENT_DELIVERIES, 60L, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(DELIVERY_QUEUE_SIZE), daemonThreads(),
            new ThreadPoolExecutor.AbortPolicy());

    /**
     * @return true when at least one non-JCR sink acknowledged the record. When JCR is configured
     *         this is advisory only: {@link io.github.rohithv16.aem.jobmanager.audit.impl.AuditServiceImpl}
     *         already decided the write on the durable commit (P6-01).
     */
    public boolean deliver(SinkRecord sinkRecord) {
        if (sinkRecord == null) {
            return false;
        }
        boolean acknowledged = false;
        for (AuditSink sink : sinks()) {
            if (sink != null && !JCR_SINK_ID.equals(sink.id())) {
                boolean enabled;
                try {
                    enabled = sink.enabled();
                } catch (RuntimeException exception) {
                    enabled = false;
                    error(sink.id(), exception);
                }
                if (enabled && accept(sink, sinkRecord)) {
                    acknowledged = true;
                    clearError(sink.id());
                }
            }
        }
        return acknowledged;
    }

    /** P6-11: one bounded attempt, so a synchronous third-party sink cannot stall the action. */
    private boolean accept(AuditSink sink, SinkRecord sinkRecord) {
        int timeout = timeoutMs();
        Future<Boolean> future;
        try {
            future = dispatcher.submit(() -> sink.accept(sinkRecord));
        } catch (RejectedExecutionException exception) {
            error(sink.id(), exception);
            return false;
        }
        try {
            boolean accepted = Boolean.TRUE.equals(future.get(timeout, TimeUnit.MILLISECONDS));
            if (!accepted) {
                error(sink.id(), null);
            }
            return accepted;
        } catch (TimeoutException exception) {
            future.cancel(true);
            error(sink.id(), new TimeoutException("no answer within " + timeout + " ms"));
            return false;
        } catch (ExecutionException exception) {
            error(sink.id(), exception.getCause());
            return false;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            error(sink.id(), exception);
            return false;
        }
    }

    /** The JCR sink is on unless the configuration explicitly removed it. */
    public boolean jcrEnabled() {
        try {
            return settings.auditSinks().contains(JCR_SINK_ID);
        } catch (RuntimeException exception) {
            return true;
        }
    }

    /** Configured sink ids, in a stable order, whether or not a sink answers to them. */
    public Set<String> configuredSinkIds() {
        try {
            return new LinkedHashSet<>(new java.util.TreeSet<>(settings.auditSinks()));
        } catch (RuntimeException exception) {
            return Set.of();
        }
    }

    /** Configured ids that no registered sink (and no JCR store) answers to. */
    public Set<String> unregisteredSinkIds() {
        Set<String> configured;
        try {
            configured = settings.auditSinks();
        } catch (RuntimeException exception) {
            return Set.of();
        }
        Set<String> registered = new LinkedHashSet<>();
        registered.add(JCR_SINK_ID);
        for (AuditSink sink : sinks()) {
            if (sink != null) {
                registered.add(sink.id());
            }
        }
        Set<String> unknown = new LinkedHashSet<>();
        for (String id : configured) {
            if (id != null && !registered.contains(id)) {
                unknown.add(id);
            }
        }
        return unknown;
    }

    /** True when a registered non-JCR sink is currently enabled. */
    public boolean anyEnabledSideSink() {
        for (AuditSink sink : sinks()) {
            if (sink == null || JCR_SINK_ID.equals(sink.id())) {
                continue;
            }
            try {
                if (sink.enabled()) {
                    return true;
                }
            } catch (RuntimeException exception) {
                // A broken sink is not an enabled one.
            }
        }
        return false;
    }

    /**
     * P6-05: the durable JCR row is emitted from {@link #jcrEnabled()} rather than from a
     * registered sink, because no {@link AuditSink} has the id {@code jcr}. Without it the health
     * check reported PASS while every write was refused.
     */
    public List<Map<String, Object>> health() {
        List<Map<String, Object>> rows = new ArrayList<>();
        Map<String, Object> durable = new LinkedHashMap<>();
        durable.put("id", JCR_SINK_ID);
        durable.put(ENABLED, jcrEnabled());
        durable.put("durable", true);
        durable.put("detail", jcrEnabled()
                ? "Durable JCR store under /var/aem-job-manager/audit."
                : "Not in auditSinks: there is no durable audit store; sink-only writes are "
                        + "accepted only while a configured side sink acknowledges each record.");
        rows.add(durable);
        for (AuditSink sink : sinks()) {
            if (sink == null) {
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", sink.id());
            try {
                row.put(ENABLED, sink.enabled());
                Map<String, Object> reported = sink.health();
                if (reported != null) {
                    row.putAll(reported);
                }
            } catch (RuntimeException exception) {
                row.put(ENABLED, false);
                row.put("lastError", exception.getClass().getSimpleName());
            }
            String lastError = errorFor(sink.id());
            if (lastError != null) {
                row.put("dispatcherLastError", lastError);
            }
            rows.add(row);
        }
        return rows;
    }

    public boolean anyFailure() {
        for (AuditSink sink : sinks()) {
            if (sink == null || JCR_SINK_ID.equals(sink.id())) {
                continue;
            }
            try {
                if (sink.enabled() && errorFor(sink.id()) != null) {
                    return true;
                }
            } catch (RuntimeException exception) {
                return true;
            }
        }
        return false;
    }

    @Deactivate
    protected void deactivate() {
        dispatcher.shutdownNow();
    }

    private int timeoutMs() {
        int configured;
        try {
            configured = settings.auditSinkTimeoutMs();
        } catch (RuntimeException exception) {
            configured = DEFAULT_TIMEOUT_MS;
        }
        return configured <= 0 ? DEFAULT_TIMEOUT_MS : configured;
    }

    @Reference(name = "sinks", service = AuditSink.class, cardinality = ReferenceCardinality.MULTIPLE,
            policy = ReferencePolicy.DYNAMIC, updated = "bindSink", unbind = "unbindSink")
    synchronized void bindSink(AuditSink sink, ServiceReference<AuditSink> reference) {
        registrations.put(reference, sink);
        refreshSinks();
    }

    synchronized void unbindSink(ServiceReference<AuditSink> reference) {
        registrations.remove(reference);
        refreshSinks();
    }

    private void refreshSinks() {
        // Preserve the DS collection order (natural ServiceReference ordering: lower ranking first).
        // Re-sort on service property updates too.
        sinks = registrations.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(Map.Entry::getValue)
                .toList();
    }

    private synchronized List<AuditSink> sinks() {
        return sinks == null ? List.of() : sinks;
    }

    private void error(String sinkId, Throwable exception) {
        String message;
        if (exception == null) {
            message = "The sink reported the record was not accepted.";
        } else {
            String exceptionMessage = exception.getMessage();
            if (exceptionMessage == null) {
                exceptionMessage = "";
            } else {
                exceptionMessage = ": " + exceptionMessage;
            }
            message = exception.getClass().getSimpleName() + exceptionMessage;
        }
        if (message.length() > 300) {
            message = message.substring(0, 300);
        }
        synchronized (lastErrors) {
            if (lastErrors.size() >= MAX_ERRORS && !lastErrors.containsKey(sinkId)) {
                return;
            }
            lastErrors.put(sinkId, message);
        }
        if (exception != null) {
            LOG.debug("Audit sink {} rejected a record", sinkId, exception);
        }
    }

    private void clearError(String sinkId) {
        synchronized (lastErrors) {
            lastErrors.remove(sinkId);
        }
    }

    private String errorFor(String sinkId) {
        synchronized (lastErrors) {
            return lastErrors.get(sinkId);
        }
    }

    private static java.util.concurrent.ThreadFactory daemonThreads() {
        AtomicInteger sequence = new AtomicInteger();
        return runnable -> {
            Thread thread = new Thread(runnable,
                    "ajm-audit-sink-" + sequence.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }
}

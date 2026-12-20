package io.github.rohithv16.aem.jobmanager.audit;

import java.util.Map;

/**
 * F6.6: the audit sink SPI.
 *
 * <p>Implementations are OSGi services; the dispatcher picks up every {@code AuditSink} and calls
 * {@link #accept(SinkRecord)}. A sink must not throw to signal "not delivered" (return false), but
 * the dispatcher catches {@link Throwable} anyway: a customer sink that explodes must never fail a
 * console action.</p>
 */
public interface AuditSink {

    /**
     * Stable id, {@code logger} for the shipped sink. {@code jcr} is reserved for the durable
     * store, which is not an {@link AuditSink}.
     */
    String id();

    /** False when configuration excludes this sink; disabled sinks are not called. */
    boolean enabled();

    /**
     * @return true when the sink acknowledged the record (durably written, logged, or accepted
     *         into its bounded queue)
     */
    boolean accept(SinkRecord sinkRecord);

    /** Non-secret state for the admin diagnostics view and the health report. */
    Map<String, Object> health();
}

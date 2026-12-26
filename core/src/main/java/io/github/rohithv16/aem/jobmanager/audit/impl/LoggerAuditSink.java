package io.github.rohithv16.aem.jobmanager.audit.impl;

import io.github.rohithv16.aem.jobmanager.audit.AuditSink;
import io.github.rohithv16.aem.jobmanager.audit.SinkRecord;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The NDJSON logger sink. One JSON line per audit record, on its own logger so a customer can
 * route it to a log forwarder without touching the console's diagnostics.
 *
 * <p>A logger call cannot fail the caller in any way an exception would surface, which makes this
 * the sink the acceptance test uses for "only the logger is enabled".</p>
 */
@Component(service = AuditSink.class, immediate = true)
public class LoggerAuditSink implements AuditSink {

    public static final String LOGGER_NAME = "io.github.rohithv16.aem.jobmanager.audit.sink";

    private static final Logger LOG = LoggerFactory.getLogger(LOGGER_NAME);
    private static final String SINK_ID = "logger";

    @Reference
    private JobManagerSettings settings;

    private final AtomicLong sent = new AtomicLong();
    private final AtomicLong failed = new AtomicLong();

    /** Test seam for an INFO-disabled logger; production always consults the SLF4J logger. */
    private java.util.function.BooleanSupplier infoEnabled = () -> LOG.isInfoEnabled();

    public void infoEnabled(java.util.function.BooleanSupplier infoEnabled) {
        this.infoEnabled = infoEnabled == null ? () -> LOG.isInfoEnabled() : infoEnabled;
    }

    @Override
    public String id() {
        return SINK_ID;
    }

    @Override
    public boolean enabled() {
        try {
            return settings.auditSinks().contains(SINK_ID);
        } catch (RuntimeException exception) {
            return false;
        }
    }

    @Override
    public boolean accept(SinkRecord sinkRecord) {
        try {
            // INFO-disabled means no NDJSON line reaches the forwarder. Acknowledging it
                // would let a sink-only deployment report success with zero durable evidence.
            if (!infoEnabled.getAsBoolean()) {
                failed.incrementAndGet();
                return false;
            }
                LOG.info(sinkRecord.json());
            sent.incrementAndGet();
            return true;
        } catch (RuntimeException exception) {
            failed.incrementAndGet();
            return false;
        }
    }

    @Override
    public Map<String, Object> health() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("sent", sent.get());
        row.put("failed", failed.get());
        return row;
    }
}

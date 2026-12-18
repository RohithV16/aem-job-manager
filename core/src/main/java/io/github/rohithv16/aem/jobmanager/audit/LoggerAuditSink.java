package io.github.rohithv16.aem.jobmanager.audit;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.service.ConsoleMetrics;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * F6.6: the NDJSON logger sink. One JSON line per audit record, on its own logger so a customer can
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

    @Reference
    private ConsoleMetrics metrics;

    private final AtomicLong sent = new AtomicLong();
    private final AtomicLong failed = new AtomicLong();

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
            if (LOG.isInfoEnabled()) {
                LOG.info(sinkRecord.json());
            }
            sent.incrementAndGet();
            metrics.sink(SINK_ID, "sent");
            return true;
        } catch (RuntimeException exception) {
            failed.incrementAndGet();
            metrics.sink(SINK_ID, "failed");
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

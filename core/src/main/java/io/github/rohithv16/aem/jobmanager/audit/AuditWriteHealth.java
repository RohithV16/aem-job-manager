package io.github.rohithv16.aem.jobmanager.audit;

import io.github.rohithv16.aem.jobmanager.util.JobMapper;
import org.osgi.service.component.annotations.Component;

import java.util.concurrent.atomic.AtomicReference;

/**
 * Bounded in-memory health of the durable audit write path (#205), fed by
 * {@code AuditServiceImpl.writeJcr} and read by console health and diagnostics.
 *
 * <p>Not a sampler and not persisted: it is the last attempt, the consecutive failure count and a
 * redacted error. {@code null} means no durable write has been attempted since this instance
 * started, which console health reports as UNKNOWN rather than PASS.</p>
 */
@Component(service = AuditWriteHealth.class, immediate = true)
public class AuditWriteHealth {

    private static final int MAX_ERROR = 300;

    public record Snapshot(String outcome, long at, int consecutiveFailures, String lastError) {
    }

    private final AtomicReference<Snapshot> last = new AtomicReference<>();

    public void recordSuccess() {
        last.set(new Snapshot("PASS", System.currentTimeMillis(), 0, null));
    }

    public void recordFailure(String error) {
        last.updateAndGet(previous -> new Snapshot("FAIL", System.currentTimeMillis(),
                (previous == null ? 0 : previous.consecutiveFailures()) + 1, detail(error)));
    }

    /** Forgets the snapshot, used when a runtime switch leaves no durable write path. */
    public void clear() {
        last.set(null);
    }

    public Snapshot snapshot() {
        return last.get();
    }

    /** Redacted, one-line and bounded: this text reaches the health report and diagnostics. */
    static String detail(String error) {
        String text = error == null || error.isBlank() ? "Unknown error" : error;
        String redacted = JobMapper.redactText(text)
                .replaceAll("\\s+", " ")
                .trim();
        return redacted.length() > MAX_ERROR ? redacted.substring(0, MAX_ERROR) + "..." : redacted;
    }
}

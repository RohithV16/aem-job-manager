package io.github.rohithv16.aem.jobmanager.audit;

import org.osgi.service.component.annotations.Component;

import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The last retention run this instance knows about, for readiness and diagnostics (#108).
 *
 * <p>In-memory on purpose: it is an operator signal, not an audit record. The durable evidence is
 * the {@code RETENTION}/{@code PURGE} row the executor already writes to the audit trail; after a
 * restart this holder is empty and the readiness row says no run has been recorded yet.</p>
 */
@Component(service = RetentionStatus.class, immediate = true)
public class RetentionStatus {

    /** One run: {@code RUNNING} while in flight, then {@code OK} or {@code ERROR}. */
    public record Run(String outcome, String message, String startedAt, String finishedAt) {
    }

    private final AtomicReference<Run> lastRun = new AtomicReference<>();

    public synchronized void recordStarted() {
        lastRun.set(new Run("RUNNING", "The nightly retention job is running.",
                Instant.now().toString(), null));
    }

    public synchronized void recordFinished(String outcome, String message) {
        Run previous = lastRun.get();
        lastRun.set(new Run(outcome, message,
                previous == null ? null : previous.startedAt(), Instant.now().toString()));
    }

    public Run lastRun() {
        return lastRun.get();
    }
}

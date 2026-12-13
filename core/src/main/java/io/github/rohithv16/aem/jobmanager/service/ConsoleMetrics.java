package io.github.rohithv16.aem.jobmanager.service;

import java.util.List;
import java.util.Map;

/**
 * F6.1: the console's own metric store.
 *
 * <p>The design constraint is that instrumentation must be cheaper than the thing it measures.
 * Every label value is resolved through one of three fixed allowlists below, so the store is a
 * set of fixed-size arrays: a caller cannot create a new time series, no matter how many distinct
 * job ids, topics or paths it sends. There is no map keyed by request input anywhere in this
 * class, which is also why there is no {@link java.util.HashMap} in it.</p>
 *
 * <p>There is deliberately no Micrometer (or any other) registry dependency: AEMaaCS cannot take
 * a new bundle, and embedding a client library only to expose nine counters costs more than the
 * counters save. The Prometheus text endpoint renders these arrays directly; a platform agent
 * that wants OTLP scrapes the same numbers.</p>
 *
 * <p>Unknown values are folded into {@code operation="other"}, {@code outcome="unknown"} and
 * {@code tier="unknown"} instead of being dropped, so a new endpoint that forgets to register is
 * visible rather than invisible.</p>
 */
public interface ConsoleMetrics {

    /**
     * The endpoints that may appear as the {@code operation} label. Adding an endpoint means
     * adding it here; that is the allowlist the plan requires.
     */
    String[] OPERATIONS = {
            "meta", "health", "stats", "audit", "list", "detail", "action", "elevation",
            "quarantine", "scheduled", "queue", "diagnostics", "metrics", "export", "other"
    };
    String[] OUTCOMES = {
            "success", "denied", "client_error", "error", "unknown"
    };
    String[] TIERS = { "author", "publish", "unknown" };

    /**
     * Sinks and their results are a fixed cross-product too: 4 x 4 cells, forever. P6-07: both
     * lists end with a reserved bucket, so an unmapped customer sink id (for example
     * {@code splunk}) or an unmapped result is reported as {@code other}/{@code unknown} instead of
     * being miscounted as the shipped {@code webhook}/{@code dropped} pair.
     */
    String[] SINKS = { "jcr", "logger", "webhook", "other" };
    String[] SINK_RESULTS = { "sent", "failed", "dropped", "unknown" };

    /** Counters that are not per-request. Fixed enumeration, fixed array. */
    enum Named {
        AUDIT_WRITE_OK,
        AUDIT_WRITE_FAILED,
        METRICS_WRITE_OK,
        METRICS_WRITE_FAILED,
        DIAGNOSTICS_PROBE_OK,
        DIAGNOSTICS_PROBE_FAILED,
        QUEUE_SAMPLE_JOBS,
        SINK_QUEUE_REJECTED
    }

    /**
     * Records one API request. The duration is clamped to a sane positive range so a broken clock
     * cannot poison the sum.
     */
    void api(String operation, String tier, String outcome, long durationMs);

    void sink(String sink, String result);

    void increment(Named counter);

    void add(Named counter, long delta);

    long count(Named counter);

    /** Called by the sampler task on every tick, successful or not. */
    void samplerTick(boolean success, long at);

    /**
     * F6.3: audit write outcomes with their timestamps, so "the last write failed" can be
     * distinguished from "a write failed an hour ago and everything works now".
     */
    void auditResult(boolean success, long at);

    long auditLastOk();

    long auditLastFailure();

    void snapshotWritten(boolean success, long at);

    /**
     * P6-12: the interval bucket already existed because another instance won the cluster-wide
     * race. The snapshot series is fresh for this instance too, but this instance did not write it.
     */
    void snapshotObserved(long at);

    long samplerLastTick();

    long samplerLastSuccess();

    long snapshotLastWrite();

    long snapshotLastObserved();

    long snapshotLastFailure();

    /**
     * Non-zero series only, already flattened for JSON. The list is at most
     * {@link #apiCardinality()} rows plus the fixed counters, so a response cannot grow with load.
     */
    List<Map<String, Object>> snapshot();

    /** Prometheus text exposition, version 0.0.4. Labels come only from the allowlists above. */
    String prometheus(String version, String tier, String instanceId);

    /** Test seam: clear everything. */
    void reset();

    /** The number of addressable API series. Constant by construction; asserted by a unit test. */
    static int apiCardinality() {
        return OPERATIONS.length * OUTCOMES.length * TIERS.length;
    }

    static int sinkCardinality() {
        return SINKS.length * SINK_RESULTS.length;
    }
}

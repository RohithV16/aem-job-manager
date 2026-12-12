package io.github.rohithv16.aem.jobmanager.service;

import org.osgi.service.component.annotations.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicLongArray;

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
@Component(service = ConsoleMetrics.class, immediate = true)
public class ConsoleMetrics {

    /**
     * The endpoints that may appear as the {@code operation} label. Adding an endpoint means
     * adding it here; that is the allowlist the plan requires.
     */
    public static final String[] OPERATIONS = {
            "meta", "health", "stats", "audit", "list", "detail", "action", "elevation",
            "quarantine", "scheduled", "queue", "diagnostics", "metrics", "export", "other"
    };
    public static final String[] OUTCOMES = {
            "success", "denied", "client_error", "error", "unknown"
    };
    public static final String[] TIERS = { "author", "publish", "unknown" };

    /**
     * Sinks and their results are a fixed cross-product too: 4 x 4 cells, forever. P6-07: both
     * lists end with a reserved bucket, so an unmapped customer sink id (for example
     * {@code splunk}) or an unmapped result is reported as {@code other}/{@code unknown} instead of
     * being miscounted as the shipped {@code webhook}/{@code dropped} pair.
     */
    public static final String[] SINKS = { "jcr", "logger", "webhook", "other" };
    public static final String[] SINK_RESULTS = { "sent", "failed", "dropped", "unknown" };

    /** Counters that are not per-request. Fixed enumeration, fixed array. */
    public enum Named {
        AUDIT_WRITE_OK,
        AUDIT_WRITE_FAILED,
        METRICS_WRITE_OK,
        METRICS_WRITE_FAILED,
        DIAGNOSTICS_PROBE_OK,
        DIAGNOSTICS_PROBE_FAILED,
        QUEUE_SAMPLE_JOBS,
        SINK_QUEUE_REJECTED
    }

    private static final int API_CELLS = OPERATIONS.length * OUTCOMES.length * TIERS.length;
    private static final int SINK_CELLS = SINKS.length * SINK_RESULTS.length;

    private final AtomicLongArray apiCalls = new AtomicLongArray(API_CELLS);
    private final AtomicLongArray apiTotalMs = new AtomicLongArray(API_CELLS);
    private final AtomicLongArray apiMaxMs = new AtomicLongArray(API_CELLS);
    private final AtomicLongArray sinkEvents = new AtomicLongArray(SINK_CELLS);
    private final AtomicLong[] named = new AtomicLong[Named.values().length];

    private final AtomicLong samplerLastTick = new AtomicLong();
    private final AtomicLong samplerLastSuccess = new AtomicLong();
    private final AtomicLong snapshotLastWrite = new AtomicLong();
    private final AtomicLong snapshotLastObserved = new AtomicLong();
    private final AtomicLong snapshotLastFailure = new AtomicLong();
    private final AtomicLong auditLastOk = new AtomicLong();
    private final AtomicLong auditLastFailure = new AtomicLong();

    public ConsoleMetrics() {
        for (int i = 0; i < named.length; i++) {
            named[i] = new AtomicLong();
        }
    }

    // --- recording ------------------------------------------------------------------------------

    /**
     * Records one API request. The duration is clamped to a sane positive range so a broken clock
     * cannot poison the sum.
     */
    public void api(String operation, String tier, String outcome, long durationMs) {
        int index = index(operation, outcome, tier);
        long bounded = Math.max(0L, Math.min(durationMs, 3_600_000L));
        apiCalls.incrementAndGet(index);
        apiTotalMs.addAndGet(index, bounded);
        // Bounded CAS loop: the array cell is the only place a value can grow to.
        long previous = apiMaxMs.get(index);
        while (bounded > previous && !apiMaxMs.compareAndSet(index, previous, bounded)) {
            previous = apiMaxMs.get(index);
        }
    }

    public void sink(String sink, String result) {
        sinkEvents.incrementAndGet(sinkIndex(sink, result));
    }

    public void increment(Named counter) {
        if (counter != null) {
            named[counter.ordinal()].incrementAndGet();
        }
    }

    public void add(Named counter, long delta) {
        if (counter != null) {
            named[counter.ordinal()].addAndGet(delta);
        }
    }

    public long count(Named counter) {
        return counter == null ? 0L : named[counter.ordinal()].get();
    }

    /** Called by the sampler task on every tick, successful or not. */
    public void samplerTick(boolean success, long at) {
        long when = at <= 0 ? System.currentTimeMillis() : at;
        samplerLastTick.set(when);
        if (success) {
            samplerLastSuccess.set(when);
        }
    }

    /**
     * F6.3: audit write outcomes with their timestamps, so "the last write failed" can be
     * distinguished from "a write failed an hour ago and everything works now".
     */
    public void auditResult(boolean success, long at) {
        long when = at <= 0 ? System.currentTimeMillis() : at;
        if (success) {
            auditLastOk.set(when);
        } else {
            auditLastFailure.set(when);
        }
    }

    public long auditLastOk() { return auditLastOk.get(); }
    public long auditLastFailure() { return auditLastFailure.get(); }

    public void snapshotWritten(boolean success, long at) {
        long when = at <= 0 ? System.currentTimeMillis() : at;
        if (success) {
            snapshotLastWrite.set(when);
        } else {
            snapshotLastFailure.set(when);
        }
    }

    /**
     * P6-12: the interval bucket already existed because another instance won the cluster-wide
     * race. The snapshot series is fresh for this instance too, but this instance did not write it.
     */
    public void snapshotObserved(long at) {
        snapshotLastObserved.set(at <= 0 ? System.currentTimeMillis() : at);
    }

    public long samplerLastTick() { return samplerLastTick.get(); }
    public long samplerLastSuccess() { return samplerLastSuccess.get(); }
    public long snapshotLastWrite() { return snapshotLastWrite.get(); }
    public long snapshotLastObserved() { return snapshotLastObserved.get(); }
    public long snapshotLastFailure() { return snapshotLastFailure.get(); }

    /** The number of addressable API series. Constant by construction; asserted by a unit test. */
    public static int apiCardinality() {
        return API_CELLS;
    }

    public static int sinkCardinality() {
        return SINK_CELLS;
    }

    // --- reading --------------------------------------------------------------------------------

    /**
     * Non-zero series only, already flattened for JSON. The list is at most
     * {@link #apiCardinality()} rows plus the fixed counters, so a response cannot grow with load.
     */
    public List<Map<String, Object>> snapshot() {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int tier = 0; tier < TIERS.length; tier++) {
            for (int outcome = 0; outcome < OUTCOMES.length; outcome++) {
                for (int operation = 0; operation < OPERATIONS.length; operation++) {
                    int index = cell(operation, outcome, tier);
                    long calls = apiCalls.get(index);
                    if (calls == 0) {
                        continue;
                    }
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("operation", OPERATIONS[operation]);
                    row.put("outcome", OUTCOMES[outcome]);
                    row.put("tier", TIERS[tier]);
                    row.put("calls", calls);
                    row.put("totalMs", apiTotalMs.get(index));
                    row.put("maxMs", apiMaxMs.get(index));
                    rows.add(row);
                }
            }
        }
        for (int sink = 0; sink < SINKS.length; sink++) {
            for (int result = 0; result < SINK_RESULTS.length; result++) {
                long value = sinkEvents.get(sink * SINK_RESULTS.length + result);
                if (value == 0) {
                    continue;
                }
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("sink", SINKS[sink]);
                row.put("result", SINK_RESULTS[result]);
                row.put("count", value);
                rows.add(row);
            }
        }
        for (Named counter : Named.values()) {
            long value = named[counter.ordinal()].get();
            if (value == 0) {
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("counter", counter.name().toLowerCase(java.util.Locale.ROOT));
            row.put("count", value);
            rows.add(row);
        }
        return rows;
    }

    /** Prometheus text exposition, version 0.0.4. Labels come only from the allowlists above. */
    public String prometheus(String version, String tier, String instanceId) {
        StringBuilder out = new StringBuilder(4096);
        out.append("# HELP aem_jobmanager_api_calls_total API requests handled by the console.\n");
        out.append("# TYPE aem_jobmanager_api_calls_total counter\n");
        for (int t = 0; t < TIERS.length; t++) {
            for (int o = 0; o < OUTCOMES.length; o++) {
                for (int op = 0; op < OPERATIONS.length; op++) {
                    int index = cell(op, o, t);
                    long calls = apiCalls.get(index);
                    if (calls == 0) {
                        continue;
                    }
                    String labels = labels(OPERATIONS[op], OUTCOMES[o], TIERS[t]);
                    out.append("aem_jobmanager_api_calls_total").append(labels).append(' ')
                            .append(calls).append('\n');
                }
            }
        }
        out.append("# HELP aem_jobmanager_api_duration_seconds Wall time of API requests.\n");
        out.append("# TYPE aem_jobmanager_api_duration_seconds summary\n");
        for (int t = 0; t < TIERS.length; t++) {
            for (int o = 0; o < OUTCOMES.length; o++) {
                for (int op = 0; op < OPERATIONS.length; op++) {
                    int index = cell(op, o, t);
                    long calls = apiCalls.get(index);
                    if (calls == 0) {
                        continue;
                    }
                    String labels = labels(OPERATIONS[op], OUTCOMES[o], TIERS[t]);
                    double sum = apiTotalMs.get(index) / 1000.0d;
                    out.append("aem_jobmanager_api_duration_seconds_sum").append(labels).append(' ')
                            .append(format(sum)).append('\n');
                    out.append("aem_jobmanager_api_duration_seconds_count").append(labels).append(' ')
                            .append(calls).append('\n');
                    out.append("aem_jobmanager_api_duration_seconds_max").append(labels).append(' ')
                            .append(format(apiMaxMs.get(index) / 1000.0d)).append('\n');
                }
            }
        }
        out.append("# HELP aem_jobmanager_sink_events_total Audit fan-out per sink and result.\n");
        out.append("# TYPE aem_jobmanager_sink_events_total counter\n");
        for (int s = 0; s < SINKS.length; s++) {
            for (int r = 0; r < SINK_RESULTS.length; r++) {
                long value = sinkEvents.get(s * SINK_RESULTS.length + r);
                if (value == 0) {
                    continue;
                }
                out.append("aem_jobmanager_sink_events_total{sink=\"").append(SINKS[s])
                        .append("\",result=\"").append(SINK_RESULTS[r]).append("\"} ")
                        .append(value).append('\n');
            }
        }
        out.append("# HELP aem_jobmanager_audit_writes_total Audit store writes by result.\n");
        out.append("# TYPE aem_jobmanager_audit_writes_total counter\n");
        out.append("aem_jobmanager_audit_writes_total{result=\"ok\"} ")
                .append(count(Named.AUDIT_WRITE_OK)).append('\n');
        out.append("aem_jobmanager_audit_writes_total{result=\"failed\"} ")
                .append(count(Named.AUDIT_WRITE_FAILED)).append('\n');
        // P6-19: "never run" is not the epoch. Omitting the timestamp series and publishing an
        // explicit presence gauge keeps `time() - metric` alerts from firing on the first scrape.
        out.append("# HELP aem_jobmanager_sampler_present 1 when the sampler has ticked on this instance.\n");
        out.append("# TYPE aem_jobmanager_sampler_present gauge\n");
        out.append("aem_jobmanager_sampler_present ").append(samplerLastTick.get() > 0 ? 1 : 0)
                .append('\n');
        if (samplerLastSuccess.get() > 0) {
            out.append("# HELP aem_jobmanager_sampler_last_success_timestamp_seconds Last successful sampler tick.\n");
            out.append("# TYPE aem_jobmanager_sampler_last_success_timestamp_seconds gauge\n");
            out.append("aem_jobmanager_sampler_last_success_timestamp_seconds ")
                    .append(samplerLastSuccess.get() / 1000L).append('\n');
        }
        if (snapshotLastWrite.get() > 0) {
            out.append("# HELP aem_jobmanager_snapshot_last_write_timestamp_seconds Last persisted metrics snapshot.\n");
            out.append("# TYPE aem_jobmanager_snapshot_last_write_timestamp_seconds gauge\n");
            out.append("aem_jobmanager_snapshot_last_write_timestamp_seconds ")
                    .append(snapshotLastWrite.get() / 1000L).append('\n');
        }
        out.append("# HELP aem_jobmanager_info Build information for this instance.\n");
        out.append("# TYPE aem_jobmanager_info gauge\n");
        out.append("aem_jobmanager_info{version=\"").append(escape(version))
                .append("\",tier=\"").append(escape(tier))
                .append("\",instance=\"").append(escape(instanceId)).append("\"} 1\n");
        return out.toString();
    }

    /** Test seam: clear everything. */
    public void reset() {
        for (int i = 0; i < API_CELLS; i++) {
            apiCalls.set(i, 0);
            apiTotalMs.set(i, 0);
            apiMaxMs.set(i, 0);
        }
        for (int i = 0; i < SINK_CELLS; i++) {
            sinkEvents.set(i, 0);
        }
        for (AtomicLong counter : named) {
            counter.set(0);
        }
        samplerLastTick.set(0);
        samplerLastSuccess.set(0);
        snapshotLastWrite.set(0);
        snapshotLastObserved.set(0);
        snapshotLastFailure.set(0);
        auditLastOk.set(0);
        auditLastFailure.set(0);
    }

    // --- allowlist resolution -------------------------------------------------------------------

    static int index(String operation, String outcome, String tier) {
        return cell(operationIndex(operation), outcomeIndex(outcome), tierIndex(tier));
    }

    private static int cell(int operation, int outcome, int tier) {
        return (tier * OUTCOMES.length + outcome) * OPERATIONS.length + operation;
    }

    private static int operationIndex(String value) {
        return indexOf(OPERATIONS, value);
    }

    private static int outcomeIndex(String value) {
        return indexOf(OUTCOMES, value);
    }

    private static int tierIndex(String value) {
        return indexOf(TIERS, value);
    }

    private static int indexOf(String[] allowlist, String value) {
        if (value != null) {
            for (int i = 0; i < allowlist.length; i++) {
                if (allowlist[i].equals(value)) {
                    return i;
                }
            }
        }
        // Last element of each allowlist is the "unknown"/"other" bucket by convention.
        return allowlist.length - 1;
    }

    private static int sinkIndex(String sink, String result) {
        return indexOf(SINKS, sink) * SINK_RESULTS.length + indexOf(SINK_RESULTS, result);
    }

    private static String labels(String operation, String outcome, String tier) {
        return "{operation=\"" + operation + "\",outcome=\"" + outcome + "\",tier=\"" + tier + "\"}";
    }

    private static String format(double value) {
        // Fixed precision keeps the output diffable and avoids locale-dependent formatting.
        return String.format(java.util.Locale.ROOT, "%.3f", value);
    }

    private static String escape(String value) {
        if (value == null) {
            return "unknown";
        }
        return value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ");
    }
}

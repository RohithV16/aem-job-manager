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
public class ConsoleMetricsImpl implements ConsoleMetrics {

    private static final int API_CELLS = ConsoleMetrics.apiCardinality();
    private static final int SINK_CELLS = ConsoleMetrics.sinkCardinality();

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

    public ConsoleMetricsImpl() {
        for (int i = 0; i < named.length; i++) {
            named[i] = new AtomicLong();
        }
    }

    // --- recording ------------------------------------------------------------------------------

    @Override
    public void api(String operation, String tier, String outcome, long durationMs) {
        int index = index(operation, outcome, tier);
        long bounded = Math.clamp(durationMs, 0L, 3_600_000L);
        apiCalls.incrementAndGet(index);
        apiTotalMs.addAndGet(index, bounded);
        // Bounded CAS loop: the array cell is the only place a value can grow to.
        long previous = apiMaxMs.get(index);
        while (bounded > previous && !apiMaxMs.compareAndSet(index, previous, bounded)) {
            previous = apiMaxMs.get(index);
        }
    }

    @Override
    public void sink(String sink, String result) {
        sinkEvents.incrementAndGet(sinkIndex(sink, result));
    }

    @Override
    public void increment(Named counter) {
        if (counter != null) {
            named[counter.ordinal()].incrementAndGet();
        }
    }

    @Override
    public void add(Named counter, long delta) {
        if (counter != null) {
            named[counter.ordinal()].addAndGet(delta);
        }
    }

    @Override
    public long count(Named counter) {
        return counter == null ? 0L : named[counter.ordinal()].get();
    }

    @Override
    public void samplerTick(boolean success, long at) {
        long when = at <= 0 ? System.currentTimeMillis() : at;
        samplerLastTick.set(when);
        if (success) {
            samplerLastSuccess.set(when);
        }
    }

    @Override
    public void auditResult(boolean success, long at) {
        long when = at <= 0 ? System.currentTimeMillis() : at;
        if (success) {
            auditLastOk.set(when);
        } else {
            auditLastFailure.set(when);
        }
    }

    @Override
    public long auditLastOk() { return auditLastOk.get(); }

    @Override
    public long auditLastFailure() { return auditLastFailure.get(); }

    @Override
    public void snapshotWritten(boolean success, long at) {
        long when = at <= 0 ? System.currentTimeMillis() : at;
        if (success) {
            snapshotLastWrite.set(when);
        } else {
            snapshotLastFailure.set(when);
        }
    }

    @Override
    public void snapshotObserved(long at) {
        snapshotLastObserved.set(at <= 0 ? System.currentTimeMillis() : at);
    }

    @Override
    public long samplerLastTick() { return samplerLastTick.get(); }

    @Override
    public long samplerLastSuccess() { return samplerLastSuccess.get(); }

    @Override
    public long snapshotLastWrite() { return snapshotLastWrite.get(); }

    @Override
    public long snapshotLastObserved() { return snapshotLastObserved.get(); }

    @Override
    public long snapshotLastFailure() { return snapshotLastFailure.get(); }

    // --- reading --------------------------------------------------------------------------------

    @Override
    public List<Map<String, Object>> snapshot() {
        List<Map<String, Object>> rows = new ArrayList<>();
        addApiRows(rows);
        addSinkRows(rows);
        addCounterRows(rows);
        return rows;
    }

    private void addApiRows(List<Map<String, Object>> rows) {
        for (int tier = 0; tier < ConsoleMetricsLabels.TIERS.size(); tier++) {
            for (int outcome = 0; outcome < ConsoleMetricsLabels.OUTCOMES.size(); outcome++) {
                for (int operation = 0; operation < ConsoleMetricsLabels.OPERATIONS.size(); operation++) {
                    int index = cell(operation, outcome, tier);
                    long calls = apiCalls.get(index);
                    if (calls != 0) {
                        rows.add(apiRow(operation, outcome, tier, index, calls));
                    }
                }
            }
        }
    }

    private Map<String, Object> apiRow(int operation, int outcome, int tier, int index,
            long calls) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("operation", ConsoleMetricsLabels.OPERATIONS.get(operation));
        row.put("outcome", ConsoleMetricsLabels.OUTCOMES.get(outcome));
        row.put("tier", ConsoleMetricsLabels.TIERS.get(tier));
        row.put("calls", calls);
        row.put("totalMs", apiTotalMs.get(index));
        row.put("maxMs", apiMaxMs.get(index));
        return row;
    }

    private void addSinkRows(List<Map<String, Object>> rows) {
        for (int sink = 0; sink < ConsoleMetricsLabels.SINKS.size(); sink++) {
            for (int result = 0; result < ConsoleMetricsLabels.SINK_RESULTS.size(); result++) {
                long value = sinkEvents.get(sink * ConsoleMetricsLabels.SINK_RESULTS.size() + result);
                if (value != 0) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("sink", ConsoleMetricsLabels.SINKS.get(sink));
                    row.put("result", ConsoleMetricsLabels.SINK_RESULTS.get(result));
                    row.put("count", value);
                    rows.add(row);
                }
            }
        }
    }

    private void addCounterRows(List<Map<String, Object>> rows) {
        for (Named counter : Named.values()) {
            long value = named[counter.ordinal()].get();
            if (value != 0) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("counter", counter.name().toLowerCase(java.util.Locale.ROOT));
                row.put("count", value);
                rows.add(row);
            }
        }
    }

    @Override
    public String prometheus(String version, String tier, String instanceId) {
        StringBuilder out = new StringBuilder(4096);
        appendApiCalls(out);
        appendApiDuration(out);
        appendSinkEvents(out);
        appendAuditWrites(out);
        appendNamedCounters(out);
        appendSamplerAndSnapshot(out);
        appendInfo(out, version, tier, instanceId);
        return out.toString();
    }

    private void appendNamedCounters(StringBuilder out) {
        for (Named counter : Named.values()) {
            if (counter == Named.AUDIT_WRITE_OK || counter == Named.AUDIT_WRITE_FAILED) {
                continue;
            }
            String name = "aem_jobmanager_" + counter.name().toLowerCase(java.util.Locale.ROOT)
                    + "_total";
            out.append("# HELP ").append(name).append(" Console counter ")
                    .append(counter.name().toLowerCase(java.util.Locale.ROOT)).append(".\n");
            out.append("# TYPE ").append(name).append(" counter\n");
            out.append(name).append(' ').append(count(counter)).append('\n');
        }
    }

    private void appendApiCalls(StringBuilder out) {
        out.append("# HELP aem_jobmanager_api_calls_total API requests handled by the console.\n");
        out.append("# TYPE aem_jobmanager_api_calls_total counter\n");
        for (int t = 0; t < ConsoleMetricsLabels.TIERS.size(); t++) {
            for (int o = 0; o < ConsoleMetricsLabels.OUTCOMES.size(); o++) {
                for (int op = 0; op < ConsoleMetricsLabels.OPERATIONS.size(); op++) {
                    int index = cell(op, o, t);
                    long calls = apiCalls.get(index);
                    if (calls != 0) {
                        String labels = labels(ConsoleMetricsLabels.OPERATIONS.get(op),
                                ConsoleMetricsLabels.OUTCOMES.get(o),
                                ConsoleMetricsLabels.TIERS.get(t));
                        out.append("aem_jobmanager_api_calls_total").append(labels).append(' ')
                                .append(calls).append('\n');
                    }
                }
            }
        }
    }

    private void appendApiDuration(StringBuilder out) {
        out.append("# HELP aem_jobmanager_api_duration_seconds Wall time of API requests.\n");
        out.append("# TYPE aem_jobmanager_api_duration_seconds summary\n");
        for (int t = 0; t < ConsoleMetricsLabels.TIERS.size(); t++) {
            for (int o = 0; o < ConsoleMetricsLabels.OUTCOMES.size(); o++) {
                for (int op = 0; op < ConsoleMetricsLabels.OPERATIONS.size(); op++) {
                    int index = cell(op, o, t);
                    long calls = apiCalls.get(index);
                    if (calls != 0) {
                        appendDuration(out, op, o, t, index, calls);
                    }
                }
            }
        }
        appendMaxDuration(out);
    }

    private void appendMaxDuration(StringBuilder out) {
        out.append("# HELP aem_jobmanager_api_duration_seconds_max Maximum API request duration.\n");
        out.append("# TYPE aem_jobmanager_api_duration_seconds_max gauge\n");
        for (int t = 0; t < ConsoleMetricsLabels.TIERS.size(); t++) {
            for (int o = 0; o < ConsoleMetricsLabels.OUTCOMES.size(); o++) {
                for (int op = 0; op < ConsoleMetricsLabels.OPERATIONS.size(); op++) {
                    int index = cell(op, o, t);
                    if (apiCalls.get(index) == 0) {
                        continue;
                    }
                    String labels = labels(ConsoleMetricsLabels.OPERATIONS.get(op),
                            ConsoleMetricsLabels.OUTCOMES.get(o),
                            ConsoleMetricsLabels.TIERS.get(t));
                    out.append("aem_jobmanager_api_duration_seconds_max").append(labels).append(' ')
                            .append(format(apiMaxMs.get(index) / 1000.0d)).append('\n');
                }
            }
        }
    }

    private void appendDuration(StringBuilder out, int op, int o, int t, int index, long calls) {
        String labels = labels(ConsoleMetricsLabels.OPERATIONS.get(op),
                ConsoleMetricsLabels.OUTCOMES.get(o),
                ConsoleMetricsLabels.TIERS.get(t));
        double sum = apiTotalMs.get(index) / 1000.0d;
        out.append("aem_jobmanager_api_duration_seconds_sum").append(labels).append(' ')
                .append(format(sum)).append('\n');
        out.append("aem_jobmanager_api_duration_seconds_count").append(labels).append(' ')
                .append(calls).append('\n');
    }

    private void appendSinkEvents(StringBuilder out) {
        out.append("# HELP aem_jobmanager_sink_events_total Audit fan-out per sink and result.\n");
        out.append("# TYPE aem_jobmanager_sink_events_total counter\n");
        for (int s = 0; s < ConsoleMetricsLabels.SINKS.size(); s++) {
            for (int r = 0; r < ConsoleMetricsLabels.SINK_RESULTS.size(); r++) {
                long value = sinkEvents.get(s * ConsoleMetricsLabels.SINK_RESULTS.size() + r);
                if (value != 0) {
                    out.append("aem_jobmanager_sink_events_total{sink=\"")
                            .append(ConsoleMetricsLabels.SINKS.get(s))
                            .append("\",result=\"")
                            .append(ConsoleMetricsLabels.SINK_RESULTS.get(r))
                            .append("\"} ")
                            .append(value).append('\n');
                }
            }
        }
    }

    private void appendAuditWrites(StringBuilder out) {
        out.append("# HELP aem_jobmanager_audit_writes_total Audit store writes by result.\n");
        out.append("# TYPE aem_jobmanager_audit_writes_total counter\n");
        out.append("aem_jobmanager_audit_writes_total{result=\"ok\"} ")
                .append(count(Named.AUDIT_WRITE_OK)).append('\n');
        out.append("aem_jobmanager_audit_writes_total{result=\"failed\"} ")
                .append(count(Named.AUDIT_WRITE_FAILED)).append('\n');
    }

    private void appendSamplerAndSnapshot(StringBuilder out) {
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
    }

    private void appendInfo(StringBuilder out, String version, String tier, String instanceId) {
        out.append("# HELP aem_jobmanager_info Build information for this instance.\n");
        out.append("# TYPE aem_jobmanager_info gauge\n");
        out.append("aem_jobmanager_info{version=\"").append(escape(version))
                .append("\",tier=\"").append(escape(tier))
                .append("\",instance=\"").append(escape(instanceId)).append("\"} 1\n");
    }

    @Override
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
        return (tier * ConsoleMetricsLabels.OUTCOMES.size() + outcome)
                * ConsoleMetricsLabels.OPERATIONS.size() + operation;
    }

    private static int operationIndex(String value) {
        return indexOf(ConsoleMetricsLabels.OPERATIONS, value);
    }

    private static int outcomeIndex(String value) {
        return indexOf(ConsoleMetricsLabels.OUTCOMES, value);
    }

    private static int tierIndex(String value) {
        return indexOf(ConsoleMetricsLabels.TIERS, value);
    }

    private static int indexOf(List<String> allowlist, String value) {
        if (value != null) {
            for (int i = 0; i < allowlist.size(); i++) {
                if (allowlist.get(i).equals(value)) {
                    return i;
                }
            }
        }
        // Last element of each allowlist is the "unknown"/"other" bucket by convention.
        return allowlist.size() - 1;
    }

    private static int sinkIndex(String sink, String result) {
        return indexOf(ConsoleMetricsLabels.SINKS, sink)
                * ConsoleMetricsLabels.SINK_RESULTS.size()
                + indexOf(ConsoleMetricsLabels.SINK_RESULTS, result);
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

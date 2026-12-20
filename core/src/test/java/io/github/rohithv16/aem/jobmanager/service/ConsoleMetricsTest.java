package io.github.rohithv16.aem.jobmanager.service;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * F6.1: instrumentation must be bounded by construction. These tests prove the store cannot grow
 * with request input, and that the Prometheus rendering carries only allowlisted labels.
 */
class ConsoleMetricsTest {

    @Test
    void unknownLabelValuesFoldIntoTheReservedBucket() {
        ConsoleMetrics metrics = new ConsoleMetricsImpl();
        metrics.api("not-an-operation", "not-a-tier", "not-an-outcome", 5);

        Map<String, Object> row = metrics.snapshot().get(0);
        assertEquals("other", row.get("operation"));
        assertEquals("unknown", row.get("outcome"));
        assertEquals("unknown", row.get("tier"));
        assertEquals(1L, row.get("calls"));
    }

    @Test
    void aBurstOfDistinctOperationNamesCannotGrowTheStore() {
        ConsoleMetrics metrics = new ConsoleMetricsImpl();
        int cardinality = ConsoleMetrics.apiCardinality();
        for (int i = 0; i < 10_000; i++) {
            metrics.api("op-" + i, "author", "success", 1);
        }
        // Every distinct name lands in operation="other"; one series, not ten thousand.
        assertEquals(1, metrics.snapshot().size());
        assertEquals(cardinality, ConsoleMetrics.apiCardinality(),
                "the addressable series count is a constant");
        long calls = 0;
        for (Map<String, Object> row : metrics.snapshot()) {
            calls += (Long) row.get("calls");
        }
        assertEquals(10_000L, calls, "no sample is dropped, only folded");
    }

    @Test
    void aBurstOfDistinctSinkNamesCannotGrowTheStore() {
        ConsoleMetrics metrics = new ConsoleMetricsImpl();
        for (int i = 0; i < 5_000; i++) {
            metrics.sink("sink-" + i, "result-" + i);
        }
        assertEquals(1, metrics.snapshot().size());
        assertEquals(16, ConsoleMetrics.sinkCardinality());
        // P6-07: an unmapped sink/result pair folds into the reserved buckets, never into
        // webhook/dropped. Asserting the label is the point of the test.
        assertEquals("other", metrics.snapshot().get(0).get("sink"));
        assertEquals("unknown", metrics.snapshot().get(0).get("result"));
        assertEquals(5_000L, metrics.snapshot().get(0).get("count"));
    }

    @Test
    void aShippedSinkKeepsItsOwnLabel() {
        ConsoleMetrics metrics = new ConsoleMetricsImpl();
        metrics.sink("webhook", "dropped");
        Map<String, Object> row = metrics.snapshot().get(0);
        assertEquals("webhook", row.get("sink"));
        assertEquals("dropped", row.get("result"));
    }

    @Test
    void aNeverRunSamplerDoesNotPublishTheEpochAsItsTimestamp() {
        ConsoleMetrics metrics = new ConsoleMetricsImpl();
        String prom = metrics.prometheus("1.0", "author", "i-1");
        assertTrue(prom.contains("aem_jobmanager_sampler_present 0"));
        assertFalse(prom.contains("aem_jobmanager_sampler_last_success_timestamp_seconds"));
        assertFalse(prom.contains("aem_jobmanager_snapshot_last_write_timestamp_seconds"));
    }

    @Test
    void timerKeepsCountSumAndMax() {
        ConsoleMetrics metrics = new ConsoleMetricsImpl();
        metrics.api("meta", "author", "success", 10);
        metrics.api("meta", "author", "success", 30);

        Map<String, Object> row = metrics.snapshot().get(0);
        assertEquals(2L, row.get("calls"));
        assertEquals(40L, row.get("totalMs"));
        assertEquals(30L, row.get("maxMs"));
    }

    @Test
    void negativeDurationsAreClampedToZero() {
        ConsoleMetrics metrics = new ConsoleMetricsImpl();
        metrics.api("meta", "author", "success", -50);
        assertEquals(0L, metrics.snapshot().get(0).get("totalMs"));
    }

    @Test
    void prometheusExposesAllowlistedLabelsAndRealValues() {
        ConsoleMetrics metrics = new ConsoleMetricsImpl();
        metrics.api("meta", "author", "success", 12);
        metrics.api("action", "author", "denied", 4);
        metrics.increment(ConsoleMetrics.Named.AUDIT_WRITE_OK);
        metrics.samplerTick(true, 1_700_000_000_000L);

        String text = metrics.prometheus("1.2.3", "author", "pod-a");

        assertTrue(text.contains(
                "aem_jobmanager_api_calls_total{operation=\"meta\",outcome=\"success\",tier=\"author\"} 1"));
        assertTrue(text.contains(
                "aem_jobmanager_api_calls_total{operation=\"action\",outcome=\"denied\",tier=\"author\"} 1"));
        assertTrue(text.contains("aem_jobmanager_api_duration_seconds_count"));
        assertTrue(text.contains("aem_jobmanager_audit_writes_total{result=\"ok\"} 1"));
        assertTrue(text.contains("aem_jobmanager_info{version=\"1.2.3\",tier=\"author\",instance=\"pod-a\"} 1"));
        assertTrue(text.contains("aem_jobmanager_metrics_write_ok_total"));
        assertTrue(text.contains("aem_jobmanager_api_duration_seconds_max{operation=\"action\""));
        metrics.sink("webhook", "dropped");
        assertTrue(metrics.prometheus("1.2.3", "author", "pod-a")
                .contains("aem_jobmanager_sink_events_total{sink=\"webhook\",result=\"dropped\"} 1"));
        assertNotNull(metrics.snapshot());
    }

    @Test
    void nullCountersAreIgnored() {
        ConsoleMetrics metrics = new ConsoleMetricsImpl();
        metrics.increment(null);
        metrics.add(null, 5);
        assertEquals(0L, metrics.count(null));
        assertTrue(metrics.snapshot().isEmpty());
        assertEquals(0L, metrics.count(ConsoleMetrics.Named.AUDIT_WRITE_OK));
        metrics.increment(ConsoleMetrics.Named.AUDIT_WRITE_OK);
        metrics.add(ConsoleMetrics.Named.AUDIT_WRITE_OK, 4);
        assertEquals(5L, metrics.count(ConsoleMetrics.Named.AUDIT_WRITE_OK));
    }

    @Test
    void timestampsOfZeroUseTheClockAndSuccessFlagsAreRecorded() {
        ConsoleMetrics metrics = new ConsoleMetricsImpl();
        long before = System.currentTimeMillis();
        metrics.samplerTick(false, 0);
        metrics.auditResult(true, 0);
        metrics.snapshotWritten(true, 0);
        metrics.snapshotObserved(0);

        assertTrue(metrics.samplerLastTick() >= before);
        assertEquals(0L, metrics.samplerLastSuccess());
        assertTrue(metrics.auditLastOk() >= before);
        assertEquals(0L, metrics.auditLastFailure());
        assertTrue(metrics.snapshotLastWrite() >= before);
        assertTrue(metrics.snapshotLastObserved() >= before);
        assertEquals(0L, metrics.snapshotLastFailure());

        metrics.samplerTick(true, 1234L);
        assertEquals(1234L, metrics.samplerLastSuccess());
        metrics.snapshotWritten(false, 2345L);
        assertEquals(2345L, metrics.snapshotLastFailure());
        metrics.auditResult(false, 3456L);
        assertEquals(3456L, metrics.auditLastFailure());
    }

    @Test
    void prometheusEscapesSpecialCharactersAndOmitsNullAsUnknown() {
        ConsoleMetrics metrics = new ConsoleMetricsImpl();
        metrics.samplerTick(true, 1_700_000_000_000L);
        metrics.snapshotWritten(true, 1_700_000_000_000L);

        String text = metrics.prometheus(null, "ti\"er", "pod\nx\\y");

        assertTrue(text.contains("aem_jobmanager_sampler_last_success_timestamp_seconds 1700000000"));
        assertTrue(text.contains("aem_jobmanager_snapshot_last_write_timestamp_seconds 1700000000"));
        assertTrue(text.contains("version=\"unknown\""));
        assertFalse(text.contains("\"pod\nx"));
    }

    @Test
    void resetClearsEveryCell() {
        ConsoleMetrics metrics = new ConsoleMetricsImpl();
        metrics.api("meta", "author", "success", 1);
        metrics.auditResult(false, 5);
        metrics.reset();
        assertEquals(0, metrics.snapshot().size());
        assertEquals(0L, metrics.auditLastFailure());
    }
}

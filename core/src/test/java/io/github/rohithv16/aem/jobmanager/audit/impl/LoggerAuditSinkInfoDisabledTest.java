package io.github.rohithv16.aem.jobmanager.audit.impl;

import io.github.rohithv16.aem.jobmanager.audit.AuditEvent;
import io.github.rohithv16.aem.jobmanager.audit.SinkRecord;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

    /** INFO-disabled acknowledgement and single-line JSON fallback. */
class LoggerAuditSinkInfoDisabledTest {

    private static SinkRecord record() {
        return SinkRecord.of(AuditEvent.of("STOP", "admin", "admin", "job-1", "com/acme/x",
                "OK", "Stopped."), "author");
    }

    @Test
    void anInfoDisabledLoggerRefusesTheRecordAndIncrementsFailed() {
        LoggerAuditSink sink = new LoggerAuditSink();
        sink.infoEnabled(() -> false);

        assertFalse(sink.accept(record()), "no NDJSON line means no acknowledgement");
        assertEquals(0L, sink.health().get("sent"));
        assertEquals(1L, sink.health().get("failed"));
    }

    @Test
    void anInfoEnabledLoggerAcknowledgesTheRecord() {
        LoggerAuditSink sink = new LoggerAuditSink();
        sink.infoEnabled(() -> true);

        assertTrue(sink.accept(record()));
        assertEquals(1L, sink.health().get("sent"));
        assertEquals(0L, sink.health().get("failed"));
    }

    @Test
    void theJsonFallbackScrubsControlCharactersFromAction() {
        SinkRecord hostile = new SinkRecord("STOP\r\n{\"fake\":1}\n", "admin", "admin", null, null,
                "OK", "msg", null, null, 0L, Map.of(), 1000L, "", "author");
        String fallback = hostile.fallbackJson();
        assertEquals(1, fallback.lines().count(), "one record must never emit multiple NDJSON lines");
        assertFalse(fallback.contains("\r"));
        assertFalse(fallback.contains("\n"));
        assertTrue(fallback.contains("\"action\":\"STOP{fake:1}\""), fallback);
        assertEquals(1, hostile.json().lines().count(),
                "normal serialization is also valid single-line NDJSON");
    }
}

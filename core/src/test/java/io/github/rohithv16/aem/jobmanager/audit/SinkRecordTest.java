package io.github.rohithv16.aem.jobmanager.audit;

import com.fasterxml.jackson.core.type.TypeReference;
import io.github.rohithv16.aem.jobmanager.util.Json;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The NDJSON sink record is an integration contract: field names and schemaVersion move together. */
class SinkRecordTest {

    @Test
    void jsonCarriesSchemaVersionTwoAndTheUserField() throws Exception {
        AuditEvent event = new AuditEvent("STOP", "admin", "admin", "job-1", "com/acme/import",
                "OK", "stopped", "127.0.0.1", "junit", 12, Map.of("requestId", "req-1"), 1000L);

        Map<String, Object> body = Json.MAPPER.readValue(
                SinkRecord.of(event, "author").json(), new TypeReference<>() { });

        assertEquals(2, body.get("schemaVersion"));
        assertEquals("admin", body.get("user"));
        assertFalse(body.containsKey("actor"), "schema v2 renamed actor to user");
        assertEquals("req-1", body.get("requestId"));
        assertEquals("author", body.get("tier"));
        assertEquals(Map.of("requestId", "req-1"), body.get("metadata"));
    }

    @Test
    void emergencyFallbackJsonAlsoUsesSchemaVersionTwo() throws Exception {
        SinkRecord record = new SinkRecord("STOP", "admin", "admin", null, null,
                "OK", "stopped", null, null, 0, Map.of(), 1000L, "", "author");

        String fallback = record.fallbackJson();

        assertTrue(fallback.startsWith("{\"schemaVersion\":2,\"created\":1000,"), fallback);
        Map<String, Object> body = Json.MAPPER.readValue(fallback, new TypeReference<>() { });
        assertEquals(2, body.get("schemaVersion"));
        assertEquals("STOP", body.get("action"));
    }
}

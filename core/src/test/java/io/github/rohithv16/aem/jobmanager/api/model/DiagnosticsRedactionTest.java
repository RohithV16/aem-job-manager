package io.github.rohithv16.aem.jobmanager.api.model;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

    /** recursive redaction of every emitted diagnostics string. */
class DiagnosticsRedactionTest {

    @Test
    void healthSinksWriteHealthAndRetentionBlocksAreRedactedRecursively() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("health", Map.of("rows", List.of(Map.of(
                "detail", "environmentAuthorDomain=https://author.example.com?token=supersecret",
                "fix", "password=hunter2")),
                "status", "WARN"));
        body.put("sinks", List.of(Map.of(
                "lastError", "IllegalStateException: Bearer abcdef123",
                "dispatcherLastError", "timeout password=topsecret")));
        body.put("audit", Map.of("writeHealth", Map.of(
                "lastError", "LoginException: password=dbpass")));
        body.put("retention", Map.of("scheduleError", "token=xyz987"));
        body.put("generatedAt", "2026-06-01T00:00:00Z");

        @SuppressWarnings("unchecked")
        Map<String, Object> redacted = (Map<String, Object>) DiagnosticsModel.redactDeep(body);
        String serialized = redacted.toString();

        assertFalse(serialized.contains("supersecret"), serialized);
        assertFalse(serialized.contains("hunter2"), serialized);
        assertFalse(serialized.contains("abcdef123"), serialized);
        assertFalse(serialized.contains("topsecret"), serialized);
        assertFalse(serialized.contains("dbpass"), serialized);
        assertFalse(serialized.contains("xyz987"), serialized);
        assertTrue(serialized.contains("[redacted]"), serialized);
        assertEquals("2026-06-01T00:00:00Z", redacted.get("generatedAt"));
        assertEquals("WARN", ((Map<?, ?>) redacted.get("health")).get("status"));
    }
}

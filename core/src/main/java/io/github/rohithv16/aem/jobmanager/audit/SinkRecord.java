package io.github.rohithv16.aem.jobmanager.audit;

import io.github.rohithv16.aem.jobmanager.util.Json;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * One audit record in sink-neutral form.
 *
 * <p>Carries the labels the plan requires ({@code tier}, {@code requestId}) so a SIEM can
 * attribute a record without parsing the message. There is no payload: only the audit fields,
 * never job properties.</p>
 */
public record SinkRecord(String action, String user, String role, String jobId, String topic,
                         String outcome, String message, String remoteIp, String userAgent,
                         long durationMs, Map<String, String> metadata, long created,
                         String requestId, String tier) {

    public static SinkRecord of(AuditEvent event, String tier) {
        Map<String, String> metadata = event.metadata() == null ? Map.of() : event.metadata();
        return new SinkRecord(event.action(), event.user(), event.role(), event.jobId(),
                event.topic(), event.outcome(), event.message(), event.remoteIp(), event.userAgent(),
                event.durationMs(), metadata, event.created(),
                metadata.getOrDefault("requestId", ""), tier == null ? "unknown" : tier);
    }

    /**
     * The JSON body every non-JCR sink writes. Field names are versioned: bump {@code schemaVersion}
     * whenever a breaking rename or removal lands (v2 renamed {@code actor} to {@code user}).
     */
    public String json() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("schemaVersion", 2);
        body.put("created", created);
        body.put("action", action);
        body.put("user", user);
        body.put("role", role);
        body.put("jobId", jobId);
        body.put("topic", topic);
        body.put("outcome", outcome);
        body.put("message", message);
        body.put("remoteIp", remoteIp);
        body.put("userAgent", userAgent);
        body.put("durationMs", durationMs);
        body.put("requestId", requestId);
        body.put("tier", tier);
        body.put("metadata", metadata);
        try {
            return Json.MAPPER.writeValueAsString(body);
        } catch (Exception exception) {
            return fallbackJson();
    }
}

        /** Single-line emergency JSON used only when normal serialisation fails. */
    public String fallbackJson() {
        String safeAction = action == null ? "UNKNOWN"
                : action.replaceAll("[\\p{Cntrl}\"]", "");
        return "{\"schemaVersion\":2,\"created\":" + created + ",\"action\":\""
                + safeAction + "\"}";
    }
}

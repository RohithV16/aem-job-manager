package io.github.rohithv16.aem.jobmanager.audit;

import io.github.rohithv16.aem.jobmanager.util.Json;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * F6.6: one audit record in sink-neutral form.
 *
 * <p>Carries the labels the plan requires ({@code tier}, {@code regionId}, {@code requestId}) so a
 * SIEM can attribute a record without parsing the message. There is no payload: only the audit
 * fields, never job properties.</p>
 */
public record SinkRecord(String action, String actor, String role, String jobId, String topic,
                         String outcome, String message, String remoteIp, String userAgent,
                         long durationMs, Map<String, String> metadata, long created,
                         String requestId, String tier, String regionId) {

    public static SinkRecord of(AuditEvent event, String tier, String regionId) {
        Map<String, String> metadata = event.metadata() == null ? Map.of() : event.metadata();
        return new SinkRecord(event.action(), event.actor(), event.role(), event.jobId(),
                event.topic(), event.outcome(), event.message(), event.remoteIp(), event.userAgent(),
                event.durationMs(), metadata, event.created(),
                metadata.getOrDefault("requestId", ""), tier == null ? "unknown" : tier,
                regionId == null ? "" : regionId);
    }

    /** The JSON body every non-JCR sink writes. Stable field names; additive changes only. */
    public String json() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("schemaVersion", 1);
        body.put("created", created);
        body.put("action", action);
        body.put("actor", actor);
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
        body.put("regionId", regionId);
        body.put("metadata", metadata);
        try {
            return Json.MAPPER.writeValueAsString(body);
        } catch (Exception exception) {
            // A sink must never be the reason an audit call fails. Degrade to a fixed line.
            return "{\"schemaVersion\":1,\"created\":" + created + ",\"action\":\""
                    + (action == null ? "UNKNOWN" : action.replace("\"", "")) + "\"}";
        }
    }
}

package io.github.rohithv16.aem.jobmanager.audit;

import java.util.Map;

/**
 * A single audit record. Creation time is milliseconds since the epoch.
 */
public record AuditEvent(String action, String actor, String role, String jobId, String topic,
                         String outcome, String message, String remoteIp, String userAgent,
                         long durationMs, Map<String, String> metadata, long created) {

    public static AuditEvent of(String action, String actor, String role, String jobId, String topic,
                                String outcome, String message) {
        return new AuditEvent(action, actor, role, jobId, topic, outcome, message, null, null, 0,
                Map.of(), System.currentTimeMillis());
    }
}

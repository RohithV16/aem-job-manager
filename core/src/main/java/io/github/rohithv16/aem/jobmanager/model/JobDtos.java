package io.github.rohithv16.aem.jobmanager.model;

import java.util.List;
import java.util.Map;

/**
 * Transport records for the console API. Records keep the wire format explicit and versionable.
 */
public final class JobDtos {

    private JobDtos() {
    }

    public record Topic(String topic, String label, String vendorId) {
    }

    public record Vendor(String id, String name, boolean enabled, int displayOrder,
                         String owner, String contact, int slaMinutes,
                         boolean oagEnabled, String oagBaseUrl, String oagHealthPath,
                         String oagAuthType, boolean credentialsConfigured,
                         List<String> topicPatterns) {
    }

    public record Phase(int number, String message, String detail, String status) {
    }

    public record Job(String id,
                      String topic,
                      String topicLabel,
                      String vendorId,
                      String state,
                      String created,
                      String started,
                      String finished,
                      Long durationMs,
                      String duration,
                      int progressStep,
                      int progressSteps,
                      Integer progressPercent,
                      String progressEta,
                      String queue,
                      String resultMessage,
                      int retryCount,
                      int numberOfRetries,
                      boolean terminal,
                      boolean stoppable,
                      boolean retryable,
                      boolean removable,
                      boolean requeueable,
                      List<Phase> phases,
                      List<String> progressLog,
                      Map<String, Object> properties) {
    }

    public record Summary(int total, int active, int queued, int succeeded, int failed, int stopped) {
        public static Summary empty() {
            return new Summary(0, 0, 0, 0, 0, 0);
        }
    }

    public record Pagination(int returned, int available, boolean hasMore, Integer nextCursor,
                             boolean truncated, String generatedAt) {
    }

    public record Capabilities(String role, boolean canView, boolean canStop, boolean canRetry,
                               boolean canRemove, boolean canRequeue, boolean canViewAudit,
                               boolean canPurgeAudit, boolean canViewVendors, boolean canManageVendors,
                               boolean readOnlyMode) {
        public static Capabilities none() {
            return new Capabilities("none", false, false, false, false, false, false, false, false, false, false);
        }
    }

    public record ListResponse(List<Job> jobs,
                               Summary summary,
                               Map<String, Map<String, String>> topicGroups,
                               List<Topic> topics,
                               List<Vendor> vendors,
                               List<Map<String, Object>> topicStatistics,
                               Pagination pagination,
                               List<String> warnings,
                               boolean partial,
                               List<String> validStates,
                               Capabilities capabilities,
                               String generatedAt) {
    }

    public record Stats(Map<String, Object> overall,
                        List<Map<String, Object>> topics,
                        List<Map<String, Object>> history,
                        Map<String, Object> health,
                        Capabilities capabilities,
                        String generatedAt) {
    }

    public record AuditRecord(String id, long created, String action, String actor, String role,
                              String jobId, String topic, String outcome, String message,
                              String remoteIp, String userAgent, long durationMs,
                              Map<String, String> metadata) {
    }

    public record AuditPage(List<AuditRecord> records, int total, boolean truncated) {
    }

    public record ActionRequest(String action, List<String> jobIds, String reason) {
    }

    public record ActionOutcome(String jobId, String action, String outcome, String message,
                                String newJobId, boolean verified, boolean auditRecorded) {
    }

    public record ActionResponse(List<ActionOutcome> results, boolean success, String message) {
    }

    public record Health(String status, String version, String instanceId, boolean jobManagerAvailable,
                         long uptimeMs) {
    }
}

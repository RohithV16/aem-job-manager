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

    public record Vendor(String id, String name, String owner, String contact, int slaMinutes,
                         List<String> topicPatterns) {
    }

    public record Phase(int number, String message, String detail, String status) {
    }

    public record Job(String id,
                      String topic,
                      String topicLabel,
                      String vendorId,
                      String state,
                      String slingState,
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
                      Map<String, Object> properties,
                      // Derived from JobActionPolicy. The four legacy booleans above equal
                      // allowedActions so an old client keeps working; a new client reads the
                      // reason codes instead of inferring intent from a boolean.
                      List<String> allowedActions,
                      Map<String, String> blockedReasons,
                      // F2.1 requeue lineage. All four are absent unless this job is a clone.
                      String requeuedFrom,
                      String requeuedAt,
                      String requeuedBy,
                      String rootJobId,
                      // F2.2 why-not-running. createdInstance/targetInstance are Sling's own
                      // placement facts; queueState explains what the queue is doing.
                      String createdInstance,
                      String targetInstance,
                      QueueState queueState,
                      // F2.1 reverse link: the clone this job produced, when one exists.
                      String requeuedAs,
                      // F5.6 ownership annotation (never a gate): the site that owns the topic, the
                      // owner, and whether the job has outlived that owner's SLA.
                      String site,
                      String owner,
                      boolean slaBreached) {
    }

    /**
     * The state of the queue a job sits in, phrased as "not processing now" plus a cause - never
     * as a diagnosis. A suspended queue or a topic with no consumer is an explanation, not a
     * failure the console is entitled to declare.
     */
    public record QueueState(String name,
                             boolean suspended,
                             List<String> topics,
                             long pending,
                             long active,
                             boolean noHandler,
                             String createdInstance,
                             String targetInstance,
                             int maxParallel,
                             int maxRetries,
                             long retryDelayMs,
                             String explanation) {
    }

    public record Summary(int total, int active, int queued, int succeeded, int failed, int stopped) {
        public static Summary empty() {
            return new Summary(0, 0, 0, 0, 0, 0);
        }
    }

    /**
     * @param nextCursor      deprecated integer offset, always null now. Kept because removing a
     *                        field would break an old client; new clients use {@code nextCursorToken}.
     * @param nextCursorToken F2.3 opaque keyset cursor (base64 of sort key + job id + asOf).
     * @param cursorExpired   the supplied cursor was minted for a different filter/sort (or its
     *                        sort key is no longer in the scan), so this page starts at the top.
     * @param windowSize      the number of jobs actually pulled from Sling before in-memory filters,
     *                        kept separate from {@code available} (the number that matched).
     */
    public record Pagination(int returned, int available, boolean hasMore, Integer nextCursor,
                             boolean truncated, String generatedAt, String nextCursorToken,
                             boolean cursorExpired, int windowSize) {
    }

    public record Capabilities(String role, boolean canView, boolean canStop, boolean canRetry,
                               boolean canRemove, boolean canRequeue, boolean canViewAudit,
                               boolean canPurgeAudit, boolean readOnlyMode,
                               // Effective write mode: read-only mode is on but a live break-glass
                               // elevation makes writes possible, so the flags above and this value
                               // are what every write path must consult - never readOnlyMode alone.
                               boolean writable,
                               // Phase 7 (Gap #3): the topic prefixes this caller may act on.
                               // null = unrestricted (nothing configured, or an administrator);
                               // an empty list = scoped to nothing, which denies rather than widens.
                               List<String> topicPrefixes) {

        /** The pre-scope shape: no topic rules configured means unrestricted, which is null. */
        public Capabilities(String role, boolean canView, boolean canStop, boolean canRetry,
                            boolean canRemove, boolean canRequeue, boolean canViewAudit,
                            boolean canPurgeAudit, boolean readOnlyMode, boolean writable) {
            this(role, canView, canStop, canRetry, canRemove, canRequeue, canViewAudit,
                    canPurgeAudit, readOnlyMode, writable, null);
        }

        public static Capabilities none() {
            // Nobody: the scope is closed as well, so a caller that ignores the role cannot widen it.
            return new Capabilities("none", false, false, false, false, false, false, false, false,
                    false, List.of());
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
                               String generatedAt,
                               // F2.4: when group=fingerprint, one row per distinct failure and
                               // jobs[] holds only the sample job of each issue.
                               List<Issue> issues,
                               String group,
                               // A served-but-empty answer with a reason. Null when there is nothing
                               // to explain; never an error (the request succeeded).
                               Notice notice,
                               // Per-state counts over the same window BEFORE the state filter is
                               // applied, so a chip can say how many jobs selecting it would show.
                               // `summary` stays the counts of the rows actually returned.
                               Summary stateCounts) {

        /** Additive-compatible form: a response written before notices existed. */
        public ListResponse(List<Job> jobs, Summary summary,
                            Map<String, Map<String, String>> topicGroups, List<Topic> topics,
                            List<Vendor> vendors, List<Map<String, Object>> topicStatistics,
                            Pagination pagination, List<String> warnings, boolean partial,
                            List<String> validStates, Capabilities capabilities, String generatedAt,
                            List<Issue> issues, String group) {
            this(jobs, summary, topicGroups, topics, vendors, topicStatistics, pagination, warnings,
                    partial, validStates, capabilities, generatedAt, issues, group, null,
                    Summary.empty());
        }

        /** Form used before per-state counts existed. */
        public ListResponse(List<Job> jobs, Summary summary,
                            Map<String, Map<String, String>> topicGroups, List<Topic> topics,
                            List<Vendor> vendors, List<Map<String, Object>> topicStatistics,
                            Pagination pagination, List<String> warnings, boolean partial,
                            List<String> validStates, Capabilities capabilities, String generatedAt,
                            List<Issue> issues, String group, Notice notice) {
            this(jobs, summary, topicGroups, topics, vendors, topicStatistics, pagination, warnings,
                    partial, validStates, capabilities, generatedAt, issues, group, notice,
                    Summary.empty());
        }
    }

    /**
     * A configuration fact attached to a successful response: the console answered, and the answer
     * is deliberately empty or limited. {@code code} is stable and machine-readable so the SPA can
     * offer the right next step instead of parsing prose.
     */
    public record Notice(String code, String message) {
    }

    /**
     * One clustered failure. {@code count} is how many jobs in the window share the fingerprint;
     * {@code retained} is how many of them this response could keep, so "N of M retained" is
     * readable even when the scan window truncated the group.
     */
    public record Issue(String fingerprint,
                        String topic,
                        String topicLabel,
                        int count,
                        int retained,
                        boolean truncated,
                        String firstSeen,
                        String lastSeen,
                        String sampleJobId,
                        String sampleQueue,
                        String sampleMessage) {
    }

    public record Stats(Map<String, Object> overall,
                        List<Map<String, Object>> topics,
                        List<Map<String, Object>> history,
                        Map<String, Object> health,
                        Capabilities capabilities,
                        String generatedAt) {
    }

    /**
     * One audit row.
     *
     * @param authenticatedAs F7.5: the principal the credential belongs to. Equal to
     *                        {@code effectiveUser} for an ordinary request; different when a
     *                        principal is impersonating.
     * @param effectiveUser   F7.5: the repository user the resolver ran as (the identity whose
     *                        permissions applied).
     * @param prevHash        F7.2: the previous record's hash in the same day bucket. Null on a
     *                        legacy row.
     * @param recordHash      F7.2: SHA-256 over the canonical field set. Null on a legacy row.
     * @param chainStatus     {@code CHAINED} or {@code UNCHAINED} (written before the chain existed).
     */
    public record AuditRecord(String id, long created, String action, String actor, String role,
                              String jobId, String topic, String outcome, String message,
                              String remoteIp, String userAgent, long durationMs,
                              Map<String, String> metadata,
                              String authenticatedAs, String effectiveUser,
                              String prevHash, String recordHash, String chainStatus) {

        /** Backwards-compatible shape for the pre-F7 audit record. */
        public AuditRecord(String id, long created, String action, String actor, String role,
                           String jobId, String topic, String outcome, String message,
                           String remoteIp, String userAgent, long durationMs,
                           Map<String, String> metadata) {
            this(id, created, action, actor, role, jobId, topic, outcome, message, remoteIp,
                    userAgent, durationMs, metadata, actor, actor, null, null, "UNCHAINED");
        }
    }

    public record AuditPage(List<AuditRecord> records, int total, boolean truncated) {
    }

    /**
     * F7.3: an immutable record of one purge. {@code receiptHash} is SHA-256 over the receipt's own
     * canonical fields, so a later edit to the receipt is detectable by recomputation even though
     * the node is writable by the retention user. Receipts live outside the retention tree and are
     * never purged.
     */
    public record PurgeReceipt(String id, String requestedFrom, String purgedTo, int buckets,
                               long records, String actor, String chainHead, int blocked,
                               List<String> blockedDays, String createdAt, String receiptHash) {
    }

    /** What one purge actually did, including what a hold refused. */
    public record PurgeOutcome(int buckets, long records, int blocked, List<String> blockedDays,
                               String receiptId, String receiptHash, boolean receiptWritten) {
    }

    /** One day bucket inside a chain verification report. */
    public record AuditVerifyBucket(String day, String status, int rows, int chained,
                                    int unchained, String head, String sealStatus) {
    }

    /**
     * F7.2: the result of verifying a range. {@code firstBreak} is the first divergence in storage
     * order, with the expected and actual hash so the tampering is visible, not merely asserted.
     */
    public record AuditVerify(String status, String from, String to, int buckets, int rows,
                              int chained, int unchained, String firstBreakDay,
                              Integer firstBreakIndex, String firstBreakId, String firstBreakReason,
                              String expected, String actual, String keyId, boolean productionKey,
                              List<AuditVerifyBucket> bucketList, List<String> notes,
                              String generatedAt) {
    }

    /**
     * @param dryRun    when {@code true} the request is planned only: every id is re-resolved and
     *                  judged, nothing is written and no audit record is produced.
     * @param requestId optional client-generated UUID. The applied result is stored under
     *                  {@code /var/aem-job-manager/requests/<requestId>} so a retry after a timeout
     *                  returns the first result instead of running the batch twice.
     */
    public record ActionRequest(String action, List<String> jobIds, String reason,
                                Boolean dryRun, String requestId,
                                // F2.6: ISO-8601 instant for SCHEDULE. Ignored by the four
                                // immediate actions; a SCHEDULE without it is refused.
                                String at) {

        /** Backwards-compatible shape for callers that predate dryRun/requestId/at. */
        public ActionRequest(String action, List<String> jobIds, String reason) {
            this(action, jobIds, reason, null, null, null);
        }

        /** Backwards-compatible shape for callers that predate the SCHEDULE timestamp. */
        public ActionRequest(String action, List<String> jobIds, String reason, Boolean dryRun,
                             String requestId) {
            this(action, jobIds, reason, dryRun, requestId, null);
        }

        public boolean dryRunRequested() {
            return Boolean.TRUE.equals(dryRun);
        }
    }

    public record ActionOutcome(String jobId, String action, String outcome, String message,
                                String newJobId, boolean verified, boolean auditRecorded,
                                // The JobActionPolicy reason code behind the outcome: OK when the
                                // action ran, otherwise why it was refused.
                                String reason,
                                // The state the job was in when the action was evaluated, in the
                                // normalised bucket (ACTIVE, QUEUED, FAILED, STOPPED, SUCCEEDED).
                                String previousState,
                                // The raw Sling state observed after the action, or null when it
                                // could not be observed (VANISHED, or an unreadable state).
                                String observedState,
                                // True only for STOP_REQUESTED: the stop was accepted by the job
                                // manager but the job is still ACTIVE/QUEUED, so the console must
                                // say "stop requested" and not "stopped".
                                boolean pending) {

        /** Backwards-compatible shape for the pre-F1.3 eight-field outcome. */
        public ActionOutcome(String jobId, String action, String outcome, String message,
                             String newJobId, boolean verified, boolean auditRecorded, String reason) {
            this(jobId, action, outcome, message, newJobId, verified, auditRecorded, reason,
                    null, null, false);
        }
    }

    /** One line of a dry-run plan. */
    public record ActionPlanItem(String jobId, String action, boolean allowed, String reason,
                                 String previousState, String slingState) {
    }

    /**
     * The dry-run answer to {@code POST …/api/action} with {@code "dryRun": true}.
     * {@code allowed + blocked == items.size()}.
     */
    public record ActionPlan(String action, boolean dryRun, List<ActionPlanItem> items,
                             int allowed, int blocked) {
    }

    /** Per-batch tally. {@code applied + skipped + failed == results.size()}. */
    public record ActionSummary(int applied, int skipped, int failed) {
    }

    public record ActionResponse(List<ActionOutcome> results, boolean success, String message,
                                 ActionSummary summary, boolean replayed) {

        /** Backwards-compatible shape for the pre-F1.5 envelope. */
        public ActionResponse(List<ActionOutcome> results, boolean success, String message) {
            this(results, success, message, null, false);
        }
    }

    public record Health(String status, String version, String instanceId, boolean jobManagerAvailable,
                         long uptimeMs) {
    }

    /** One entry of {@code api/scheduled.model.json} (F2.6). */
    public record ScheduledJob(String id,
                               String topic,
                               String topicLabel,
                               String nextExecution,
                               boolean suspended,
                               int scheduleCount,
                               Map<String, Object> properties,
                               boolean propertiesOmitted) {
    }

    /**
     * A quarantined failure (F2.5). The payload is bounded at capture time, so what is here is what
     * was kept: {@code propertiesOmitted} and the truncated strings are the honest record.
     */
    public record QuarantineRecord(String id,
                                   String jobId,
                                   String fingerprint,
                                   String topic,
                                   String topicLabel,
                                   String queue,
                                   String state,
                                   String slingState,
                                   String resultMessage,
                                   Map<String, Object> properties,
                                   boolean propertiesOmitted,
                                   String stack,
                                   String logTail,
                                   boolean stackTruncated,
                                   boolean logTruncated,
                                   String capturedAt,
                                   String createdInstance,
                                   String targetInstance,
                                   long sizeBytes,
                                   String redriveJobId,
                                   String redrivenAt) {
    }

    /**
     * A page of schedules plus how many were withheld as outside this console's topics. A count that
     * excludes rows must say so, or the tab looks like it lost work.
     */
    public record ScheduledPage(List<ScheduledJob> items, int filteredOut, boolean scopedToConsole) {
    }

    /**
     * The Parked list: one row per stored record, newest first.
     *
     * <p>{@code canRedrive} is the effective write verdict for the caller: it is true only when
     * the console is writable (read-only mode off, or a live break-glass elevation) <em>and</em>
     * the role may requeue. It is the same pair of checks {@code QuarantineServlet.doPost}
     * applies, so the Parked tab can render the Redrive control from the payload instead of
     * guessing from {@code /meta}.</p>
     */
    public record QuarantinePage(List<QuarantineRecord> records, int total, boolean truncated,
                                 List<String> fingerprints, String generatedAt, boolean canRedrive,
                                 int filteredOut) {

        /** Additive-compatible form: a page built before filteredOut was counted. */
        public QuarantinePage(List<QuarantineRecord> records, int total, boolean truncated,
                              List<String> fingerprints, String generatedAt, boolean canRedrive) {
            this(records, total, truncated, fingerprints, generatedAt, canRedrive, 0);
        }

        /** Additive-compatible form: a page built before the write verdict was known. */
        public QuarantinePage(List<QuarantineRecord> records, int total, boolean truncated,
                              List<String> fingerprints, String generatedAt) {
            this(records, total, truncated, fingerprints, generatedAt, false, 0);
        }

        public QuarantinePage withFilteredOut(int filteredOut) {
            return new QuarantinePage(records, total, truncated, fingerprints, generatedAt,
                    canRedrive, filteredOut);
        }

        /** The same page with the caller's redrive verdict attached. */
        public QuarantinePage withCanRedrive(boolean allowed) {
            return new QuarantinePage(records, total, truncated, fingerprints, generatedAt, allowed,
                    filteredOut);
        }
    }

    /** A legal hold (F7.3), as the Audit tab and the API report it. */
    public record LegalHoldView(String id, String scope, String from, String to, String reason,
                                String actor, String createdAt, String until, boolean active,
                                boolean indefinite, boolean blocksToday) {
    }

    /** What a redaction changed, and what it could not reach (F7.3). */
    public record RedactionResult(String id, String actor, String reason,
                                  List<String> clearedFields, boolean alreadyRedacted,
                                  boolean versioned, String versioningDetail,
                                  String irreversibilityCaveat, String redactedAt) {
    }

    /** What a redrive produced, so the caller can link to the new job (F2.5). */
    public record RedriveResponse(String quarantineId, String jobId, String topic, String outcome,
                                  String message) {
    }
}

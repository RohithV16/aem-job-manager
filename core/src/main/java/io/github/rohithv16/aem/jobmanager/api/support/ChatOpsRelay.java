package io.github.rohithv16.aem.jobmanager.api.support;

import io.github.rohithv16.aem.jobmanager.model.JobDtos;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * F8.11: the outbound notification relay.
 *
 * <p>Operator writes, background job failures and scheduled success digests are routed through
 * one outbound pipeline. The contract is intentionally one-way:</p>
 * <ul>
 *   <li><b>Outbound only.</b> There is no inbound endpoint, no command vocabulary and no code path
 *       that reads a chat message. A message may carry a console link; acting on it is an ordinary
 *       authenticated console session, not a chat command.</li>
 *   <li><b>Never blocks or fails a write.</b> {@link #afterAction} and {@link #afterOperation}
 *       enqueue the summary on a small bounded executor and catch their own failures. The write's
 *       own audit record is already written before the summary is attempted.</li>
 *   <li><b>Redacted and capped.</b> Every string in a summary passes the same redactor job detail
 *       uses, the Slack and Teams webhook URLs are OSGi properties (which may hold AEM
 *       {@code $[secret:...]} placeholders, never hardcoded here), and a hard per-interval cap
 *       refuses - and audits - any excess summary.</li>
 * </ul>
 */
public interface ChatOpsRelay {

    /** What happened to one summary. */
    enum Outcome {
        /** Accepted for asynchronous delivery. */
        QUEUED,
        /** The relay is off in configuration. */
        DISABLED,
        /** The event category is switched off in configuration; not audited. */
        FILTERED,
        /** No transport is configured for this event class. */
        NOT_CONFIGURED,
        /** The hard per-interval cap is exhausted; nothing was queued. */
        CAP_REACHED,
        /** The bounded delivery queue is full; nothing was queued. */
        QUEUE_FULL,
        /** The summary could not be built. */
        FAILED
    }

    /** The three enterprise notification classes with independent routing switches. */
    enum Category {
        /** Background job failures and failed action batches; immediate, `.txt` log attachment on email. */
        FAILURE,
        /** Operator write operations; immediate, includes actor user id and job details. */
        OPERATION,
        /** Scheduled cron digest of newly succeeded jobs; one capped notification per run. */
        SUCCESS
    }

    /** One job outcome in a summary. */
    record Item(String jobId, String topic, String outcome, String message) {
    }

    /** A redacted text file attached to failure emails. */
    record LogAttachment(String fileName, String content) {
    }

    /**
     * A transport-neutral write summary.
     *
     * @param action      the core action name (STOP, RETRY, ELEVATION, JOB_FAILED, ...)
     * @param actor       the authenticated principal, or "system" for background events
     * @param role        the resolved console role
     * @param reason      the operator reason (redacted before it leaves the instance)
     * @param summary     a one-line result (redacted)
     * @param items       up to ten per-job outcomes; the relay caps the list again
     * @param consoleUrl  absolute console link, or null when it could not be derived
     * @param category    routing class: failure, operation or success digest
     * @param details     extra redacted key/value details (user id, request id, state, topic ...)
     * @param attachments redacted `.txt` attachments for email (chat gets an inline excerpt)
     */
    record Notification(String action, String actor, String role, String reason, String summary,
                        List<Item> items, String consoleUrl, Category category,
                        Map<String, String> details, List<LogAttachment> attachments) {

        public Notification {
            items = items == null ? List.of() : List.copyOf(items);
            category = category == null ? Category.OPERATION : category;
            details = details == null ? Map.of()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(details));
            attachments = attachments == null ? List.of() : List.copyOf(attachments);
        }

        /** Backwards-compatible shape for callers that predate categories and attachments. */
        public Notification(String action, String actor, String role, String reason, String summary,
                            List<Item> items, String consoleUrl) {
            this(action, actor, role, reason, summary, items, consoleUrl, Category.OPERATION,
                    Map.of(), List.of());
        }
    }

    record Delivery(Outcome outcome, String detail, int remaining) {
    }

    /**
     * Posts a summary of an applied action batch. Must never throw.
     */
    Delivery afterAction(String action, String actor, String role, String reason,
                         JobDtos.ActionResponse response, String consoleUrl);

    /** Same as {@link #afterAction(String, String, String, String, JobDtos.ActionResponse, String)}
     * with the request correlation id included in the redacted details. */
    default Delivery afterAction(String action, String actor, String role, String reason,
                                 JobDtos.ActionResponse response, String consoleUrl,
                                 String requestId) {
        return afterAction(action, actor, role, reason, response, consoleUrl);
    }

    /**
     * Posts a summary of any other write (elevation, purge, hold, redrive,
     * attestation). Must never throw.
     */
    Delivery afterOperation(String action, String actor, String role, String reason,
                             String summary, List<Item> items, String consoleUrl);

    /**
     * Parameters for an operation summary that includes its request correlation id.
     * This avoids a parameter-heavy overload while preserving request correlation details.
     */
    record OperationParameters(String action, String actor, String role, String reason,
                               String summary, List<Item> items, String consoleUrl,
                               String requestId) {
    }

    /** Posts an operation summary with correlation details supplied as a single parameter record. */
    default Delivery afterOperation(OperationParameters parameters) {
        java.util.Objects.requireNonNull(parameters, "parameters");
        return afterOperation(parameters.action(), parameters.actor(), parameters.role(),
                parameters.reason(), parameters.summary(), parameters.items(), parameters.consoleUrl());
    }

    /**
     * Posts an immediate failure notification for a newly quarantined job failure, with a redacted
     * `.txt` log attachment built from the quarantine record. Must never throw.
     */
    Delivery afterJobFailure(JobDtos.QuarantineRecord quarantineRecord, String consoleUrl);

    /**
     * Posts one batched digest of newly succeeded jobs produced by the cron task. Must never throw.
     */
    Delivery afterSuccessDigest(List<Item> items, String consoleUrl);

    /** Health/status row: presence of configuration, counters, cap remaining. Never a URL. */
    Map<String, Object> status();
}

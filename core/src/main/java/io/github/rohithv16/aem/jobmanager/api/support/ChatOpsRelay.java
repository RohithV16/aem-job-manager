package io.github.rohithv16.aem.jobmanager.api.support;

import io.github.rohithv16.aem.jobmanager.model.JobDtos;

import java.util.List;
import java.util.Map;

/**
 * F8.11: the outbound notification relay.
 *
 * <p>After a write is applied, the console posts one redacted summary to Slack, Microsoft Teams
 * and/or email. The contract is intentionally one-way:</p>
 * <ul>
 *   <li><b>Outbound only.</b> There is no inbound endpoint, no command vocabulary and no code path
 *       that reads a chat message. A message may carry a console link; acting on it is an ordinary
 *       authenticated console session, not a chat command.</li>
 *   <li><b>Never blocks or fails a write.</b> {@link #afterAction} and {@link #afterOperation}
 *       enqueue the summary on a small bounded executor and catch their own failures. The write's
 *       own audit record is already written before the summary is attempted.</li>
 *   <li><b>Redacted and capped.</b> Every string in a summary passes the same redactor job detail
 *       uses, the Slack and Teams URLs come from deployment variables (never OSGi config), and a
 *       hard per-interval cap refuses - and audits - any excess summary.</li>
 * </ul>
 */
public interface ChatOpsRelay {

    /** What happened to one summary. */
    enum Outcome {
        /** Accepted for asynchronous delivery. */
        QUEUED,
        /** The relay is off in configuration. */
        DISABLED,
        /** No transport is configured (no Slack URL, no Teams URL, no email recipients). */
        NOT_CONFIGURED,
        /** The hard per-interval cap is exhausted; nothing was queued. */
        CAP_REACHED,
        /** The bounded delivery queue is full; nothing was queued. */
        QUEUE_FULL,
        /** The summary could not be built. */
        FAILED
    }

    /** One job outcome in a summary. */
    record Item(String jobId, String topic, String outcome, String message) {
    }

    /**
     * A transport-neutral write summary.
     *
     * @param action   the core action name (STOP, RETRY, ELEVATION, SCHEDULE_CANCEL, ...)
     * @param actor    the authenticated principal
     * @param role     the resolved console role
     * @param reason   the operator reason (redacted before it leaves the instance)
     * @param summary  a one-line result (redacted)
     * @param items    up to ten per-job outcomes; the relay caps the list again
     * @param consoleUrl absolute console link, or null when it could not be derived
     */
    record Notification(String action, String actor, String role, String reason, String summary,
                        List<Item> items, String consoleUrl) {

        public Notification {
            items = items == null ? List.of() : List.copyOf(items);
        }
    }

    record Delivery(Outcome outcome, String detail, int remaining) {
    }

    /**
     * Posts a summary of an applied action batch. Must never throw.
     */
    Delivery afterAction(String action, String actor, String role, String reason,
                         JobDtos.ActionResponse response, String consoleUrl);

    /**
     * Posts a summary of any other write (schedule cancel, elevation, purge, hold, redrive,
     * attestation). Must never throw.
     */
    Delivery afterOperation(String action, String actor, String role, String reason,
                            String summary, List<Item> items, String consoleUrl);

    /** Health/status row: presence of configuration, counters, cap remaining. Never a URL. */
    Map<String, Object> status();
}

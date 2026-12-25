package io.github.rohithv16.aem.jobmanager.api.support;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.security.Role;
import io.github.rohithv16.aem.jobmanager.security.TopicPolicy;
import io.github.rohithv16.aem.jobmanager.service.TopicCatalog;
import io.github.rohithv16.aem.jobmanager.util.JobMapper;
import org.apache.sling.event.jobs.Job;

/**
 * The single source of truth for "may this action run on this job, and if not, why not".
 *
 * <p>Three consumers exist and they used to disagree:</p>
 * <ul>
 *   <li>{@link io.github.rohithv16.aem.jobmanager.util.JobMapper} renders the per-job affordances
 *       ({@code allowedActions} and {@code blockedReasons}),</li>
 *   <li>{@link io.github.rohithv16.aem.jobmanager.service.impl.JobControlServiceImpl} refuses a write, and</li>
 *   <li>the React console decides which buttons to render.</li>
 * </ul>
 *
 * <p>Because every one of them asks this class, the button the operator can see is exactly the call
 * the endpoint will accept. The reason codes are stable strings: the UI translates them, the API
 * returns them, and nothing infers intent from a message.</p>
 *
 * <p>Order matters and is deliberate. Read-only mode is evaluated <em>before</em> the role so a
 * frozen console reports {@link #READ_ONLY} instead of blaming the operator's role - that was the
 * bug that made a read-only refusal look like a permissions problem. Role comes before the
 * per-action switches (all four are fixed {@code true} in this build), and the switches come before
 * the job's own state, because that is the order the request is actually authorized in:
 * request-level facts first, per-job facts last. The topic
 * scope ({@link #TOPIC_NOT_PERMITTED}) is a per-job fact: it needs the job's topic, so it is read
 * after the state and before the action's own rules.</p>
 */
public final class JobActionPolicy {

    private JobActionPolicy() {
    }

    /** The write actions the console exposes. */
    public enum Action {
        STOP,
        RETRY,
        REQUEUE,
        REMOVE;

        /** Parses a request value, returning {@code null} for anything unsupported. */
        public static Action parse(String value) {
            if (value == null) {
                return null;
            }
            try {
                return valueOf(value.trim().toUpperCase(java.util.Locale.ROOT));
            } catch (IllegalArgumentException exception) {
                return null;
            }
        }
    }

    /** Allowed. */
    public static final String OK = "OK";
    /** The job's state does not permit the action (stop needs ACTIVE/QUEUED, retry FAILED/STOPPED). */
    public static final String STATE_NOT_STOPPABLE = "STATE_NOT_STOPPABLE";
    /** The topic is a platform topic and {@code allowOotbOperations} is false. */
    public static final String OOTB_PROTECTED = "OOTB_PROTECTED";
    /** The console is frozen for everyone; nobody may write, whatever their role. */
    public static final String READ_ONLY = "READ_ONLY";
    /** The role is below the level the action requires. */
    public static final String ROLE_TOO_LOW = "ROLE_TOO_LOW";
    /** Remove/Requeue need a finished job and this one is still active or queued. */
    public static final String TERMINAL = "TERMINAL";
    /** The retry budget is spent, or Sling already gave the job up. */
    public static final String RETRIES_EXHAUSTED = "RETRIES_EXHAUSTED";
    /** The Sling state could not be read, so no action may be offered on it. */
    public static final String UNKNOWN_STATE = "UNKNOWN_STATE";
    /**
     * The per-action switch ({@code allowStop}, ...) is off for this console. The four switches are
     * fixed {@code true} and not exposed as OSGi configuration in this build, so the code remains
     * unreachable unless the implementation changes; the reason code is kept stable for callers.
     */
    public static final String ACTION_DISABLED = "ACTION_DISABLED";
    /** The id in a plan or apply request no longer resolves to a job (or is not visible here). */
    public static final String NOT_FOUND = "NOT_FOUND";
    /**
     * The job already SUCCEEDED and {@code allowRerun} is off. Cloning it would repeat whatever
     * side effects the first run had, so it is refused rather than silently re-executed.
     */
    public static final String RERUN_NOT_ALLOWED = "RERUN_NOT_ALLOWED";
    /** The job's queue is suspended, so a clone would sit in a queue that is not processing now. */
    public static final String QUEUE_SUSPENDED = "QUEUE_SUSPENDED";
    /**
     * Phase 7 (Gap #3): the job's topic is outside the caller's configured topic scope. The caller
     * may hold the operator role globally; their team simply does not own this topic.
     */
    public static final String TOPIC_NOT_PERMITTED = "TOPIC_NOT_PERMITTED";

    /** One action's verdict. {@code reason} is {@link #OK} when {@code allowed}. */
    public record Decision(Action action, boolean allowed, String reason) {

        public static Decision allow(Action action) {
            return new Decision(action, true, OK);
        }

        public static Decision deny(Action action, String reason) {
            return new Decision(action, false, reason);
        }
    }

    /**
     * Request-level gate: write mode, role and the per-action switches (fixed {@code true} in this
     * build). It does not look at a job, so it can answer before any job is resolved and so the
     * write path can map the reason to an HTTP code (403 with {@link #READ_ONLY} rather than a
     * generic {@code FORBIDDEN}).
     */
    public static Decision gate(Action action, JobDtos.Capabilities capabilities, JobManagerSettings settings) {
        if (capabilities == null) {
            // Fail closed. A caller with no capabilities is nobody in particular, and "nobody" may
            // not write: skipping the gate here reported every action as allowed.
            return Decision.deny(action, ROLE_TOO_LOW);
        }
        // Read-only first: a frozen console must never report ROLE_TOO_LOW to an operator.
        if (!capabilities.writable()) {
            return Decision.deny(action, READ_ONLY);
        }
        if (!roleAllows(capabilities.role(), action)) {
            return Decision.deny(action, ROLE_TOO_LOW);
        }
        if (settings != null && !enabled(settings, action)) {
            return Decision.deny(action, ACTION_DISABLED);
        }
        return Decision.allow(action);
    }

    /** Every action's verdict for one job, in {@link Action} order. */
    public static java.util.Map<Action, Decision> decide(Job job, JobDtos.Capabilities capabilities,
                                                         TopicCatalog catalog, JobManagerSettings settings) {
        return decide(job, capabilities, catalog, settings, false);
    }

    /** Every action's verdict for one job, with the queue's suspension state factored into REQUEUE. */
    public static java.util.Map<Action, Decision> decide(Job job, JobDtos.Capabilities capabilities,
                                                         TopicCatalog catalog, JobManagerSettings settings,
                                                         boolean queueSuspended) {
        java.util.EnumMap<Action, Decision> decisions = new java.util.EnumMap<>(Action.class);
        for (Action action : Action.values()) {
            decisions.put(action, decide(action, job, capabilities, catalog, settings, queueSuspended));
        }
        return java.util.Collections.unmodifiableMap(decisions);
    }

    /** One action's verdict for one job: the request-level gate, then the job's own facts. */
    public static Decision decide(Action action, Job job, JobDtos.Capabilities capabilities,
                                  TopicCatalog catalog, JobManagerSettings settings) {
        return decide(action, job, capabilities, catalog, settings, false);
    }

    /**
     * @param queueSuspended whether the queue the job sits in is suspended. It only narrows REQUEUE:
     *                       cloning into a paused queue would produce a clone that is not processing
     *                       now, which the console would then have to explain again.
     */
    public static Decision decide(Action action, Job job, JobDtos.Capabilities capabilities,
                                  TopicCatalog catalog, JobManagerSettings settings,
                                  boolean queueSuspended) {
        Decision gate = gate(action, capabilities, settings);
        if (!gate.allowed()) {
            return gate;
        }
        if (job == null) {
            throw new IllegalArgumentException("A job is required to decide a job action.");
        }
        String rawState = JobMapper.rawState(job);
        // A state the console could not read is not evidence of anything - not of failure, and not
        // of finished-ness - so no action may be derived from it.
        if ("UNKNOWN".equals(rawState)) {
            return Decision.deny(action, UNKNOWN_STATE);
        }
        Decision scope = scopeDecision(action, job, capabilities, catalog, settings);
        if (scope != null) {
            return scope;
        }
        return decideAction(action, job, rawState, settings, queueSuspended);
    }

    private static Decision scopeDecision(Action action, Job job,
                                          JobDtos.Capabilities capabilities,
                                          TopicCatalog catalog, JobManagerSettings settings) {
        // Phase 7 (Gap #3): topic scope. It sits here, inside the one decision path, so the button
        // the console renders, the DTO's allowedActions and the write endpoint's refusal cannot
        // disagree. A null list is "unrestricted"; an empty one is "scoped to nothing" and denies.
        if (capabilities == null || !TopicPolicy.allows(capabilities.topicPrefixes(), job.getTopic())) {
            return Decision.deny(action, TOPIC_NOT_PERMITTED);
        }
        if (settings != null && !settings.allowOotbOperations()
                && catalog != null && !catalog.isCustom(job.getTopic())) {
            return Decision.deny(action, OOTB_PROTECTED);
        }
        return null;
    }

    private static Decision decideAction(Action action, Job job, String rawState,
                                         JobManagerSettings settings, boolean queueSuspended) {
        return switch (action) {
            case STOP -> decideStop(action, rawState);
            case RETRY -> decideRetry(action, job, rawState);
            case REMOVE -> decideRemove(action, job);
            case REQUEUE -> decideRequeue(action, job, settings, queueSuspended);
        };
    }

    private static Decision decideStop(Action action, String rawState) {
        return "ACTIVE".equals(rawState) || "QUEUED".equals(rawState)
                ? Decision.allow(action)
                : Decision.deny(action, STATE_NOT_STOPPABLE);
    }

    private static Decision decideRetry(Action action, Job job, String rawState) {
        String bucket = JobMapper.state(job);
        if (!"FAILED".equals(bucket) && !"STOPPED".equals(bucket)) {
            return Decision.deny(action, STATE_NOT_STOPPABLE);
        }
        // GIVEN_UP is Sling saying the retry budget is gone, even if the counters look odd.
        if ("GIVEN_UP".equals(rawState) || job.getRetryCount() >= job.getNumberOfRetries()) {
            return Decision.deny(action, RETRIES_EXHAUSTED);
        }
        return Decision.allow(action);
    }

    private static Decision decideRemove(Action action, Job job) {
        return JobMapper.terminal(job)
                ? Decision.allow(action)
                : Decision.deny(action, TERMINAL);
    }

    private static Decision decideRequeue(Action action, Job job,
                                          JobManagerSettings settings, boolean queueSuspended) {
        if (!JobMapper.terminal(job)) {
            return Decision.deny(action, TERMINAL);
        }
        // A clone of a job that already succeeded re-runs its side effects; that needs the
        // separate RERUN switch, not the ordinary requeue affordance.
        if (settings != null && !settings.allowRerun()
                && "SUCCEEDED".equals(JobMapper.state(job))) {
            return Decision.deny(action, RERUN_NOT_ALLOWED);
        }
        if (queueSuspended) {
            return Decision.deny(action, QUEUE_SUSPENDED);
        }
        return Decision.allow(action);
    }

    /** The operator-facing sentence for a verdict, kept next to the codes so they cannot drift. */
    public static String message(Decision decision) {
        String verb = decision.action().name().toLowerCase(java.util.Locale.ROOT);
        return switch (decision.reason()) {
            case READ_ONLY -> "The console is in read-only mode. Turn off read-only mode in the "
                    + "AEM Job Manager configuration to allow write actions.";
            case ROLE_TOO_LOW -> "Your role does not allow " + verb + " on jobs.";
            case ACTION_DISABLED -> "This console does not allow " + verb + " on jobs; the action is "
                    + "disabled in this console build.";
            case OOTB_PROTECTED -> "Operations on out-of-the-box jobs are disabled.";
            case UNKNOWN_STATE -> "The job's state cannot be read, so " + verb + " is not available for it.";
            case TERMINAL -> decision.action() == Action.REMOVE
                    ? "Active or queued jobs must be stopped before they can be removed."
                    : "Only finished jobs can be requeued. Stop an active job first.";
            case RETRIES_EXHAUSTED -> "The job has used every retry it was allowed, so retry is no "
                    + "longer available; requeue it instead.";
            case STATE_NOT_STOPPABLE -> decision.action() == Action.STOP
                    ? "Only active or queued jobs can be stopped."
                    : "Only failed or stopped jobs can be retried.";
            case NOT_FOUND -> "The job is no longer available.";
            case RERUN_NOT_ALLOWED -> "This job already succeeded. Re-running it would repeat its side "
                    + "effects, which this console only allows when re-runs are explicitly enabled.";
            case QUEUE_SUSPENDED -> "The job's queue is suspended, so a new clone would not be "
                    + "processed now. Resume the queue first.";
            case TOPIC_NOT_PERMITTED -> "Your team is not scoped to the topic of this job, so "
                    + verb + " is not available.";
            default -> "The action is not available for this job.";
        };
    }

    /** The minimum role an action needs. Remove edits history, so it is administrator-only. */
    private static boolean roleAllows(String roleId, Action action) {
        Role role = Role.NONE;
        if (roleId != null) {
            for (Role candidate : Role.values()) {
                if (candidate.id().equalsIgnoreCase(roleId)) {
                    role = candidate;
                    break;
                }
            }
        }
        return role.atLeast(action == Action.REMOVE ? Role.ADMIN : Role.OPERATOR);
    }

    private static boolean enabled(JobManagerSettings settings, Action action) {
        return switch (action) {
            case STOP -> settings.allowStop();
            case RETRY -> settings.allowRetry();
            case REMOVE -> settings.allowRemove();
            case REQUEUE -> settings.allowRequeue();
        };
    }
}

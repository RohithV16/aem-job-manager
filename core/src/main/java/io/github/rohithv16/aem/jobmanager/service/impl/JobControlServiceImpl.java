package io.github.rohithv16.aem.jobmanager.service.impl;

import io.github.rohithv16.aem.jobmanager.service.ActionRequestStore;
import io.github.rohithv16.aem.jobmanager.service.JobControlService;
import io.github.rohithv16.aem.jobmanager.service.JobLineage;
import io.github.rohithv16.aem.jobmanager.service.QueueInspector;
import io.github.rohithv16.aem.jobmanager.service.TopicCatalog;

import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.security.ElevationService;
import io.github.rohithv16.aem.jobmanager.security.TopicPolicy;
import io.github.rohithv16.aem.jobmanager.api.support.JobActionPolicy;
import io.github.rohithv16.aem.jobmanager.audit.AuditEvent;
import io.github.rohithv16.aem.jobmanager.audit.AuditService;
import io.github.rohithv16.aem.jobmanager.config.AemRepositoryPaths;
import io.github.rohithv16.aem.jobmanager.config.InstanceId;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.util.JobMapper;
import io.github.rohithv16.aem.jobmanager.util.Json;
import org.apache.sling.api.resource.PersistenceException;
import org.apache.sling.api.resource.Resource;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.apache.sling.event.jobs.Job;
import org.apache.sling.event.jobs.JobManager;
import org.apache.sling.settings.SlingSettingsService;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/**
 * Executes stop/retry/remove/requeue with per-job conflict handling and audit.
 *
 * <p>Two properties are load-bearing and must not be relaxed:</p>
 * <ul>
 *   <li><b>Every outcome is observed, not assumed.</b> {@code stopJobById} returns nothing, so the
 *       stop path re-reads the job and reports what Sling actually says: {@code STOPPED},
 *       {@code CANCELLED_OTHER} (terminal, but not through our stop), {@code STOP_REQUESTED}
 *       (still active after the observation window) or {@code VANISHED} (the job disappeared).
 *       A job that is gone is never reported as stopped, and {@code removeJobById} is never used
 *       as a fallback - it un-persists a job that keeps processing.</li>
 *   <li><b>Plan, then apply.</b> {@link #plan} resolves every id and answers the policy matrix
 *       without writing anything; {@link #execute} re-checks the policy and the read-only switch
 *       for every item, so a plan made before a configuration change cannot be applied silently.</li>
 * </ul>
 */
@Component(service = JobControlService.class, immediate = true)
public class JobControlServiceImpl implements JobControlService {

    private static final Logger LOG = LoggerFactory.getLogger(JobControlServiceImpl.class);

    private static final String OUTCOME_ERROR = "ERROR";
    private static final String OUTCOME_FORBIDDEN = "FORBIDDEN";
    private static final String OUTCOME_NOT_FOUND = "NOT_FOUND";
    private static final String KEY_POLICY_REASON = "policyReason";
    private static final String ACTION_REQUEUE = "REQUEUE";
    private static final String KEY_ROOT_JOB_ID = "rootJobId";

    /** Outcomes where our call took effect (or was accepted) and the job is accounted for. */
    private static final Set<String> APPLIED = Set.of(
            "STOPPED", "CANCELLED_OTHER", "RETRIED", "REMOVED", "REQUEUED",
            "ALREADY_REQUEUED",
            // an item that an interrupted earlier attempt of the same request already applied.
            // It is a success for the retry (nothing was executed twice), not a skip.
            "ALREADY_APPLIED");
    /**
     * STOP_REQUESTED is deliberately NOT in APPLIED: Sling's stopJobById is local to one JVM and
     * cooperative, so an unacknowledged stop has not been proven. The batch requestId still stores
     * the completed response (operators retry with a new requestId); the outcome carries
     * pending=true for HTTP 202 and cooperative messaging.
     */
    private static final Set<String> SKIPPED = Set.of(
            OUTCOME_NOT_FOUND, "VANISHED", OUTCOME_FORBIDDEN, "CONFLICT");
    /** How long a stop is observed before the outcome is downgraded to STOP_REQUESTED. */
    static final long STOP_OBSERVE_MS = 500L;
    private static final long STOP_POLL_MS = 25L;
    /** How long a crashed requeue claim stays before it can be reclaimed by another pod. */
    private static final long REQUEUE_CLAIM_STALE_MS = 120_000L;

    private static final Pattern REQUEST_ID = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

    @Reference
    private JobManager jobManager;

    @Reference
    private JobManagerSettings settings;

    @Reference
    private TopicCatalog catalog;

    @Reference
    private AuditService audit;

    @Reference
    private ActionRequestStore requestStore;

    @Reference
    private QueueInspector queueInspector;

    @Reference
    private JobLineage lineage;

    /** Optional so the executor still works in a unit test that does not model elevation. */
    @Reference
    private ElevationService elevation;

    /** Used for the cluster-wide requeue claim under {@link AemRepositoryPaths#REQUESTS_PATH}. */
    @Reference
    private ResourceResolverFactory resolverFactory;

    /** Used to detect a STOP aimed at a job pinned to another cluster instance. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL)
    private SlingSettingsService slingSettings;

    // --- plan -----------------------------------------------------------------------------------

    /**
     * Resolves every id and evaluates the same matrix the apply path will use. Nothing is written:
     * no audit record, no job mutation, no idempotency entry.
     *
     * <p>The request-level gate (read-only mode, role, per-action switch) is not thrown here; it is
     * reported per item. That is the point of a plan: it shows that the console is in read-only
     * mode instead of failing the call that was supposed to explain it.</p>
     */
    @Override
    public JobDtos.ActionPlan plan(JobDtos.ActionRequest request, JobDtos.Capabilities capabilities) {
        JobActionPolicy.Action action = requireAction(request);
        String jobId = requireSingleJob(request);
        Job job = jobManager.getJobById(jobId);
        // A scoped caller must not be able to probe another team's job through the reason code
        // or the state fields a plan reports: an out-of-scope job is indistinguishable from a
        // missing one (NOT_FOUND with no state), exactly as the detail read does.
        boolean outOfScope = capabilities != null
                && !TopicPolicy.allows(capabilities.topicPrefixes(), job == null ? null : job.getTopic());
        JobDtos.ActionPlanItem item;
        if (job == null || catalog.isHidden(job.getTopic()) || outOfScope) {
            item = new JobDtos.ActionPlanItem(jobId, action.name(), false,
                    JobActionPolicy.NOT_FOUND, null, null);
        } else {
            JobActionPolicy.Decision decision = JobActionPolicy.decide(action, job, capabilities,
                    catalog, settings, suspended(job));
            item = new JobDtos.ActionPlanItem(jobId, action.name(), decision.allowed(),
                    decision.reason(), JobMapper.state(job), JobMapper.rawState(job));
        }
        int allowed = item.allowed() ? 1 : 0;
        return new JobDtos.ActionPlan(action.name(), true, List.of(item), allowed, 1 - allowed);
    }

    // --- apply ----------------------------------------------------------------------------------

    @Override
    public JobDtos.ActionResponse execute(JobDtos.ActionRequest request, JobDtos.Capabilities capabilities,
                                          AuditContext context) {
        JobActionPolicy.Action action = requireAction(request);
        if (request.dryRunRequested()) {
            throw ApiException.badRequest("A dry-run request is planned, not applied.");
        }
        // Request-level gate, evaluated before any job is read: write mode, then role, then the
        // per-action switch. The refusal carries the matrix reason code (READ_ONLY, ROLE_TOO_LOW,
        // ACTION_DISABLED) so a client can tell "the console is frozen" from "your role is too low"
        // without parsing an English sentence.
        JobActionPolicy.Decision gate = JobActionPolicy.gate(action, capabilities, settings);
        if (!gate.allowed()) {
            Map<String, String> metadata = elevationMetadata(Map.of(KEY_POLICY_REASON, gate.reason()), context.user());
            withRequest(metadata, context);
            audit.append(new AuditEvent(action.name(), context.user(), context.role(), null, null,
                    OUTCOME_FORBIDDEN, JobActionPolicy.message(gate), context.remoteIp(),
                    context.userAgent(), 0, metadata, System.currentTimeMillis()));
            throw new ApiException(403, gate.reason(), JobActionPolicy.message(gate));
        }
        List<String> jobIds = List.of(requireSingleJob(request));
        String reason = request.reason() == null ? "" : request.reason().trim();
        if (settings.requireReason() && reason.length() < settings.minReasonLength()) {
            throw ApiException.badRequest("A reason of at least " + settings.minReasonLength()
                    + " characters is required for this action.");
        }

        String requestId = requestId(request.requestId());
        String fingerprint = fingerprint(action, jobIds, reason, context.user(), capabilities);
        // Items an earlier, interrupted attempt of this same request already applied. A stale claim
        // is re-claimed in place and carries these markers, so a retry never re-executes a stop or
        // a requeue that already happened. The JCR store combines claim + applied read in one
        // resolver session; the interface methods remain the fallback for other implementations.
        Set<String> alreadyApplied = Set.of();
        String owner = null;
        if (requestId != null) {
            if (requestStore instanceof ActionRequestStoreImpl impl) {
                ActionRequestStoreImpl.ClaimAttempt attempt;
                try {
                    attempt = impl.claimAndReadApplied(requestId, fingerprint, action.name(),
                            context.user(), jobIds.size());
                } catch (RuntimeException exception) {
                    LOG.warn("Action request store unavailable for {}", requestId, exception);
                    throw new ApiException(503, "REQUEST_STORE_UNAVAILABLE",
                            "The request could not be recorded, so the action was not executed.");
                }
                if (!attempt.claimed()) {
                    return replayOrRefuse(requestId, fingerprint);
                }
                owner = attempt.owner();
                alreadyApplied = attempt.applied();
            } else {
            ActionRequestStore.Entry prior = requestStore.find(requestId);
            boolean claimed;
            try {
                    claimed = requestStore.claim(requestId, fingerprint, action.name(),
                            context.user(), jobIds.size());
            } catch (RuntimeException exception) {
                // Fail closed: without the claim we cannot prove we have not already run this batch.
                LOG.warn("Action request store unavailable for {}", requestId, exception);
                throw new ApiException(503, "REQUEST_STORE_UNAVAILABLE",
                        "The request could not be recorded, so the action was not executed.");
            }
            if (!claimed) {
                return replayOrRefuse(requestId, fingerprint);
            }
            try {
                alreadyApplied = requestStore.applied(requestId);
            } catch (RuntimeException exception) {
                LOG.warn("Action request store unavailable while reading applied markers for {}",
                        requestId, exception);
                if (prior == null) {
                    // A fresh claim has no prior execution to protect: release it so the retry does
                    // not sit behind a dead IN_PROGRESS claim for the stale window.
                    requestStore.abandon(requestId);
                } else {
                    // A reclaimed claim may already carry applied markers: keep the evidence and
                    // let the fail-closed incomplete state refuse an unproven replay.
                    requestStore.markIncomplete(requestId);
                }
                throw new ApiException(503, "REQUEST_STORE_UNAVAILABLE",
                        "The request progress could not be read, so the action was not executed.");
            }
        }
        }
        AtomicBoolean mutated = new AtomicBoolean();
        ApplyResult result;
        try {
            result = apply(
                    new ApplySpec(action, jobIds, reason, requestId, owner, alreadyApplied, mutated),
                    capabilities, context);
        } catch (RuntimeException exception) {
            if (requestId != null && !(exception instanceof AppliedProgressUnavailableException)) {
                // Never delete a claim once something may have been applied: keeping
                // INCOMPLETE plus the per-job markers is what makes a retry fail closed.
                boolean abandon = !mutated.get() && alreadyApplied.isEmpty();
                recordRequestFailureState(requestId, owner, abandon, exception);
            }
            throw exception;
        }
        if (requestId != null && !result.completed()) {
            boolean stored;
            try {
                if (requestStore instanceof ActionRequestStoreImpl impl && owner != null) {
                    stored = impl.completeWithMarker(requestId, owner, null, result.response());
                } else {
                    stored = requestStore.complete(requestId, result.response());
                }
            } catch (RuntimeException exception) {
                ApiException failure = requestCompletionFailure();
                failure.addSuppressed(exception);
                recordRequestFailureState(requestId, owner, false, failure);
                throw failure;
            }
            if (!stored) {
                // The batch was applied but its result was not stored. Reporting success would leave an
                // IN_PROGRESS claim that is later reclaimed and replayed as if nothing had run, so the
                // claim is marked incomplete and the caller is told to retry. The claim and its per-job
                // markers are kept: a retry of the same id must skip the jobs that already ran instead of
                // repeating them. The audit records above already describe what happened.
                ApiException failure = requestCompletionFailure();
                recordRequestFailureState(requestId, owner, false, failure);
                throw failure;
            }
        }
        return result.response();
    }

    private static ApiException requestCompletionFailure() {
        return new ApiException(503, "REQUEST_STORE_UNAVAILABLE",
                "The action was applied but its result could not be recorded. Retry with the "
                        + "same requestId: jobs that already ran will be skipped, not repeated.");
    }

    private JobDtos.ActionResponse replayOrRefuse(String requestId, String fingerprint) {
        ActionRequestStore.Entry entry = requestStore.find(requestId);
        if (entry != null && entry.fingerprint() != null && !entry.fingerprint().equals(fingerprint)) {
            throw new ApiException(409, "REQUEST_ID_REUSED",
                    "This requestId was already used for a different action or set of jobs.");
        }
        if (entry != null && entry.response() != null) {
            JobDtos.ActionResponse stored = entry.response();
            return new JobDtos.ActionResponse(stored.results(), stored.success(), stored.message(),
                    stored.summary(), true);
        }
        if (entry != null && ActionRequestStore.STATUS_INCOMPLETE.equals(entry.status())) {
            // The action ran, but its applied marker could not be recorded, so there is no proof
            // of what executed. Fail closed: never replay, never execute the action a second time.
            throw new ApiException(409, "REQUEST_APPLIED_UNRECORDED",
                    "This request already ran, but its progress could not be recorded, so it cannot "
                            + "be replayed safely and the action will not be executed again. Check "
                            + "the job state, then use a new requestId to apply the action again.");
        }
        if (entry == null) {
            // claim() returned false without leaving a record: the store is unavailable, not busy.
            throw new ApiException(503, "REQUEST_STORE_UNAVAILABLE",
                    "The request could not be recorded, so the action was not executed.");
        }
        throw new ApiException(409, "REQUEST_IN_PROGRESS",
                "An identical request is still being applied; retry once it completes.");
    }

    private record ApplySpec(JobActionPolicy.Action action, List<String> jobIds, String reason,
                             String requestId, String owner, Set<String> alreadyApplied,
                             AtomicBoolean mutated) {
    }

    /** An applied response plus whether its applied marker and result were already committed. */
    private record ApplyResult(JobDtos.ActionResponse response, boolean completed) {
    }

    private ApplyResult apply(ApplySpec spec, JobDtos.Capabilities capabilities,
                                         AuditContext context) {
        // STOP is a request, not a transition: issue it, then observe the single job. Its markers
        // are written by recordStopMarkers only for actually observed outcomes, so a single commit
            // with the response is not applicable here.
        if (spec.action() == JobActionPolicy.Action.STOP) {
            return new ApplyResult(summarize(stopBatch(spec.jobIds(), spec.reason(), capabilities,
                    context, spec.requestId(), spec.alreadyApplied(), spec.owner(),
                    spec.mutated())), false);
        }
        String jobId = spec.jobIds().get(0);
        JobDtos.ActionOutcome outcome;
        if (spec.alreadyApplied().contains(jobId)) {
            outcome = alreadyAppliedOutcome(spec.action(), jobId, spec.reason(), context);
        } else {
            outcome = executeOne(spec.action(), jobId, spec.reason(), capabilities,
                    context, spec.mutated());
        }
        JobDtos.ActionResponse response = summarize(List.of(outcome));
        if (APPLIED.contains(outcome.outcome())) {
            // An applied outcome (including an earlier attempt's marker) must never let a marker
            // failure fall back to abandon(): keep the claim as INCOMPLETE instead.
            spec.mutated().set(true);
        }
        if (spec.requestId() != null && APPLIED.contains(outcome.outcome())) {
            // Single-job actions collapse markApplied + complete into one commit so a crash can
                // never leave the mutation applied with no durable marker.
            if (spec.owner() != null && requestStore instanceof ActionRequestStoreImpl impl) {
                if (impl.completeWithMarker(spec.requestId(), spec.owner(), jobId, response)) {
                    return new ApplyResult(response, true);
                }
                // Either the commit failed or our claim was stolen: do not fall back to separate
                // markApplied/complete writes that could append markers to the winner's claim.
                ApiException failure = new AppliedProgressUnavailableException(
                        "The action was applied but its progress could not be recorded, so the "
                                + "same requestId will not be replayed. Check the job state before "
                                + "applying the action again with a new requestId.");
                recordRequestFailureState(spec.requestId(), spec.owner(), false, failure);
                throw failure;
            }
            recordAppliedOrFail(spec.requestId(), jobId, spec.owner());
        }
        return new ApplyResult(response, false);
    }

    /** The tally + message for a finished action. */
    private JobDtos.ActionResponse summarize(List<JobDtos.ActionOutcome> results) {
        int applied = 0;
        int skipped = 0;
        int failed = 0;
        boolean pending = false;
        for (JobDtos.ActionOutcome result : results) {
            if (APPLIED.contains(result.outcome())) {
                applied++;
            } else if (SKIPPED.contains(result.outcome())) {
                skipped++;
            } else {
                failed++;
            }
            pending |= result.pending();
        }
        boolean success = applied == results.size();
        String message;
        if (success) {
            message = successMessage(applied, results, pending);
        } else if (pending && applied == 0) {
            long count = countPending(results);
            // Surface a remote-instance stop warning instead of hiding it behind a generic
                    // "still pending" sentence.
            String detail = results.stream().map(JobDtos.ActionOutcome::message)
                    .filter(text -> text != null && text.contains("assigned to instance"))
                    .findFirst().orElse(null);
            message = detail != null ? detail
                    : count + " stop request" + plural(count) + " still pending; the consumer "
                            + "has not acknowledged it yet. Retry with a new requestId if the job is "
                            + "still active.";
        } else {
            message = partialMessage(applied, results.size(), skipped, failed);
        }
        return new JobDtos.ActionResponse(List.copyOf(results), success, message,
                new JobDtos.ActionSummary(applied, skipped, failed), false);
    }

    private static String successMessage(int applied, List<JobDtos.ActionOutcome> results,
            boolean pending) {
        String base = applied + " job" + plural(applied) + " updated.";
        if (!pending) {
            return base;
        }
        long count = countPending(results);
        return base + " " + count + " stop request" + plural(count) + " still pending.";
    }

    private static String partialMessage(int applied, int total, int skipped, int failed) {
        StringBuilder message = new StringBuilder();
        message.append(applied).append(" of ").append(total).append(" job").append(plural(total))
                .append(" updated");
        if (skipped > 0) {
            message.append(", ").append(skipped).append(" skipped");
        }
        if (failed > 0) {
            message.append(", ").append(failed).append(" failed");
        }
        return message.append('.').toString();
    }

    private static String plural(long count) {
        return count == 1 ? "" : "s";
    }

    /**
     * Persists one applied-item marker. A false return means the retry record is incomplete, so the
     * batch stops immediately and the request fails with 503 instead of executing more items whose
     * markers would also be missing.
     */
    private void recordAppliedOrFail(String requestId, String jobId, String owner) {
        boolean marked = requestStore instanceof ActionRequestStoreImpl impl && owner != null
                ? impl.markAppliedOwned(requestId, jobId, owner)
                : requestStore.markApplied(requestId, jobId);
        if (marked) {
            return;
        }
        ApiException failure = new AppliedProgressUnavailableException(
                "The action was applied but its progress could not be recorded, so the same "
                        + "requestId will not be replayed. Check the job state before applying the "
                        + "action again with a new requestId.");
        recordRequestFailureState(requestId, owner, false, failure);
        throw failure;
    }

    /** Marks an applied-progress failure whose INCOMPLETE state was already recorded once. */
    private static final class AppliedProgressUnavailableException extends ApiException {
        private AppliedProgressUnavailableException(String message) {
            super(503, "REQUEST_STORE_UNAVAILABLE", message);
        }
    }

    /**
     * Best-effort status update that never masks the original failure or touches a claim whose
     * stored owner differs at read time.
     */
    private void recordRequestFailureState(String requestId, String owner, boolean abandon,
                                           RuntimeException original) {
        try {
            if (requestStore instanceof ActionRequestStoreImpl impl && owner != null) {
                if (abandon) {
                    impl.abandonOwned(requestId, owner);
                } else {
                    impl.markIncompleteOwned(requestId, owner);
                }
            } else if (abandon) {
                requestStore.abandon(requestId);
            } else {
                requestStore.markIncomplete(requestId);
            }
        } catch (RuntimeException updateFailure) {
            original.addSuppressed(updateFailure);
            LOG.warn("Unable to record the failure state of action request {}", requestId,
                    updateFailure);
        }
    }

    /**
     * An item this request already applied on an earlier attempt. It is reported as applied and
     * audited, but nothing is executed again.
     */
    private JobDtos.ActionOutcome alreadyAppliedOutcome(JobActionPolicy.Action action, String jobId,
                                                        String reason, AuditContext context) {
        return finish(action.name(), jobId, null, "ALREADY_APPLIED",
                "This job was already updated by an earlier attempt of the same request; it was not "
                        + "executed again.", null, true, reason, context, System.currentTimeMillis());
    }

    private static long countPending(List<JobDtos.ActionOutcome> results) {
        return results.stream().filter(JobDtos.ActionOutcome::pending).count();
    }

    private JobDtos.ActionOutcome executeOne(JobActionPolicy.Action action, String jobId, String reason,
                                             JobDtos.Capabilities capabilities, AuditContext context,
                                             AtomicBoolean mutated) {
        long started = System.currentTimeMillis();
        Job job = null;
        try {
            Prepared prepared = prepare(action, jobId, reason, capabilities, context, started);
            if (prepared.outcome() != null) {
                return prepared.outcome();
            }
            job = prepared.job();
            return switch (action) {
                case STOP -> throw new IllegalStateException("STOP is executed as a batch.");
                case RETRY -> retry(job, reason, context, started, mutated);
                case REMOVE -> remove(job, reason, context, started, mutated);
                case REQUEUE -> requeue(job, reason, context, started, mutated);
            };
        } catch (ApiException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            LOG.warn("Job action {} failed for {}", action, jobId, exception);
            return finish(action.name(), jobId, job, OUTCOME_ERROR, safeMessage(), null, false, reason,
                    context, started);
        }
    }

    /**
     * Resolves one id and applies the same three checks the apply path has always used: the job
     * exists and is visible, the policy matrix allows the action, and the INTENT audit record is
     * written before anything is mutated. A non-null outcome means "stop here, this is the answer".
     */
    private Prepared prepare(JobActionPolicy.Action action, String jobId, String reason,
                             JobDtos.Capabilities capabilities, AuditContext context, long started) {
        if (!JobIds.isValid(jobId)) {
            throw new ApiException(400, "INVALID_JOB_ID", "The job id is not valid.");
        }
        // Ids go stale the instant a list renders: re-resolve, never trust the cached row.
        Job job = jobManager.getJobById(jobId);
        if (job == null) {
            return new Prepared(null, finish(action.name(), jobId, null, OUTCOME_NOT_FOUND,
                    "The job is no longer available.", null, false, reason, context, started,
                    JobActionPolicy.NOT_FOUND, null, false));
        }
        // A scoped caller must not be able to probe another team's job through its existence, state
        // or message: an out-of-scope job is indistinguishable from a missing one, as in plan().
        boolean outOfScope = capabilities != null
                && !TopicPolicy.allows(capabilities.topicPrefixes(), job.getTopic());
        if (catalog.isHidden(job.getTopic()) || outOfScope) {
            return new Prepared(null, finish(action.name(), jobId, null, OUTCOME_NOT_FOUND,
                    "The job is not available in this console.", null, false, reason, context,
                    started, JobActionPolicy.NOT_FOUND, null, false));
        }
        // Same matrix the DTO used to render the affordance: a button the console shows is a call
        // this method accepts, and a refusal names the reason instead of guessing. It is evaluated
        // again here, against the live capabilities and settings, so a plan made before a read-only
        // toggle cannot be applied.
        JobActionPolicy.Decision decision = JobActionPolicy.decide(action, job, capabilities,
                catalog, settings, suspended(job));
        if (!decision.allowed()) {
            String outcome = switch (decision.reason()) {
                case JobActionPolicy.OOTB_PROTECTED, JobActionPolicy.READ_ONLY,
                     JobActionPolicy.ROLE_TOO_LOW, JobActionPolicy.ACTION_DISABLED,
                     JobActionPolicy.TOPIC_NOT_PERMITTED -> OUTCOME_FORBIDDEN;
                default -> "CONFLICT";
            };
            return new Prepared(job, finish(action.name(), jobId, job, outcome,
                    JobActionPolicy.message(decision), null, false, reason, context, started,
                    decision.reason(), null, false));
        }
        JobDtos.ActionOutcome blocked = intent(action.name(), job, reason, context, started);
        return new Prepared(job, blocked);
    }

    /**
     * Stop is a request, not a transition. {@code stopJobById} only asks the consumer to stop; the
     * job may stop, may finish, may fail, or may still be running when we look. Every stop in the
     * batch is issued first, then the batch is observed in one poll loop within a single
     * {@link #STOP_OBSERVE_MS} budget:
     *
     * <ul>
     *   <li>{@code STOPPED} - observed {@link Job.JobState#STOPPED},</li>
     *   <li>{@code CANCELLED_OTHER} - observed another terminal state (SUCCEEDED, ERROR, GIVEN_UP,
     *       DROPPED); the observed state is carried in {@code observedState},</li>
     *   <li>{@code STOP_REQUESTED} - still ACTIVE/QUEUED when the budget closed; {@code pending=true}, HTTP 202,</li>
     *   <li>{@code VANISHED} - the job is gone; never reported as a success.</li>
     * </ul>
     *
     * <p>{@code removeJobById} is deliberately never called here. Removing a job that is still
     * processing un-persists it while the consumer keeps working.</p>
     */
    private List<JobDtos.ActionOutcome> stopBatch(List<String> jobIds, String reason,
                                                  JobDtos.Capabilities capabilities,
                                                  AuditContext context, String requestId,
                                                  Set<String> alreadyApplied, String owner,
                                                  AtomicBoolean mutated) {
        List<JobDtos.ActionOutcome> results =
                new ArrayList<>(Collections.nCopies(jobIds.size(), (JobDtos.ActionOutcome) null));
        List<PendingStop> pending = new ArrayList<>();
        for (int index = 0; index < jobIds.size(); index++) {
            String jobId = jobIds.get(index);
            if (alreadyApplied.contains(jobId)) {
                results.set(index, alreadyAppliedOutcome(JobActionPolicy.Action.STOP, jobId, reason, context));
            } else {
                long started = System.currentTimeMillis();
                try {
                    Prepared prepared = prepare(JobActionPolicy.Action.STOP, jobId, reason, capabilities,
                            context, started);
                    if (prepared.outcome() != null) {
                        results.set(index, prepared.outcome());
                    } else {
                        JobDtos.ActionOutcome remote = stopOnOtherInstance(prepared.job(), reason,
                                context, started);
                        if (remote != null) {
                            results.set(index, remote);
                        } else {
                        mutated.set(true);
                        jobManager.stopJobById(jobId);
                        pending.add(new PendingStop(index, prepared.job(), started));
                        }
                    }
                } catch (ApiException exception) {
                    throw exception;
                } catch (RuntimeException exception) {
                    LOG.warn("Job action STOP failed for {}", jobId, exception);
                    results.set(index, finish("STOP", jobId, null, OUTCOME_ERROR, safeMessage(), null,
                            false, reason, context, started));
                }
            }
        }
        observeStops(pending, results, reason, context, requestId, owner);
        return results;
    }

    /**
     * One poll loop for the whole batch. Each round re-reads every still-running job; the round
     * sleeps {@link #STOP_POLL_MS}, and the loop stops at the batch deadline, not after a per-job
     * window. Whatever is still running is reported as {@code STOP_REQUESTED}.
     */
    private void observeStops(List<PendingStop> pending, List<JobDtos.ActionOutcome> results,
                              String reason, AuditContext context, String requestId, String owner) {
        long deadline = System.currentTimeMillis() + STOP_OBSERVE_MS;
        while (!pending.isEmpty() && System.currentTimeMillis() < deadline) {
            pollRound(pending, results, reason, context);
            if (!pending.isEmpty() && System.currentTimeMillis() < deadline && !pollAgain(deadline)) {
                break;
            }
        }
        for (PendingStop item : pending) {
            results.set(item.index(), item.missing()
                    ? stopVanished(item, reason, context)
                    : stopRequested(item, reason, context));
        }
        recordStopMarkers(requestId, owner, results);
    }

    private void pollRound(List<PendingStop> pending, List<JobDtos.ActionOutcome> results,
                           String reason, AuditContext context) {
        Iterator<PendingStop> iterator = pending.iterator();
        while (iterator.hasNext()) {
            PendingStop item = iterator.next();
            if (pollStop(item, results, reason, context)) {
                iterator.remove();
            }
        }
    }

    private boolean pollStop(PendingStop item, List<JobDtos.ActionOutcome> results, String reason,
                             AuditContext context) {
        Job after = jobManager.getJobById(item.job().getId());
        if (after == null) {
            // A queued stop can move the job from the queue to history between two reads; a single
            // null is not proof of disappearance. Keep polling until the window closes.
            item.missing(true);
            return false;
        }
        item.missing(false);
        item.lastSeen(JobMapper.rawState(after));
        if (after.getJobState() == Job.JobState.STOPPED) {
            results.set(item.index(), stopStopped(item, reason, context));
            return true;
        }
        if (JobMapper.terminal(after)) {
            results.set(item.index(), stopCancelledOther(item, reason, context));
            return true;
        }
        return false;
    }

    private static boolean pollAgain(long deadline) {
        if (System.currentTimeMillis() >= deadline) {
            return false;
        }
        try {
            Thread.sleep(STOP_POLL_MS);
            return true;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private void recordStopMarkers(String requestId, String owner,
                                   List<JobDtos.ActionOutcome> results) {
        if (requestId == null) {
            return;
        }
        for (JobDtos.ActionOutcome result : results) {
            if (result != null && APPLIED.contains(result.outcome())) {
                // Only a mutation is a marker: a refused or missing job must stay retryable,
                // otherwise a transient ERROR replays as "already applied".
                recordAppliedOrFail(requestId, result.jobId(), owner);
            }
        }
    }

    private JobDtos.ActionOutcome stopVanished(PendingStop item, String reason, AuditContext context) {
        return finish("STOP", item.job().getId(), item.job(), "VANISHED",
                "The job disappeared before its stop could be observed; verify the outcome in the "
                        + "job history.", null, false, reason, context, item.started());
    }

    private JobDtos.ActionOutcome stopStopped(PendingStop item, String reason, AuditContext context) {
        return finish("STOP", item.job().getId(), item.job(), "STOPPED", "The job is stopped.", null,
                true, reason, context, item.started(), JobActionPolicy.OK, item.lastSeen(), false);
    }

    private JobDtos.ActionOutcome stopCancelledOther(PendingStop item, String reason, AuditContext context) {
        return finish("STOP", item.job().getId(), item.job(), "CANCELLED_OTHER",
                "The job finished as " + item.lastSeen() + " instead of being stopped; it is no "
                        + "longer running.", null, true, reason, context, item.started(),
                JobActionPolicy.OK, item.lastSeen(), false);
    }

    /**
     * Sling's {@code stopJobById} only signals the local JVM's {@code JobQueueImpl}. When the job
     * is pinned to another cluster instance, calling it here would write a misleading {@code STOPPED}
     * history row without ever setting the executing consumer's {@code isStopped} flag. Refuse
     * to claim progress and audit the warning instead, leaving the stop retryable.
     */
    private JobDtos.ActionOutcome stopOnOtherInstance(Job job, String reason, AuditContext context,
                                                      long started) {
        String target = job.getTargetInstance();
        String local = InstanceId.orNull(slingSettings);
        if (target == null || local == null || target.equals(local)) {
            return null;
        }
        String message = "This job is assigned to instance " + target
                + ", but stop is local to this instance (" + local
                + ") and cannot signal the consumer on another pod. Issue STOP on " + target
                + "; cooperative cancellation requires the consumer to check isStopped().";
        LOG.warn("STOP for {} was issued on {} but the job targets {}", job.getId(), local, target);
        return finish("STOP", job.getId(), job, "STOP_REQUESTED", message, null, false, reason,
                context, started, JobActionPolicy.OK, JobMapper.rawState(job), true,
                Map.of("targetInstance", target, "localInstance", local,
                        "stopScope", "LOCAL_ONLY"));
    }

    private JobDtos.ActionOutcome stopRequested(PendingStop item, String reason, AuditContext context) {
        return finish("STOP", item.job().getId(), item.job(), "STOP_REQUESTED",
                "The stop request was accepted; the job is still " + item.lastSeen()
                        + " and the consumer has not acknowledged it yet. Stop is local to this "
                        + "instance and cooperative: the consumer must check isStopped().",
                null, false, reason, context, item.started(), JobActionPolicy.OK,
                item.lastSeen(), true);
    }

    /** One issued stop awaiting an observed outcome. */
    private static final class PendingStop {
        private final int index;
        private final Job job;
        private final long started;
        private String lastSeen;
        private boolean missing;

        private PendingStop(int index, Job job, long started) {
            this.index = index;
            this.job = job;
            this.started = started;
            this.lastSeen = JobMapper.rawState(job);
        }

        int index() {
            return index;
        }

        Job job() {
            return job;
        }

        long started() {
            return started;
        }

        String lastSeen() {
            return lastSeen == null ? "ACTIVE" : lastSeen;
        }

        void lastSeen(String value) {
            if (value != null) {
                this.lastSeen = value;
            }
        }

        boolean missing() {
            return missing;
        }

        void missing(boolean value) {
            this.missing = value;
        }
    }

    /** A resolved id plus the outcome that ends it, or null when the action may proceed. */
    private record Prepared(Job job, JobDtos.ActionOutcome outcome) {
    }

    /**
     * Sling's {@code retryJobById} deletes the original job node before re-adding, so an add
     * failure destroys the failed job's result message, progress log and properties. Creating a
     * fresh job from the stripped payload preserves the original history; the RETRIES_EXHAUSTED
     * policy check in {@link #prepare} still governs eligibility.
     */
    private JobDtos.ActionOutcome retry(Job job, String reason, AuditContext context, long started,
                                        AtomicBoolean mutated) {
        Job retried = null;
        try {
            mutated.set(true);
            retried = jobManager.createJob(job.getTopic())
                    .properties(payloadProperties(job))
                    .add();
        } catch (RuntimeException exception) {
            LOG.warn("Retry failed for {}", job.getId(), exception);
        }
        if (retried == null) {
            return finish("RETRY", job.getId(), job, OUTCOME_ERROR,
                    "The job manager did not accept the retry; check the AEM error log.",
                    null, false, reason, context, started);
        }
        return finish("RETRY", job.getId(), job, "RETRIED", "The job was queued for another attempt.",
                retried.getId(), true, reason, context, started);
    }

    private JobDtos.ActionOutcome remove(Job job, String reason, AuditContext context, long started,
                                         AtomicBoolean mutated) {
        mutated.set(true);
        boolean removed = jobManager.removeJobById(job.getId());
        Job after = removed ? null : jobManager.getJobById(job.getId());
        return finish("REMOVE", job.getId(), job, removed ? "REMOVED" : "NOT_REMOVED",
                removed ? "The history entry was removed." : "The job manager did not remove the entry.",
                null, removed, reason, context, started, JobActionPolicy.OK,
                after == null ? null : JobMapper.rawState(after), false);
    }

    /**
     * A requeue is a new job carrying lineage, never a copy of the old one's platform
     * properties. A cluster-wide JCR claim node (not a JVM-local lock) serializes the duplicate
     * check plus clone creation across pods, and the clone carries a deterministic key derived
     * from the source id so recovery never depends on a bounded scan.
     */
    private JobDtos.ActionOutcome requeue(Job job, String reason, AuditContext context, long started,
                                          AtomicBoolean mutated) {
        Map<String, Object> properties = payloadProperties(job);
        String rootJobId = propertyText(job, JobLineage.ROOT_JOB_ID);
        if (rootJobId == null) {
            rootJobId = job.getId();
        }
        String claimKey = AjmProperties.requeueClaimKey(job.getId());
        properties.put(JobLineage.REQUEUED_FROM, job.getId());
        properties.put(JobLineage.REQUEUED_BY, context.user());
        properties.put(JobLineage.REQUEUED_AT, Instant.now().toString());
        properties.put(JobLineage.ROOT_JOB_ID, rootJobId);
        properties.put(AjmProperties.KEY_REQUEUE_CLAIM, claimKey);

        RequeueClaim claim = acquireRequeueClaim(job, claimKey);
        try {
            Job existing;
            try {
                existing = lineage == null ? null : lineage.cloneOfFresh(job);
            } catch (JobLineage.LookupIncompleteException exception) {
                // Keep failing closed when the lineage scan hits its cap: the distributed claim is
                // released in `finally` right after completion, so a later requeue would otherwise
                // miss an existing clone and create a duplicate.
                LOG.warn("Requeue duplicate guard could not finish for {}", job.getId(), exception);
                return finish(ACTION_REQUEUE, job.getId(), job, OUTCOME_ERROR,
                        "The existing requeue could not be ruled out within the lineage scan "
                                + "limit, so no new clone was created.", null, false, reason,
                        context, started);
            }
            if (claim != null && !claim.acquired() && existing == null) {
                return finish(ACTION_REQUEUE, job.getId(), job, "CONFLICT",
                        "A requeue of this job is already being applied on another instance; "
                                + "retry once it completes.", null, false, reason, context, started);
            }
            if (existing != null) {
                return finish(ACTION_REQUEUE, job.getId(), job, "ALREADY_REQUEUED",
                        "This job was already requeued as " + existing.getId()
                                + "; no second clone was created.", existing.getId(), true, reason,
                        context, started, JobActionPolicy.OK, null, false,
                        Map.of(KEY_ROOT_JOB_ID, rootJobId, "reused", "true"));
            }
            mutated.set(true);
            Job created = jobManager.createJob(job.getTopic()).properties(properties).add();
            if (created == null) {
                return finish(ACTION_REQUEUE, job.getId(), job, OUTCOME_ERROR,
                        "The job manager did not create a new job.", null, false, reason, context,
                        started);
            }
            return finish(ACTION_REQUEUE, job.getId(), job, "REQUEUED",
                    "A new job was created with the same properties.", created.getId(), true, reason,
                    context, started, JobActionPolicy.OK, null, false,
                    Map.of(KEY_ROOT_JOB_ID, rootJobId));
        } finally {
            releaseRequeueClaim(claim);
        }
    }

    private record RequeueClaim(ResourceResolver resolver, String owner, String path,
                                boolean acquired) {
    }

    /**
     * Acquires the cluster-wide requeue claim for one source job. Node creation is the CAS; a
     * crashed claim is reclaimed after {@link #REQUEUE_CLAIM_STALE_MS} with owner verification.
     * Returns null only when no service resolver is wired (unit tests with an in-memory store).
     */
    private RequeueClaim acquireRequeueClaim(Job job, String claimKey) {
        if (resolverFactory == null || settings == null) {
            return null;
        }
        ResourceResolver resolver = ServiceResolvers.open(resolverFactory, settings.writeSubservice());
        if (resolver == null) {
            return null;
        }
        String path = AemRepositoryPaths.REQUESTS_PATH + "/" + claimKey;
        String owner = ClaimService.newOwner();
        try {
            Resource existing = resolver.getResource(path);
            if (existing != null) {
                if (!ClaimService.isStale(existing.getValueMap(), REQUEUE_CLAIM_STALE_MS)) {
                    return new RequeueClaim(resolver, null, path, false);
                }
                Map<String, Object> reclaim = new LinkedHashMap<>();
                reclaim.put("status", "IN_PROGRESS");
                reclaim.put("action", ACTION_REQUEUE);
                reclaim.put("sourceJobId", job.getId());
                reclaim.put("created", java.util.Date.from(Instant.now()));
                boolean won = ClaimService.reclaim(resolver, path, existing, owner, reclaim);
                return new RequeueClaim(resolver, won ? owner : null, path, won);
            }
            Resource parent = ensureRequestsFolder(resolver);
            Map<String, Object> properties = new LinkedHashMap<>();
            properties.put("jcr:primaryType", "nt:unstructured");
            properties.put("status", "IN_PROGRESS");
            properties.put("action", ACTION_REQUEUE);
            properties.put("sourceJobId", job.getId());
            properties.put("created", java.util.Date.from(Instant.now()));
            boolean won = ClaimService.create(resolver, path, () -> parent, claimKey, properties, owner);
            return new RequeueClaim(resolver, won ? owner : null, path, won);
        } catch (PersistenceException exception) {
            resolver.revert();
            LOG.warn("Unable to acquire the requeue claim for {}", job.getId(), exception);
            return new RequeueClaim(resolver, null, path, false);
        } catch (RuntimeException exception) {
            resolver.revert();
            try {
                resolver.close();
            } catch (RuntimeException closeIgnored) {
                LOG.debug("Unable to close the requeue claim resolver after failure", closeIgnored);
            }
            throw exception;
        }
    }

    private static Resource ensureRequestsFolder(ResourceResolver resolver) throws PersistenceException {
        Resource requests = resolver.getResource(AemRepositoryPaths.REQUESTS_PATH);
        if (requests != null) {
            return requests;
        }
        Resource varResource = resolver.getResource("/var");
        Resource root = resolver.getResource(AemRepositoryPaths.JOB_MANAGER_VAR_ROOT);
        if (root == null) {
            if (varResource == null) {
                throw new PersistenceException("/var does not exist");
            }
            root = resolver.create(varResource, "aem-job-manager",
                    Map.of("jcr:primaryType", "sling:Folder"));
        }
        try {
            return resolver.create(root, "requests", Map.of("jcr:primaryType", "sling:Folder"));
        } catch (PersistenceException exception) {
            ClaimService.refreshQuietly(resolver);
            Resource created = resolver.getResource(AemRepositoryPaths.REQUESTS_PATH);
            if (created != null) {
                return created;
            }
            throw exception;
        }
    }

    private static void releaseRequeueClaim(RequeueClaim claim) {
        if (claim == null) {
            return;
        }
        ResourceResolver resolver = claim.resolver();
        try {
            if (claim.acquired()) {
                ClaimService.refreshQuietly(resolver);
                Resource node = resolver.getResource(claim.path());
                if (node != null && ClaimService.isOwnedBy(node.getValueMap(), claim.owner())) {
                    resolver.delete(node);
                    resolver.commit();
                }
            }
        } catch (Exception exception) {
            // Leave the claim to expire by its lease rather than risk deleting another pod's
            // reclaimed node; the deterministic clone stamp still prevents duplicate clones.
            LOG.debug("Unable to release requeue claim {}", claim.path(), exception);
            try {
                resolver.revert();
            } catch (RuntimeException ignored) {
        // Best effort.
            }
        } finally {
            try {
                resolver.close();
            } catch (RuntimeException exception) {
                LOG.debug("Unable to close the requeue claim resolver", exception);
            }
        }
    }

    /**
     * The properties a derived job may carry: never the platform's own bookkeeping, and never any
     * console-internal lineage or recovery stamp (a single registry shared with trigger/redrive).
     */
    private Map<String, Object> payloadProperties(Job job) {
        Map<String, Object> properties = new LinkedHashMap<>();
        for (String name : job.getPropertyNames()) {
            if (AjmProperties.isPlatformKey(name)) {
                continue;
            }
            Object value = job.getProperty(name);
            if (value != null) {
                properties.put(name, value);
            }
        }
        return properties;
    }

    private static String propertyText(Job job, String name) {
        try {
            Object value = job.getProperty(name);
            return value == null ? null : String.valueOf(value);
        } catch (RuntimeException exception) {
            return null;
        }
    }

    /** True when the job's queue is suspended. Never throws: an unreadable queue is not suspended. */
    private boolean suspended(Job job) {
        if (queueInspector == null) {
            return false;
        }
        try {
            return queueInspector.isSuspended(job);
        } catch (RuntimeException exception) {
            return false;
        }
    }

    private JobDtos.ActionOutcome intent(String action, Job job, String reason,
                                         AuditContext context, long started) {
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("reason", reason);
        metadata.put(KEY_POLICY_REASON, JobActionPolicy.OK);
        // A write made while a break-glass grant was live names that grant, so an auditor can
        // tell it from an ordinary write without correlating timestamps.
        withElevation(metadata, context.user());
        withRequest(metadata, context);
        boolean recorded = audit.append(new AuditEvent(action, context.user(), context.role(), job.getId(),
                job.getTopic(), "INTENT", "Action accepted for execution.", context.remoteIp(),
                context.userAgent(), System.currentTimeMillis() - started, metadata,
                System.currentTimeMillis()));
        if (recorded) {
            return null;
        }
        return new JobDtos.ActionOutcome(job.getId(), action, OUTCOME_ERROR,
                "The audit store is unavailable; the action was not executed.", null, false, false,
                JobActionPolicy.OK, JobMapper.state(job), null, false);
    }

    @SuppressWarnings("java:S107")
    private JobDtos.ActionOutcome finish(String action, String jobId, Job job, String outcome, String message,
                                         String newJobId, boolean verified, String reason,
                                         AuditContext context, long started) {
        return finish(action, jobId, job, outcome, message, newJobId, verified, reason, context, started,
                JobActionPolicy.OK);
    }

    @SuppressWarnings("java:S107")
    private JobDtos.ActionOutcome finish(String action, String jobId, Job job, String outcome, String message,
                                         String newJobId, boolean verified, String reason,
                                         AuditContext context, long started, String policyReason) {
        return finish(action, jobId, job, outcome, message, newJobId, verified, reason, context, started,
                policyReason, null, false);
    }

    /**
     * @param policyReason  the {@link JobActionPolicy} code behind the outcome. It is carried into
     *                      the audit record and back to the client, so a refusal is explainable
     *                      without reading the message text.
     * @param observedState the raw Sling state seen after the action, or null when it could not be
     *                      observed.
     * @param pending       true only when the job manager accepted the request but the job has not
     *                      transitioned yet.
     */
    @SuppressWarnings("java:S107")
    private JobDtos.ActionOutcome finish(String action, String jobId, Job job, String outcome, String message,
                                         String newJobId, boolean verified, String reason,
                                         AuditContext context, long started, String policyReason,
                                         String observedState, boolean pending) {
        return finish(action, jobId, job, outcome, message, newJobId, verified, reason, context,
                started, policyReason, observedState, pending, null);
    }

    /**
     * @param extra additional audit metadata (lineage, schedule timestamp). It is merged after the
     *              standard keys, so a caller cannot overwrite the reason or the previous state.
     */
    @SuppressWarnings("java:S107")
    private JobDtos.ActionOutcome finish(String action, String jobId, Job job, String outcome, String message,
                                         String newJobId, boolean verified, String reason,
                                         AuditContext context, long started, String policyReason,
                                         String observedState, boolean pending, Map<String, String> extra) {
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("reason", reason);
        metadata.put(KEY_POLICY_REASON, policyReason);
        if (newJobId != null) {
            metadata.put("newJobId", newJobId);
        }
        if (job != null) {
            metadata.put("previousState", JobMapper.state(job));
        }
        String previousState = job == null ? null : JobMapper.state(job);
        if (observedState != null) {
            metadata.put("observedState", observedState);
        }
        if (extra != null) {
            extra.forEach(metadata::putIfAbsent);
        }
        withElevation(metadata, context.user());
        withRequest(metadata, context);
        boolean recorded = audit.append(new AuditEvent(action, context.user(), context.role(), jobId,
                job == null ? null : job.getTopic(), outcome, message, context.remoteIp(), context.userAgent(),
                System.currentTimeMillis() - started, metadata, System.currentTimeMillis()));
        return new JobDtos.ActionOutcome(jobId, action, outcome, message, newJobId, verified, recorded,
                policyReason, previousState, observedState, pending);
    }

    // --- validation -----------------------------------------------------------------------------

    private JobActionPolicy.Action requireAction(JobDtos.ActionRequest request) {
        if (request == null || request.action() == null) {
            throw ApiException.badRequest("An action is required.");
        }
        JobActionPolicy.Action action = JobActionPolicy.Action.parse(request.action());
        if (action == null) {
            throw ApiException.badRequest("Unsupported action: " + request.action());
        }
        return action;
    }

    /**
     * Rejects a malformed request id before it reaches the repository: the id becomes a node name
     * under {@code /var/aem-job-manager/requests}, so it must be exactly a UUID.
     */
    private String requestId(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String value = raw.trim();
        if (!REQUEST_ID.matcher(value).matches()) {
            throw ApiException.badRequest("The requestId must be a UUID.");
        }
        return value.toLowerCase(java.util.Locale.ROOT);
    }

    /** Identifies the request a requestId belongs to, so a reused id is refused rather than replayed. */
    private static String fingerprint(JobActionPolicy.Action action, List<String> jobIds, String reason,
                                      String user, JobDtos.Capabilities capabilities) {
        List<String> prefixes = capabilities == null ? null : capabilities.topicPrefixes();
        String scope = prefixes == null
                ? "<unrestricted>"
                : "scoped:" + String.join(",", new TreeSet<>(prefixes));
        String canonical;
        try {
            // Canonical JSON, not an unescaped '|' join: a delimiter inside reason/user/scope
                    // must not be able to shift field boundaries and collide with a different request.
            canonical = Json.MAPPER.writeValueAsString(List.of(action.name(),
                    new TreeSet<>(jobIds), reason == null ? "" : reason,
                    user == null ? "" : user, scope));
        } catch (Exception exception) {
            canonical = action.name() + "|" + new TreeSet<>(jobIds) + "|" + reason
                + "|" + (user == null ? "" : user) + "|" + scope;
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16));
                hex.append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (Exception exception) {
            return Integer.toHexString(Arrays.hashCode(canonical.getBytes(StandardCharsets.UTF_8)));
        }
    }

    /**
     * Every job mutation is single-job, and the id is validated before it can reach Sling's
     * unescaped XPath lookup.
     */
    private static String requireSingleJob(JobDtos.ActionRequest request) {
        List<String> ids = request == null ? null : request.jobIds();
        if (ids == null || ids.size() != 1 || ids.get(0) == null || ids.get(0).isBlank()) {
            throw new ApiException(400, "BULK_NOT_SUPPORTED",
                    "One job per action request; bulk actions are not supported.");
        }
        String jobId = ids.get(0).trim();
        if (!JobIds.isValid(jobId)) {
            throw new ApiException(400, "INVALID_JOB_ID", "The job id is not valid.");
    }
        return jobId;
    }

    /**
     * A fixed sentence for an unexpected failure. The exception's own message is logged (and was
     * already carried into the audit record by {@code finish}), but it is not returned to the
     * caller: it can contain class names and repository paths that a viewer has no need to see.
     */
    private static String safeMessage() {
        return "The action failed unexpectedly. The failure was logged and recorded in the audit "
                + "trail; check the AEM error log for details.";
    }

    /**
     * Adds the live elevation id and holder to a write's audit metadata. The grant is read for the
     * acting user, so a row is only ever attributed to the grant that user actually held.
     */
    private void withElevation(Map<String, String> metadata, String userId) {
        if (elevation == null || metadata == null || userId == null || userId.isBlank()) {
            return;
        }
        ElevationService.State state = elevation.active(userId);
        if (state == null) {
            return;
        }
        if (state.id() != null && !state.id().isBlank()) {
            metadata.put("elevation", state.id());
        }
        if (state.userId() != null && !state.userId().isBlank()) {
            metadata.put("elevationUser", state.userId());
        }
    }

    private Map<String, String> elevationMetadata(Map<String, String> metadata, String userId) {
        Map<String, String> copy = new LinkedHashMap<>(metadata);
        withElevation(copy, userId);
        return copy;
    }

    /**
     * Carries the request's correlation id (and the client idempotency key, when one was
     * sent) into every action audit row. Reads already carried it through
     * {@code ApiSupport.recordAudit}; action rows are exactly the ones an operator correlates during an
     * incident, and they used to show no Request value at all.
     */
    private static void withRequest(Map<String, String> metadata, AuditContext context) {
        if (metadata == null || context == null) {
            return;
        }
        if (context.requestId() != null && !context.requestId().isBlank()) {
            metadata.putIfAbsent("requestId", context.requestId());
        }
        if (context.idempotencyKey() != null && !context.idempotencyKey().isBlank()) {
            metadata.putIfAbsent("idempotencyKey", context.idempotencyKey());
        }
        // AuthenticatedAs/effectiveUser/impersonator travel with the action row, so an
        // impersonated STOP is never filed against the impersonated user alone.
        if (context.identity() != null) {
            context.identity().forEach(metadata::putIfAbsent);
        }
    }
}

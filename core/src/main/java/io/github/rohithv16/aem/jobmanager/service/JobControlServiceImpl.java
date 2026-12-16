package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.security.ElevationService;
import io.github.rohithv16.aem.jobmanager.security.TopicPolicy;
import io.github.rohithv16.aem.jobmanager.api.support.JobActionPolicy;
import io.github.rohithv16.aem.jobmanager.audit.AuditEvent;
import io.github.rohithv16.aem.jobmanager.audit.AuditService;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.util.JobMapper;
import org.apache.sling.event.jobs.Job;
import org.apache.sling.event.jobs.JobManager;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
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
            "STOPPED", "STOP_REQUESTED", "CANCELLED_OTHER", "RETRIED", "REMOVED", "REQUEUED",
            "SCHEDULED", "ALREADY_REQUEUED",
            // C1: an item that an interrupted earlier attempt of the same request already applied.
            // It is a success for the retry (nothing was executed twice), not a skip.
            "ALREADY_APPLIED");
    /** Outcomes where nothing was mutated: refused before the write, or nothing left to act on. */
    private static final Set<String> SKIPPED = Set.of(
            OUTCOME_NOT_FOUND, "VANISHED", OUTCOME_FORBIDDEN, "CONFLICT");
    /** How long a stop is observed before the outcome is downgraded to STOP_REQUESTED. */
    static final long STOP_OBSERVE_MS = 500L;
    private static final long STOP_POLL_MS = 25L;

    private static final Pattern REQUEST_ID = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

    /** Striped locks that serialize the requeue duplicate check and clone creation. */
    private static final Object[] REQUEUE_LOCKS = new Object[64];

    static {
        for (int index = 0; index < REQUEUE_LOCKS.length; index++) {
            REQUEUE_LOCKS[index] = new Object();
        }
    }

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
        List<String> jobIds = normalizeIds(request.jobIds());
        List<JobDtos.ActionPlanItem> items = new ArrayList<>();
        for (String jobId : jobIds) {
            Job job = jobManager.getJobById(jobId);
            // A scoped caller must not be able to probe another team's job through the reason code
            // or the state fields a plan reports: an out-of-scope job is indistinguishable from a
            // missing one (NOT_FOUND with no state), exactly as the detail read does.
            boolean outOfScope = capabilities != null
                    && !TopicPolicy.allows(capabilities.topicPrefixes(), job == null ? null : job.getTopic());
            if (job == null || catalog.isHidden(job.getTopic()) || outOfScope) {
                items.add(new JobDtos.ActionPlanItem(jobId, action.name(), false,
                        JobActionPolicy.NOT_FOUND, null, null));
                continue;
            }
            JobActionPolicy.Decision decision = JobActionPolicy.decide(action, job, capabilities,
                    catalog, settings, suspended(job));
            items.add(new JobDtos.ActionPlanItem(jobId, action.name(), decision.allowed(),
                    decision.reason(), JobMapper.state(job), JobMapper.rawState(job)));
        }
        int allowed = (int) items.stream().filter(JobDtos.ActionPlanItem::allowed).count();
        return new JobDtos.ActionPlan(action.name(), true, List.copyOf(items), allowed,
                items.size() - allowed);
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
            Map<String, String> metadata = elevationMetadata(Map.of(KEY_POLICY_REASON, gate.reason()), context.actor());
            withRequest(metadata, context);
            audit.append(new AuditEvent(action.name(), context.actor(), context.role(), null, null,
                    OUTCOME_FORBIDDEN, JobActionPolicy.message(gate), context.remoteIp(),
                    context.userAgent(), 0, metadata, System.currentTimeMillis()));
            throw new ApiException(403, gate.reason(), JobActionPolicy.message(gate));
        }
        List<String> jobIds = normalizeIds(request.jobIds());
        String reason = request.reason() == null ? "" : request.reason().trim();
        if (settings.requireReason() && reason.length() < settings.minReasonLength()) {
            throw ApiException.badRequest("A reason of at least " + settings.minReasonLength()
                    + " characters is required for this action.");
        }

        String requestId = requestId(request.requestId());
        String fingerprint = fingerprint(action, jobIds, reason, context.actor(), capabilities);
        Instant scheduledAt = scheduledAt(action, request.at());
        // Items an earlier, interrupted attempt of this same request already applied. A stale claim
        // is re-claimed in place and carries these markers, so a retry never re-executes a stop or
        // a requeue that already happened (C1).
        Set<String> alreadyApplied = Set.of();
        if (requestId != null) {
            boolean claimed;
            try {
                claimed = requestStore.claim(requestId, fingerprint, action.name(), context.actor(),
                        jobIds.size());
                if (claimed) {
                    alreadyApplied = requestStore.applied(requestId);
                }
            } catch (RuntimeException exception) {
                // Fail closed: without the claim we cannot prove we have not already run this batch.
                LOG.warn("Action request store unavailable for {}", requestId, exception);
                throw new ApiException(503, "REQUEST_STORE_UNAVAILABLE",
                        "The request could not be recorded, so the action was not executed.");
            }
            if (!claimed) {
                return replayOrRefuse(requestId, fingerprint);
            }
        }
        JobDtos.ActionResponse response = apply(
                new ApplySpec(action, jobIds, reason, scheduledAt, requestId, alreadyApplied),
                capabilities, context);
        if (requestId != null && !requestStore.complete(requestId, response)) {
            // The batch was applied but its result was not stored. Reporting success would leave an
            // IN_PROGRESS claim that is later reclaimed and replayed as if nothing had run, so the
            // claim is abandoned (the client may retry) and the caller is told to retry. The audit
            // records above already describe what happened.
            // Keep the claim and its per-job markers: a retry of the same id must skip the jobs
            // that already ran. Abandoning it deleted the markers and let the retry repeat them.
            requestStore.markIncomplete(requestId);
            throw new ApiException(503, "REQUEST_STORE_UNAVAILABLE",
                    "The action was applied but its result could not be recorded. Retry with the "
                            + "same requestId: jobs that already ran will be skipped, not repeated.");
        }
        return response;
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
        if (entry == null) {
            // claim() returned false without leaving a record: the store is unavailable, not busy.
            throw new ApiException(503, "REQUEST_STORE_UNAVAILABLE",
                    "The request could not be recorded, so the action was not executed.");
        }
        throw new ApiException(409, "REQUEST_IN_PROGRESS",
                "An identical request is still being applied; retry once it completes.");
    }

    private record ApplySpec(JobActionPolicy.Action action, List<String> jobIds, String reason,
                             Instant scheduledAt, String requestId, Set<String> alreadyApplied) {
    }

    private JobDtos.ActionResponse apply(ApplySpec spec, JobDtos.Capabilities capabilities,
                                         AuditContext context) {
        // STOP is a request, not a transition. Observing each stop as it is issued costs the
        // servlet thread STOP_OBSERVE_MS per id - a 25-job bulk stop held the thread for 12.5 s.
        // So the whole batch is issued first, then observed once, against one total budget.
        if (spec.action() == JobActionPolicy.Action.STOP) {
            return summarize(stopBatch(spec.jobIds(), spec.reason(), capabilities, context,
                    spec.requestId(), spec.alreadyApplied()));
        }
        List<JobDtos.ActionOutcome> results = new ArrayList<>(spec.jobIds().size());
        for (String jobId : spec.jobIds()) {
            if (spec.alreadyApplied().contains(jobId)) {
                results.add(alreadyAppliedOutcome(spec.action(), jobId, spec.reason(), context));
                continue;
            }
            results.add(executeOne(spec.action(), jobId, spec.reason(), capabilities, context,
                    spec.scheduledAt()));
            // The marker is written per item, as it finishes, so a reclaim after a dead pod skips
            // exactly the items that were executed - not the whole batch.
            if (spec.requestId() != null && APPLIED.contains(results.get(results.size() - 1).outcome())) {
                recordAppliedOrFail(spec.requestId(), jobId);
            }
        }
        return summarize(results);
    }

    /** The tally + message for a finished batch. */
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
        String message = success
                ? successMessage(applied, results, pending)
                : partialMessage(applied, results.size(), skipped, failed);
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
    private void recordAppliedOrFail(String requestId, String jobId) {
        if (requestStore.markApplied(requestId, jobId)) {
            return;
        }
        requestStore.markIncomplete(requestId);
        throw new ApiException(503, "REQUEST_STORE_UNAVAILABLE",
                "The action was applied but its progress could not be recorded. Retry with the "
                        + "same requestId: jobs that already ran will be skipped, not repeated.");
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
                                             Instant scheduledAt) {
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
                case RETRY -> retry(job, reason, context, started);
                case REMOVE -> remove(job, reason, context, started);
                case REQUEUE -> requeue(job, reason, context, started);
                case SCHEDULE -> schedule(job, scheduledAt, reason, context, started);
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
                                                  Set<String> alreadyApplied) {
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
                        jobManager.stopJobById(jobId);
                        pending.add(new PendingStop(index, prepared.job(), started));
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
        observeStops(pending, results, reason, context, requestId);
        return results;
    }

    /**
     * One poll loop for the whole batch. Each round re-reads every still-running job; the round
     * sleeps {@link #STOP_POLL_MS}, and the loop stops at the batch deadline, not after a per-job
     * window. Whatever is still running is reported as {@code STOP_REQUESTED}.
     */
    private void observeStops(List<PendingStop> pending, List<JobDtos.ActionOutcome> results,
                              String reason, AuditContext context, String requestId) {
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
        recordStopMarkers(requestId, results);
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

    private void recordStopMarkers(String requestId, List<JobDtos.ActionOutcome> results) {
        if (requestId == null) {
            return;
        }
        for (JobDtos.ActionOutcome result : results) {
            if (result != null && APPLIED.contains(result.outcome())) {
                // Only a mutation is a marker: a refused or missing job must stay retryable,
                // otherwise a transient ERROR replays as "already applied".
                recordAppliedOrFail(requestId, result.jobId());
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

    private JobDtos.ActionOutcome stopRequested(PendingStop item, String reason, AuditContext context) {
        return finish("STOP", item.job().getId(), item.job(), "STOP_REQUESTED",
                "The stop request was accepted; the job is still " + item.lastSeen()
                        + " and the consumer has not acknowledged it yet.", null, false, reason,
                context, item.started(), JobActionPolicy.OK, item.lastSeen(), true);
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

    private JobDtos.ActionOutcome retry(Job job, String reason, AuditContext context, long started) {
        Job retried = jobManager.retryJobById(job.getId());
        if (retried == null) {
            return finish("RETRY", job.getId(), job, OUTCOME_ERROR,
                    "The job manager did not accept the retry.", null, false, reason, context, started);
        }
        return finish("RETRY", job.getId(), job, "RETRIED", "The job was queued for another attempt.",
                retried.getId(), true, reason, context, started);
    }

    private JobDtos.ActionOutcome remove(Job job, String reason, AuditContext context, long started) {
        boolean removed = jobManager.removeJobById(job.getId());
        Job after = removed ? null : jobManager.getJobById(job.getId());
        return finish("REMOVE", job.getId(), job, removed ? "REMOVED" : "NOT_REMOVED",
                removed ? "The history entry was removed." : "The job manager did not remove the entry.",
                null, removed, reason, context, started, JobActionPolicy.OK,
                after == null ? null : JobMapper.rawState(after), false);
    }

    /**
     * F2.1: a requeue is a new job carrying lineage, never a copy of the old one's platform
     * properties. The duplicate guard makes the operation idempotent: a second requeue of the same
     * source returns the clone that already exists instead of creating a second one.
     */
    private JobDtos.ActionOutcome requeue(Job job, String reason, AuditContext context, long started) {
        Map<String, Object> properties = payloadProperties(job);
        String rootJobId = propertyText(job, JobLineage.ROOT_JOB_ID);
        if (rootJobId == null) {
            rootJobId = job.getId();
        }
        properties.put(JobLineage.REQUEUED_FROM, job.getId());
        properties.put(JobLineage.REQUEUED_BY, context.actor());
        properties.put(JobLineage.REQUEUED_AT, Instant.now().toString());
        properties.put(JobLineage.ROOT_JOB_ID, rootJobId);
        // Check-then-create is a race: two concurrent requeues of the same job could both see no
        // clone and each create one. Serialize the whole guard + create per source job id.
        synchronized (requeueLock(job.getId())) {
            Job existing = lineage == null ? null : lineage.cloneOf(job);
            if (existing != null) {
                return finish(ACTION_REQUEUE, job.getId(), job, "ALREADY_REQUEUED",
                        "This job was already requeued as " + existing.getId()
                                + "; no second clone was created.", existing.getId(), true, reason,
                        context, started, JobActionPolicy.OK, null, false,
                        Map.of(KEY_ROOT_JOB_ID, rootJobId, "reused", "true"));
            }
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
        }
    }

    private static Object requeueLock(String jobId) {
        int hash = jobId == null ? 0 : jobId.hashCode();
        return REQUEUE_LOCKS[Math.floorMod(hash, REQUEUE_LOCKS.length)];
    }

    /**
     * F2.6: a one-shot scheduled clone. Recurring schedules are deliberately not exposed: the
     * console schedules an announcement, and a cron would keep firing after the incident is over.
     */
    private JobDtos.ActionOutcome schedule(Job job, Instant at, String reason, AuditContext context,
                                           long started) {
        if (at == null) {
            throw ApiException.badRequest("A SCHEDULE request needs an 'at' timestamp (ISO-8601).");
        }
        Map<String, Object> properties = payloadProperties(job);
        String rootJobId = propertyText(job, JobLineage.ROOT_JOB_ID);
        if (rootJobId == null) {
            rootJobId = job.getId();
        }
        properties.put(JobLineage.REQUEUED_FROM, job.getId());
        properties.put(JobLineage.REQUEUED_BY, context.actor());
        properties.put(JobLineage.REQUEUED_AT, Instant.now().toString());
        properties.put(JobLineage.ROOT_JOB_ID, rootJobId);
        org.apache.sling.event.jobs.ScheduledJobInfo info;
        try {
            info = jobManager.createJob(job.getTopic()).properties(properties)
                    .schedule().at(java.util.Date.from(at)).add();
        } catch (RuntimeException exception) {
            LOG.warn("Scheduling {} failed", job.getTopic(), exception);
            info = null;
        }
        if (info == null) {
            return finish("SCHEDULE", job.getId(), job, OUTCOME_ERROR,
                    "The job manager did not accept the schedule.", null, false, reason, context,
                    started);
        }
        Map<String, String> extra = new java.util.LinkedHashMap<>();
        extra.put(KEY_ROOT_JOB_ID, rootJobId);
        extra.put("scheduledAt", at.toString());
        return finish("SCHEDULE", job.getId(), job, "SCHEDULED",
                "Scheduled to run at " + at + ". A scheduled job is an announcement, not a guarantee: "
                        + "it is not queued until it fires.", null, true, reason, context, started,
                JobActionPolicy.OK, null, false, extra);
    }

    /**
     * The properties a clone may carry: never the platform's own bookkeeping, and never the
     * lineage of the source (a clone of a clone roots at the original, it does not inherit the
     * previous hop).
     */
    private Map<String, Object> payloadProperties(Job job) {
        Map<String, Object> properties = new LinkedHashMap<>();
        for (String name : job.getPropertyNames()) {
            if (name == null || name.startsWith("event.job.") || name.startsWith("slingevent:")
                    || name.startsWith("jcr:") || name.startsWith("rep:")
                    || name.startsWith("ajm:requeued") || JobLineage.ROOT_JOB_ID.equals(name)) {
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

    /**
     * Validates {@code at} for SCHEDULE and returns null for every other action. The horizon is a
     * guardrail against a fat-fingered year, not a scheduling feature.
     */
    private Instant scheduledAt(JobActionPolicy.Action action, String raw) {
        if (action != JobActionPolicy.Action.SCHEDULE) {
            return null;
        }
        if (raw == null || raw.isBlank()) {
            throw ApiException.badRequest("A SCHEDULE request needs an 'at' timestamp (ISO-8601).");
        }
        Instant at;
        try {
            at = Instant.parse(raw.trim());
        } catch (DateTimeParseException exception) {
            throw ApiException.badRequest("The 'at' timestamp must be an ISO-8601 instant.");
        }
        Instant now = Instant.now();
        if (!at.isAfter(now)) {
            throw ApiException.badRequest("A scheduled retry must be in the future.");
        }
        if (at.isAfter(now.plus(java.time.Duration.ofDays(settings.scheduleHorizonDays())))) {
            throw ApiException.badRequest("A scheduled retry may be at most "
                    + settings.scheduleHorizonDays() + " days ahead.");
        }
        return at;
    }

    private JobDtos.ActionOutcome intent(String action, Job job, String reason,
                                         AuditContext context, long started) {
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("reason", reason);
        metadata.put(KEY_POLICY_REASON, JobActionPolicy.OK);
        // H3: a write made while a break-glass grant was live names that grant, so an auditor can
        // tell it from an ordinary write without correlating timestamps.
        withElevation(metadata, context.actor());
        withRequest(metadata, context);
        boolean recorded = audit.append(new AuditEvent(action, context.actor(), context.role(), job.getId(),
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
        withElevation(metadata, context.actor());
        withRequest(metadata, context);
        boolean recorded = audit.append(new AuditEvent(action, context.actor(), context.role(), jobId,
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
                                      String actor, JobDtos.Capabilities capabilities) {
        List<String> prefixes = capabilities == null ? null : capabilities.topicPrefixes();
        String scope = prefixes == null
                ? "<unrestricted>"
                : "scoped:" + String.join(",", new TreeSet<>(prefixes));
        String canonical = action.name() + "|" + new TreeSet<>(jobIds) + "|" + reason
                + "|" + (actor == null ? "" : actor) + "|" + scope;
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

    private List<String> normalizeIds(List<String> ids) {
        if (ids == null || ids.isEmpty()) {
            throw ApiException.badRequest("At least one job id is required.");
        }
        Set<String> unique = new HashSet<>();
        for (String id : ids) {
            if (id != null && !id.isBlank()) {
                unique.add(id.trim());
            }
        }
        if (unique.isEmpty()) {
            throw ApiException.badRequest("At least one job id is required.");
        }
        if (unique.size() > settings.maxBulkActions()) {
            throw ApiException.badRequest("A single request may operate on at most "
                    + settings.maxBulkActions() + " jobs.");
        }
        return new ArrayList<>(unique);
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
            metadata.put("elevationActor", state.userId());
        }
    }

    private Map<String, String> elevationMetadata(Map<String, String> metadata, String userId) {
        Map<String, String> copy = new LinkedHashMap<>(metadata);
        withElevation(copy, userId);
        return copy;
    }

    /**
     * P6-02: carries the request's correlation id (and the client idempotency key, when one was
     * sent) into every action audit row. Reads already carried it through
     * {@code ApiSupport.record}; action rows are exactly the ones an operator correlates during an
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
        // F7.5: authenticatedAs/effectiveUser/impersonator travel with the action row, so an
        // impersonated STOP is never filed against the impersonated user alone.
        if (context.identity() != null) {
            context.identity().forEach(metadata::putIfAbsent);
        }
    }
}

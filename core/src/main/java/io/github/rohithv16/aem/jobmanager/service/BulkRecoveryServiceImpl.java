package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.api.support.JobActionPolicy;
import io.github.rohithv16.aem.jobmanager.audit.AuditEvent;
import io.github.rohithv16.aem.jobmanager.audit.AuditService;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.security.RoleResolver;
import org.apache.jackrabbit.JcrConstants;
import org.apache.sling.api.resource.ModifiableValueMap;
import org.apache.sling.api.resource.PersistenceException;
import org.apache.sling.api.resource.Resource;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.apache.sling.api.resource.ValueMap;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.UUID;

/**
 * T10.3: the background recovery runner.
 *
 * <p>One daemon thread serves every batch on this instance. Two recoveries must not interleave: the
 * point of the pause between chunks is to keep the job manager responsive, and two threads doubling
 * the request rate inside the pause would undo it.</p>
 *
 * <p>Progress is a repository record, not memory, so a status read on another pod answers and a pod
 * recycle leaves an honest {@code RUNNING} row with the last counts it reached. Nothing resumes an
 * abandoned batch: at-most-once per chunk is not something a lease-less runner can promise, and
 * pretending otherwise is how a recovery stops a job twice.</p>
 */
@Component(service = BulkRecoveryService.class, immediate = true)
public class BulkRecoveryServiceImpl implements BulkRecoveryService {

    public static final String QUEUED = "QUEUED";
    public static final String RUNNING = "RUNNING";
    public static final String DONE = "DONE";
    public static final String CANCELLED = "CANCELLED";
    public static final String FAILED = "FAILED";
    /** A non-terminal batch whose pod stopped updating it for longer than the reaper window. */
    public static final String ABANDONED = "ABANDONED";

    /** A RUNNING/QUEUED batch with no update for this long is reaped as ABANDONED. */
    static final long ABANDONED_AFTER_MS = 2 * 3_600_000L;

    /** The maximum number of QUEUED/RUNNING batch records the cluster may hold at once. */
    public static final int MAX_ACTIVE_BATCHES = 10;

    private static final String ABANDONED_MESSAGE =
            "The pod running this batch recycled; the remaining jobs were not attempted.";

    /** Stable refusal codes: the servlet maps each to its own HTTP status and message. */
    public static final String ACTION_UNSUPPORTED = BulkRecoveryService.ACTION_UNSUPPORTED;
    public static final String IDS_REQUIRED = BulkRecoveryService.IDS_REQUIRED;
    public static final String TOO_LARGE = BulkRecoveryService.TOO_LARGE;
    public static final String STORE_UNAVAILABLE = BulkRecoveryService.STORE_UNAVAILABLE;
    public static final String ACTIVE_LIMIT = "BULK_ACTIVE_LIMIT";

    private static final Logger LOG = LoggerFactory.getLogger(BulkRecoveryServiceImpl.class);

    /** Actions a batch may run. SCHEDULE needs a timestamp per job, which a batch does not carry. */
    private static final List<JobActionPolicy.Action> BATCHABLE = List.of(
            JobActionPolicy.Action.STOP, JobActionPolicy.Action.RETRY,
            JobActionPolicy.Action.REQUEUE, JobActionPolicy.Action.REMOVE);

    private static final String PROP_STATUS = "status";
    private static final String PROP_CANCELLED = "cancelled";
    private static final String PROP_LEASE = "runnerLease";
    private static final String PROP_ACTION = "action";
    private static final String PROP_TOTAL = "total";
    private static final String PROP_PROCESSED = "processed";
    private static final String PROP_APPLIED = "applied";
    private static final String PROP_SKIPPED = "skipped";
    private static final String PROP_FAILED = "failed";
    private static final String PROP_CREATED_AT = "createdAt";
    private static final String PROP_UPDATED = "updated";
    private static final String PROP_MESSAGE = "message";
    private static final String PROP_FINISHED_AT = "finishedAt";
    private static final Object START_LOCK = new Object();

    /**
     * The batch id the service mints: epoch millis, a dash, six hex digits.
     *
     * <p>Every path this class builds comes from an id the servlet passed in, so the shape is
     * validated before it is concatenated into {@code BASE_PATH + "/" + id}. Without that check
     * {@code ?id=../elevation/<hash>} reaches a sibling tree that the write service user can also
     * write.</p>
     */
    private static final java.util.regex.Pattern ID_PATTERN =
            java.util.regex.Pattern.compile("^\\d{1,19}-[0-9a-f]{6}$");

    @Reference
    private JobManagerSettings settings;

    /** Optional: absence means the read-only switch alone decides whether a chunk may run. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL)
    private io.github.rohithv16.aem.jobmanager.security.ElevationService elevation;

    /** Optional: re-resolves the caller's role and topic scope before every chunk. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL)
    private RoleResolver roleResolver;

    @Reference
    private ResourceResolverFactory resolverFactory;

    @Reference
    private JobControlService control;

    /** Optional: a missing audit service degrades the runner's BULK_DONE row, never the batch. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL)
    private AuditService audit;

    private final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "aem-job-manager-bulk");
        thread.setDaemon(true);
        return thread;
    });

    @Deactivate
    void deactivate() {
        executor.shutdownNow();
        try {
            executor.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }

    // --- start -----------------------------------------------------------------------------------

    @Override
    public JobDtos.BulkStatus start(JobDtos.BulkRequest request, JobDtos.Capabilities capabilities,
                                    String actor) {
        String action = action(request == null ? null : request.action());
        List<String> ids = ids(request == null ? null : request.jobIds());
        int maxJobs = Math.max(1, settings.bulkRecoveryMaxJobs());
        if (ids.size() > maxJobs) {
            // Refused before a record is claimed or a single job is touched.
            throw new IllegalArgumentException(TOO_LARGE);
        }
        String id = id();
        String lease = UUID.randomUUID().toString();
        long createdAt = System.currentTimeMillis();
        String createdBy = actor == null || actor.isBlank() ? "unknown" : actor;
        Map<String, Object> batchValues = new LinkedHashMap<>();
        batchValues.put(JcrConstants.JCR_PRIMARYTYPE, JcrConstants.NT_UNSTRUCTURED);
        batchValues.put(PROP_STATUS, QUEUED);
        batchValues.put(PROP_LEASE, lease);
        batchValues.put(PROP_ACTION, action);
        batchValues.put(PROP_TOTAL, (long) ids.size());
        batchValues.put(PROP_PROCESSED, 0L);
        batchValues.put(PROP_APPLIED, 0L);
        batchValues.put(PROP_SKIPPED, 0L);
        batchValues.put(PROP_FAILED, 0L);
        batchValues.put(PROP_CANCELLED, false);
        batchValues.put("createdBy", createdBy);
        batchValues.put(PROP_CREATED_AT, java.util.Date.from(Instant.ofEpochMilli(createdAt)));
        synchronized (START_LOCK) {
            if (activeBatchCount() >= MAX_ACTIVE_BATCHES) {
                throw new IllegalStateException(ACTIVE_LIMIT);
            }
            if (!create(id, batchValues)) {
                throw new IllegalStateException(STORE_UNAVAILABLE);
            }
        }
        String reason = request.reason();
        String requestId = request.requestId();
        BatchRun batch = new BatchRun(id,
                new JobDtos.BulkRequest(action, ids, reason, requestId),
                capabilities, createdBy, lease);
        try {
            submit(() -> run(batch));
        } catch (java.util.concurrent.RejectedExecutionException exception) {
            // The executor is shut down (typically during bundle deactivation). The record must
            // not stay QUEUED forever pretending it will run.
            LOG.warn("Bulk batch {} could not be scheduled on this instance", id, exception);
            String message = "The batch could not be scheduled on this instance.";
            Map<String, Object> failed = new LinkedHashMap<>();
            failed.put(PROP_STATUS, FAILED);
            failed.put(PROP_MESSAGE, message);
            failed.put(PROP_FINISHED_AT, java.util.Date.from(Instant.now()));
            if (!update(id, failed)) {
                LOG.warn("Unable to mark rejected bulk batch {} as FAILED", id);
            }
            long finishedAt = System.currentTimeMillis();
            return new JobDtos.BulkStatus(id, action, FAILED, ids.size(), 0, 0, 0, 0, createdBy,
                    createdAt, finishedAt, message);
        }
        return new JobDtos.BulkStatus(id, action, QUEUED, ids.size(), 0, 0, 0, 0, createdBy,
                createdAt, null, null);
    }

    /** Test seam: submit one batch task. */
    void submit(Runnable task) {
        executor.execute(task);
    }

    // --- status and cancel -----------------------------------------------------------------------

    @Override
    public JobDtos.BulkStatus status(String id) {
        String path = pathOf(id);
        if (path == null) {
            return null;
        }
        Optional<ResourceResolver> opened = ServiceResolvers.tryOpen(
                resolverFactory, settings.writeSubservice());
        if (opened.isEmpty()) {
            throw new IllegalStateException(STORE_UNAVAILABLE);
        }
        try (ResourceResolver resolver = opened.get()) {
            Resource node = resolver.getResource(path);
            return node == null ? null : statusOf(id, node.getValueMap());
        } catch (RuntimeException exception) {
            LOG.warn("Unable to read bulk batch {}", id, exception);
            throw new IllegalStateException(STORE_UNAVAILABLE, exception);
        }
    }

    @Override
    public boolean cancel(String id) {
        JobDtos.BulkStatus current = status(id);
        if (current == null || !(QUEUED.equals(current.status()) || RUNNING.equals(current.status()))) {
            // Only an active batch can be cancelled; in particular ABANDONED is already terminal
            // and must not be turned back into a cancellable record.
            return false;
        }
        Map<String, Object> values = new LinkedHashMap<>();
        values.put(PROP_CANCELLED, true);
        values.put(PROP_MESSAGE, "Cancellation requested; the chunk in flight will finish.");
        // The runner observes the flag between chunks and writes the final CANCELLED status.
        return write(id, java.util.Set.of(QUEUED, RUNNING), null, values);
    }

    @Override
    public int purgeOlderThan(long maxAgeMillis) {
        long now = System.currentTimeMillis();
        long cutoff = now - Math.max(0L, maxAgeMillis);
        long abandonedCutoff = now - ABANDONED_AFTER_MS;
        Optional<ResourceResolver> opened = ServiceResolvers.tryOpen(
                resolverFactory, settings.writeSubservice());
        if (opened.isEmpty()) {
            return 0;
        }
        ResourceResolver resolver = opened.get();
        int removed = 0;
        try {
            Resource parent = resolver.getResource(BASE_PATH);
            if (parent == null) {
                return 0;
            }
            // Collect while the iterator is live; mutate/delete afterwards so a commit (or a node
            // removal) cannot invalidate the getChildren() iterator mid-sweep.
            List<String> remove = new ArrayList<>();
            boolean changed = false;
            for (Resource child : parent.getChildren()) {
                if (sweepChild(child, now, cutoff, abandonedCutoff, remove)) {
                    changed = true;
                }
            }
            removed = deleteChildren(resolver, remove);
            if (changed || removed > 0) {
                resolver.commit();
            }
        } catch (PersistenceException | RuntimeException exception) {
            // Nothing was committed: report zero removed, not the tentative delete count.
            removed = 0;
            try {
                resolver.revert();
            } catch (RuntimeException revertFailure) {
                LOG.debug("Unable to revert bulk retention session", revertFailure);
            }
            LOG.warn("Bulk batch retention failed; no records were removed", exception);
        } finally {
            resolver.close();
        }
        return removed;
    }

    private static int deleteChildren(ResourceResolver resolver, List<String> paths)
            throws PersistenceException {
        int removed = 0;
        for (String path : paths) {
            Resource child = resolver.getResource(path);
            if (child != null) {
                resolver.delete(child);
                removed++;
            }
        }
        return removed;
    }

    @SuppressWarnings("java:S3776")
    private static boolean sweepChild(Resource child, long now, long cutoff, long abandonedCutoff,
            List<String> remove) {
        ValueMap values = child.getValueMap();
        String status = values.get(PROP_STATUS, "");
        long last = lastActivity(values);
        java.util.Date finished = values.get(PROP_FINISHED_AT, java.util.Date.class);
        boolean changed = false;
        if (QUEUED.equals(status) || RUNNING.equals(status)) {
            if (last <= 0 || last < abandonedCutoff) {
                long finishedAt = last > 0 ? last : now;
                changed = abandonChild(child, finishedAt, now);
                if (changed) {
                    status = ABANDONED;
                    finished = java.util.Date.from(Instant.ofEpochMilli(finishedAt));
                }
            } else {
                // Non-terminal and not yet abandoned; still age out if the retention window
                // is shorter than the abandonment window.
                if (last > 0 && last < cutoff) {
                    remove.add(child.getPath());
                }
                return false;
            }
        }
        if (!isTerminal(status)) {
            return changed;
        }
        long at = finished != null ? finished.getTime() : last;
        if (at <= 0 || at < cutoff) {
            remove.add(child.getPath());
        }
        return changed;
    }

    private static boolean abandonChild(Resource child, long finishedAt, long now) {
        ModifiableValueMap map = child.adaptTo(ModifiableValueMap.class);
        if (map == null) {
            return false;
        }
        map.put(PROP_STATUS, ABANDONED);
        map.put(PROP_MESSAGE, ABANDONED_MESSAGE);
        map.put(PROP_FINISHED_AT, java.util.Date.from(Instant.ofEpochMilli(finishedAt)));
        map.put(PROP_UPDATED, java.util.Date.from(Instant.ofEpochMilli(now)));
        return true;
    }

    /** Number of non-terminal batch records, used to enforce the cluster-wide active cap. */
    private int activeBatchCount() {
        Optional<ResourceResolver> opened = ServiceResolvers.tryOpen(
                resolverFactory, settings.writeSubservice());
        if (opened.isEmpty()) {
            throw new IllegalStateException(STORE_UNAVAILABLE);
        }
        try (ResourceResolver resolver = opened.get()) {
            Resource parent = resolver.getResource(BASE_PATH);
            if (parent == null) {
                return 0;
            }
            int active = 0;
            for (Resource child : parent.getChildren()) {
                String status = child.getValueMap().get(PROP_STATUS, "");
                if (QUEUED.equals(status) || RUNNING.equals(status)) {
                    active++;
                }
            }
            return active;
        } catch (RuntimeException exception) {
            LOG.warn("Unable to count active bulk batches", exception);
            throw new IllegalStateException(STORE_UNAVAILABLE, exception);
        }
    }

    private static boolean isTerminal(String status) {
        return DONE.equals(status) || CANCELLED.equals(status) || FAILED.equals(status)
                || ABANDONED.equals(status);
    }

    /** Last observed activity: the updated stamp when written, else creation. */
    private static long lastActivity(ValueMap values) {
        java.util.Date updated = values.get(PROP_UPDATED, java.util.Date.class);
        if (updated != null) {
            return updated.getTime();
        }
        java.util.Date created = values.get(PROP_CREATED_AT, java.util.Date.class);
        return created == null ? 0L : created.getTime();
    }

    /** The record path for an id the caller supplied, or null when the id is not one we minted. */
    private static String pathOf(String id) {
        return id != null && ID_PATTERN.matcher(id).matches() ? BASE_PATH + "/" + id : null;
    }

    // --- the runner ------------------------------------------------------------------------------

    @SuppressWarnings("java:S3776")
    private void run(BatchRun batch) {
        int chunk = Math.max(1, settings.maxBulkActions());
        long pause = Math.max(0L, settings.bulkRecoveryPauseMs());
        Progress progress = new Progress(batch.request().jobIds().size(), System.currentTimeMillis());
        if (!claimRun(batch.id(), batch.lease())) {
            // The record may already have been reaped as ABANDONED, or another runner owns it.
            // A stale queued task must never overwrite that terminal record back to RUNNING.
            LOG.warn("Bulk batch {} is no longer QUEUED/RUNNING under this runner; not starting", batch.id());
            return;
        }
        try {
            for (int start = 0; start < batch.request().jobIds().size(); start += chunk) {
                if (cancelled(batch.id())) {
                    // The chunk in flight has finished by now: cancellation is checked between
                    // chunks so the caller always knows which of the ids landed.
                    finish(batch, CANCELLED, "Cancelled after " + progress.processed + " jobs.", progress);
                    return;
                }
                if (!stillRunning(batch.id(), batch.lease())) {
                    LOG.warn("Bulk batch {} is no longer RUNNING under this runner; stopping", batch.id());
                    return;
                }
                JobDtos.Capabilities chunkCapabilities = freshCapabilities(batch.actor(), batch.capabilities());
                batch.capabilities = chunkCapabilities;
                if (!writableNow(batch.actor()) || chunkCapabilities == null || !chunkCapabilities.writable()) {
                    // Read-only mode coming back (or a grant lapsing, or the caller losing write
                    // capability) must stop remaining chunks, not be inherited from submit time.
                    finish(batch, CANCELLED,
                            "Stopped after " + progress.processed + " jobs: writes were disabled.", progress);
                    return;
                }
                executeChunk(batch, chunkCapabilities, start, chunk, progress);
                if (!updateOwned(batch.id(), batch.lease(),
                        counts(progress.processed, progress.applied, progress.skipped, progress.failed))) {
                    LOG.warn("Bulk batch {} could not persist its progress; stopping", batch.id());
                    return;
                }
                if (pause > 0 && start + chunk < batch.request().jobIds().size()) {
                    Thread.sleep(pause);
                }
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            finish(batch, FAILED, "The batch was interrupted after " + progress.processed + " jobs.", progress);
            return;
        } catch (RuntimeException exception) {
            LOG.error("Bulk batch {} failed", batch.id(), exception);
            finish(batch, FAILED, "The batch failed after " + progress.processed + " jobs: "
                    + exception.getMessage(), progress);
            return;
        }
        boolean nothingRan = progress.chunksRun == 0 && progress.incomplete > 0;
        String message;
        if (nothingRan) {
            String error = progress.firstError == null ? "unknown error" : progress.firstError;
            message = "No chunk could be executed: " + error;
        } else {
            message = "Applied " + progress.applied + ", skipped " + progress.skipped
                    + ", failed " + progress.failed + ".";
        }
        finish(batch, nothingRan ? FAILED : DONE, message, progress);
    }

    private void executeChunk(BatchRun batch, JobDtos.Capabilities chunkCapabilities,
            int start, int chunk, Progress progress) {
        List<String> ids = batch.request().jobIds();
        List<String> slice = new ArrayList<>(ids.subList(start, Math.min(ids.size(), start + chunk)));
        try {
            // No per-chunk requestId: `execute` validates that field as a UUID for its
            // idempotency store, and a batch chunk is never replayed by the runner. The
            // batch correlation lives in the audit context instead, so every per-job row
            // names the batch and the caller's own requestId.
            JobDtos.ActionResponse response = control.execute(
                    new JobDtos.ActionRequest(batch.request().action(), slice,
                            batch.request().reason(), false, null, null),
                    chunkCapabilities,
                    new JobControlService.AuditContext(batch.actor(),
                            chunkCapabilities == null ? null : chunkCapabilities.role(),
                            null, null, batch.id() + "-" + start, batch.request().requestId(),
                            Map.of()));
            int[] tally = tally(response, slice.size());
            progress.applied += tally[0];
            progress.skipped += tally[1];
            progress.failed += tally[2];
            progress.processed += tally[3];
            progress.chunksRun++;
        } catch (RuntimeException exception) {
            // One chunk failing is not the batch failing: the remaining jobs are still worth
            // attempting, and the count says exactly how many were refused here.
            progress.incomplete++;
            progress.failed += slice.size();
            progress.processed += slice.size();
            if (progress.firstError == null) {
                progress.firstError = exception.getMessage();
            }
            LOG.warn("Bulk batch {}: chunk at {} failed", batch.id(), start, exception);
        }
    }

    private static final class BatchRun {
        private final String id;
        private final JobDtos.BulkRequest request;
        private final String actor;
        private final String lease;
        private JobDtos.Capabilities capabilities;

        private BatchRun(String id, JobDtos.BulkRequest request, JobDtos.Capabilities capabilities,
                String actor, String lease) {
            this.id = id;
            this.request = request;
            this.capabilities = capabilities;
            this.actor = actor;
            this.lease = lease;
        }

        private String id() { return id; }
        private JobDtos.BulkRequest request() { return request; }
        private String actor() { return actor; }
        private String lease() { return lease; }
        private JobDtos.Capabilities capabilities() { return capabilities; }
    }

    private static final class Progress {
        private final int total;
        private final long started;
        private int processed;
        private int applied;
        private int skipped;
        private int failed;
        private int chunksRun;
        private int incomplete;
        private String firstError;

        private Progress(int total, long started) {
            this.total = total;
            this.started = started;
        }
    }

    /** Resolves the caller's live capabilities for the next chunk; failures fail closed. */
    private JobDtos.Capabilities freshCapabilities(String actor, JobDtos.Capabilities fallback) {
        if (roleResolver == null) {
            return fallback == null ? JobDtos.Capabilities.none() : fallback;
        }
        Optional<ResourceResolver> opened = ServiceResolvers.tryOpen(
                resolverFactory, settings.readSubservice());
        if (opened.isEmpty()) {
            opened = ServiceResolvers.tryOpen(resolverFactory, settings.writeSubservice());
        }
        if (opened.isEmpty()) {
            LOG.warn("Unable to re-resolve capabilities for bulk runner {}", actor);
            return JobDtos.Capabilities.none();
        }
        try (ResourceResolver resolver = opened.get()) {
            JobDtos.Capabilities resolved = roleResolver.capabilitiesFor(resolver, actor);
            return resolved == null ? JobDtos.Capabilities.none() : resolved;
        } catch (RuntimeException exception) {
            LOG.warn("Unable to re-resolve capabilities for bulk runner {}", actor, exception);
            return JobDtos.Capabilities.none();
        }
    }

    /**
     * Applies one chunk's response to the batch counters.
     *
     * @return {@code applied, skipped, failed, processed}. The response's own summary is the source
     *         when present, so the runner and the interactive path count the same way.
     */
    static int[] tally(JobDtos.ActionResponse response, int sliceSize) {
        if (response == null) {
            return new int[] { 0, sliceSize, 0, sliceSize };
        }
        if (response.summary() != null) {
            JobDtos.ActionSummary summary = response.summary();
            return new int[] { summary.applied(), summary.skipped(), summary.failed(), sliceSize };
        }
        int applied = 0;
        int skipped = 0;
        int failed = 0;
        List<JobDtos.ActionOutcome> results = response.results() == null ? List.of() : response.results();
        if (results.isEmpty()) {
            // A response that carries neither a summary nor a per-job outcome proves nothing was
            // applied, but it does not prove nothing was attempted: count the slice as skipped, so
            // `processed` still reaches `total` and the batch cannot report DONE with progress 0.
            return new int[] { 0, sliceSize, 0, sliceSize };
        }
        for (JobDtos.ActionOutcome result : results) {
            switch (outcomeKind(result.outcome())) {
                case PROP_APPLIED -> applied++;
                case PROP_FAILED -> failed++;
                default -> skipped++;
            }
        }
        return new int[] { applied, skipped, failed, results.size() };
    }

    /** How one outcome counts: the same three buckets {@code ActionSummary} reports. */
    static String outcomeKind(String outcome) {
        if (outcome == null) {
            return PROP_SKIPPED;
        }
        return switch (outcome) {
            case "STOPPED", "STOP_REQUESTED", "CANCELLED_OTHER", "RETRIED", "REMOVED", "REQUEUED",
                 "ALREADY_REQUEUED", "SCHEDULED", "ALREADY_APPLIED" -> PROP_APPLIED;
            case "ERROR", "NOT_REMOVED" -> PROP_FAILED;
            default -> PROP_SKIPPED;
        };
    }

    // --- records ---------------------------------------------------------------------------------

    private void finish(BatchRun batch, String status, String message, Progress progress) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put(PROP_STATUS, status);
        values.put(PROP_MESSAGE, message);
        values.put(PROP_FINISHED_AT, java.util.Date.from(Instant.now()));
        values.putAll(counts(progress.processed, progress.applied, progress.skipped, progress.failed));
        if (!updateOwned(batch.id(), batch.lease(), values)) {
            LOG.warn("Unable to finalize bulk batch {} as {}; it may have been reaped or superseded",
                    batch.id(), status);
            return;
        }
        auditDone(batch, status, message, progress);
    }

    /**
     * One BULK_DONE row for the whole batch. The per-job rows the chunks produced are the detail;
     * this is the summary an incident review reads first, and it names the batch id.
     */
    private void auditDone(BatchRun batch, String status, String message, Progress progress) {
        if (audit == null) {
            return;
        }
        JobDtos.Capabilities capabilities = batch.capabilities();
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("batchId", batch.id());
        metadata.put(PROP_ACTION, batch.request().action());
        metadata.put(PROP_STATUS, status);
        metadata.put(PROP_TOTAL, Integer.toString(progress.total));
        metadata.put(PROP_PROCESSED, Integer.toString(progress.processed));
        metadata.put(PROP_APPLIED, Integer.toString(progress.applied));
        metadata.put(PROP_SKIPPED, Integer.toString(progress.skipped));
        metadata.put(PROP_FAILED, Integer.toString(progress.failed));
        try {
            audit.append(new AuditEvent("BULK_DONE", batch.actor(),
                    capabilities == null ? null : capabilities.role(), null, null,
                    FAILED.equals(status) ? "ERROR" : "OK", message, null, null,
                    System.currentTimeMillis() - progress.started, metadata,
                    System.currentTimeMillis()));
        } catch (RuntimeException exception) {
            LOG.warn("Unable to record the BULK_DONE audit row for batch {}", batch.id(), exception);
        }
    }

    private static Map<String, Object> counts(int processed, int applied, int skipped, int failed) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put(PROP_PROCESSED, (long) processed);
        values.put(PROP_APPLIED, (long) applied);
        values.put(PROP_SKIPPED, (long) skipped);
        values.put(PROP_FAILED, (long) failed);
        return values;
    }

    private JobDtos.BulkStatus statusOf(String id, ValueMap values) {
        java.util.Date created = values.get(PROP_CREATED_AT, java.util.Date.class);
        java.util.Date finished = values.get(PROP_FINISHED_AT, java.util.Date.class);
        return new JobDtos.BulkStatus(id,
                values.get(PROP_ACTION, ""),
                values.get(PROP_STATUS, QUEUED),
                number(values, PROP_TOTAL),
                number(values, PROP_PROCESSED),
                number(values, PROP_APPLIED),
                number(values, PROP_SKIPPED),
                number(values, PROP_FAILED),
                values.get("createdBy", "unknown"),
                created == null ? 0L : created.getTime(),
                finished == null ? null : finished.getTime(),
                values.get(PROP_MESSAGE, String.class));
    }

    private static int number(ValueMap values, String name) {
        Long value = values.get(name, Long.class);
        return value == null ? 0 : value.intValue();
    }

    /** Whether this caller may still write: read-only mode is off, or their own grant is live. */
    private boolean writableNow(String actor) {
        if (!settings.readOnlyMode()) {
            return true;
        }
        return settings.allowElevation() && elevation != null && elevation.active(actor) != null;
    }

    /** Whether a cancel was requested; an unreadable flag is not a cancel. */
    private boolean cancelled(String id) {
        String path = pathOf(id);
        if (path == null) {
            return false;
        }
        Optional<ResourceResolver> opened = ServiceResolvers.tryOpen(
                resolverFactory, settings.writeSubservice());
        if (opened.isEmpty()) {
            return false;
        }
        try (ResourceResolver resolver = opened.get()) {
            Resource node = resolver.getResource(path);
            if (node == null) {
                return false;
            }
            return Boolean.TRUE.equals(node.getValueMap().get(PROP_CANCELLED, Boolean.class));
        } catch (RuntimeException exception) {
            LOG.debug("Unable to read the cancel flag for bulk batch {}", id, exception);
            return false;
        }
    }

    private boolean create(String id, Map<String, Object> properties) {
        Optional<ResourceResolver> opened = ServiceResolvers.tryOpen(
                resolverFactory, settings.writeSubservice());
        if (opened.isEmpty()) {
            return false;
        }
        try (ResourceResolver resolver = opened.get()) {
            Resource parent = ensureParent(resolver);
            if (parent == null) {
                return false;
            }
            resolver.create(parent, id, properties);
            resolver.commit();
            return true;
        } catch (PersistenceException | RuntimeException exception) {
            LOG.warn("Unable to claim bulk batch {}", id, exception);
            return false;
        }
    }

    private boolean update(String id, Map<String, Object> values) {
        return write(id, null, null, values);
    }

    /** Re-reads the record and only writes when it still has the expected status and lease. */
    private boolean updateOwned(String id, String lease, Map<String, Object> values) {
        return write(id, java.util.Set.of(RUNNING), lease, values);
    }

    private boolean write(String id, Set<String> allowedStatuses, String lease,
                          Map<String, Object> values) {
        String path = pathOf(id);
        if (path == null) {
            return false;
        }
        Optional<ResourceResolver> opened = ServiceResolvers.tryOpen(
                resolverFactory, settings.writeSubservice());
        if (opened.isEmpty()) {
            return false;
        }
        ResourceResolver resolver = opened.get();
        try {
            Resource node = resolver.getResource(path);
            if (node == null) {
                return false;
            }
            if (allowedStatuses != null || lease != null) {
                ValueMap current = node.getValueMap();
                String status = current.get(PROP_STATUS, "");
                if (allowedStatuses != null && !allowedStatuses.contains(status)) {
                    return false;
                }
                if (lease != null && !lease.equals(current.get(PROP_LEASE, String.class))) {
                    return false;
                }
            }
            ModifiableValueMap map = node.adaptTo(ModifiableValueMap.class);
            if (map == null) {
                return false;
            }
            map.putAll(values);
            // Every progress/cancel update advances lastActivity, so a long-running batch is not
            // reaped as ABANDONED while its runner is still writing chunks.
            map.put(PROP_UPDATED, java.util.Date.from(Instant.now()));
            resolver.commit();
            return true;
        } catch (PersistenceException | RuntimeException exception) {
            try {
                resolver.revert();
            } catch (RuntimeException revertFailure) {
                LOG.debug("Unable to revert bulk batch update session for {}", id, revertFailure);
            }
            LOG.warn("Unable to update bulk batch {}", id, exception);
            return false;
        } finally {
            resolver.close();
        }
    }

    /** Moves a QUEUED batch to RUNNING, but only while this runner still holds its lease. */
    private boolean claimRun(String id, String lease) {
        String path = pathOf(id);
        if (path == null) {
            return false;
        }
        Optional<ResourceResolver> opened = ServiceResolvers.tryOpen(
                resolverFactory, settings.writeSubservice());
        if (opened.isEmpty()) {
            return false;
        }
        try (ResourceResolver resolver = opened.get()) {
            Resource node = resolver.getResource(path);
            if (node == null) {
                return false;
            }
            ValueMap current = node.getValueMap();
            String status = current.get(PROP_STATUS, "");
            if (!QUEUED.equals(status) && !RUNNING.equals(status)) {
                return false;
            }
            if (!lease.equals(current.get(PROP_LEASE, String.class))) {
                return false;
            }
            ModifiableValueMap map = node.adaptTo(ModifiableValueMap.class);
            if (map == null) {
                return false;
            }
            map.put(PROP_STATUS, RUNNING);
            map.put(PROP_UPDATED, java.util.Date.from(Instant.now()));
            resolver.commit();
            return true;
        } catch (PersistenceException | RuntimeException exception) {
            LOG.warn("Unable to claim the runner lease for bulk batch {}", id, exception);
            return false;
        }
    }

    /** True while the record is still RUNNING under this runner's lease. */
    private boolean stillRunning(String id, String lease) {
        String path = pathOf(id);
        if (path == null) {
            return false;
        }
        Optional<ResourceResolver> opened = ServiceResolvers.tryOpen(
                resolverFactory, settings.writeSubservice());
        if (opened.isEmpty()) {
            return false;
        }
        try (ResourceResolver resolver = opened.get()) {
            Resource node = resolver.getResource(path);
            if (node == null) {
                return false;
            }
            ValueMap current = node.getValueMap();
            return RUNNING.equals(current.get(PROP_STATUS, ""))
                    && lease.equals(current.get(PROP_LEASE, String.class));
        } catch (RuntimeException exception) {
            LOG.debug("Unable to re-check the runner lease for bulk batch {}", id, exception);
            return false;
        }
    }

    /** Creates the path down to {@link #BASE_PATH}; a segment that cannot be created is a failure. */
    private Resource ensureParent(ResourceResolver resolver) throws PersistenceException {
        Resource bulk = resolver.getResource(BASE_PATH);
        if (bulk != null) {
            return bulk;
        }
        Resource varResource = resolver.getResource("/var");
        if (varResource == null) {
            return null;
        }
        Resource root = resolver.getResource("/var/aem-job-manager");
        if (root == null) {
            root = resolver.create(varResource, "aem-job-manager",
                    Map.of(JcrConstants.JCR_PRIMARYTYPE, "sling:Folder"));
        }
        try {
            return resolver.create(root, "bulk", Map.of(JcrConstants.JCR_PRIMARYTYPE, "sling:Folder"));
        } catch (PersistenceException exception) {
            // Another request created the folder between the read above and this create: that is
            // the only reason the path exists now, so use it rather than failing the first batch.
            Resource created = resolver.getResource(BASE_PATH);
            if (created != null) {
                return created;
            }
            throw exception;
        }
    }

    // --- validation ------------------------------------------------------------------------------

    /** The canonical action name, or {@link #ACTION_UNSUPPORTED}. */
    private static String action(String requested) {
        JobActionPolicy.Action parsed = JobActionPolicy.Action.parse(requested);
        if (parsed == null || !BATCHABLE.contains(parsed)) {
            throw new IllegalArgumentException(ACTION_UNSUPPORTED);
        }
        return parsed.name();
    }

    private static List<String> ids(List<String> supplied) {
        if (supplied == null || supplied.isEmpty()) {
            throw new IllegalArgumentException(IDS_REQUIRED);
        }
        // A duplicate id would be counted twice here and deduplicated inside a chunk, so `total`
        // would never be reached and the progress bar would stall short of 100%.
        List<String> ids = new ArrayList<>(supplied.size());
        Set<String> seen = new HashSet<>();
        for (String id : supplied) {
            if (id != null && !id.isBlank()) {
                String clean = id.trim();
                if (seen.add(clean)) {
                    ids.add(clean);
                }
            }
        }
        if (ids.isEmpty()) {
            throw new IllegalArgumentException(IDS_REQUIRED);
        }
        return ids;
    }

    private static final AtomicInteger SEQUENCE = new AtomicInteger();

    /** {@code <millis>-<6 hex>}: sortable, readable, and safe as a node name. */
    static String id() {
        return System.currentTimeMillis() + "-" + String.format("%06x",
                (System.nanoTime() ^ (SEQUENCE.incrementAndGet() * 0x9E3779B9L)) & 0xFFFFFF);
    }
}

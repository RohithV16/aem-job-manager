package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.api.support.JobActionPolicy;
import io.github.rohithv16.aem.jobmanager.audit.AuditEvent;
import io.github.rohithv16.aem.jobmanager.audit.AuditService;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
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
import java.util.Date;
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

    private static final String ABANDONED_MESSAGE =
            "The pod running this batch recycled; the remaining jobs were not attempted.";

    /** Stable refusal codes: the servlet maps each to its own HTTP status and message. */
    public static final String ACTION_UNSUPPORTED = BulkRecoveryService.ACTION_UNSUPPORTED;
    public static final String IDS_REQUIRED = BulkRecoveryService.IDS_REQUIRED;
    public static final String TOO_LARGE = BulkRecoveryService.TOO_LARGE;
    public static final String STORE_UNAVAILABLE = BulkRecoveryService.STORE_UNAVAILABLE;

    private static final Logger LOG = LoggerFactory.getLogger(BulkRecoveryServiceImpl.class);

    /** Actions a batch may run. SCHEDULE needs a timestamp per job, which a batch does not carry. */
    private static final List<JobActionPolicy.Action> BATCHABLE = List.of(
            JobActionPolicy.Action.STOP, JobActionPolicy.Action.RETRY,
            JobActionPolicy.Action.REQUEUE, JobActionPolicy.Action.REMOVE);

    private static final String PROP_STATUS = "status";
    private static final String PROP_CANCELLED = "cancelled";

    /**
     * The batch id the service mints: epoch millis, a dash, six hex digits.
     *
     * <p>Every path this class builds comes from an id the servlet passed in, so the shape is
     * validated before it is concatenated into {@code BASE_PATH + "/" + id}. Without that check
     * {@code ?id=../elevation/<hash>} reaches a sibling tree that the write service user can also
     * write.</p>
     */
    private static final java.util.regex.Pattern ID_PATTERN =
            java.util.regex.Pattern.compile("^[0-9]{1,19}-[0-9a-f]{6}$");

    @Reference
    private JobManagerSettings settings;

    /** Optional: absence means the read-only switch alone decides whether a chunk may run. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL)
    private io.github.rohithv16.aem.jobmanager.security.ElevationService elevation;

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
        long createdAt = System.currentTimeMillis();
        String createdBy = actor == null || actor.isBlank() ? "unknown" : actor;
        Map<String, Object> record = new LinkedHashMap<>();
        record.put(JcrConstants.JCR_PRIMARYTYPE, JcrConstants.NT_UNSTRUCTURED);
        record.put(PROP_STATUS, QUEUED);
        record.put("action", action);
        record.put("total", (long) ids.size());
        record.put("processed", 0L);
        record.put("applied", 0L);
        record.put("skipped", 0L);
        record.put("failed", 0L);
        record.put(PROP_CANCELLED, false);
        record.put("createdBy", createdBy);
        record.put("createdAt", new Date(createdAt));
        if (!create(id, record)) {
            throw new IllegalStateException(STORE_UNAVAILABLE);
        }
        String reason = request.reason();
        String requestId = request.requestId();
        try {
            submit(() -> run(id, action, ids, reason, requestId, capabilities, createdBy));
        } catch (java.util.concurrent.RejectedExecutionException exception) {
            // The executor is shut down (typically during bundle deactivation). The record must
            // not stay QUEUED forever pretending it will run.
            LOG.warn("Bulk batch {} could not be scheduled on this instance", id, exception);
            String message = "The batch could not be scheduled on this instance.";
            Map<String, Object> failed = new LinkedHashMap<>();
            failed.put(PROP_STATUS, FAILED);
            failed.put("message", message);
            failed.put("finishedAt", Date.from(Instant.now()));
            update(id, failed);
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
            return null;
        }
        try (ResourceResolver resolver = opened.get()) {
            Resource node = resolver.getResource(path);
            return node == null ? null : statusOf(id, node.getValueMap());
        } catch (RuntimeException exception) {
            LOG.warn("Unable to read bulk batch {}", id, exception);
            return null;
        }
    }

    @Override
    public boolean cancel(String id) {
        JobDtos.BulkStatus current = status(id);
        if (current == null || DONE.equals(current.status()) || CANCELLED.equals(current.status())
                || FAILED.equals(current.status())) {
            return false;
        }
        Map<String, Object> values = new LinkedHashMap<>();
        values.put(PROP_CANCELLED, true);
        values.put("message", "Cancellation requested; the chunk in flight will finish.");
        if (!update(id, values)) {
            return false;
        }
        // The runner observes the flag between chunks and writes the final CANCELLED status.
        return true;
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
        int removed = 0;
        try (ResourceResolver resolver = opened.get()) {
            Resource parent = resolver.getResource(BASE_PATH);
            if (parent == null) {
                return 0;
            }
            // Collect while the iterator is live; mutate/delete afterwards so a commit (or a node
            // removal) cannot invalidate the getChildren() iterator mid-sweep.
            List<String> remove = new ArrayList<>();
            boolean changed = false;
            for (Resource child : parent.getChildren()) {
                ValueMap values = child.getValueMap();
                String status = values.get(PROP_STATUS, "");
                long last = lastActivity(values);
                Date finished = values.get("finishedAt", Date.class);
                if (QUEUED.equals(status) || RUNNING.equals(status)) {
                    if (last > 0 && last < abandonedCutoff) {
                        ModifiableValueMap map = child.adaptTo(ModifiableValueMap.class);
                        if (map != null) {
                            map.put(PROP_STATUS, ABANDONED);
                            map.put("message", ABANDONED_MESSAGE);
                            map.put("finishedAt", new Date(last));
                            map.put("updated", new Date(now));
                            changed = true;
                            status = ABANDONED;
                            finished = new Date(last);
                        }
                    } else {
                        // Non-terminal and not yet abandoned; still age out if the retention window
                        // is shorter than the abandonment window.
                        if (last > 0 && last < cutoff) {
                            remove.add(child.getPath());
                        }
                        continue;
                    }
                }
                if (!isTerminal(status)) {
                    continue;
                }
                long at = finished != null ? finished.getTime() : last;
                if (at > 0 && at < cutoff) {
                    remove.add(child.getPath());
                }
            }
            for (String path : remove) {
                Resource child = resolver.getResource(path);
                if (child != null) {
                    resolver.delete(child);
                    removed++;
                }
            }
            if (changed || removed > 0) {
                resolver.commit();
            }
        } catch (PersistenceException | RuntimeException exception) {
            LOG.warn("Bulk batch retention failed after {} record(s)", removed, exception);
        }
        return removed;
    }

    private static boolean isTerminal(String status) {
        return DONE.equals(status) || CANCELLED.equals(status) || FAILED.equals(status)
                || ABANDONED.equals(status);
    }

    /** Last observed activity: the updated stamp when written, else creation. */
    private static long lastActivity(ValueMap values) {
        Date updated = values.get("updated", Date.class);
        if (updated != null) {
            return updated.getTime();
        }
        Date created = values.get("createdAt", Date.class);
        return created == null ? 0L : created.getTime();
    }

    /** The record path for an id the caller supplied, or null when the id is not one we minted. */
    private static String pathOf(String id) {
        return id != null && ID_PATTERN.matcher(id).matches() ? BASE_PATH + "/" + id : null;
    }

    // --- the runner ------------------------------------------------------------------------------

    private void run(String id, String action, List<String> ids, String reason, String requestId,
                     JobDtos.Capabilities capabilities, String actor) {
        int chunk = Math.max(1, settings.maxBulkActions());
        long pause = Math.max(0L, settings.bulkRecoveryPauseMs());
        int processed = 0;
        int applied = 0;
        int skipped = 0;
        int failed = 0;
        int chunksRun = 0;
        int incomplete = 0;
        String firstError = null;
        long started = System.currentTimeMillis();
        update(id, Map.of(PROP_STATUS, RUNNING));
        try {
            for (int start = 0; start < ids.size(); start += chunk) {
                if (cancelled(id)) {
                    // The chunk in flight has finished by now: cancellation is checked between
                    // chunks so the caller always knows which of the ids landed.
                    finish(id, CANCELLED, "Cancelled after " + processed + " jobs.",
                            actor, capabilities, action, ids.size(), processed, applied, skipped,
                            failed, started);
                    return;
                }
                if (!writableNow(actor)) {
                    // The capabilities were captured when the batch was submitted. Re-check the one
                    // part that can change while it runs: read-only mode coming back (or a grant
                    // lapsing) must stop the remaining chunks, not be inherited by them.
                    finish(id, CANCELLED,
                            "Stopped after " + processed + " jobs: writes were disabled.",
                            actor, capabilities, action, ids.size(), processed, applied, skipped,
                            failed, started);
                    return;
                }
                List<String> slice = new ArrayList<>(ids.subList(start, Math.min(ids.size(), start + chunk)));
                try {
                    // No per-chunk requestId: `execute` validates that field as a UUID for its
                    // idempotency store, and a batch chunk is never replayed by the runner. The
                    // batch correlation lives in the audit context instead, so every per-job row
                    // names the batch and the caller's own requestId.
                    JobDtos.ActionResponse response = control.execute(
                            new JobDtos.ActionRequest(action, slice, reason, false, null, null),
                            capabilities,
                            new JobControlService.AuditContext(actor,
                                    capabilities == null ? null : capabilities.role(),
                                    null, null, id + "-" + start, requestId, Map.of()));
                    int[] tally = tally(response, slice.size());
                    applied += tally[0];
                    skipped += tally[1];
                    failed += tally[2];
                    processed += tally[3];
                    chunksRun++;
                } catch (RuntimeException exception) {
                    // One chunk failing is not the batch failing: the remaining jobs are still
                    // worth attempting, and the count says exactly how many were refused here.
                    incomplete++;
                    failed += slice.size();
                    processed += slice.size();
                    if (firstError == null) {
                        firstError = exception.getMessage();
                    }
                    LOG.warn("Bulk batch {}: chunk at {} failed", id, start, exception);
                }
                update(id, counts(processed, applied, skipped, failed));
                if (pause > 0 && start + chunk < ids.size()) {
                    Thread.sleep(pause);
                }
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            finish(id, FAILED, "The batch was interrupted after " + processed + " jobs.",
                    actor, capabilities, action, ids.size(), processed, applied, skipped, failed,
                    started);
            return;
        } catch (RuntimeException exception) {
            LOG.error("Bulk batch {} failed", id, exception);
            finish(id, FAILED, "The batch failed after " + processed + " jobs: "
                    + exception.getMessage(), actor, capabilities, action, ids.size(), processed,
                    applied, skipped, failed, started);
            return;
        }
        boolean nothingRan = chunksRun == 0 && incomplete > 0;
        String message = nothingRan
                ? "No chunk could be executed: " + (firstError == null ? "unknown error" : firstError)
                : "Applied " + applied + ", skipped " + skipped + ", failed " + failed + ".";
        finish(id, nothingRan ? FAILED : DONE, message, actor, capabilities, action, ids.size(),
                processed, applied, skipped, failed, started);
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
                case "applied" -> applied++;
                case "failed" -> failed++;
                default -> skipped++;
            }
        }
        return new int[] { applied, skipped, failed, results.size() };
    }

    /** How one outcome counts: the same three buckets {@code ActionSummary} reports. */
    static String outcomeKind(String outcome) {
        if (outcome == null) {
            return "skipped";
        }
        return switch (outcome) {
            case "STOPPED", "STOP_REQUESTED", "CANCELLED_OTHER", "RETRIED", "REMOVED", "REQUEUED",
                 "ALREADY_REQUEUED", "SCHEDULED", "ALREADY_APPLIED" -> "applied";
            case "ERROR", "NOT_REMOVED" -> "failed";
            default -> "skipped";
        };
    }

    // --- records ---------------------------------------------------------------------------------

    private void finish(String id, String status, String message, String actor,
                        JobDtos.Capabilities capabilities, String action, int total, int processed,
                        int applied, int skipped, int failed, long started) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put(PROP_STATUS, status);
        values.put("message", message);
        values.put("finishedAt", Date.from(Instant.now()));
        values.putAll(counts(processed, applied, skipped, failed));
        update(id, values);
        auditDone(id, status, message, actor, capabilities, action, total, processed, applied,
                skipped, failed, started);
    }

    /**
     * One BULK_DONE row for the whole batch. The per-job rows the chunks produced are the detail;
     * this is the summary an incident review reads first, and it names the batch id.
     */
    private void auditDone(String id, String status, String message, String actor,
                           JobDtos.Capabilities capabilities, String action, int total,
                           int processed, int applied, int skipped, int failed, long started) {
        if (audit == null) {
            return;
        }
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("batchId", id);
        metadata.put("action", action);
        metadata.put("status", status);
        metadata.put("total", Integer.toString(total));
        metadata.put("processed", Integer.toString(processed));
        metadata.put("applied", Integer.toString(applied));
        metadata.put("skipped", Integer.toString(skipped));
        metadata.put("failed", Integer.toString(failed));
        try {
            audit.record(new AuditEvent("BULK_DONE", actor,
                    capabilities == null ? null : capabilities.role(), null, null,
                    FAILED.equals(status) ? "ERROR" : "OK", message, null, null,
                    System.currentTimeMillis() - started, metadata, System.currentTimeMillis()));
        } catch (RuntimeException exception) {
            LOG.warn("Unable to record the BULK_DONE audit row for batch {}", id, exception);
        }
    }

    private static Map<String, Object> counts(int processed, int applied, int skipped, int failed) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("processed", (long) processed);
        values.put("applied", (long) applied);
        values.put("skipped", (long) skipped);
        values.put("failed", (long) failed);
        return values;
    }

    private JobDtos.BulkStatus statusOf(String id, ValueMap values) {
        Date created = values.get("createdAt", Date.class);
        Date finished = values.get("finishedAt", Date.class);
        return new JobDtos.BulkStatus(id,
                values.get("action", ""),
                values.get(PROP_STATUS, QUEUED),
                number(values, "total"),
                number(values, "processed"),
                number(values, "applied"),
                number(values, "skipped"),
                number(values, "failed"),
                values.get("createdBy", "unknown"),
                created == null ? 0L : created.getTime(),
                finished == null ? null : finished.getTime(),
                values.get("message", String.class));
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
            ModifiableValueMap map = node.adaptTo(ModifiableValueMap.class);
            if (map == null) {
                return false;
            }
            map.putAll(values);
            // Every progress/cancel update advances lastActivity, so a long-running batch is not
            // reaped as ABANDONED while its runner is still writing chunks.
            map.put("updated", Date.from(Instant.now()));
            resolver.commit();
            return true;
        } catch (PersistenceException | RuntimeException exception) {
            LOG.warn("Unable to update bulk batch {}", id, exception);
            return false;
        }
    }

    /** Creates the path down to {@link #BASE_PATH}; a segment that cannot be created is a failure. */
    private Resource ensureParent(ResourceResolver resolver) throws PersistenceException {
        Resource bulk = resolver.getResource(BASE_PATH);
        if (bulk != null) {
            return bulk;
        }
        Resource var = resolver.getResource("/var");
        if (var == null) {
            return null;
        }
        Resource root = resolver.getResource("/var/aem-job-manager");
        if (root == null) {
            root = resolver.create(var, "aem-job-manager",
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

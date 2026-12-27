package io.github.rohithv16.aem.jobmanager.service.impl;

import io.github.rohithv16.aem.jobmanager.service.QuarantineService;
import io.github.rohithv16.aem.jobmanager.service.TopicCatalog;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.api.support.ChatOpsRelay;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.security.TopicPolicy;
import io.github.rohithv16.aem.jobmanager.util.FailureFingerprint;
import io.github.rohithv16.aem.jobmanager.config.AemRepositoryPaths;
import io.github.rohithv16.aem.jobmanager.util.JobMapper;
import io.github.rohithv16.aem.jobmanager.util.Json;
import org.apache.jackrabbit.JcrConstants;
import org.apache.sling.api.resource.ModifiableValueMap;
import org.apache.sling.api.resource.Resource;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.apache.sling.api.resource.ValueMap;
import org.apache.sling.event.jobs.Job;
import org.apache.sling.event.jobs.JobManager;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BooleanSupplier;

/**
 * JCR-backed failure quarantine.
 *
 * <p><b>Storage.</b> Records live under
 * {@code /var/aem-job-manager/quarantine/<fingerprint>/<jobId>}. The dedicated {@code quarantine}
 * subtree is created and granted to the write service user by the shipped repoinit, so the capture
 * path needs no ACL of its own and the {@code requests} subtree keeps only the idempotency records
 * it was created for.</p>
 *
 * <p><b>Caps.</b> Every capture is bounded before it is written: message 1 KB, allowlisted
 * properties 32 KB, stack 16 KB, log tail 8 KB. The node stores one JSON payload plus a few
 * indexable fields, so the total size is knowable without parsing. TTL and the total ceiling are
 * enforced oldest-first whenever capture activity runs (after a sweep, and throttled after queued
 * listener batches) and by the nightly retention job, so a quiet instance no longer keeps expired
 * records until the next capture or restart.</p>
 */
@Component(service = QuarantineService.class, immediate = true)
public class QuarantineServiceImpl implements QuarantineService {

    private static final Logger LOG = LoggerFactory.getLogger(QuarantineServiceImpl.class);

    private static final String KEY_JOB_ID = "jobId";
    private static final String KEY_FINGERPRINT = "fingerprint";
    private static final String KEY_TOPIC = "topic";
    private static final String KEY_QUEUE = "queue";
    private static final String KEY_CAPTURED = "captured";
    private static final String KEY_BYTES = "bytes";
    private static final String KEY_PAYLOAD = "payload";
    private static final String KEY_RESULT_MESSAGE = "resultMessage";
    private static final String KEY_STACK = "stack";
    private static final String KEY_LOG_TAIL = "logTail";
    private static final String KEY_PROPERTIES = "properties";
    private static final String KEY_PROPERTY_TYPES = "propertyTypes";
    private static final String KEY_PROPERTIES_OMITTED = "propertiesOmitted";
    private static final String KEY_REDACTED_AT = "redactedAt";
    private static final String KEY_REDRIVE_REQUEST_ID = "ajm:redriveRequestId";
    private static final String KEY_REDRIVE_QUARANTINE_ID = "ajm:redriveQuarantineId";
    private static final String TRUNCATION_SUFFIX = "…[truncated]";
    private static final String UNKNOWN = "unknown";
    private static final String STORE_UNAVAILABLE = "The quarantine store is not available.";
    private static final String RECORD_NOT_FOUND = "The quarantine record does not exist.";
    private static final String QUARANTINE_PATH = AemRepositoryPaths.QUARANTINE_PATH;
    private static final String IDEMPOTENCY_PATH = AemRepositoryPaths.REDRIVE_REQUESTS_PATH;

    /** A crashed in-progress redrive claim is reclaimable after this long. */
    private static final long STALE_CLAIM_MS = 120_000L;

    public static final int MAX_MESSAGE_BYTES = 1024;
    static final int MAX_PROPERTY_BYTES = 32 * 1024;
    static final int MAX_STACK_BYTES = 16 * 1024;
    static final int MAX_LOG_BYTES = 8 * 1024;
    /** JobManager has no offset query, so a one-shot sweep reads at most this many per state. */
    public static final int SWEEP_LIMIT = 1000;
    /** Eviction commits in bounded batches instead of one transaction over the whole store. */
    public static final int EVICT_BATCH_SIZE = 200;
    private static final int MAX_LIST = 200;

    @Reference
    private ResourceResolverFactory resolverFactory;

    @Reference
    private JobManagerSettings settings;

    @Reference
    private JobManager jobManager;

    @Reference
    private TopicCatalog catalog;

    /** Optional outbound relay: a newly captured failure triggers an immediate notification. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL)
    private ChatOpsRelay relay;

    // --- capture --------------------------------------------------------------------------------

    /** The validated capture inputs for one job, or null when this job is not in scope. */
    private CaptureTarget target(Job job) {
        if (job == null || job.getId() == null || job.getTopic() == null) {
            return null;
        }
        if (!failureState(job.getJobState())) {
            return null;
        }
        // Scope is enforced here, not only by the listener and sweep, so every caller of the
        // exported service obeys "console-owned topics only".
        if (!inScope(job.getTopic())) {
            return null;
        }
        String fingerprint = FailureFingerprint.of(job.getTopic(), job.getQueueName(),
                JobMapper.redactText(job.getResultMessage()));
        // Sling job ids contain slashes (yyyy/MM/dd/hh/m/<instance>_<n>), which are not valid
        // node names. The record id keeps the job id readable but path-safe.
        return new CaptureTarget(fingerprint, fingerprint + "/" + safeName(job.getId()));
    }

    private record CaptureTarget(String fingerprint, String id) {
    }

    @Override
    public boolean capture(Job job) {
        CaptureTarget target = target(job);
        if (target == null) {
            return false;
        }
        ResourceResolver resolver = serviceResolver();
        if (resolver == null) {
            return false;
        }
        try {
            return captureWithResolver(job, target.fingerprint(), target.id(), resolver, true);
        } finally {
            closeQuietly(resolver);
        }
    }

    /**
     * Explicit failure states only. A manually stopped job is written to the same cancelled
     * subtree as {@code STOPPED}, and an unreadable (null) state must not look like a failure.
     */
    private static boolean failureState(Job.JobState state) {
        return state == Job.JobState.ERROR || state == Job.JobState.GIVEN_UP
                || state == Job.JobState.DROPPED;
    }

    private boolean captureWithResolver(Job job, String fingerprint, String id,
                                        ResourceResolver resolver, boolean mayRetry) {
        boolean creating = false;
        try {
            if (resolver.getResource(quarantinePath() + "/" + id) != null) {
                return false;
            }
            Map<String, Object> payload = snapshot(job, fingerprint, id);
            Map<String, Object> stored = new LinkedHashMap<>();
            stored.put(JcrConstants.JCR_PRIMARYTYPE, JcrConstants.NT_UNSTRUCTURED);
            stored.put("schemaVersion", 1L);
            stored.put(KEY_JOB_ID, job.getId());
            stored.put(KEY_FINGERPRINT, fingerprint);
            stored.put(KEY_TOPIC, job.getTopic());
            stored.put(KEY_QUEUE, job.getQueueName());
            stored.put(KEY_CAPTURED, java.util.Date.from(Instant.now()));
            String json = Json.MAPPER.writeValueAsString(payload);
            stored.put(KEY_BYTES, (long) json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
            stored.put(KEY_PAYLOAD, json);
            creating = true;
            Resource parent = ensurePath(resolver, quarantinePath() + "/" + fingerprint);
            Resource created = resolver.create(parent, safeName(job.getId()), stored);
            JobDtos.QuarantineRecord quarantineRecord = map(created);
            // Keep creating true through commit: Oak can surface a concurrent parent-folder
            // conflict during commit() rather than create(), and that race must also retry once.
            resolver.commit();
            creating = false;
            notifyFailure(quarantineRecord);
            return true;
        } catch (Exception exception) {
            revertQuietly(resolver);
            // Two pods can observe the same terminal node and both pass the existence check before
            // either commits. The loser's create fails; that is "already captured", not an error.
            if (alreadyCaptured(resolver, quarantinePath() + "/" + id)) {
                LOG.debug("Quarantine record {} was written concurrently by another instance", id);
                return false;
            }
            if (creating && mayRetry) {
                // Another instance created the fingerprint folder between our read and create.
                // The refresh above made it visible; retry once against the same session.
                LOG.debug("Quarantine folder raced for job {}; retrying once", job.getId());
                return captureWithResolver(job, fingerprint, id, resolver, false);
            }
            LOG.warn("Unable to quarantine job {}", job.getId(), exception);
            return false;
        }
    }

    private static boolean alreadyCaptured(ResourceResolver resolver, String path) {
        try {
            resolver.refresh();
            return resolver.getResource(path) != null;
        } catch (RuntimeException exception) {
            return false;
        }
    }

    private static void revertQuietly(ResourceResolver resolver) {
        try {
            resolver.revert();
        } catch (RuntimeException exception) {
            LOG.debug("Unable to revert the quarantine resolver", exception);
        }
    }

    private static void closeQuietly(ResourceResolver resolver) {
        try {
            resolver.close();
        } catch (RuntimeException exception) {
            LOG.debug("Unable to close the quarantine resolver", exception);
        }
    }

    /**
     * Bounded snapshot of one failure. This is the whole point of the feature: after this runs the
     * payload is safe even if Sling, or an operator with Remove, deletes the job.
     */
    public Map<String, Object> snapshot(Job job, String fingerprint, String id) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("id", id);
        payload.put(KEY_JOB_ID, job.getId());
        payload.put(KEY_FINGERPRINT, fingerprint);
        payload.put(KEY_TOPIC, job.getTopic());
        payload.put("topicLabel", catalog == null ? job.getTopic() : catalog.label(job.getTopic()));
        payload.put(KEY_QUEUE, job.getQueueName());
        payload.put("state", JobMapper.state(job));
        payload.put("slingState", JobMapper.rawState(job));
        payload.put("createdInstance", job.getCreatedInstance());
        payload.put("targetInstance", job.getTargetInstance());
        payload.put("capturedAt", Instant.now().toString());
        payload.put("jobCreatedAt", iso(job.getCreated()));
        payload.put("jobFinishedAt", iso(job.getFinishedDate()));

        String message = JobMapper.redactText(job.getResultMessage());
        payload.put(KEY_RESULT_MESSAGE, truncate(message, MAX_MESSAGE_BYTES));

        String[] log = job.getProgressLog();
        String stack = stack(log, message);
        payload.put(KEY_STACK, stack);
        payload.put("stackTruncated", stack != null && stack.endsWith(TRUNCATION_SUFFIX));
        String tail = logTail(log);
        payload.put(KEY_LOG_TAIL, tail);
        payload.put("logTruncated", tail != null && tail.endsWith(TRUNCATION_SUFFIX));

        Map<String, Object> raw = new LinkedHashMap<>();
        for (String name : job.getPropertyNames()) {
            if (name == null) {
                continue;
            }
            try {
                Object value = job.getProperty(name);
                if (value != null) {
                    raw.put(name, value);
                }
            } catch (RuntimeException exception) {
                // One unreadable property must not lose the snapshot.
                LOG.debug("Unable to read property {} of job {}", name, job.getId(), exception);
            }
        }
        // The operator's patterns and built-in rule are applied here, strings are scrubbed for
        // inline credentials, and primitive types/arrays/dates keep
        // their type through the JSON round-trip instead of being stringified for redrive.
        JobMapper.TypedSanitized sanitized = JobMapper.sanitizeTyped(raw, MAX_PROPERTY_BYTES,
                settings == null ? null : settings.redactPropertyPatterns());
        payload.put(KEY_PROPERTIES, sanitized.properties());
        if (!sanitized.types().isEmpty()) {
            payload.put(KEY_PROPERTY_TYPES, sanitized.types());
        }
        payload.put(KEY_PROPERTIES_OMITTED, sanitized.omitted());

        payload.put("handlerBundleVersion", JobMapper.redactText(job.getProperty("slingevent:jobHandler", String.class)));
        return payload;
    }

    /** Fires the immediate failure notification after a new record has been committed. */
    private void notifyFailure(JobDtos.QuarantineRecord quarantineRecord) {
        ChatOpsRelay target = relay;
        if (target == null || quarantineRecord == null) {
            return;
        }
        // A hidden topic is "never listed or operated on"; naming it outbound would disclose it.
        // Captured platform failures outside the console's operable topics are not its work either.
        if (isHidden(quarantineRecord.topic()) || !isOperable(quarantineRecord.topic())) {
            return;
        }
        try {
            target.afterJobFailure(quarantineRecord, settings.environmentAuthorDomain());
        } catch (RuntimeException exception) {
            LOG.debug("Unable to notify the relay about quarantined job {}",
                    quarantineRecord.jobId(), exception);
        }
    }

    @Override
    public int sweep() {
        return sweep(null);
    }

    /**
     * Sweep with an optional cancellation predicate: the listener's daemon checks it
     * before every query, capture and commit so a redeploy cannot keep writing after deactivation.
     */
    public int sweep(BooleanSupplier cancelled) {
        if (cancelled != null && cancelled.getAsBoolean()) {
            return 0;
        }
        ResourceResolver resolver = serviceResolver();
        if (resolver == null) {
            return 0;
        }
        int written = 0;
        try {
            for (JobManager.QueryType type : List.of(JobManager.QueryType.ERROR,
                    JobManager.QueryType.GIVEN_UP, JobManager.QueryType.DROPPED)) {
                if (cancelled != null && cancelled.getAsBoolean()) {
                    break;
                }
                java.util.Collection<Job> jobs;
                try {
                    jobs = find(type);
                } catch (RuntimeException exception) {
                    LOG.debug("Quarantine sweep failed to read {} failures", type, exception);
                    continue;
                }
                if (jobs == null) {
                    continue;
                }
                if (jobs.size() >= SWEEP_LIMIT) {
                    // JobManager cannot page, so a larger backlog needs another capture event/activation.
                    LOG.warn("Quarantine sweep reached its {}-job read cap for {}; older failures stay "
                            + "unquarantined", SWEEP_LIMIT, type);
                }
                for (Job job : jobs) {
                    if (cancelled != null && cancelled.getAsBoolean()) {
                        break;
                    }
                    // target() enforces the topic scope and terminal-failure check before any parse.
                    CaptureTarget target = target(job);
                    if (target == null) {
                        continue;
                    }
                    try {
                        if (captureWithResolver(job, target.fingerprint(), target.id(), resolver,
                                true)) {
                            written++;
                        }
                    } catch (RuntimeException exception) {
                        revertQuietly(resolver);
                        LOG.warn("Quarantine sweep could not capture job {}", job.getId(), exception);
                    }
                }
            }
            if (cancelled == null || !cancelled.getAsBoolean()) {
            try {
                    evictOn(resolver, cancelled);
            } catch (RuntimeException exception) {
                LOG.warn("Quarantine eviction after sweep failed", exception);
                }
            }
        } finally {
            closeQuietly(resolver);
        }
        return written;
    }

    private java.util.Collection<Job> find(JobManager.QueryType type) {
        return jobManager.findJobs(type, null, SWEEP_LIMIT, (Map<String, Object>[]) null);
    }

    // --- read -----------------------------------------------------------------------------------

    @Override
    public JobDtos.QuarantinePage list(String fingerprint, int limit) {
        ResourceResolver resolver = serviceResolver();
        if (resolver == null) {
            throw ApiException.unavailable(STORE_UNAVAILABLE);
        }
        try {
            Resource base = resolver.getResource(quarantinePath());
            List<Candidate> candidates = new ArrayList<>();
            List<String> fingerprints = new ArrayList<>();
            int filteredOut = 0;
            if (base != null) {
                for (Resource group : base.getChildren()) {
                    GroupScan scan = scanGroup(group, fingerprint);
                    candidates.addAll(scan.candidates);
                    filteredOut += scan.filteredOut;
                    if (scan.visible) {
                        fingerprints.add(group.getName());
                    }
                }
            }
            candidates.sort(Comparator
                    .comparing(Candidate::capturedMillis,
                            Comparator.nullsLast(Comparator.reverseOrder()))
                    .thenComparing(candidate -> candidate.node().getPath()));
            int total = candidates.size();
            int capped = Math.clamp(limit <= 0 ? MAX_LIST : limit, 1, MAX_LIST);
            List<Candidate> selected = candidates.size() > capped
                    ? candidates.subList(0, capped) : candidates;
            // Payload JSON is parsed only for the returned page; metadata filtering/sorting above
            // uses the indexable node properties.
            List<JobDtos.QuarantineRecord> page = new ArrayList<>(selected.size());
            for (Candidate candidate : selected) {
                JobDtos.QuarantineRecord entry = candidate.preParsed() != null
                        ? candidate.preParsed() : map(candidate.node());
                if (entry != null) {
                    page.add(entry);
                }
            }
            fingerprints.sort(String::compareTo);
            return new JobDtos.QuarantinePage(List.copyOf(page), total, total > page.size(),
                    List.copyOf(fingerprints), Instant.now().toString(), false, filteredOut);
        } finally {
            closeQuietly(resolver);
        }
    }

    private record Candidate(Resource node, Long capturedMillis,
                             JobDtos.QuarantineRecord preParsed) {
    }

    private GroupScan scanGroup(Resource group, String fingerprint) {
        GroupScan scan = new GroupScan();
        boolean matchesFingerprint = fingerprint == null || fingerprint.isBlank()
                || fingerprint.equals(group.getName());
        for (Resource child : group.getChildren()) {
            ValueMap stored = child.getValueMap();
            String payload = stored.get(KEY_PAYLOAD, String.class);
            String topic = stored.get(KEY_TOPIC, String.class);
            if (topic == null) {
                continue;
            }
            if (payload == null || payload.isBlank()) {
                // A node without a payload is dropped from the list; its non-hidden topic still
                // keeps the fingerprint group visible, matching the old map-null path.
                scan.visible = scan.visible || !isHidden(topic);
                continue;
            }
            if (isHidden(topic)) {
                continue;
            }
            scan.visible = true;
            if (!matchesFingerprint) {
                continue;
            }
            if (isOperable(topic)) {
                scan.candidates.add(new Candidate(child, capturedMillisOrNull(stored), null));
            } else {
                // A captured platform failure is not this console's work; count it so the
                // Parked badge cannot quietly disagree with the list it opens.
                scan.filteredOut++;
            }
        }
        // A topic configured as hidden is "never listed or operated on", so a record captured for
        // one is skipped silently - not even counted, because counting it would be a way of
        // mentioning it. The group fingerprint is withheld too: a fingerprint derived from the
        // hidden failure would mention the topic even with every record hidden.
        return scan;
    }

    private static Long capturedMillisOrNull(ValueMap stored) {
        java.util.Date captured = stored.get(KEY_CAPTURED, java.util.Date.class);
        return captured == null ? null : captured.getTime();
    }


    private boolean inScope(String topic) {
        return topic != null && !isHidden(topic) && isOperable(topic);
    }

    private boolean isHidden(String topic) {
        return catalog != null && catalog.isHidden(topic);
    }

    private boolean isOperable(String topic) {
        return catalog == null || catalog.isOperable(topic);
    }

    private static final class GroupScan {
        private final List<Candidate> candidates = new ArrayList<>();
        private boolean visible;
        private int filteredOut;
    }

    @Override
    public JobDtos.QuarantineRecord read(String id) {
        return readRecord(id, false, null);
    }

    /**
     * Scoped read for a caller with topic restrictions: an out-of-scope id returns the exact same
     * 404 as an absent id, so a scoped operator cannot use redrive to probe whether a record on
     * another team's topic exists.
     */
    public JobDtos.QuarantineRecord read(String id, JobDtos.Capabilities capabilities) {
        return readRecord(id, false, capabilities);
    }

    @Override
    public JobDtos.QuarantineRecord readForRedaction(String id) {
        return readRecord(id, true, null);
    }

    private JobDtos.QuarantineRecord readRecord(String id, boolean includeHidden,
                                                JobDtos.Capabilities capabilities) {
        requireId(id);
        ResourceResolver resolver = serviceResolver();
        if (resolver == null) {
            throw ApiException.unavailable(STORE_UNAVAILABLE);
        }
        try {
            Resource node = resolver.getResource(quarantinePath() + "/" + id);
            if (node == null) {
                throw ApiException.notFound(RECORD_NOT_FOUND);
            }
            JobDtos.QuarantineRecord entry = map(node);
            if (entry == null) {
                throw ApiException.notFound("The quarantine record could not be read.");
            }
            // Same rule as the list: a hidden topic's failure is not in this console, so neither a
            // direct read nor the redrive that starts with one may reach it. The answer is the one
            // the action path gives for a hidden job - not found, not forbidden - because the
            // console was told the topic does not exist here. Redaction uses readForRedaction so
            // evidence captured before a topic was hidden can still be blanked by id.
            if (!includeHidden && (isHidden(entry.topic())
                    || (capabilities != null
                        && !TopicPolicy.allows(capabilities.topicPrefixes(), entry.topic())))) {
                throw ApiException.notFound(RECORD_NOT_FOUND);
            }
            return entry;
        } finally {
            resolver.close();
        }
    }

    private static void requireId(String id) {
        if (id == null || !id.matches("^[0-9a-f]{12}/(?!\\.{1,2}$)[A-Za-z0-9_.-]+$")) {
            throw ApiException.badRequest("A quarantine id is required.");
        }
    }

    // --- redrive --------------------------------------------------------------------------------

    @Override
    public JobDtos.RedriveResponse redrive(String id, String user) {
        return redrive(id, user, null);
    }

    /**
     * Redrive with an optional caller-supplied idempotency key. Replaying the same requestId for
     * the same record returns the original outcome without creating a second job; reusing the key
     * for a different record is refused.
     */
    @Override
    public JobDtos.RedriveResponse redrive(String id, String user, String requestId) {
        JobDtos.QuarantineRecord entry = read(id);
        String key = normalizeRequestId(requestId);
        if (key != null) {
            JobDtos.RedriveResponse replayed = findIdempotent(key, id, entry.topic());
            if (replayed != null) {
                return replayed;
            }
        }
        if (entry.propertiesOmitted() || hasRedactedValue(entry.properties())) {
            // Secrets were replaced with [REDACTED] or properties were dropped at capture time:
            // replaying them would run the handler against different values than the original job.
            // Refuse before claiming the idempotency key so the key is not poisoned permanently.
            return new JobDtos.RedriveResponse(id, null, entry.topic(), "REFUSED",
                    "This record was stored with redacted or omitted properties, so it cannot be "
                            + "redriven faithfully. Re-run the source pipeline instead.");
        }
        String owner = key == null ? null : claimIdempotent(key, id);
        if (key != null && owner == null) {
            // Lost a concurrent claim race. If the winner completed, replay it; otherwise
            // refuse rather than creating a second job.
            JobDtos.RedriveResponse replayed = findIdempotent(key, id, entry.topic());
            if (replayed != null) {
                return replayed;
            }
            return new JobDtos.RedriveResponse(id, null, entry.topic(), "REFUSED",
                    "This requestId is already being applied; retry once it completes.");
        }
        Map<String, Object> properties = new LinkedHashMap<>();
        // Types decoded from the typed payload (numbers, booleans, dates, arrays) are passed
        // through unchanged; console-internal lineage/recovery stamps of the failed source are
            // stripped so they cannot leak onto this derived job.
        entry.properties().forEach((name, value) -> {
            if (!AjmProperties.isPlatformKey(name)) {
                properties.put(name, value);
            }
        });
        properties.put("ajm:requeuedFrom", entry.jobId());
        properties.put("ajm:requeuedBy", user == null ? UNKNOWN : user);
        properties.put("ajm:requeuedAt", Instant.now().toString());
        properties.put("ajm:rootJobId", entry.jobId());
        if (key != null) {
            // Stamp the job with the request identity so a retry can recover it even when the
            // idempotency completion write below fails and the claim node has no jobId yet.
            properties.put(KEY_REDRIVE_REQUEST_ID, key);
            properties.put(KEY_REDRIVE_QUARANTINE_ID, id);
        }
        Job created;
        try {
            created = jobManager.createJob(entry.topic()).properties(properties).add();
        } catch (RuntimeException exception) {
            LOG.warn("Redrive of {} failed", id, exception);
            created = null;
        }
        if (created == null) {
            if (key != null) {
                releaseIdempotent(key, owner);
            }
            return new JobDtos.RedriveResponse(id, null, entry.topic(), "ERROR",
                    "The job manager did not create a new job.");
        }
        JobDtos.RedriveResponse response = new JobDtos.RedriveResponse(id, created.getId(),
                entry.topic(), "REDRIVEN", "A new job was created from the quarantined payload.");
        // Persist the created job id before the secondary quarantine marker, shrinking the window
        // in which a crash could leave an in-progress claim without a replayable job id.
        if (key != null && !completeIdempotent(key, id, response, owner)) {
            throw new ApiException(503, "REQUEST_STORE_UNAVAILABLE",
                    "The job was created (" + created.getId() + ") but its progress could not be "
                            + "recorded. Retry with the same requestId: it will return this job "
                            + "instead of creating another.");
        }
        markRedriven(id, created.getId());
        return response;
    }

    private static String normalizeRequestId(String requestId) {
        if (requestId == null || requestId.isBlank()) {
            return null;
        }
        String trimmed = requestId.trim();
        if (trimmed.length() > 128 || ".".equals(trimmed) || "..".equals(trimmed)
                || trimmed.contains("..") || trimmed.indexOf('/') >= 0
                || trimmed.indexOf('\\') >= 0
                || trimmed.chars().anyMatch(Character::isISOControl)) {
            throw ApiException.badRequest("The requestId is not valid.");
        }
        return trimmed;
    }

    private static String idempotencyName(String requestId) {
        StringBuilder builder = new StringBuilder(requestId.length());
        for (int index = 0; index < requestId.length(); index++) {
            char character = requestId.charAt(index);
            if ((character >= 'a' && character <= 'z') || (character >= 'A' && character <= 'Z')
                    || (character >= '0' && character <= '9') || character == '.' || character == '-') {
                builder.append(character);
            } else if (character == '_') {
                // Escape the escape character too, so a literal "_20" cannot collide with an
                // encoded space and "a__b" cannot collide with "a_b".
                builder.append("__");
            } else {
                // Fixed-width hex: "_1" + "0" must not collide with the single character 0x10.
                builder.append('_').append(String.format(java.util.Locale.ROOT, "%04x",
                        (int) character));
            }
        }
        return builder.toString();
    }

    private JobDtos.RedriveResponse findIdempotent(String requestId, String id, String topic) {
        ResourceResolver resolver = serviceResolver();
        if (resolver == null) {
            return null;
        }
        try {
            Resource node = resolver.getResource(idempotencyPath() + "/"
                    + idempotencyName(requestId));
            if (node == null) {
                return null;
            }
            ValueMap values = node.getValueMap();
            String storedId = values.get("quarantineId", String.class);
            if (storedId != null && !storedId.equals(id)) {
                return new JobDtos.RedriveResponse(id, null, topic, "REFUSED",
                        "This requestId was already used for a different quarantine record.");
            }
            String jobId = values.get(KEY_JOB_ID, String.class);
            if (jobId == null) {
                // The claim exists but its completion write failed (or the claim is stale). A
                // previous attempt may already have created the job: recover it by the lineage
                // stamped on the created job instead of creating a second one.
                Job recovered = findRedrivenJob(requestId, id, topic);
                if (recovered == null) {
                    return null;
                }
                JobDtos.RedriveResponse response = new JobDtos.RedriveResponse(id, recovered.getId(),
                        topic, "REDRIVEN", "A new job was created from the quarantined payload.");
                if (completeIdempotent(requestId, id, response)) {
                    markRedriven(id, recovered.getId());
                }
                return response;
            }
            return new JobDtos.RedriveResponse(id, jobId,
                    values.get(KEY_TOPIC, topic), values.get("outcome", "REDRIVEN"),
                    values.get("message", "A new job was created from the quarantined payload."));
        } catch (ApiException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            LOG.warn("Unable to read redrive request {}", requestId, exception);
            return null;
        } finally {
            resolver.close();
        }
    }

    /**
     * Finds a job previously created for this request id and quarantine record. Looks up the
     * stamped lineage property directly first and falls back to a bounded scan when the Sling
     * template filter does not match namespaced properties.
     */
    private Job findRedrivenJob(String requestId, String id, String topic) {
        try {
            Job direct = jobManager.getJob(topic,
                    Map.of(KEY_REDRIVE_REQUEST_ID, requestId, KEY_REDRIVE_QUARANTINE_ID, id));
            if (direct != null) {
                return direct;
            }
        } catch (RuntimeException exception) {
            LOG.debug("Redrive recovery template lookup failed for {}", requestId, exception);
        }
        boolean primaryConclusive = true;
        for (JobManager.QueryType type : List.of(
                JobManager.QueryType.ALL, JobManager.QueryType.HISTORY)) {
            try {
                java.util.Collection<Job> candidates = jobManager.findJobs(type, topic,
                        SWEEP_LIMIT, (Map<String, Object>[]) null);
                if (candidates == null) {
                    continue;
                }
                if (candidates.size() >= SWEEP_LIMIT) {
                    primaryConclusive = false;
                }
                for (Job candidate : candidates) {
                    if (matchesRedrivenJob(candidate, requestId, id)) {
                        return candidate;
                    }
                }
            } catch (RuntimeException exception) {
                primaryConclusive = false;
                LOG.debug("Redrive recovery scan failed for {} in {}", requestId, type, exception);
            }
        }
        if (primaryConclusive) {
            return null;
        }
        // ALL/HISTORY share one bounded window; when a busy mixed-state topic fills it,
        // check each state's own window before concluding no earlier job exists.
        boolean fallbackConclusive = true;
        for (JobManager.QueryType type : List.of(
                JobManager.QueryType.ACTIVE, JobManager.QueryType.QUEUED,
                JobManager.QueryType.SUCCEEDED, JobManager.QueryType.ERROR,
                JobManager.QueryType.STOPPED, JobManager.QueryType.GIVEN_UP,
                JobManager.QueryType.DROPPED)) {
            try {
                java.util.Collection<Job> candidates = jobManager.findJobs(type, topic,
                        SWEEP_LIMIT, (Map<String, Object>[]) null);
                if (candidates == null) {
                    continue;
                }
                if (candidates.size() >= SWEEP_LIMIT) {
                    fallbackConclusive = false;
                }
                for (Job candidate : candidates) {
                    if (matchesRedrivenJob(candidate, requestId, id)) {
                        return candidate;
                    }
                }
            } catch (RuntimeException exception) {
                fallbackConclusive = false;
                LOG.debug("Redrive recovery scan failed for {} in {}", requestId, type, exception);
            }
        }
        if (!fallbackConclusive) {
            throw new ApiException(503, "REQUEST_RECOVERY_INCOMPLETE",
                    "An earlier redrive attempt may have created this job, but the bounded recovery "
                            + "scan could not rule it out; no duplicate job was created. Retry the "
                            + "same requestId later.");
        }
        return null;
    }

    private static boolean matchesRedrivenJob(Job candidate, String requestId, String id) {
        return candidate != null && candidate.getId() != null
                && requestId.equals(String.valueOf(candidate.getProperty(KEY_REDRIVE_REQUEST_ID)))
                && id.equals(String.valueOf(candidate.getProperty(KEY_REDRIVE_QUARANTINE_ID)));
    }

    /**
     * Atomically claims the idempotency node before a job is created, closing the TOCTOU window.
     *
     * <p>A stale claim is transferred by committing a fresh {@code claimOwner} + {@code claimLease}
     * and re-reading the node to verify ownership; two concurrent reclaims cannot both win. Returns
     * the winning owner token, or null when the key is held by a live/incomplete claim.</p>
     */
    private String claimIdempotent(String requestId, String id) {
        ResourceResolver resolver = serviceResolver();
        if (resolver == null) {
            throw new ApiException(503, "REQUEST_STORE_UNAVAILABLE",
                    "The redrive request could not be recorded, so nothing was redriven.");
        }
        String name = idempotencyName(requestId);
        String path = idempotencyPath() + "/" + name;
        String owner = ClaimService.newOwner();
        try {
            Resource parent = ensurePath(resolver, idempotencyPath());
            Resource existing = resolver.getResource(path);
            if (existing != null) {
                ValueMap values = existing.getValueMap();
                String storedQuarantine = values.get("quarantineId", String.class);
                if (storedQuarantine != null && !storedQuarantine.equals(id)) {
                    return null;
                }
                if (values.get(KEY_JOB_ID, String.class) != null) {
                    return null;
                }
                String status = values.get("status", String.class);
                        // A claim with no status is not ours to reclaim (e.g. a partial legacy record).
                if (!"IN_PROGRESS".equals(status)
                        || !ClaimService.isStale(values, STALE_CLAIM_MS)) {
                    return null;
                }
                Map<String, Object> reclaim = new LinkedHashMap<>();
                reclaim.put("status", "IN_PROGRESS");
                reclaim.put("created", java.util.Date.from(Instant.now()));
                return ClaimService.reclaim(resolver, path, existing, owner, reclaim) ? owner : null;
            }
            Map<String, Object> stored = new LinkedHashMap<>();
            stored.put(JcrConstants.JCR_PRIMARYTYPE, JcrConstants.NT_UNSTRUCTURED);
            stored.put("action", "REDRIVE");
            stored.put("status", "IN_PROGRESS");
            stored.put("quarantineId", id);
            stored.put("created", java.util.Date.from(Instant.now()));
            return ClaimService.create(resolver, path, () -> parent, name, stored, owner)
                    ? owner : null;
        } catch (Exception exception) {
            LOG.warn("Unable to claim redrive request {}", requestId, exception);
            try {
                resolver.revert();
            } catch (RuntimeException ignored) {
                // Best effort revert; the store outage is still reported below.
            }
            throw new ApiException(503, "REQUEST_STORE_UNAVAILABLE",
                    "The redrive request could not be recorded, so nothing was redriven.");
        } finally {
            resolver.close();
        }
    }

    private boolean completeIdempotent(String requestId, String id,
                                       JobDtos.RedriveResponse response) {
        return completeIdempotent(requestId, id, response, null);
    }

                                       /** Persists the created jobId in the claim node itself so recovery needs no 9x1000 scans. */
    private boolean completeIdempotent(String requestId, String id,
                                       JobDtos.RedriveResponse response, String owner) {
        if (response == null || response.jobId() == null) {
            return false;
        }
        ResourceResolver resolver = serviceResolver();
        if (resolver == null) {
            return false;
        }
        try {
            Resource node = resolver.getResource(idempotencyPath() + "/"
                    + idempotencyName(requestId));
            if (node == null) {
                return false;
            }
            // Pre-commit ownership check: rejects a claim already reclaimed by another worker.
            // JCR has no per-property CAS, so a worker paused across the stale-lease reclaim
            // window can still race the winner between this read and the commit below.
            if (owner != null && !ClaimService.isOwnedBy(node.getValueMap(), owner)) {
                LOG.warn("Redrive request {} is no longer owned by this caller", requestId);
                return false;
            }
            ModifiableValueMap values = node.adaptTo(ModifiableValueMap.class);
            if (values == null) {
                return false;
            }
            values.put("status", "COMPLETED");
            values.put("quarantineId", id);
            values.put(KEY_JOB_ID, response.jobId());
            values.put(KEY_TOPIC, response.topic());
            values.put("outcome", response.outcome());
            values.put("message", response.message());
            resolver.commit();
            return true;
        } catch (Exception exception) {
            LOG.warn("Unable to complete redrive request {}", requestId, exception);
            resolver.revert();
            return false;
        } finally {
            resolver.close();
        }
    }

    private void releaseIdempotent(String requestId, String owner) {
        ResourceResolver resolver = serviceResolver();
        if (resolver == null) {
            return;
        }
        try {
            Resource node = resolver.getResource(idempotencyPath() + "/"
                    + idempotencyName(requestId));
            // Pre-commit ownership check; the read-to-delete window is not a JCR property CAS.
            if (node == null || !ClaimService.isOwnedBy(node.getValueMap(), owner)) {
                return;
            }
            resolver.delete(node);
            resolver.commit();
        } catch (Exception exception) {
            LOG.warn("Unable to release redrive request {}", requestId, exception);
            resolver.revert();
        } finally {
            resolver.close();
        }
    }

    private static boolean hasRedactedValue(Object value) {
        if (value == null) {
            return false;
        }
        if (value instanceof String text) {
            return text.toUpperCase(java.util.Locale.ROOT).contains(JobMapper.REDACTED);
        }
        if (value instanceof Map<?, ?> map) {
            return containsRedaction(map.values());
        }
        if (value instanceof Iterable<?> iterable) {
            return containsRedaction(iterable);
        }
        if (value.getClass().isArray()) {
            return hasRedactedValueInArray(value);
        }
        return false;
    }

    private static boolean containsRedaction(Iterable<?> values) {
        for (Object item : values) {
            if (hasRedactedValue(item)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasRedactedValueInArray(Object array) {
        if (array instanceof char[] chars) {
            return hasRedactedValue(new String(chars));
        }
        if (isPrimitiveNonCharArray(array)) {
            return false;
        }
        int length = java.lang.reflect.Array.getLength(array);
        for (int index = 0; index < length; index++) {
            if (hasRedactedValue(java.lang.reflect.Array.get(array, index))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isPrimitiveNonCharArray(Object array) {
        return array instanceof byte[] || array instanceof int[] || array instanceof long[]
                || array instanceof short[] || array instanceof double[]
                || array instanceof float[] || array instanceof boolean[];
    }

    private void markRedriven(String id, String jobId) {
        ResourceResolver resolver = serviceResolver();
        if (resolver == null) {
            return;
        }
        try {
            Resource node = resolver.getResource(quarantinePath() + "/" + id);
            if (node == null) {
                return;
            }
            ModifiableValueMap map = node.adaptTo(ModifiableValueMap.class);
            if (map == null) {
                return;
            }
            map.put("redriveJobId", jobId);
            map.put("redrivenAt", java.util.Date.from(Instant.now()));
            resolver.commit();
        } catch (Exception exception) {
            LOG.warn("Unable to mark quarantine record {} as redriven", id, exception);
            resolver.revert();
        } finally {
            resolver.close();
        }
    }

    // --- redaction -----------------------------------------------------------------------

    /**
     * Overwrites the stored copy in place. The payload is a single JSON property, so "redacting" a
     * field means rewriting the JSON without it and committing; there is no shadow copy.
     *
     * <p><b>What this cannot do.</b> It cannot reach a repository backup, a TarMK segment still
     * retaining the old value, or - if the node were versionable - an earlier version. The response
     * says which of those apply rather than implying the value is gone everywhere.</p>
     */
    @Override
    public JobDtos.RedactionResult redact(String id, String user, String reason) {
        requireId(id);
        ResourceResolver resolver = serviceResolver();
        if (resolver == null) {
            throw ApiException.unavailable(STORE_UNAVAILABLE);
        }
        try {
            Resource node = resolver.getResource(quarantinePath() + "/" + id);
            if (node == null) {
                throw ApiException.notFound(RECORD_NOT_FOUND);
            }
            ValueMap stored = node.getValueMap();
            boolean already = stored.get(KEY_REDACTED_AT, java.util.Date.class) != null;
            List<String> cleared = new ArrayList<>();
            String versioningDetail = versioningDetail(node);
            if (already) {
                cleared.addAll(List.of(stored.get("redactedFields", new String[0])));
            } else {
                cleared.addAll(applyRedaction(resolver, node, stored, user, reason));
            }
            return new JobDtos.RedactionResult(id, user, reason, List.copyOf(cleared), already,
                    versioningDetail.startsWith("versionable"), versioningDetail,
                    IRREVERSIBILITY_CAVEAT, Instant.now().toString());
        } catch (ApiException exception) {
            throw exception;
        } catch (Exception exception) {
            LOG.warn("Unable to redact quarantine record {}", id, exception);
            resolver.revert();
            throw ApiException.unavailable("The quarantine record could not be redacted.");
        } finally {
            resolver.close();
        }
    }

    private static List<String> applyRedaction(ResourceResolver resolver, Resource node,
            ValueMap stored, String user, String reason)
            throws JsonProcessingException, org.apache.sling.api.resource.PersistenceException {
        Map<String, Object> payload = parsePayload(stored.get(KEY_PAYLOAD, String.class));
        List<String> cleared = clearSensitiveFields(payload);
        payload.put(KEY_REDACTED_AT, Instant.now().toString());
        payload.put("redactedBy", user == null ? UNKNOWN : user);
        ModifiableValueMap values = node.adaptTo(ModifiableValueMap.class);
        if (values == null) {
            throw ApiException.unavailable("The quarantine record cannot be modified.");
        }
        String rewritten = Json.MAPPER.writeValueAsString(payload);
        values.put(KEY_PAYLOAD, rewritten);
        // the stored byte ceiling and diagnostics use KEY_BYTES, so a smaller redacted
        // payload must update it in the same commit or size estimates stay permanently inflated.
        values.put(KEY_BYTES, (long) rewritten.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
        values.put(KEY_REDACTED_AT, java.util.Date.from(Instant.now()));
        values.put("redactedBy", user == null ? UNKNOWN : user);
        values.put("redactionReason", reason == null ? "" : reason);
        values.put("redactedFields", cleared.toArray(new String[0]));
        resolver.commit();
        return cleared;
    }

    private static List<String> clearSensitiveFields(Map<String, Object> payload) {
        List<String> cleared = new ArrayList<>();
        for (String field : List.of(KEY_RESULT_MESSAGE, KEY_STACK, KEY_LOG_TAIL)) {
            if (payload.remove(field) != null) {
                cleared.add(field);
            }
        }
        if (payload.get(KEY_PROPERTIES) instanceof Map<?, ?> properties && !properties.isEmpty()) {
            payload.remove(KEY_PROPERTIES);
            payload.remove(KEY_PROPERTY_TYPES);
            payload.put(KEY_PROPERTIES_OMITTED, true);
            cleared.add(KEY_PROPERTIES);
        }
        return cleared;
    }

    private static Map<String, Object> parsePayload(String json) throws JsonProcessingException {
        return json == null || json.isBlank()
                ? new LinkedHashMap<>()
                : Json.MAPPER.readValue(json, new TypeReference<Map<String, Object>>() { });
    }

    static final String IRREVERSIBILITY_CAVEAT =
            "The stored copy was overwritten in place. This is irreversible for the live repository "
                    + "only: a repository backup (or, if the node were versionable, a JCR version) "
                    + "taken before this redaction still contains the original value, and the "
                    + "underlying storage segments are not rewritten by a property update. Treat the "
                    + "redacted fields as removed from the API, not as destroyed evidence.";

    /** Whether this node has a version history, which would keep the pre-redaction value. */
    private static String versioningDetail(Resource node) {
        try {
            javax.jcr.Node jcrNode = node.adaptTo(javax.jcr.Node.class);
            if (jcrNode == null) {
                return "unknown: the node could not be adapted to JCR, so versioning could not be checked";
            }
            if (jcrNode.isNodeType("mix:versionable")) {
                return "versionable: this node has mix:versionable, so earlier versions still hold "
                        + "the pre-redaction value";
            }
            if (jcrNode.hasProperty("jcr:versionHistory")) {
                return "versionable: a jcr:versionHistory property exists, so earlier versions may "
                        + "hold the pre-redaction value";
            }
            return "not versionable: no mix:versionable or jcr:versionHistory on this node, so the "
                    + "repository holds no earlier version of it";
        } catch (Exception exception) {
            return "unknown: versioning could not be checked (" + exception.getClass().getSimpleName()
                    + ")";
        }
    }

    // --- eviction -------------------------------------------------------------------------------

    /** TTL first, then oldest-first until the total is under the ceiling. */
    @Override
    public void evict() {
        ResourceResolver resolver = serviceResolver();
        if (resolver == null) {
            return;
        }
        try {
            evictOn(resolver);
        } finally {
            closeQuietly(resolver);
        }
    }

    private void evictOn(ResourceResolver resolver) {
        evictOn(resolver, null);
    }

        /** TTL first, then oldest-first, tolerating concurrent per-child deletes. */
    private void evictOn(ResourceResolver resolver, BooleanSupplier cancelled) {
        try {
            Resource base = resolver.getResource(quarantinePath());
            if (base == null) {
                return;
            }
            long cutoff = System.currentTimeMillis()
                    - settings.quarantineRetentionDays() * 24L * 60L * 60L * 1000L;
            long ceiling = settings.quarantineMaxMegabytes() * 1024L * 1024L;
            record EvictCandidate(Resource node, long captured, long bytes) {
            }
            List<EvictCandidate> all = new ArrayList<>();
            long total = 0;
            for (Resource group : base.getChildren()) {
                for (Resource child : group.getChildren()) {
                    ValueMap vm = child.getValueMap();
                    long bytes = vm.get(KEY_BYTES, 0L);
                    java.util.Date capturedDate = vm.get(KEY_CAPTURED, java.util.Date.class);
                    long captured = capturedDate == null ? 0L : capturedDate.getTime();
                    all.add(new EvictCandidate(child, captured, bytes));
                    total += bytes;
                }
            }
            all.sort(Comparator.comparingLong(EvictCandidate::captured));
            java.util.Set<String> touchedGroups = new java.util.LinkedHashSet<>();
            int inBatch = 0;
            for (EvictCandidate candidate : all) {
                if (cancelled != null && cancelled.getAsBoolean()) {
                    break;
                }
                long captured = candidate.captured();
                boolean expired = captured > 0 && captured < cutoff;
                if (expired || total > ceiling) {
                    Resource child = candidate.node();
                    long bytes = candidate.bytes();
                    Resource parent = child.getParent();
                    try {
                        resolver.delete(child);
                    } catch (RuntimeException exception) {
                        // A concurrent capture/eviction/retention run may have removed this child
                        // between the initial walk and the delete. Skip it without abandoning the
                                // rest of the batch.
                        LOG.debug("Quarantine record {} disappeared during eviction",
                                child.getPath(), exception);
                        continue;
                    }
                    total -= bytes;
                    if (parent != null) {
                        touchedGroups.add(parent.getPath());
                    }
                    inBatch++;
                    if (inBatch >= EVICT_BATCH_SIZE) {
                        resolver.commit();
                        inBatch = 0;
                        // Recompute at the batch boundary: the pre-commit snapshot cannot know
                    // about concurrent writes or deletes on an active cluster.
                        total = recomputeTotal(resolver);
                    }
                }
            }
            if (inBatch > 0) {
                resolver.commit();
            }
            if (!touchedGroups.isEmpty() && (cancelled == null || !cancelled.getAsBoolean())) {
                // Prune fingerprint folders left empty by the deletions so the tree cannot grow
                // empty parents indefinitely.
                ClaimService.refreshQuietly(resolver);
                boolean pruned = false;
                for (String groupPath : touchedGroups) {
                    Resource group = resolver.getResource(groupPath);
                    if (group != null && !group.getChildren().iterator().hasNext()) {
                        try {
                        resolver.delete(group);
                        pruned = true;
                        } catch (RuntimeException exception) {
                            LOG.debug("Quarantine folder {} disappeared during pruning",
                                    groupPath, exception);
                        }
                    }
                }
                if (pruned) {
                    resolver.commit();
                }
            }
        } catch (Exception exception) {
            LOG.warn("Quarantine eviction failed", exception);
            revertQuietly(resolver);
        }
    }

    private long recomputeTotal(ResourceResolver resolver) {
        ClaimService.refreshQuietly(resolver);
        Resource base = resolver.getResource(quarantinePath());
        if (base == null) {
            return 0L;
        }
        long total = 0;
        for (Resource group : base.getChildren()) {
            for (Resource child : group.getChildren()) {
                total += child.getValueMap().get(KEY_BYTES, 0L);
            }
        }
        return total;
    }

    @Override
    public long sizeBytes() {
        ResourceResolver resolver = serviceResolver();
        if (resolver == null) {
            // 0 would read as a healthy empty store; the diagnostics caller turns this into a
            // named error in its quarantine block instead.
            throw new IllegalStateException("The quarantine store has no service resolver");
        }
        try {
            Resource base = resolver.getResource(quarantinePath());
            if (base == null) {
                return 0;
            }
            long total = 0;
            for (Resource group : base.getChildren()) {
                for (Resource child : group.getChildren()) {
                    total += child.getValueMap().get(KEY_BYTES, 0L);
                }
            }
            return total;
        } finally {
            resolver.close();
        }
    }

    // --- mapping --------------------------------------------------------------------------------

    private JobDtos.QuarantineRecord map(Resource node) {
        ValueMap stored = node.getValueMap();
        String json = stored.get(KEY_PAYLOAD, String.class);
        if (json == null || json.isBlank()) {
            return null;
        }
        Map<String, Object> payload;
        try {
            payload = parsePayload(json);
        } catch (Exception exception) {
            LOG.warn("Quarantine record {} has an unreadable payload", node.getPath(), exception);
            return null;
        }
        java.util.Date redriven = stored.get("redrivenAt", java.util.Date.class);
        return new JobDtos.QuarantineRecord(
                string(payload.get("id")),
                string(payload.get(KEY_JOB_ID)),
                string(payload.get(KEY_FINGERPRINT)),
                string(payload.get(KEY_TOPIC)),
                string(payload.get("topicLabel")),
                string(payload.get(KEY_QUEUE)),
                string(payload.get("state")),
                string(payload.get("slingState")),
                string(payload.get(KEY_RESULT_MESSAGE)),
                decodeProperties(payload.get(KEY_PROPERTIES), payload.get(KEY_PROPERTY_TYPES)),
                Boolean.TRUE.equals(payload.get(KEY_PROPERTIES_OMITTED)),
                string(payload.get(KEY_STACK)),
                string(payload.get(KEY_LOG_TAIL)),
                Boolean.TRUE.equals(payload.get("stackTruncated")),
                Boolean.TRUE.equals(payload.get("logTruncated")),
                string(payload.get("capturedAt")),
                string(payload.get("createdInstance")),
                string(payload.get("targetInstance")),
                stored.get(KEY_BYTES, 0L),
                stored.get("redriveJobId", String.class),
                redriven == null ? null : redriven.toInstant().toString());
    }

    private static Map<String, Object> decodeProperties(Object raw, Object rawTypes) {
        if (!(raw instanceof Map<?, ?> map)) {
            return Map.of();
        }
        Map<?, ?> types = rawTypes instanceof Map<?, ?> typeMap ? typeMap : Map.of();
        Map<String, Object> decoded = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (entry.getKey() == null) {
                continue;
            }
            String name = String.valueOf(entry.getKey());
            Object value = entry.getValue();
            Object type = types.get(name);
            decoded.put(name, type instanceof String typeName
                    ? decodeTyped(value, typeName) : value);
        }
        return decoded;
    }

    private static Object decodeTyped(Object value, String type) {
        try {
            if ("date".equals(type) && value instanceof String text) {
                return java.util.Date.from(Instant.parse(text));
            }
            if ("calendar".equals(type) && value instanceof String text) {
                java.util.Calendar calendar = new java.util.GregorianCalendar(
                        java.util.TimeZone.getTimeZone("UTC"));
                calendar.setTime(java.util.Date.from(Instant.parse(text)));
                return calendar;
            }
            if (type.startsWith("array:") && value instanceof List<?> list) {
                Class<?> component = componentType(type.substring("array:".length()));
                Object array = java.lang.reflect.Array.newInstance(component, list.size());
                for (int index = 0; index < list.size(); index++) {
                    java.lang.reflect.Array.set(array, index, coerce(list.get(index), component));
                }
                return array;
            }
            if ("list".equals(type) && value instanceof List<?> list) {
                return new ArrayList<>(list);
            }
            if (type.startsWith("number:") && value instanceof Number number) {
                return typedNumber(number, type.substring("number:".length()));
            }
        } catch (RuntimeException exception) {
            // A type tag we cannot honour must not make the record unreadable; keep the JSON value.
            LOG.debug("Unable to restore quarantine property type {}", type, exception);
        }
        return value;
    }

    private static Number typedNumber(Number number, String typeName) {
        return switch (typeName) {
            case "java.lang.Integer" -> number.intValue();
            case "java.lang.Long" -> number.longValue();
            case "java.lang.Short" -> number.shortValue();
            case "java.lang.Byte" -> number.byteValue();
            case "java.lang.Double" -> number.doubleValue();
            case "java.lang.Float" -> number.floatValue();
            case "java.math.BigInteger" -> new java.math.BigInteger(String.valueOf(number));
            case "java.math.BigDecimal" -> new java.math.BigDecimal(String.valueOf(number));
            default -> number;
        };
    }

    private static Class<?> componentType(String name) {
        return switch (name) {
            case "int" -> int.class;
            case "long" -> long.class;
            case "short" -> short.class;
            case "byte" -> byte.class;
            case "double" -> double.class;
            case "float" -> float.class;
            case "boolean" -> boolean.class;
            case "char" -> char.class;
            case "java.lang.String" -> String.class;
            case "java.lang.Integer" -> Integer.class;
            case "java.lang.Long" -> Long.class;
            case "java.lang.Short" -> Short.class;
            case "java.lang.Byte" -> Byte.class;
            case "java.lang.Double" -> Double.class;
            case "java.lang.Float" -> Float.class;
            case "java.lang.Boolean" -> Boolean.class;
            case "java.lang.Character" -> Character.class;
            default -> {
                try {
                    yield Class.forName(name);
                } catch (ClassNotFoundException exception) {
                    yield Object.class;
                }
            }
        };
    }

    private static Object coerce(Object value, Class<?> component) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            Object numeric = coerceNumber(number, component);
            if (numeric != null) {
                return numeric;
            }
        }
        if (needsConversion(component, boolean.class, Boolean.class)) {
            return coerceBoolean(value);
        }
        if (needsConversion(component, char.class, Character.class)) {
            return coerceChar(value);
        }
        if (component == String.class) {
            return String.valueOf(value);
        }
        return value;
    }

    private static Object coerceNumber(Number number, Class<?> component) {
        if (needsConversion(component, int.class, Integer.class)) {
            return number.intValue();
        }
        if (needsConversion(component, long.class, Long.class)) {
            return number.longValue();
        }
        if (needsConversion(component, short.class, Short.class)) {
            return number.shortValue();
        }
        if (needsConversion(component, byte.class, Byte.class)) {
            return number.byteValue();
        }
        if (needsConversion(component, double.class, Double.class)) {
            return number.doubleValue();
        }
        if (needsConversion(component, float.class, Float.class)) {
            return number.floatValue();
        }
        return null;
    }

    private static boolean needsConversion(Class<?> component, Class<?> primitive, Class<?> boxed) {
        return component == primitive || component == boxed;
    }

    private static Boolean coerceBoolean(Object value) {
        return value instanceof Boolean bool ? bool : Boolean.valueOf(String.valueOf(value));
    }

    private static Character coerceChar(Object value) {
        if (value instanceof Character character) {
            return character;
        }
        String text = String.valueOf(value);
        return text.isEmpty() ? '\0' : text.charAt(0);
    }

    private static String string(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static String iso(java.util.Calendar value) {
        return value == null ? null : value.toInstant().toString();
    }

    /**
     * The stack is whatever the progress log lines that look like stack frames or exception causes
     * contain; Sling does not expose the thrown exception, so this is the best evidence available.
     * Every line is byte-capped <em>before</em> redaction so one enormous log line cannot make the
     * quarantine worker OOM.
     */
    private static String stack(String[] log, String message) {
        StringBuilder builder = new StringBuilder();
        long used = 0;
        if (isStackMessage(message)) {
            used = appendStackEntry(builder, JobMapper.redactText(truncate(message, MAX_STACK_BYTES)), used);
        }
        if (log != null) {
            for (String line : log) {
                if (line == null) {
                    continue;
                }
                String trimmed = line.trim();
                if (!isStackLine(trimmed)) {
                    continue;
                }
                String capped = truncate(trimmed, MAX_STACK_BYTES);
                used = appendStackEntry(builder, JobMapper.redactText(capped), used);
                if (used >= MAX_STACK_BYTES) {
                    break;
                }
            }
        }
        return builder.isEmpty() ? null : truncate(builder.toString(), MAX_STACK_BYTES);
    }

    private static boolean isStackMessage(String message) {
        return message != null
                && (message.contains("\n\tat ") || message.contains("Caused by"));
    }

    private static boolean isStackLine(String trimmed) {
        return trimmed.startsWith("at ") || trimmed.startsWith("Caused by:")
                || trimmed.contains("Exception:") || trimmed.contains("Error:");
    }

    private static long appendStackEntry(StringBuilder builder, String line, long used) {
        if (used >= MAX_STACK_BYTES) {
            return used;
        }
        int lineBytes = line.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
        int separator = builder.isEmpty() ? 0 : 1;
        if (used + separator + lineBytes > MAX_STACK_BYTES) {
            return MAX_STACK_BYTES;
        }
        if (separator > 0) {
            builder.append('\n');
        }
        builder.append(line);
        return used + separator + lineBytes;
    }

        /** Bounded deque, newest-first collection, with each line capped before redaction. */
    private static String logTail(String[] log) {
        if (log == null || log.length == 0) {
            return null;
        }
        Deque<String> lines = new ArrayDeque<>();
        long used = 0;
            // Collect a little more than the cap, then cut once, so a single enormous line still
            // leaves a truncated tail instead of an empty one.
        int budget = MAX_LOG_BYTES * 2;
        for (int index = log.length - 1; index >= 0; index--) {
            String raw = log[index] == null ? "" : log[index];
            String capped = truncate(raw, MAX_LOG_BYTES);
            String redacted = JobMapper.redactText(capped);
            int bytes = redacted.getBytes(java.nio.charset.StandardCharsets.UTF_8).length + 1;
            if (used + bytes > budget) {
                break;
            }
            lines.addFirst(redacted);
            used += bytes;
        }
        if (lines.isEmpty()) {
            return null;
        }
        StringBuilder builder = new StringBuilder();
        for (String line : lines) {
            builder.append(line).append('\n');
        }
        return truncate(builder.toString().trim(), MAX_LOG_BYTES);
    }

    public static String truncate(String value, int maxBytes) {
        if (value == null) {
            return null;
        }
        byte[] bytes = value.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        if (bytes.length <= maxBytes) {
            return value;
        }
        byte[] suffixBytes = TRUNCATION_SUFFIX.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        int budget = Math.max(0, maxBytes - suffixBytes.length);
        // Cutting at a byte boundary can split a multi-byte character; cut on a char boundary.
        StringBuilder builder = new StringBuilder();
        int used = 0;
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            int size = String.valueOf(character).getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
            if (used + size > budget) {
                break;
            }
            builder.append(character);
            used += size;
        }
        return builder + TRUNCATION_SUFFIX;
    }

    /** A job id is not a JCR name; replace everything a path segment cannot contain. */
    static String safeName(String value) {
        return value == null ? UNKNOWN : value.replaceAll("[^A-Za-z0-9_.-]", "_");
    }

    // --- plumbing -------------------------------------------------------------------------------

    private String quarantinePath() {
        return QUARANTINE_PATH;
    }

    private String idempotencyPath() {
        return IDEMPOTENCY_PATH;
    }

    private Resource ensurePath(ResourceResolver resolver, String path) throws Exception {
        Resource existing = resolver.getResource(path);
        if (existing != null) {
            return existing;
        }
        int slash = path.lastIndexOf('/');
        Resource parent = ensurePath(resolver, path.substring(0, slash));
        String name = path.substring(slash + 1);
        try {
            return resolver.create(parent, name,
                    Map.of(JcrConstants.JCR_PRIMARYTYPE, JcrConstants.NT_UNSTRUCTURED));
        } catch (org.apache.sling.api.resource.PersistenceException exception) {
            // Another writer created the same folder between our read and create: refresh so a
            // committed sibling node is visible, then reuse it instead of failing the capture.
            resolver.refresh();
            Resource created = resolver.getResource(path);
            if (created != null) {
                return created;
            }
            throw exception;
        }
    }

    private ResourceResolver serviceResolver() {
        Optional<ResourceResolver> opened =
                ServiceResolvers.tryOpen(resolverFactory, settings.writeSubservice());
        if (opened.isEmpty()) {
            LOG.warn("The quarantine store has no service resolver");
            return null;
        }
        return opened.get();
    }
}

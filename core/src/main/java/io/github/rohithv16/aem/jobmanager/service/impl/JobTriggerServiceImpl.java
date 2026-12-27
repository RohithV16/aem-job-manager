package io.github.rohithv16.aem.jobmanager.service.impl;

import io.github.rohithv16.aem.jobmanager.service.ActionRequestStore;
import io.github.rohithv16.aem.jobmanager.service.JobQuery;
import io.github.rohithv16.aem.jobmanager.service.JobQueryService;
import io.github.rohithv16.aem.jobmanager.service.JobTriggerService;
import io.github.rohithv16.aem.jobmanager.service.TopicCatalog;

import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.security.TopicPolicy;
import io.github.rohithv16.aem.jobmanager.util.JobMapper;
import org.apache.sling.event.jobs.Job;
import org.apache.sling.event.jobs.JobManager;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * The server half of the Trigger dashboard. The servlet owns the HTTP gates (tier, CSRF, role,
 * writable, reason, INTENT audit); this service owns payload assembly and idempotent creation,
 * reusing the action request store so a retry with the same requestId replays the created job
 * instead of firing it twice.
 */
@Component(service = JobTriggerService.class, immediate = true)
public class JobTriggerServiceImpl implements JobTriggerService {

    private static final Logger LOG = LoggerFactory.getLogger(JobTriggerServiceImpl.class);
    private static final String JOB_TRIGGER = "JOB_TRIGGER";
    private static final String PARAMETER_PREFIX = "Parameter '";
    static final String KEY_TRIGGER_REQUEST_ID = "ajm:triggerRequestId";
    static final String KEY_TRIGGER_FINGERPRINT = "ajm:triggerFingerprint";
    private static final int RECOVERY_SCAN_LIMIT = 1000;

    /** Same display budget the job detail uses (32 KiB of sanitized property text). */
    private static final int MAX_PROPERTY_BYTES = 32 * 1024;

    private static final Pattern REQUEST_ID = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

    @Reference
    private JobManager jobManager;

    @Reference
    private TopicCatalog catalog;

    @Reference
    private ActionRequestStore requestStore;

    @Reference
    private JobQueryService queryService;

    @Reference
    private JobManagerSettings settings;

    @Override
    public Template template(String jobId, JobDtos.Capabilities capabilities) {
        return buildTemplate(resolveJob(jobId, capabilities));
    }

    @Override
    public Template templateByTopic(String topic, JobDtos.Capabilities capabilities) {
        if (topic == null || topic.isBlank()) {
            throw ApiException.badRequest("A topic is required to read a template.");
        }
        String wanted = topic.trim();
        if (catalog != null && catalog.isHidden(wanted)) {
            throw new ApiException(404, "NO_SUCCESSFUL_JOB",
                    "No successful job on that topic is available in the retained history.");
        }
        requireScope(capabilities, wanted);
        JobQuery query = new JobQuery("all", java.util.Set.of(wanted), java.util.Set.of("SUCCEEDED"),
                java.util.Set.of(), null, "", null, null, 1, null, "created", "desc", false, null, null);
        JobDtos.ListResponse page = queryService.list(query, capabilities);
        if (page.jobs() == null || page.jobs().isEmpty()) {
            throw new ApiException(404, "NO_SUCCESSFUL_JOB",
                    "No successful job on topic " + wanted + " in the retained history.");
        }
        return buildTemplate(resolveJob(page.jobs().get(0).id(), capabilities));
    }

    private Template buildTemplate(Job job) {
        Map<String, Object> raw = payloadProperties(job);
        // The same configured patterns the detail view applies: the template is a display form
        // and must not leak a value the detail view would mask.
        JobMapper.Sanitized display = settings == null
                ? JobMapper.sanitize(raw, MAX_PROPERTY_BYTES)
                : JobMapper.sanitize(raw, MAX_PROPERTY_BYTES, settings.redactPropertyPatterns());
        Map<String, Object> shown = display.properties();
        List<TemplateEntry> entries = new ArrayList<>();
        for (Map.Entry<String, Object> entry : shown.entrySet()) {
            Object rawValue = raw.get(entry.getKey());
            String value = entry.getValue() == null ? "" : String.valueOf(entry.getValue());
            boolean redacted = JobMapper.REDACTED.equals(value);
            entries.add(new TemplateEntry(entry.getKey(), value, valueType(rawValue), redacted,
                    truncated(rawValue)));
        }
        return new Template(job.getId(), job.getTopic(), List.copyOf(entries), display.omitted());
    }

    @Override
    public TriggerResult trigger(TriggerCommand command) {
        String topic = command.topic() == null ? "" : command.topic().trim();
        if (topic.isBlank()) {
            throw ApiException.badRequest("A topic is required to trigger a job.");
        }
        requireKnownTopic(topic);
        requireScope(command.capabilities(), topic);

        Map<String, Object> params = validateParams(command.params());
        List<String> removeKeys = validateRemoveKeys(command.removeKeys());
        String requestId = requestId(command.requestId());
        String fingerprint = fingerprint(command, topic, params, removeKeys);
        Map<String, Object> payload = buildPayload(command, topic, params, removeKeys);
        String owner = null;
        if (requestId != null) {
            // Stamp the created job with the request identity so a retry after a failed applied
            // marker or completion write can recover it instead of creating a duplicate.
            payload.put(KEY_TRIGGER_REQUEST_ID, requestId);
            payload.put(KEY_TRIGGER_FINGERPRINT, fingerprint);
            ClaimOutcome claim = claimTrigger(requestId, fingerprint, topic, command.user());
            if (!claim.proceed()) {
                return claim.result();
            }
            owner = claim.owner();
        }

        Job created = createTriggerJob(topic, payload);
        if (created == null) {
            if (requestId != null) {
                abandonClaim(requestId, owner);
            }
            throw new ApiException(503, "JOB_CREATE_FAILED",
                    "The job manager did not accept the job, so nothing was triggered. Retry is safe.");
        }
        String createdJobId = created.getId();
        if (requestId != null) {
            markAppliedOrFail(requestId, createdJobId, owner);
            completeOrFail(requestId, topic, createdJobId, owner);
        }
        return new TriggerResult(createdJobId, topic, false);
    }

    private void markAppliedOrFail(String requestId, String createdJobId, String owner) {
        boolean marked = requestStore instanceof ActionRequestStoreImpl impl && owner != null
                ? impl.markAppliedOwned(requestId, createdJobId, owner)
                : requestStore.markApplied(requestId, createdJobId);
        if (!marked) {
            ApiException failure = new ApiException(503, "REQUEST_STORE_UNAVAILABLE",
                    "The job was created (" + createdJobId + ") but its progress could not be "
                            + "recorded. Check the job list; use a new requestId before triggering "
                            + "again.");
            recordFailureState(requestId, owner, failure);
            throw failure;
        }
    }

    private Map<String, Object> buildPayload(TriggerCommand command, String topic,
                                             Map<String, Object> params,
                                             List<String> removeKeys) {
        Map<String, Object> payload = new LinkedHashMap<>();
        if (command.templateJobId() != null && !command.templateJobId().isBlank()) {
            Job templateJob = resolveJob(command.templateJobId().trim(), command.capabilities());
            if (!topic.equals(templateJob.getTopic())) {
                throw new ApiException(400, "TEMPLATE_TOPIC_MISMATCH",
                        "The template job is on topic " + templateJob.getTopic()
                                + "; a template only fills parameters for its own topic.");
            }
            payload.putAll(payloadProperties(templateJob));
        }
        removeKeys.forEach(payload::remove);
        payload.putAll(params);
        if (payload.size() > JobMapper.MAX_PROPERTIES) {
            throw ApiException.badRequest("Too many parameters: at most " + JobMapper.MAX_PROPERTIES
                    + " are allowed on one job. This trigger carries " + payload.size() + ".");
        }
        return payload;
    }

    private ClaimOutcome claimTrigger(String requestId, String fingerprint, String topic, String user) {
        if (requestStore instanceof ActionRequestStoreImpl impl) {
            ActionRequestStoreImpl.ClaimAttempt attempt;
            try {
                attempt = impl.claimAndReadApplied(requestId, fingerprint, JOB_TRIGGER, user, 1);
            } catch (RuntimeException exception) {
                LOG.warn("Trigger request store unavailable for {}", requestId, exception);
                throw new ApiException(503, "REQUEST_STORE_UNAVAILABLE",
                        "The request could not be recorded, so no job was triggered.");
            }
            if (!attempt.claimed()) {
                return new ClaimOutcome(false,
                        replayOrRefuse(requestId, fingerprint, topic), null);
            }
            String owner = attempt.owner();
            if (!attempt.applied().isEmpty()) {
                String createdJobId = attempt.applied().iterator().next();
                completeOrFail(requestId, topic, createdJobId, owner);
                return new ClaimOutcome(false,
                        new TriggerResult(createdJobId, topic, true), owner);
            }
            Job recovered = findTriggeredJob(requestId, fingerprint, topic, attempt.hadPrior());
            if (recovered != null) {
                String createdJobId = recovered.getId();
                markAppliedOrFail(requestId, createdJobId, owner);
                completeOrFail(requestId, topic, createdJobId, owner);
                return new ClaimOutcome(false,
                        new TriggerResult(createdJobId, topic, true), owner);
            }
            return new ClaimOutcome(true, null, owner);
        }
        ActionRequestStore.Entry prior = requestStore.find(requestId);
        boolean claimed;
        try {
            claimed = requestStore.claim(requestId, fingerprint, JOB_TRIGGER, user, 1);
        } catch (RuntimeException exception) {
            LOG.warn("Trigger request store unavailable for {}", requestId, exception);
            throw new ApiException(503, "REQUEST_STORE_UNAVAILABLE",
                    "The request could not be recorded, so no job was triggered.");
        }
        if (!claimed) {
            return new ClaimOutcome(false, replayOrRefuse(requestId, fingerprint, topic), null);
        }
        Set<String> alreadyApplied;
        try {
            alreadyApplied = requestStore.applied(requestId);
        } catch (RuntimeException exception) {
            LOG.warn("Trigger request store unavailable while reading applied markers for {}", requestId,
                    exception);
            if (prior == null) {
                // A fresh claim created no job: release it so the retry is not blocked behind a
            // dead IN_PROGRESS claim for the stale window (same rule as JobControlServiceImpl).
                requestStore.abandon(requestId);
            } else {
                // A reclaimed claim may already carry applied markers: keep the evidence and let
            // the fail-closed INCOMPLETE state refuse an unproven replay.
            requestStore.markIncomplete(requestId);
            }
            throw new ApiException(503, "REQUEST_STORE_UNAVAILABLE",
                    "The request progress could not be read, so no job was triggered.");
        }
        if (!alreadyApplied.isEmpty()) {
            // An earlier attempt created the job but died before storing the result: the
            // marker is the created job id, and re-creating would fire the work twice.
            String createdJobId = alreadyApplied.iterator().next();
            completeOrFail(requestId, topic, createdJobId, null);
            return new ClaimOutcome(false, new TriggerResult(createdJobId, topic, true), null);
        }
        Job recovered = findTriggeredJob(requestId, fingerprint, topic, prior != null);
        if (recovered != null) {
            // The earlier attempt created the job but failed to record its marker (or the claim
            // was reclaimed after going stale). Recover by lineage instead of creating a duplicate.
            String createdJobId = recovered.getId();
            markAppliedOrFail(requestId, createdJobId, null);
            completeOrFail(requestId, topic, createdJobId, null);
            return new ClaimOutcome(false, new TriggerResult(createdJobId, topic, true), null);
        }
        return new ClaimOutcome(true, null, null);
    }

    private Job findTriggeredJob(String requestId, String fingerprint, String topic,
                                 boolean reclaimed) {
        try {
            Job direct = jobManager.getJob(topic,
                    Map.of(KEY_TRIGGER_REQUEST_ID, requestId, KEY_TRIGGER_FINGERPRINT, fingerprint));
            if (direct != null && matchesTrigger(direct, requestId, fingerprint)) {
                return direct;
            }
        } catch (RuntimeException exception) {
            LOG.debug("Trigger recovery template lookup failed for {}", requestId, exception);
        }
        if (!reclaimed) {
            return null;
        }
        boolean primaryConclusive = true;
        for (JobManager.QueryType type : List.of(
                JobManager.QueryType.ALL, JobManager.QueryType.HISTORY)) {
            try {
                java.util.Collection<Job> candidates = jobManager.findJobs(type, topic,
                        RECOVERY_SCAN_LIMIT, (Map<String, Object>[]) null);
                if (candidates == null) {
                    continue;
                }
                if (candidates.size() >= RECOVERY_SCAN_LIMIT) {
                    primaryConclusive = false;
                }
                for (Job candidate : candidates) {
                    if (matchesTrigger(candidate, requestId, fingerprint)) {
                        return candidate;
                    }
                }
            } catch (RuntimeException exception) {
                primaryConclusive = false;
                LOG.debug("Trigger recovery scan failed for {} in {}", requestId, type, exception);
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
                        RECOVERY_SCAN_LIMIT, (Map<String, Object>[]) null);
                if (candidates == null) {
                    continue;
                }
                if (candidates.size() >= RECOVERY_SCAN_LIMIT) {
                    fallbackConclusive = false;
                }
                for (Job candidate : candidates) {
                    if (matchesTrigger(candidate, requestId, fingerprint)) {
                        return candidate;
                    }
                }
            } catch (RuntimeException exception) {
                fallbackConclusive = false;
                LOG.debug("Trigger recovery scan failed for {} in {}", requestId, type, exception);
            }
        }
        if (!fallbackConclusive) {
            throw new ApiException(503, "REQUEST_RECOVERY_INCOMPLETE",
                    "An earlier attempt may have triggered this job, but the bounded recovery scan "
                            + "could not rule it out; no duplicate job was created. Retry the same "
                            + "requestId later.");
        }
        return null;
    }

    private static boolean matchesTrigger(Job job, String requestId, String fingerprint) {
        return job != null && job.getId() != null
                && requestId.equals(String.valueOf(job.getProperty(KEY_TRIGGER_REQUEST_ID)))
                && fingerprint.equals(String.valueOf(job.getProperty(KEY_TRIGGER_FINGERPRINT)));
    }

    private Job createTriggerJob(String topic, Map<String, Object> payload) {
        try {
            return jobManager.createJob(topic).properties(payload).add();
        } catch (RuntimeException exception) {
            LOG.warn("Triggering a job on {} failed", topic, exception);
            return null;
        }
    }

    private record ClaimOutcome(boolean proceed, TriggerResult result, String owner) {
    }

    /** Stores the synthetic action response the replay path reads the created id back from. */
    private void completeOrFail(String requestId, String topic, String createdJobId, String owner) {
        JobDtos.ActionOutcome outcome = new JobDtos.ActionOutcome(null, JOB_TRIGGER, "CREATED",
                "Triggered job " + createdJobId + " on topic " + topic, createdJobId, true, true,
                "OK", null, null, false);
        JobDtos.ActionResponse response = new JobDtos.ActionResponse(List.of(outcome), true,
                "Job triggered.", new JobDtos.ActionSummary(1, 0, 0), false);
        boolean stored;
        try {
            if (requestStore instanceof ActionRequestStoreImpl impl && owner != null) {
                stored = impl.completeWithMarker(requestId, owner, createdJobId, response);
            } else {
                stored = requestStore.complete(requestId, response);
            }
        } catch (RuntimeException exception) {
            ApiException failure = completionFailure(createdJobId);
            failure.addSuppressed(exception);
            recordFailureState(requestId, owner, failure);
            throw failure;
        }
        if (!stored) {
            ApiException failure = completionFailure(createdJobId);
            recordFailureState(requestId, owner, failure);
            throw failure;
        }
    }

    private static ApiException completionFailure(String createdJobId) {
        return new ApiException(503, "REQUEST_STORE_UNAVAILABLE",
                "The job was created (" + createdJobId + ") but its result could not be recorded. "
                        + "Retry with the same requestId: it will return this job instead of creating another.");
    }

    private void recordFailureState(String requestId, String owner, RuntimeException original) {
        try {
            if (requestStore instanceof ActionRequestStoreImpl impl && owner != null) {
                impl.markIncompleteOwned(requestId, owner);
            } else {
                requestStore.markIncomplete(requestId);
            }
        } catch (RuntimeException updateFailure) {
            original.addSuppressed(updateFailure);
            LOG.warn("Unable to record the failure state of trigger request {}", requestId,
                    updateFailure);
        }
    }

    private void abandonClaim(String requestId, String owner) {
        try {
            if (requestStore instanceof ActionRequestStoreImpl impl && owner != null) {
                impl.abandonOwned(requestId, owner);
            } else {
                requestStore.abandon(requestId);
            }
        } catch (RuntimeException exception) {
            LOG.warn("Unable to abandon trigger request {}", requestId, exception);
        }
    }

    private TriggerResult replayOrRefuse(String requestId, String fingerprint, String topic) {
        ActionRequestStore.Entry entry = requestStore.find(requestId);
        if (entry != null && !fingerprint.equals(entry.fingerprint())) {
            throw new ApiException(409, "REQUEST_ID_REUSED",
                    "This requestId was already used for a different trigger.");
        }
        if (entry != null && entry.response() != null && !entry.response().results().isEmpty()) {
            String createdJobId = entry.response().results().get(0).newJobId();
            if (createdJobId != null) {
                return new TriggerResult(createdJobId, topic, true);
            }
        }
        if (entry != null && ActionRequestStore.STATUS_INCOMPLETE.equals(entry.status())) {
            // The action ran, but its progress could not be recorded: fail closed instead of
                    // firing a second trigger under the same requestId.
            throw new ApiException(409, "REQUEST_APPLIED_UNRECORDED",
                    "This request already ran, but its progress could not be recorded, so it "
                            + "cannot be replayed safely and no second job will be triggered. "
                            + "Check the job list, then use a new requestId to trigger again.");
        }
        if (entry == null) {
            throw new ApiException(503, "REQUEST_STORE_UNAVAILABLE",
                    "The request could not be recorded, so no job was triggered.");
        }
        throw new ApiException(409, "REQUEST_IN_PROGRESS",
                "An identical trigger is still being applied; retry once it completes.");
    }

    private Job resolveJob(String jobId, JobDtos.Capabilities capabilities) {
        if (jobId == null || jobId.isBlank()) {
            throw ApiException.badRequest("A job id is required.");
        }
        String trimmed = jobId.trim();
        // Validate before calling Sling's getJobById, which concatenates the id unescaped into an
        // XPath predicate. Return the same 404 as missing or out-of-scope ids.
        if (!JobIds.isValid(trimmed)) {
            throw new ApiException(404, "JOB_NOT_FOUND",
                    "No job with that id exists on this instance; it may have expired from the retained history.");
        }
        Job job = jobManager.getJobById(trimmed);
        if (job == null || (catalog != null && catalog.isHidden(job.getTopic()))
                || capabilities == null
                || !TopicPolicy.allows(capabilities.topicPrefixes(), job.getTopic())) {
            // Same answer for missing, hidden and out-of-scope ids: a caller must not be able to
            // use this lookup as an existence or topic oracle.
            throw new ApiException(404, "JOB_NOT_FOUND",
                    "No job with that id exists on this instance; it may have expired from the retained history.");
        }
        return job;
    }

    private void requireKnownTopic(String topic) {
        boolean known = catalog != null && catalog.topics().stream()
                .anyMatch(entry -> topic.equals(entry.topic()));
        if (!known) {
            throw new ApiException(400, "UNKNOWN_TOPIC",
                    "Topic '" + topic + "' is not in this console's catalog, so no job can be triggered on it.");
        }
    }

    private static void requireScope(JobDtos.Capabilities capabilities, String topic) {
        if (capabilities == null || !TopicPolicy.allows(capabilities.topicPrefixes(), topic)) {
            throw new ApiException(403, "TOPIC_NOT_PERMITTED",
                    "Topic " + topic + " is outside the topics your role may operate on.");
        }
    }

    private static Map<String, Object> validateParams(Map<String, Object> params) {
        Map<String, Object> validated = new LinkedHashMap<>();
        if (params == null || params.isEmpty()) {
            return validated;
        }
        if (params.size() > JobMapper.MAX_PROPERTIES) {
            throw ApiException.badRequest("Too many parameters: at most " + JobMapper.MAX_PROPERTIES
                    + " are allowed on one job.");
        }
        for (Map.Entry<String, Object> entry : new TreeMap<>(params).entrySet()) {
            String key = entry.getKey() == null ? "" : entry.getKey().trim();
            validateKey(key);
            Object value = entry.getValue();
            Object normalized = normalizeParam(key, value);
            validated.put(key, normalized);
        }
        return validated;
    }

    private static Object normalizeParam(String key, Object value) {
        return switch (value) {
            case null -> throw unsupportedParam(key);
            case Map<?, ?> ignored -> throw unsupportedParam(key);
            case java.util.Collection<?> ignored -> throw unsupportedParam(key);
            case String string -> normalizeStringParam(key, string);
            case Boolean bool -> bool;
            case Number number -> normalizeNumberParam(key, number);
            default -> {
                if (value.getClass().isArray()) {
                    throw unsupportedParam(key);
                }
                throw unsupportedParam(key);
            }
        };
    }

    private static ApiException unsupportedParam(String key) {
        return ApiException.badRequest(PARAMETER_PREFIX + key
                + "' must be a text, number or true/false value.");
    }

    private static String normalizeStringParam(String key, String value) {
        if (value.length() > JobMapper.MAX_PROPERTY_LENGTH) {
            throw ApiException.badRequest(PARAMETER_PREFIX + key + "' is longer than "
                    + JobMapper.MAX_PROPERTY_LENGTH + " characters.");
        }
        // A template's display form replaces hidden values with this placeholder; a write
        // must never persist the placeholder in place of a real value.
        if (value.equalsIgnoreCase(JobMapper.REDACTED)) {
            throw ApiException.badRequest(PARAMETER_PREFIX + key + "' carries the redaction "
                    + "placeholder; enter a real value or remove the parameter.");
        }
        return value;
    }

    private static Object normalizeNumberParam(String key, Number number) {
        if (number instanceof Double d && !Double.isFinite(d)) {
            throw ApiException.badRequest(PARAMETER_PREFIX + key + "' must be a finite number.");
        }
        if (number instanceof Float f && !Float.isFinite(f)) {
            throw ApiException.badRequest(PARAMETER_PREFIX + key + "' must be a finite number.");
        }
        return number instanceof Float f ? f.doubleValue() : number;
    }

    private static List<String> validateRemoveKeys(List<String> removeKeys) {
        if (removeKeys == null || removeKeys.isEmpty()) {
            return List.of();
        }
        List<String> validated = new ArrayList<>();
        for (String key : removeKeys) {
            String trimmed = key == null ? "" : key.trim();
            validateKey(trimmed);
            if (!validated.contains(trimmed)) {
                validated.add(trimmed);
            }
        }
        return List.copyOf(validated);
    }

    private static void validateKey(String key) {
        if (key.isBlank() || isPlatformKey(key)) {
            throw ApiException.badRequest("Parameter names must be non-empty and must not start with "
                    + "'event.job.', 'slingevent:', 'sling:', 'jcr:' or 'rep:' (platform-owned properties).");
        }
    }

        /** The shared strip rule: platform prefixes plus every console-internal lineage/recovery stamp. */
    private static boolean isPlatformKey(String name) {
        return AjmProperties.isPlatformKey(name);
    }

    private static Map<String, Object> payloadProperties(Job job) {
        Map<String, Object> properties = new LinkedHashMap<>();
        for (String name : job.getPropertyNames()) {
            if (name == null || isPlatformKey(name)) {
                continue;
            }
            Object value = job.getProperty(name);
            if (value != null) {
                properties.put(name, value);
            }
        }
        return properties;
    }

    private static String valueType(Object value) {
        if (value instanceof Number) {
            return "number";
        }
        if (value instanceof Boolean) {
            return "boolean";
        }
        if (value instanceof String || value instanceof java.util.Date || value instanceof java.util.Calendar) {
            return "string";
        }
        return "other";
    }

    private static boolean truncated(Object value) {
        return value != null && String.valueOf(value).length() > JobMapper.MAX_PROPERTY_LENGTH;
    }

    /** Mirrors JobControlServiceImpl's requestId rule: the id becomes a node name, so it is a UUID. */
    private static String requestId(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String value = raw.trim();
        if (!REQUEST_ID.matcher(value).matches()) {
            throw ApiException.badRequest("The requestId must be a UUID.");
        }
        return value.toLowerCase(java.util.Locale.ROOT);
    }

    /**
     * Identifies this trigger attempt for the replay guard. Parameter values enter only as a
     * hash: the stored fingerprint must never become a copy of the payload.
     */
    private static String fingerprint(TriggerCommand command, String topic,
                                      Map<String, Object> params, List<String> removeKeys) {
        String scope = command.capabilities() == null || command.capabilities().topicPrefixes() == null
                ? "<unrestricted>"
                : "scoped:" + String.join(",", new TreeSet<>(command.capabilities().topicPrefixes()));
        String canonical;
        try {
            // Canonical JSON, not `key=value;` concatenation: a value containing the delimiter
            // (e.g. a='1;b=2' vs a='1',b='2') must not hash like a different payload.
            canonical = io.github.rohithv16.aem.jobmanager.util.Json.MAPPER.writeValueAsString(
                    List.of(JOB_TRIGGER, topic,
                            command.templateJobId() == null ? "" : command.templateJobId().trim(),
                            new TreeMap<>(params), new TreeSet<>(removeKeys),
                            command.reason() == null ? "" : command.reason(),
                            command.user() == null ? "" : command.user(), scope));
        } catch (Exception exception) {
            canonical = JOB_TRIGGER + "|" + topic + "|" + new TreeMap<>(params) + "|"
                    + new TreeSet<>(removeKeys) + "|" + command.reason() + "|"
                    + command.user() + "|" + scope;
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
            return Integer.toHexString(java.util.Arrays.hashCode(canonical.getBytes(StandardCharsets.UTF_8)));
        }
    }
}

package io.github.rohithv16.aem.jobmanager.service.impl;

import io.github.rohithv16.aem.jobmanager.service.QuarantineService;
import io.github.rohithv16.aem.jobmanager.service.TopicCatalog;

import com.fasterxml.jackson.core.type.TypeReference;
import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.audit.LegalHold;
import io.github.rohithv16.aem.jobmanager.audit.LegalHoldService;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.util.FailureFingerprint;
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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * JCR-backed failure quarantine.
 *
 * <p><b>Storage.</b> Records live under
 * {@code /var/aem-job-manager/requests/quarantine/<fingerprint>/<jobId>}. The {@code requests}
 * subtree is reused on purpose: it is the one writable {@code /var/aem-job-manager} subtree this
 * package already ships with an ACL for the service user, and this batch may not change
 * {@code ui.config} repoinit. The consequence is that the bundle's service user can read the
 * quarantine tree; the API still restricts reads to administrators, and no request-user ACL grants
 * it. Moving it to {@code /var/aem-job-manager/quarantine} only needs a repoinit path plus an ACE,
 * and nothing else in this class changes.</p>
 *
 * <p><b>Caps.</b> Every capture is bounded before it is written: message 1 KB, allowlisted
 * properties 32 KB, stack 16 KB, log tail 8 KB. The node stores one JSON payload plus a few
 * indexable fields, so the total size is knowable without parsing. TTL and the total ceiling are
 * enforced oldest-first on every sweep.</p>
 */
@Component(service = QuarantineService.class, immediate = true)
public class QuarantineServiceImpl implements QuarantineService {

    private static final Logger LOG = LoggerFactory.getLogger(QuarantineServiceImpl.class);

    /** Reuses the writable requests subtree; see the class comment for why. */
    static final String BASE_PATH = "/var/aem-job-manager/requests/quarantine";

    public static final int MAX_MESSAGE_BYTES = 1024;
    static final int MAX_PROPERTY_BYTES = 32 * 1024;
    static final int MAX_STACK_BYTES = 16 * 1024;
    static final int MAX_LOG_BYTES = 8 * 1024;
    private static final int MAX_LIST = 200;

    @Reference
    private ResourceResolverFactory resolverFactory;

    @Reference
    private JobManagerSettings settings;

    @Reference
    private JobManager jobManager;

    @Reference
    private TopicCatalog catalog;

    /** F7.3: optional so an upgrade that has not run the new repoinit still evicts. */
    @Reference(cardinality = org.osgi.service.component.annotations.ReferenceCardinality.OPTIONAL,
            policy = org.osgi.service.component.annotations.ReferencePolicy.DYNAMIC)
    private volatile LegalHoldService holds;

    // --- capture --------------------------------------------------------------------------------

    @Override
    public boolean capture(Job job) {
        if (job == null || job.getId() == null || job.getTopic() == null) {
            return false;
        }
        if (!"FAILED".equals(JobMapper.state(job))) {
            return false;
        }
        String fingerprint = FailureFingerprint.of(job.getTopic(), job.getQueueName(),
                job.getResultMessage());
        // Sling job ids contain slashes (yyyy/MM/dd/hh/m/<instance>_<n>), which are not valid
        // node names. The record id keeps the job id readable but path-safe.
        String id = fingerprint + "/" + safeName(job.getId());
        ResourceResolver resolver = serviceResolver();
        if (resolver == null) {
            return false;
        }
        try {
            if (resolver.getResource(BASE_PATH + "/" + id) != null) {
                return false;
            }
            Map<String, Object> payload = snapshot(job, fingerprint, id);
            Map<String, Object> stored = new LinkedHashMap<>();
            stored.put(JcrConstants.JCR_PRIMARYTYPE, JcrConstants.NT_UNSTRUCTURED);
            stored.put("schemaVersion", 1L);
            stored.put("jobId", job.getId());
            stored.put("fingerprint", fingerprint);
            stored.put("topic", job.getTopic());
            stored.put("queue", job.getQueueName());
            stored.put("captured", Date.from(Instant.now()));
            String json = Json.MAPPER.writeValueAsString(payload);
            stored.put("bytes", (long) json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
            stored.put("payload", json);
            Resource parent = ensurePath(resolver, BASE_PATH + "/" + fingerprint);
            resolver.create(parent, safeName(job.getId()), stored);
            resolver.commit();
            return true;
        } catch (Exception exception) {
            LOG.warn("Unable to quarantine job {}", job.getId(), exception);
            resolver.revert();
            return false;
        } finally {
            resolver.close();
        }
    }

    /**
     * Bounded snapshot of one failure. This is the whole point of the feature: after this runs the
     * payload is safe even if Sling, or an operator with Remove, deletes the job.
     */
    public Map<String, Object> snapshot(Job job, String fingerprint, String id) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("id", id);
        payload.put("jobId", job.getId());
        payload.put("fingerprint", fingerprint);
        payload.put("topic", job.getTopic());
        payload.put("topicLabel", catalog == null ? job.getTopic() : catalog.label(job.getTopic()));
        payload.put("queue", job.getQueueName());
        payload.put("state", JobMapper.state(job));
        payload.put("slingState", JobMapper.rawState(job));
        payload.put("createdInstance", job.getCreatedInstance());
        payload.put("targetInstance", job.getTargetInstance());
        payload.put("capturedAt", Instant.now().toString());
        payload.put("jobCreatedAt", iso(job.getCreated()));
        payload.put("jobFinishedAt", iso(job.getFinishedDate()));

        String message = JobMapper.redactText(job.getResultMessage());
        payload.put("resultMessage", truncate(message, MAX_MESSAGE_BYTES));

        String[] log = job.getProgressLog();
        String stack = stack(log, message);
        payload.put("stack", stack);
        payload.put("stackTruncated", stack != null && stack.endsWith("…[truncated]"));
        String tail = logTail(log);
        payload.put("logTail", tail);
        payload.put("logTruncated", tail != null && tail.endsWith("…[truncated]"));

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
        JobMapper.Sanitized sanitized = JobMapper.sanitize(raw, MAX_PROPERTY_BYTES);
        payload.put("properties", sanitized.properties());
        payload.put("propertiesOmitted", sanitized.omitted());

        payload.put("handlerBundleVersion", JobMapper.redactText(job.getProperty("slingevent:jobHandler", String.class)));
        return payload;
    }

    @Override
    public int sweep() {
        ResourceResolver resolver = serviceResolver();
        if (resolver == null) {
            return 0;
        }
        int written = 0;
        try {
            for (JobManager.QueryType type : List.of(JobManager.QueryType.ERROR,
                    JobManager.QueryType.GIVEN_UP, JobManager.QueryType.DROPPED)) {
                java.util.Collection<Job> jobs = find(type);
                if (jobs == null) {
                    continue;
                }
                for (Job job : jobs) {
                    if (job != null && capture(job)) {
                        written++;
                    }
                }
            }
        } catch (RuntimeException exception) {
            LOG.debug("Quarantine sweep failed to read failures", exception);
        } finally {
            resolver.close();
        }
        evict();
        return written;
    }

    @SuppressWarnings("unchecked")
    private java.util.Collection<Job> find(JobManager.QueryType type) {
        return jobManager.findJobs(type, null, 100, (Map<String, Object>[]) null);
    }

    // --- read -----------------------------------------------------------------------------------

    @Override
    public JobDtos.QuarantinePage list(String fingerprint, int limit) {
        ResourceResolver resolver = serviceResolver();
        if (resolver == null) {
            throw ApiException.unavailable("The quarantine store is not available.");
        }
        try {
            Resource base = resolver.getResource(BASE_PATH);
            List<JobDtos.QuarantineRecord> records = new ArrayList<>();
            List<String> fingerprints = new ArrayList<>();
            int filteredOut = 0;
            if (base != null) {
                for (Resource group : base.getChildren()) {
                    fingerprints.add(group.getName());
                    if (fingerprint != null && !fingerprint.isBlank()
                            && !fingerprint.equals(group.getName())) {
                        continue;
                    }
                    for (Resource child : group.getChildren()) {
                        JobDtos.QuarantineRecord record = map(child, resolver);
                        if (record == null) {
                            continue;
                        }
                        // A topic configured as hidden is "never listed or operated on", so a
                        // record captured for one is skipped silently - not even counted, because
                        // counting it would be a way of mentioning it. Every other path in this
                        // bundle asks this question; the Parked store used to be the exception,
                        // and it is the one store that holds a failure's properties and message.
                        if (catalog != null && catalog.isHidden(record.topic())) {
                            continue;
                        }
                        // A captured platform failure is not this console's work; count it so the
                        // Parked badge cannot quietly disagree with the list it opens.
                        if (catalog != null && !catalog.isOperable(record.topic())) {
                            filteredOut++;
                            continue;
                        }
                        records.add(record);
                    }
                }
            }
            records.sort(Comparator.comparing(JobDtos.QuarantineRecord::capturedAt,
                    Comparator.nullsLast(Comparator.reverseOrder())));
            int total = records.size();
            int capped = Math.max(1, Math.min(limit <= 0 ? MAX_LIST : limit, MAX_LIST));
            List<JobDtos.QuarantineRecord> page = records.size() > capped
                    ? new ArrayList<>(records.subList(0, capped)) : records;
            fingerprints.sort(String::compareTo);
            return new JobDtos.QuarantinePage(List.copyOf(page), total, total > page.size(),
                    List.copyOf(fingerprints), Instant.now().toString(), false, filteredOut);
        } finally {
            resolver.close();
        }
    }

    @Override
    public JobDtos.QuarantineRecord read(String id) {
        if (id == null || id.isBlank() || id.contains("..")) {
            throw ApiException.badRequest("A quarantine id is required.");
        }
        ResourceResolver resolver = serviceResolver();
        if (resolver == null) {
            throw ApiException.unavailable("The quarantine store is not available.");
        }
        try {
            Resource node = resolver.getResource(BASE_PATH + "/" + id);
            if (node == null) {
                throw ApiException.notFound("The quarantine record does not exist.");
            }
            JobDtos.QuarantineRecord record = map(node, resolver);
            if (record == null) {
                throw ApiException.notFound("The quarantine record could not be read.");
            }
            // Same rule as the list: a hidden topic's failure is not in this console, so neither a
            // direct read nor the redrive that starts with one may reach it. The answer is the one
            // the action path gives for a hidden job - not found, not forbidden - because the
            // console was told the topic does not exist here. Redaction does not come through
            // here (it resolves the node itself), so evidence can still be blanked by id.
            if (catalog != null && catalog.isHidden(record.topic())) {
                throw ApiException.notFound("The quarantine record does not exist.");
            }
            return record;
        } finally {
            resolver.close();
        }
    }

    // --- redrive --------------------------------------------------------------------------------

    @Override
    public JobDtos.RedriveResponse redrive(String id, String actor) {
        JobDtos.QuarantineRecord record = read(id);
        Map<String, Object> properties = new LinkedHashMap<>();
        // The stored values are all strings; Sling accepts them as job properties unchanged.
        record.properties().forEach(properties::put);
        properties.put("ajm:requeuedFrom", record.jobId());
        properties.put("ajm:requeuedBy", actor == null ? "unknown" : actor);
        properties.put("ajm:requeuedAt", Instant.now().toString());
        properties.put("ajm:rootJobId", record.jobId());
        Job created;
        try {
            created = jobManager.createJob(record.topic()).properties(properties).add();
        } catch (RuntimeException exception) {
            LOG.warn("Redrive of {} failed", id, exception);
            created = null;
        }
        if (created == null) {
            return new JobDtos.RedriveResponse(id, null, record.topic(), "ERROR",
                    "The job manager did not create a new job.");
        }
        markRedriven(id, created.getId());
        return new JobDtos.RedriveResponse(id, created.getId(), record.topic(), "REDRIVEN",
                "A new job was created from the quarantined payload.");
    }

    private void markRedriven(String id, String jobId) {
        ResourceResolver resolver = serviceResolver();
        if (resolver == null) {
            return;
        }
        try {
            Resource node = resolver.getResource(BASE_PATH + "/" + id);
            if (node == null) {
                return;
            }
            ModifiableValueMap map = node.adaptTo(ModifiableValueMap.class);
            if (map == null) {
                return;
            }
            map.put("redriveJobId", jobId);
            map.put("redrivenAt", Date.from(Instant.now()));
            resolver.commit();
        } catch (Exception exception) {
            LOG.warn("Unable to mark quarantine record {} as redriven", id, exception);
            resolver.revert();
        } finally {
            resolver.close();
        }
    }

    // --- redaction (F7.3) -----------------------------------------------------------------------

    /**
     * Overwrites the stored copy in place. The payload is a single JSON property, so "redacting" a
     * field means rewriting the JSON without it and committing; there is no shadow copy.
     *
     * <p><b>What this cannot do.</b> It cannot reach a repository backup, a TarMK segment still
     * retaining the old value, or - if the node were versionable - an earlier version. The response
     * says which of those apply rather than implying the value is gone everywhere.</p>
     */
    @Override
    public JobDtos.RedactionResult redact(String id, String actor, String reason) {
        if (id == null || id.isBlank() || id.contains("..")) {
            throw ApiException.badRequest("A quarantine id is required.");
        }
        ResourceResolver resolver = serviceResolver();
        if (resolver == null) {
            throw ApiException.unavailable("The quarantine store is not available.");
        }
        try {
            Resource node = resolver.getResource(BASE_PATH + "/" + id);
            if (node == null) {
                throw ApiException.notFound("The quarantine record does not exist.");
            }
            ValueMap stored = node.getValueMap();
            boolean already = stored.get("redactedAt", Date.class) != null;
            List<String> cleared = new ArrayList<>();
            String versioningDetail = versioningDetail(node);
            boolean versioned = versioningDetail.startsWith("versionable");
            if (!already) {
                String json = stored.get("payload", String.class);
                Map<String, Object> payload = json == null || json.isBlank()
                        ? new LinkedHashMap<>()
                        : Json.MAPPER.readValue(json, new TypeReference<Map<String, Object>>() { });
                for (String field : List.of("resultMessage", "stack", "logTail")) {
                    if (payload.get(field) != null) {
                        payload.remove(field);
                        cleared.add(field);
                    }
                }
                if (payload.get("properties") instanceof Map<?, ?> properties && !properties.isEmpty()) {
                    payload.remove("properties");
                    payload.put("propertiesOmitted", true);
                    cleared.add("properties");
                }
                payload.put("redactedAt", Instant.now().toString());
                payload.put("redactedBy", actor == null ? "unknown" : actor);
                ModifiableValueMap values = node.adaptTo(ModifiableValueMap.class);
                if (values == null) {
                    throw ApiException.unavailable("The quarantine record cannot be modified.");
                }
                values.put("payload", Json.MAPPER.writeValueAsString(payload));
                values.put("redactedAt", Date.from(Instant.now()));
                values.put("redactedBy", actor == null ? "unknown" : actor);
                values.put("redactionReason", reason == null ? "" : reason);
                values.put("redactedFields", cleared.toArray(new String[0]));
                resolver.commit();
            } else {
                cleared.addAll(List.of(stored.get("redactedFields", new String[0])));
            }
            return new JobDtos.RedactionResult(id, actor, reason, List.copyOf(cleared), already,
                    versioned, versioningDetail, IRREVERSIBILITY_CAVEAT,
                    Instant.now().toString());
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
    public void evict() {
        ResourceResolver resolver = serviceResolver();
        if (resolver == null) {
            return;
        }
        try {
            Resource base = resolver.getResource(BASE_PATH);
            if (base == null) {
                return;
            }
            long cutoff = System.currentTimeMillis()
                    - settings.quarantineRetentionDays() * 24L * 60L * 60L * 1000L;
            long ceiling = settings.quarantineMaxMegabytes() * 1024L * 1024L;
            List<Resource> all = new ArrayList<>();
            long total = 0;
            boolean deleted = false;
            int heldBack = 0;
            for (Resource group : base.getChildren()) {
                for (Resource child : group.getChildren()) {
                    all.add(child);
                    total += child.getValueMap().get("bytes", 0L);
                }
            }
            all.sort(Comparator.comparingLong(QuarantineServiceImpl::capturedMillis));
            for (Resource child : all) {
                long captured = capturedMillis(child);
                LocalDate capturedDay = captured <= 0 ? null
                        : Instant.ofEpochMilli(captured).atZone(ZoneId.systemDefault()).toLocalDate();
                LegalHold hold = holds == null || capturedDay == null
                        ? null : holds.blockFor(capturedDay);
                if (hold != null) {
                    // F7.3: a legal hold beats quarantine eviction too. The refuse is counted so a
                    // ceiling that is exceeded because of a hold is explained, not silent.
                    heldBack++;
                    continue;
                }
                boolean expired = captured > 0 && captured < cutoff;
                if (expired || total > ceiling) {
                    total -= child.getValueMap().get("bytes", 0L);
                    resolver.delete(child);
                    deleted = true;
                }
            }
            if (deleted) {
                resolver.commit();
            }
            if (heldBack > 0) {
                LOG.warn("Quarantine eviction held back {} record(s) covered by a legal hold", heldBack);
            }
        } catch (Exception exception) {
            LOG.warn("Quarantine eviction failed", exception);
            resolver.revert();
        } finally {
            resolver.close();
        }
    }

    @Override
    public long sizeBytes() {
        ResourceResolver resolver = serviceResolver();
        if (resolver == null) {
            return 0;
        }
        try {
            Resource base = resolver.getResource(BASE_PATH);
            if (base == null) {
                return 0;
            }
            long total = 0;
            for (Resource group : base.getChildren()) {
                for (Resource child : group.getChildren()) {
                    total += child.getValueMap().get("bytes", 0L);
                }
            }
            return total;
        } finally {
            resolver.close();
        }
    }

    private static long capturedMillis(Resource node) {
        Date captured = node.getValueMap().get("captured", Date.class);
        return captured == null ? 0L : captured.getTime();
    }

    // --- mapping --------------------------------------------------------------------------------

    private JobDtos.QuarantineRecord map(Resource node, ResourceResolver resolver) {
        ValueMap stored = node.getValueMap();
        String json = stored.get("payload", String.class);
        if (json == null || json.isBlank()) {
            return null;
        }
        Map<String, Object> payload;
        try {
            payload = Json.MAPPER.readValue(json, new TypeReference<Map<String, Object>>() { });
        } catch (Exception exception) {
            LOG.warn("Quarantine record {} has an unreadable payload", node.getPath(), exception);
            return null;
        }
        Date captured = stored.get("captured", Date.class);
        Date redriven = stored.get("redrivenAt", Date.class);
        return new JobDtos.QuarantineRecord(
                string(payload.get("id")),
                string(payload.get("jobId")),
                string(payload.get("fingerprint")),
                string(payload.get("topic")),
                string(payload.get("topicLabel")),
                string(payload.get("queue")),
                string(payload.get("state")),
                string(payload.get("slingState")),
                string(payload.get("resultMessage")),
                properties(payload.get("properties")),
                Boolean.TRUE.equals(payload.get("propertiesOmitted")),
                string(payload.get("stack")),
                string(payload.get("logTail")),
                Boolean.TRUE.equals(payload.get("stackTruncated")),
                Boolean.TRUE.equals(payload.get("logTruncated")),
                string(payload.get("capturedAt")),
                string(payload.get("createdInstance")),
                string(payload.get("targetInstance")),
                stored.get("bytes", 0L),
                stored.get("redriveJobId", String.class),
                redriven == null ? null : redriven.toInstant().toString());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> properties(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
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
     */
    private static String stack(String[] log, String message) {
        StringBuilder builder = new StringBuilder();
        if (message != null && (message.contains("\n\tat ") || message.contains("Caused by"))) {
            builder.append(message);
        }
        if (log != null) {
            for (String line : log) {
                if (line == null) {
                    continue;
                }
                String trimmed = line.trim();
                if (trimmed.startsWith("at ") || trimmed.startsWith("Caused by:")
                        || trimmed.contains("Exception:") || trimmed.contains("Error:")) {
                    if (builder.length() > 0) {
                        builder.append('\n');
                    }
                    builder.append(JobMapper.redactText(trimmed));
                }
            }
        }
        return builder.length() == 0 ? null : truncate(builder.toString(), MAX_STACK_BYTES);
    }

    private static String logTail(String[] log) {
        if (log == null || log.length == 0) {
            return null;
        }
        StringBuilder builder = new StringBuilder();
        for (int index = log.length - 1; index >= 0; index--) {
            String line = log[index] == null ? "" : JobMapper.redactText(log[index]);
            // Collect a little more than the cap, then cut once, so a single enormous line still
            // leaves a truncated tail instead of an empty one.
            if (builder.length() + line.length() > MAX_LOG_BYTES * 2) {
                break;
            }
            builder.insert(0, line + "\n");
        }
        return builder.length() == 0 ? null : truncate(builder.toString().trim(), MAX_LOG_BYTES);
    }

    public static String truncate(String value, int maxBytes) {
        if (value == null) {
            return null;
        }
        byte[] bytes = value.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        if (bytes.length <= maxBytes) {
            return value;
        }
        String suffix = "…[truncated]";
        byte[] suffixBytes = suffix.getBytes(java.nio.charset.StandardCharsets.UTF_8);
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
        return builder + suffix;
    }

    /** A job id is not a JCR name; replace everything a path segment cannot contain. */
    static String safeName(String value) {
        return value == null ? "unknown" : value.replaceAll("[^A-Za-z0-9_.-]", "_");
    }

    // --- plumbing -------------------------------------------------------------------------------

    private Resource ensurePath(ResourceResolver resolver, String path) throws Exception {
        Resource existing = resolver.getResource(path);
        if (existing != null) {
            return existing;
        }
        int slash = path.lastIndexOf('/');
        Resource parent = ensurePath(resolver, path.substring(0, slash));
        return resolver.create(parent, path.substring(slash + 1),
                Map.of(JcrConstants.JCR_PRIMARYTYPE, JcrConstants.NT_UNSTRUCTURED));
    }

    private ResourceResolver serviceResolver() {
        try {
            return resolverFactory.getServiceResourceResolver(
                    Map.of(ResourceResolverFactory.SUBSERVICE, settings.writeSubservice()));
        } catch (Exception exception) {
            LOG.warn("The quarantine store has no service resolver", exception);
            return null;
        }
    }
}

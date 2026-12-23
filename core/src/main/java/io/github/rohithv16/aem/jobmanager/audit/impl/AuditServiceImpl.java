package io.github.rohithv16.aem.jobmanager.audit.impl;

import io.github.rohithv16.aem.jobmanager.audit.AuditDates;
import io.github.rohithv16.aem.jobmanager.audit.AuditEvent;
import io.github.rohithv16.aem.jobmanager.audit.AuditQuery;
import io.github.rohithv16.aem.jobmanager.audit.AuditService;
import io.github.rohithv16.aem.jobmanager.audit.AuditSinkService;
import io.github.rohithv16.aem.jobmanager.audit.AuditUnavailableException;
import io.github.rohithv16.aem.jobmanager.audit.AuditWriteHealth;
import io.github.rohithv16.aem.jobmanager.audit.SinkRecord;

import com.fasterxml.jackson.core.type.TypeReference;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.util.Json;
import org.apache.jackrabbit.JcrConstants;
import org.apache.sling.api.resource.Resource;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.apache.sling.api.resource.ValueMap;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;
import org.osgi.service.component.annotations.ReferencePolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * JCR-backed audit store under {@code /var/aem-job-manager/audit/yyyy/MM/dd}.
 *
 * <p>The store is append-only for request users; only the bundle service user can write. Day
 * buckets keep reads index-free and make retention a bounded recursive delete.</p>
 *
 * <p><b>F7.1.</b> Appending a record uses the {@code audit} subservice, which is mapped
 * append-only (add child, node type management, set properties; no remove). Deleting an expired
 * bucket uses the {@code retention} subservice, so no code path that writes a record can also
 * delete one.</p>

 *
 * <p>Rows are plain unstructured nodes: one record, one commit.</p>
 */
@Component(service = AuditService.class, immediate = true)
public class AuditServiceImpl implements AuditService {

    private static final Logger LOG = LoggerFactory.getLogger(AuditServiceImpl.class);
    private static final String KEY_ACTION = "action";
    private static final String KEY_CREATED = "created";
    private static final String KEY_ACTOR = "actor";
    private static final String KEY_JOB_ID = "jobId";
    private static final String KEY_OUTCOME = "outcome";
    private static final String KEY_REQUEST_ID = "requestId";
    private static final String KEY_AUTHENTICATED_AS = "authenticatedAs";
    private static final String KEY_EFFECTIVE_USER = "effectiveUser";
    private static final String PATH_SEPARATOR = "/";
    private static final String UNKNOWN_LOWER = "unknown";
    private static final String UNKNOWN_UPPER = "UNKNOWN";

    @Reference
    private ResourceResolverFactory resolverFactory;

    @Reference
    private JobManagerSettings settings;

    /** #205: the last durable-write outcome, surfaced by console health and diagnostics. */
    @Reference
    private AuditWriteHealth writeHealth;

    /** F5.3/H4: stamped centrally so no audit producer can forget the environment. */
    @Reference
    private io.github.rohithv16.aem.jobmanager.service.EnvironmentIdentity environment;

    /** F6.6: optional so a configuration that only wants the JCR store is unaffected. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    @SuppressWarnings("java:S3077")
    private volatile AuditSinkService sinks;

    /**
     * P6-01: the durable store is the record of truth, so it alone decides whether a write may
     * proceed.
     *
     * <p>When {@code jcr} is configured (the shipped default), a failed commit returns {@code
     * false} no matter what the side sinks said, and the sinks are not even called: a logger line
     * is not a durable audit row and must never satisfy the fail-closed gate. Sinks are a
     * best-effort fan-out that runs <em>after</em> a successful commit; their failures are counted
     * per sink and surfaced as a health WARN, but they cannot change the outcome of an action.</p>
     *
     * <p>Removing {@code jcr} from {@code auditSinks} is an explicit, supported choice: the
     * deployment then has no durable store and the surviving sinks are the only acknowledgement
     * left. That is a deliberate configuration, documented in {@code docs/operations/operations.md},
     * not a side effect of adding a sink.</p>
     */
    @Override
    public boolean append(AuditEvent event) {
        if (event == null) {
            return false;
        }
        event = withEnvironment(event);
        AuditSinkService fanout = sinks;
        boolean jcrEnabled;
        if (fanout != null) {
            jcrEnabled = fanout.jcrEnabled();
        } else {
            // The dispatcher can be unbound dynamically while JCR is still configured. In a
            // sink-only deployment an unbound dispatcher must not flip the write path back to JCR.
            try {
                jcrEnabled = settings.auditSinks().contains(AuditSinkService.JCR_SINK_ID);
            } catch (RuntimeException exception) {
                jcrEnabled = true;
            }
        }
        SinkRecord sinkRecord = SinkRecord.of(event, tier(event));
        if (!jcrEnabled) {
            // Sink-only deployment: the sink acknowledgement is the only record there is. Clear any
            // snapshot from an earlier configuration so the health row does not keep a stale verdict.
            writeHealth.clear();
            return fanout != null && fanout.deliver(sinkRecord);
        }
        boolean jcrWritten = writeJcr(event);
        if (!jcrWritten) {
            return false;
        }
        // Strictly after the durable commit. A sink that drops, throws, or times out is counted by
        // the dispatcher; it can never turn a refused write into a pass.
        if (fanout != null) {
            fanout.deliver(sinkRecord);
        }
        return true;
    }

    /**
     * The JCR store: one day bucket, one record, one commit.
     */
    private boolean writeJcr(AuditEvent event) {
        ResourceResolver resolver = auditResolver();
        if (resolver == null) {
            writeHealth.recordFailure("The audit service resolver is unavailable.");
            LOG.warn("Audit record dropped because the audit service resolver is unavailable: {}",
                    event.action());
            return false;
        }
        long created = event.created() > 0 ? event.created() : System.currentTimeMillis();
        LocalDate day = Instant.ofEpochMilli(created).atZone(AuditDates.zone()).toLocalDate();
        boolean retriedAfterBucketRace = false;
        try {
            while (true) {
                try {
                    Resource bucket = ensurePath(resolver, dayPath(day));
                    Map<String, String> metadata = event.metadata() == null ? Map.of()
                            : event.metadata();
                    String name = String.format("%013d-%s", created, UUID.randomUUID());
                    Map<String, Object> properties = new LinkedHashMap<>();
                    properties.put(JcrConstants.JCR_PRIMARYTYPE, JcrConstants.NT_UNSTRUCTURED);
                    properties.put(KEY_CREATED, java.util.Date.from(Instant.ofEpochMilli(created)));
                    put(properties, KEY_ACTION, event.action());
                    put(properties, KEY_ACTOR, event.actor());
                    put(properties, "role", event.role());
                    put(properties, KEY_JOB_ID, event.jobId());
                    put(properties, "topic", event.topic());
                    put(properties, KEY_OUTCOME, event.outcome());
                    put(properties, "message", event.message());
                    put(properties, "remoteIp", event.remoteIp());
                    put(properties, "userAgent", event.userAgent());
                    properties.put("durationMs", Math.max(0, event.durationMs()));
                    // F7.5: both identities are first-class, not only metadata, so the audit table
                    // can render an impersonated write without parsing a blob.
                    put(properties, KEY_AUTHENTICATED_AS, metadata.get(KEY_AUTHENTICATED_AS));
                    put(properties, KEY_EFFECTIVE_USER, metadata.get(KEY_EFFECTIVE_USER));
                    if (!metadata.isEmpty()) {
                        properties.put("metadata", Json.MAPPER.writeValueAsString(metadata));
                        String requestId = metadata.get(KEY_REQUEST_ID);
                        if (requestId != null && !requestId.isBlank()) {
                            properties.put(KEY_REQUEST_ID, limit(requestId));
                        }
                    }
                    resolver.create(bucket, name, properties);
                    resolver.commit();
                    writeHealth.recordSuccess();
                    return true;
                } catch (Exception exception) {
                    try {
                        resolver.revert();
                    } catch (RuntimeException revertFailure) {
                        LOG.warn("Unable to revert the audit session after a write failure",
                                revertFailure);
                    }
                    if (!retriedAfterBucketRace
                            && exception instanceof org.apache.sling.api.resource.PersistenceException) {
                        // Two writers creating the first record of a day both add the day bucket;
                        // one commit wins and the loser sees a conflict on the bucket path. Refresh
                        // and retry the record once against the winner's bucket instead of dropping
                        // the event.
                        try {
                            resolver.refresh();
                        } catch (RuntimeException refreshFailure) {
                            LOG.warn("Unable to refresh the audit session after a write conflict",
                                    refreshFailure);
                        }
                        if (resolver.getResource(dayPath(day)) != null) {
                            retriedAfterBucketRace = true;
                            continue;
                        }
                    }
                    LOG.warn("Unable to write audit event {}", event.action(), exception);
                    writeHealth.recordFailure(exception.getClass().getSimpleName()
                            + (exception.getMessage() == null ? "" : ": " + exception.getMessage()));
                    return false;
                }
            }
        } finally {
            resolver.close();
        }
    }

    private static String tier(AuditEvent event) {
        String value = event.metadata() == null ? null : event.metadata().get("tier");
        return value == null || value.isBlank() ? UNKNOWN_LOWER : value;
    }

    /**
     * H4: one place stamps the environment, so a producer that builds its own {@link AuditEvent}
     * (the job control service, the elevation expiry task) cannot leave the column blank. A
     * configured-but-unresolved placeholder is stamped {@code unresolved}, never printed raw.
     */
    private AuditEvent withEnvironment(AuditEvent event) {
        String stamp;
        try {
            stamp = environment == null ? null : environment.current().stamp();
        } catch (RuntimeException exception) {
            return event;
        }
        if (stamp == null || "unconfigured".equals(stamp)) {
            return event;
        }
        String existing = event.metadata() == null ? null : event.metadata().get("environment");
        if (existing != null && !existing.isBlank()) {
            return event;
        }
        Map<String, String> metadata = new LinkedHashMap<>();
        if (event.metadata() != null) {
            metadata.putAll(event.metadata());
        }
        metadata.put("environment", stamp);
        return new AuditEvent(event.action(), event.actor(), event.role(), event.jobId(),
                event.topic(), event.outcome(), event.message(), event.remoteIp(),
                event.userAgent(), event.durationMs(), metadata, event.created());
    }

    @Override
    public JobDtos.AuditPage query(AuditQuery query) {
        int exportLimit = settings == null ? 5000 : Math.max(5000, settings.maxExportRows());
        AuditQuery normalized = (query == null ? AuditQuery.defaults() : query)
                .normalized(exportLimit);
        ResourceResolver resolver = auditResolver();
        if (resolver == null) {
            // SEC-10: an unavailable audit store is a 503, never an empty page that looks like
            // "no events happened". The audit layer stays HTTP-neutral; the API layer maps this
            // to the 503 AUDIT_UNAVAILABLE envelope.
            throw new AuditUnavailableException(
                    "The audit trail is unavailable, so the audit query could not be answered.");
        }
        try {
            List<JobDtos.AuditRecord> records = new ArrayList<>();
            for (LocalDate day = normalized.from(); !day.isAfter(normalized.to()); day = day.plusDays(1)) {
                records.addAll(readDay(resolver, day, normalized));
            }
            records.sort(Comparator.comparingLong(JobDtos.AuditRecord::created).reversed());
            int total = records.size();
            if (records.size() > normalized.limit()) {
                records = new ArrayList<>(records.subList(0, normalized.limit()));
            }
            return new JobDtos.AuditPage(List.copyOf(records), total, total > records.size());
        } catch (Exception exception) {
            LOG.warn("Unable to read audit records", exception);
            throw new AuditUnavailableException(
                    "The audit trail could not be read, so the audit query was refused.", exception);
        } finally {
            resolver.close();
        }
    }

    private List<JobDtos.AuditRecord> readDay(ResourceResolver resolver, LocalDate day,
            AuditQuery normalized) {
        List<JobDtos.AuditRecord> found = new ArrayList<>();
        Resource bucket = resolver.getResource(dayPath(day));
        if (bucket == null) {
            return found;
        }
        for (Resource child : bucket.getChildren()) {
            if (!matchesRaw(child.getValueMap(), normalized)) {
                continue;
            }
            JobDtos.AuditRecord entry = map(child);
            if (entry != null && normalized.matches(entry)) {
                found.add(entry);
            }
        }
        return found;
    }

    /** Cheap property prefilter before parsing the metadata JSON blob for a record. */
    private static boolean matchesRaw(ValueMap values, AuditQuery query) {
        if (query.action() != null
                && !query.action().equalsIgnoreCase(text(values, KEY_ACTION, UNKNOWN_UPPER))) {
            return false;
        }
        if (query.actor() != null) {
            String actor = text(values, KEY_ACTOR, UNKNOWN_LOWER);
            if (actor == null || !actor.toLowerCase(java.util.Locale.ROOT)
                    .contains(query.actor().toLowerCase(java.util.Locale.ROOT))) {
                return false;
            }
        }
        if (query.jobId() != null && !query.jobId().equals(text(values, KEY_JOB_ID, null))) {
            return false;
        }
        if (query.requestId() != null) {
            String storedRequestId = text(values, KEY_REQUEST_ID, null);
            // Pre-upgrade rows only carry requestId inside the metadata JSON blob, so fall through
            // to AuditQuery.matches(entry) when the top-level property is absent.
            if (storedRequestId != null && !query.requestId().equals(storedRequestId)) {
                return false;
            }
        }
        return query.outcome() == null
                || query.outcome().equalsIgnoreCase(text(values, KEY_OUTCOME, UNKNOWN_UPPER));
    }

    // --- purge -----------------------------------------------------------------------------------

    @Override
    public JobDtos.PurgeOutcome purge(int olderThanDays) {
        int days = Math.max(settings.auditRetentionDays(), olderThanDays);
        LocalDate cutoff = AuditDates.today().minusDays(days);
        ResourceResolver resolver = retentionResolver();
        if (resolver == null) {
            throw new AuditUnavailableException(
                    "The audit retention store is unavailable, so the purge was not executed.");
        }
        try {
            Resource base = resolver.getResource(BASE_PATH);
            if (base == null) {
                throw new AuditUnavailableException(
                        "The audit tree is unavailable, so the purge was not executed.");
            }
            // Two phases: collect the expired day buckets while the iterators are stable, then
            // delete and prune. Deleting a day (or an emptied parent) inside getChildren() can
            // invalidate the live iterator and abort the whole purge.
            List<String> expired = collectExpiredBuckets(base, cutoff);
            java.util.Collections.sort(expired);
            PurgeCounts counts = deleteExpiredBuckets(resolver, expired);
            pruneEmptyParents(resolver, base);
            resolver.commit();
            LOG.info("Audit retention removed {} day bucket(s) / {} record(s) older than {}; {} "
                    + "bucket(s) failed", counts.deleted, counts.records, cutoff, counts.failed);
            return new JobDtos.PurgeOutcome(counts.deleted, counts.records, counts.failed);
        } catch (AuditUnavailableException exception) {
            resolver.revert();
            throw exception;
        } catch (Exception exception) {
            LOG.warn("Audit retention failed", exception);
            resolver.revert();
            throw new AuditUnavailableException(
                    "The audit tree could not be read, so the purge did not complete.", exception);
        } finally {
            resolver.close();
        }
    }

    private List<String> collectExpiredBuckets(Resource base, LocalDate cutoff) {
        List<String> expired = new ArrayList<>();
        for (Resource year : base.getChildren()) {
            for (Resource month : year.getChildren()) {
                for (Resource day : month.getChildren()) {
                    LocalDate date = parseDay(year.getName(), month.getName(), day.getName());
                    if (date != null && date.isBefore(cutoff)) {
                        expired.add(day.getPath());
                    }
                }
            }
        }
        return expired;
    }

    private PurgeCounts deleteExpiredBuckets(ResourceResolver resolver, List<String> expired) {
        PurgeCounts counts = new PurgeCounts();
        for (String path : expired) {
            Resource day = resolver.getResource(path);
            if (day != null) {
                deleteBucket(resolver, path, day, counts);
            }
        }
        return counts;
    }

    private static void deleteBucket(ResourceResolver resolver, String path, Resource day,
            PurgeCounts counts) {
        long inBucket = countChildren(day);
        try {
            resolver.delete(day);
            counts.deleted++;
            counts.records += inBucket;
        } catch (Exception exception) {
            counts.failed++;
            LOG.warn("Unable to delete the expired audit bucket {}", path, exception);
        }
    }

    private static final class PurgeCounts {
        private int deleted;
        private long records;
        private int failed;
    }

    private void pruneEmptyParents(ResourceResolver resolver, Resource base)
            throws org.apache.sling.api.resource.PersistenceException {
        List<String> emptyMonths = new ArrayList<>();
        List<String> emptyYears = new ArrayList<>();
        for (Resource year : base.getChildren()) {
            for (Resource month : year.getChildren()) {
                if (!month.hasChildren()) {
                    emptyMonths.add(month.getPath());
                }
            }
        }
        for (String path : emptyMonths) {
            pruneIfEmpty(resolver, resolver.getResource(path));
        }
        for (Resource year : base.getChildren()) {
            if (!year.hasChildren()) {
                emptyYears.add(year.getPath());
            }
        }
        for (String path : emptyYears) {
            pruneIfEmpty(resolver, resolver.getResource(path));
        }
    }

    @Override
    public Map<String, Long> lastActivity(Set<String> userIds, int maxDays) {
        if (userIds == null || userIds.isEmpty()) {
            return Map.of();
        }
        Map<String, Long> found = new LinkedHashMap<>();
        int days = Math.clamp(maxDays, 1, 90);
        LocalDate day = AuditDates.today();
        ResourceResolver resolver = auditResolver();
        if (resolver == null) {
            throw new AuditUnavailableException(
                    "The audit trail is unavailable, so last activity could not be read.");
        }
        try {
            for (int index = 0; index < days && found.size() < userIds.size(); index++) {
                try {
                    Resource bucket = activityBucket(resolver, day);
                    if (bucket != null) {
                        collectActivity(bucket, userIds, found);
                    }
                } catch (AuditUnavailableException exception) {
                    throw exception;
                } catch (RuntimeException exception) {
                    LOG.warn("Unable to read audit last activity", exception);
                    throw new AuditUnavailableException(
                            "The audit trail could not be read, so last activity was refused.",
                            exception);
                }
                day = day.minusDays(1);
            }
        } finally {
            resolver.close();
        }
        return found;
    }

    private Resource activityBucket(ResourceResolver resolver, LocalDate day) {
        if (resolver.getResource(BASE_PATH) == null) {
            throw new AuditUnavailableException(
                    "The audit tree is unavailable, so last activity could not be read.");
        }
        return resolver.getResource(dayPath(day));
    }

    private static void collectActivity(Resource bucket, Set<String> userIds,
            Map<String, Long> found) {
        for (Resource child : bucket.getChildren()) {
            recordUserActivity(child, userIds, found);
        }
    }

    private static void recordUserActivity(Resource child, Set<String> userIds,
            Map<String, Long> found) {
        ValueMap values = child.getValueMap();
        java.util.Date created = values.get(KEY_CREATED, java.util.Date.class);
        String actor = values.get(KEY_ACTOR, "");
        String authenticatedAs = values.get(KEY_AUTHENTICATED_AS, "");
        String effectiveUser = values.get(KEY_EFFECTIVE_USER, "");
        long millis = created == null ? 0L : created.getTime();
        for (String user : userIds) {
            if (matchesUser(user, actor, authenticatedAs, effectiveUser)) {
                found.merge(user, millis, Math::max);
            }
        }
    }

    private static boolean matchesUser(String user, String actor, String authenticatedAs,
                                       String effectiveUser) {
        return user != null && (user.equals(actor) || user.equals(authenticatedAs)
                || user.equals(effectiveUser)
                || (actor != null && actor.startsWith(user + " as ")));
    }

    @Override
    public long count() {
        ResourceResolver resolver = auditResolver();
        if (resolver == null) {
            throw new AuditUnavailableException(
                    "The audit trail is unavailable, so the audit record count could not be read.");
        }
        long count = 0;
        try {
            Resource base = resolver.getResource(BASE_PATH);
            if (base != null) {
                for (Resource year : base.getChildren()) {
                    for (Resource month : year.getChildren()) {
                        for (Resource day : month.getChildren()) {
                            count += countChildren(day);
                        }
                    }
                }
            }
        } finally {
            resolver.close();
        }
        return count;
    }

    private static long countChildren(Resource bucket) {
        long count = 0;
        java.util.Iterator<Resource> children = bucket.getChildren().iterator();
        while (children.hasNext()) {
            children.next();
            count++;
        }
        return count;
    }

    private JobDtos.AuditRecord map(Resource resource) {
        ValueMap values = resource.getValueMap();
        java.util.Date created = values.get(KEY_CREATED, java.util.Date.class);
        long createdMs = created == null ? nameTimestamp(resource.getName()) : created.getTime();
        String actor = text(values, KEY_ACTOR, UNKNOWN_LOWER);
        return new JobDtos.AuditRecord(
                resource.getName(),
                createdMs,
                text(values, KEY_ACTION, UNKNOWN_UPPER),
                actor,
                text(values, "role", "none"),
                text(values, KEY_JOB_ID, null),
                text(values, "topic", null),
                text(values, KEY_OUTCOME, UNKNOWN_UPPER),
                text(values, "message", null),
                text(values, "remoteIp", null),
                text(values, "userAgent", null),
                values.get("durationMs", 0L),
                metadata(values.get("metadata", String.class)),
                text(values, KEY_AUTHENTICATED_AS, actor),
                text(values, KEY_EFFECTIVE_USER, actor));
    }

    private Map<String, String> metadata(String value) {
        if (value == null || value.isBlank()) {
            return Map.of();
        }
        try {
            return Json.MAPPER.readValue(value, new TypeReference<Map<String, String>>() { });
        } catch (Exception exception) {
            return Map.of();
        }
    }

    private Resource ensurePath(ResourceResolver resolver, String path)
            throws org.apache.sling.api.resource.PersistenceException {
        Resource current = resolver.getResource(path);
        if (current != null) {
            return current;
        }
        java.util.Deque<String> missing = new java.util.ArrayDeque<>();
        String parentPath = path;
        Resource parent = null;
        while (true) {
            int slash = parentPath.lastIndexOf('/');
            if (slash <= 0) {
                throw new IllegalStateException("No readable ancestor for " + path);
            }
            missing.addFirst(parentPath.substring(slash + 1));
            parentPath = parentPath.substring(0, slash);
            parent = resolver.getResource(parentPath);
            if (parent != null) {
                break;
            }
        }
        for (String segment : missing) {
            String segmentPath = joinPath(parentPath, segment);
            parent = ensureSegment(resolver, parent, segmentPath, segment);
            parentPath = segmentPath;
        }
        return parent;
    }

    private Resource ensureSegment(ResourceResolver resolver, Resource parent, String segmentPath,
            String segment) throws org.apache.sling.api.resource.PersistenceException {
        Resource child = resolver.getResource(segmentPath);
        if (child != null) {
            return child;
        }
        try {
            return resolver.create(parent, segment,
                    Map.of(JcrConstants.JCR_PRIMARYTYPE, JcrConstants.NT_UNSTRUCTURED));
        } catch (org.apache.sling.api.resource.PersistenceException exception) {
            // Another writer created the same day bucket between our read and create.
            child = resolver.getResource(segmentPath);
            if (child == null) {
                throw exception;
            }
            return child;
        }
    }

    private static String joinPath(String parentPath, String segment) {
        return parentPath + PATH_SEPARATOR + segment;
    }

    private void pruneIfEmpty(ResourceResolver resolver, Resource resource)
            throws org.apache.sling.api.resource.PersistenceException {
        if (resource != null && !resource.hasChildren() && !BASE_PATH.equals(resource.getPath())) {
            resolver.delete(resource);
        }
    }

    private ResourceResolver auditResolver() {
        return resolver(settings.auditSubservice(), "audit");
    }

    private ResourceResolver retentionResolver() {
        return resolver(settings.retentionSubservice(), "retention");
    }

    /**
     * @param subservice configured name; a blank name is a configuration fault, never a reason to
     *                   fall back to the broad service user
     */
    private ResourceResolver resolver(String subservice, String role) {
        if (subservice == null || subservice.isBlank()) {
            LOG.warn("The {} subservice is not configured; no resolver was opened", role);
            return null;
        }
        String name = subservice.trim();
        try {
            return resolverFactory.getServiceResourceResolver(
                    Map.of(ResourceResolverFactory.SUBSERVICE, name));
        } catch (Exception exception) {
            LOG.warn("Unable to obtain the {} service resolver ({})", role, name, exception);
            return null;
        }
    }

    private String dayPath(LocalDate date) {
        return BASE_PATH + "/" + date.getYear()
                + "/" + String.format("%02d", date.getMonthValue())
                + "/" + String.format("%02d", date.getDayOfMonth());
    }

    private LocalDate parseDay(String year, String month, String day) {
        try {
            return LocalDate.of(Integer.parseInt(year), Integer.parseInt(month), Integer.parseInt(day));
        } catch (RuntimeException exception) {
            return null;
        }
    }

    private long nameTimestamp(String name) {
        try {
            return Long.parseLong(name.substring(0, Math.min(13, name.length())));
        } catch (RuntimeException exception) {
            return 0L;
        }
    }

    private static String text(ValueMap values, String key, String fallback) {
        String value = values.get(key, String.class);
        if (value == null || value.isBlank()) {
            return fallback;
        }
        return value.length() > 1000 ? value.substring(0, 1000) : value;
    }

    private static String limit(String value) {
        return value.length() > 1000 ? value.substring(0, 1000) : value;
    }

    private static void put(Map<String, Object> target, String key, String value) {
        if (value != null && !value.isBlank()) {
            target.put(key, value.length() > 1000 ? value.substring(0, 1000) : value);
        }
    }
}

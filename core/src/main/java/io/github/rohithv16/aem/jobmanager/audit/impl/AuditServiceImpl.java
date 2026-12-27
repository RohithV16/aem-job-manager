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
import io.github.rohithv16.aem.jobmanager.util.JobMapper;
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

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * JCR-backed audit store under {@code /var/aem-job-manager/audit/yyyy/MM/dd}.
 *
 * <p>Day buckets keep reads index-free and make retention a bounded recursive delete. Rows are
 * plain unstructured nodes: one record, one commit.</p>
 *
 * <p>Request-path service users ({@code read}, {@code write}) have no write access to
 * the store. Appending a record uses the {@code audit} subservice, which is mapped append-only
 * (add child, node type management, set properties; no remove). Deleting an expired bucket uses
 * the {@code retention} subservice, so no code path that writes a record can also delete one.</p>
 */
@Component(service = AuditService.class, immediate = true)
public class AuditServiceImpl implements AuditService {

    private static final Logger LOG = LoggerFactory.getLogger(AuditServiceImpl.class);
    private static final String KEY_ACTION = "action";
    private static final String KEY_CREATED = "created";
    private static final String KEY_USER = "user";
    private static final String LEGACY_USER_PROPERTY = "actor";
    private static final String KEY_JOB_ID = "jobId";
    private static final String KEY_OUTCOME = "outcome";
    private static final String KEY_REQUEST_ID = "requestId";
    private static final String KEY_AUTHENTICATED_AS = "authenticatedAs";
    private static final String KEY_EFFECTIVE_USER = "effectiveUser";
    private static final String PATH_SEPARATOR = "/";
    private static final String UNKNOWN_LOWER = "unknown";
    private static final String UNKNOWN_UPPER = "UNKNOWN";
    /** bound the serialized metadata property; larger values are dropped with a marker. */
    private static final int MAX_METADATA_JSON_BYTES = 4000;
    /** bound the number of rows scanned per query so CPU cannot grow without limit. */
    private static final int MAX_SCANNED_ROWS = 250_000;
            /** structured audit facts stay verbatim; all other metadata is free text. */
    private static final Set<String> STRUCTURED_METADATA_KEYS = Set.of(
            KEY_REQUEST_ID, "clientRequestId", "clientTraceId", "environment",
            KEY_AUTHENTICATED_AS, KEY_EFFECTIVE_USER, "action", KEY_OUTCOME,
            "impersonating", "impersonator", "impersonatorClaim", "tier",
            "elevation", "elevationUser", "category", "transport");

    @Reference
    private ResourceResolverFactory resolverFactory;

    @Reference
    private JobManagerSettings settings;

    /** the last durable-write outcome, surfaced by console health and diagnostics. */
    @Reference
    private AuditWriteHealth writeHealth;

    /** Stamped centrally so no audit producer can forget the environment. */
    @Reference
    private io.github.rohithv16.aem.jobmanager.service.EnvironmentIdentity environment;

    /** Optional so a configuration that only wants the JCR store is unaffected. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    @SuppressWarnings("java:S3077")
    private volatile AuditSinkService sinks;

    /**
     * The durable store is the record of truth, so it alone decides whether a write may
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
        // normalise the timestamp once, before both SinkRecord.of and writeJcr, so the
        // NDJSON `created` and the JCR row's `created` can never disagree (1970 vs today).
        long created = event.created() > 0 ? event.created() : System.currentTimeMillis();
        if (event.created() != created) {
            event = new AuditEvent(event.action(), event.user(), event.role(), event.jobId(),
                    event.topic(), event.outcome(), event.message(), event.remoteIp(),
                    event.userAgent(), event.durationMs(), event.metadata(), created);
        }
        // scrub inline credentials from free text once, centrally, so JCR,
        // NDJSON and CSV cannot diverge or leak secrets typed into a reason or exception message.
        event = redactFreeText(withEnvironment(event));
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
            // Sink-only deployment: strict acknowledgement from every enabled side sink is the
            // only record there is. No durable store and no healthy sink is a FAIL for health.
            writeHealth.clear();
            if (fanout == null || !fanout.anyEnabledSideSink() || !fanout.deliver(sinkRecord)) {
                writeHealth.recordFailure("No durable audit store and no healthy side sink "
                        + "acknowledged the record.");
                return false;
            }
            return true;
        }
        boolean jcrWritten = writeJcr(event);
        if (!jcrWritten) {
            return false;
        }
        // Strictly after the durable commit. Only record a gap marker when a side sink is actually
        // enabled and fails delivery; JCR-only deployments have no side sink to diverge from.
        if (fanout != null && fanout.anyEnabledSideSink() && !fanout.deliver(sinkRecord)) {
            // Make the JCR/SIEM divergence visible with a durable gap marker, written
            // directly through writeJcr so this can never recurse into deliver.
            recordSinkGap(fanout, event, sinkRecord);
        }
        return true;
    }

    private static AuditEvent redactFreeText(AuditEvent event) {
        String message = JobMapper.redactText(event.message());
        Map<String, String> metadata = event.metadata();
        Map<String, String> scrubbed = null;
        if (metadata != null) {
            scrubbed = new LinkedHashMap<>();
            for (Map.Entry<String, String> entry : metadata.entrySet()) {
                String key = entry.getKey();
                String value = entry.getValue();
                scrubbed.put(key, key != null && STRUCTURED_METADATA_KEYS.contains(key)
                        ? value : JobMapper.redactText(value));
            }
        }
        if (Objects.equals(message, event.message())
                && (metadata == null || scrubbed.equals(metadata))) {
            return event;
        }
        return new AuditEvent(event.action(), event.user(), event.role(), event.jobId(),
                event.topic(), event.outcome(), message, event.remoteIp(), event.userAgent(),
                event.durationMs(), scrubbed, event.created());
    }

    private void recordSinkGap(AuditSinkService fanout, AuditEvent original, SinkRecord record) {
        try {
            Map<String, String> metadata = new LinkedHashMap<>();
            metadata.put("failedSinks", String.join(",", fanout.failedSinkIds()));
            metadata.put("originalAction", original.action());
            if (record.requestId() != null && !record.requestId().isBlank()) {
                metadata.put("originalRequestId", record.requestId());
            }
            String detail = "Side audit sink delivery failed; JCR and SIEM trails diverge: "
                    + fanout.lastFailureSummary();
            AuditEvent gap = withEnvironment(new AuditEvent("AUDIT_SINK_DROPPED", "system",
                    "system", null, null, "ERROR", detail, null, null, 0L, metadata,
                    System.currentTimeMillis()));
            if (!writeJcr(gap)) {
                LOG.warn("Unable to persist the durable gap marker for failed side sinks");
            }
        } catch (RuntimeException exception) {
            LOG.warn("Unable to persist the durable gap marker for failed side sinks", exception);
        }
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
        long created = event.created();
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
                    put(properties, KEY_USER, event.user());
                    put(properties, "role", event.role());
                    put(properties, KEY_JOB_ID, event.jobId());
                    put(properties, "topic", event.topic());
                    put(properties, KEY_OUTCOME, event.outcome());
                    put(properties, "message", event.message());
                    put(properties, "remoteIp", event.remoteIp());
                    put(properties, "userAgent", event.userAgent());
                    properties.put("durationMs", Math.max(0, event.durationMs()));
                    // Both identities are first-class, not only metadata, so the audit table
                    // can render an impersonated write without parsing a blob.
                    put(properties, KEY_AUTHENTICATED_AS, metadata.get(KEY_AUTHENTICATED_AS));
                    put(properties, KEY_EFFECTIVE_USER, metadata.get(KEY_EFFECTIVE_USER));
                    if (!metadata.isEmpty()) {
                        properties.put("metadata", boundedMetadataJson(metadata));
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

    /**
     * caps the serialized metadata JSON around 4000 UTF-8 bytes. Structured keys are kept
     * first; free-text keys are dropped until the JSON fits, and {@code metadataTruncated=true}
     * marks the row so a reader never mistakes a capped blob for a complete one.
     */
    private static String boundedMetadataJson(Map<String, String> metadata) {
        try {
            String json = Json.MAPPER.writeValueAsString(metadata);
            if (utf8Bytes(json) <= MAX_METADATA_JSON_BYTES) {
                return json;
            }
            Map<String, String> kept = new LinkedHashMap<>();
            for (String key : STRUCTURED_METADATA_KEYS) {
                String value = metadata.get(key);
                if (value != null) {
                    kept.put(key, limit(value));
                }
            }
            kept.put("metadataTruncated", "true");
            for (Map.Entry<String, String> entry : metadata.entrySet()) {
                if (STRUCTURED_METADATA_KEYS.contains(entry.getKey())
                        || "metadataTruncated".equals(entry.getKey())) {
                    continue;
                }
                kept.put(entry.getKey(), limit(entry.getValue()));
                if (utf8Bytes(Json.MAPPER.writeValueAsString(kept)) > MAX_METADATA_JSON_BYTES) {
                    kept.remove(entry.getKey());
                }
            }
            String last = null;
            for (String key : kept.keySet()) {
                last = key;
            }
            while (kept.size() > 1
                    && utf8Bytes(Json.MAPPER.writeValueAsString(kept)) > MAX_METADATA_JSON_BYTES) {
                if (last == null || "metadataTruncated".equals(last)) {
                    break;
                }
                kept.remove(last);
                last = null;
                for (String key : kept.keySet()) {
                    last = key;
                }
            }
            // A single multibyte structured value can still be near the cap on its own.
            while (utf8Bytes(Json.MAPPER.writeValueAsString(kept)) > MAX_METADATA_JSON_BYTES) {
                boolean shortened = false;
                for (Map.Entry<String, String> entry : kept.entrySet()) {
                    String value = entry.getValue();
                    if (value != null && !value.isEmpty()) {
                        int end = safeCutEnd(value, value.length() / 2);
                        kept.put(entry.getKey(), value.substring(0, end));
                        shortened = true;
                    }
                }
                if (!shortened) {
                    kept.clear();
                    kept.put("metadataTruncated", "true");
                    break;
                }
            }
            return Json.MAPPER.writeValueAsString(kept);
        } catch (Exception exception) {
            LOG.warn("Unable to serialize audit metadata", exception);
            return "{\"metadataTruncated\":\"true\"}";
        }
    }

    private static int utf8Bytes(String value) {
        return value == null ? 0 : value.getBytes(StandardCharsets.UTF_8).length;
    }

    private static String tier(AuditEvent event) {
        String value = event.metadata() == null ? null : event.metadata().get("tier");
        return value == null || value.isBlank() ? UNKNOWN_LOWER : value;
    }

    /**
     * One place stamps the environment, so a producer that builds its own {@link AuditEvent}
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
        return new AuditEvent(event.action(), event.user(), event.role(), event.jobId(),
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
            // An unavailable audit store is a 503, never an empty page that looks like
            // "no events happened". The audit layer stays HTTP-neutral; the API layer maps this
            // to the 503 AUDIT_UNAVAILABLE envelope.
            throw new AuditUnavailableException(
                    "The audit trail is unavailable, so the audit query could not be answered.");
        }
        try {
            // keep at most `limit` records in memory across all day buckets, using a
            // min-heap ordered by created (oldest first). `total` still counts every match within
            // the bounded scan, so total/truncated/ordering stay truthful without materialising
            // 100k rows on the Sling request thread.
            int limit = Math.max(1, normalized.limit());
            PriorityQueue<Ranked> top = new PriorityQueue<>(Comparator
                    .comparingLong((Ranked row) -> row.record().created())
                    .thenComparing(Comparator.comparingInt(Ranked::seq).reversed()));
            int[] scanned = {0};
            int[] matched = {0};
            for (LocalDate day = normalized.to();
                    !day.isBefore(normalized.from()) && scanned[0] < MAX_SCANNED_ROWS;
                    day = day.minusDays(1)) {
                readDay(resolver, day, normalized, entry -> {
                    int seq = matched[0]++;
                    Ranked candidate = new Ranked(seq, entry);
                    if (top.size() < limit) {
                        top.add(candidate);
                    } else if (newer(candidate, top.peek())) {
                        top.poll();
                        top.add(candidate);
            }
                }, scanned);
            }
            boolean scanCapped = scanned[0] >= MAX_SCANNED_ROWS;
            List<Ranked> ranked = new ArrayList<>(top);
            ranked.sort(Comparator.comparingLong((Ranked row) -> row.record().created()).reversed()
                    .thenComparingInt(Ranked::seq));
            List<JobDtos.AuditRecord> records = ranked.stream().map(Ranked::record).toList();
            int total = matched[0];
            return new JobDtos.AuditPage(records, total,
                    scanCapped || total > records.size());
        } catch (Exception exception) {
            LOG.warn("Unable to read audit records", exception);
            throw new AuditUnavailableException(
                    "The audit trail could not be read, so the audit query was refused.", exception);
        } finally {
            resolver.close();
        }
    }

    private static boolean newer(Ranked candidate, Ranked head) {
        if (head == null) {
            return true;
        }
        long created = candidate.record().created();
        long headCreated = head.record().created();
        return created > headCreated
                || (created == headCreated && candidate.seq() < head.seq());
    }

    private record Ranked(int seq, JobDtos.AuditRecord record) {
    }

    private void readDay(ResourceResolver resolver, LocalDate day, AuditQuery normalized,
            Consumer<JobDtos.AuditRecord> collector, int[] scanned) {
        Resource bucket = resolver.getResource(dayPath(day));
        if (bucket == null) {
            return;
        }
        for (Resource child : bucket.getChildren()) {
            if (scanned[0] >= MAX_SCANNED_ROWS) {
                return;
            }
            scanned[0]++;
            if (!matchesRaw(child.getValueMap(), normalized)) {
                continue;
            }
            JobDtos.AuditRecord entry = map(child);
            if (entry != null && normalized.matches(entry)) {
                collector.accept(entry);
            }
        }
    }

    /** Cheap property prefilter before parsing the metadata JSON blob for a record. */
    private static boolean matchesRaw(ValueMap values, AuditQuery query) {
        if (query.action() != null
                && !query.action().equalsIgnoreCase(text(values, KEY_ACTION, UNKNOWN_UPPER))) {
            return false;
        }
        if (query.user() != null) {
            String user = storedUser(values, UNKNOWN_LOWER);
            if (user == null || !user.toLowerCase(java.util.Locale.ROOT)
                    .contains(query.user().toLowerCase(java.util.Locale.ROOT))) {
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
                    if (resolver.getResource(BASE_PATH) == null) {
                        throw new AuditUnavailableException(
                                "The audit tree is unavailable, so last activity could not be read.");
                    }
                    Resource bucket = resolver.getResource(dayPath(day));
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
        String rowUser = storedUser(values, "");
        String authenticatedAs = values.get(KEY_AUTHENTICATED_AS, "");
        String effectiveUser = values.get(KEY_EFFECTIVE_USER, "");
        long millis = created == null ? 0L : created.getTime();
        if (rowUser != null && !rowUser.isEmpty()) {
            if (userIds.contains(rowUser)) {
                found.merge(rowUser, millis, Math::max);
            }
            int asIndex = rowUser.indexOf(" as ");
            while (asIndex > 0) {
                String impersonator = rowUser.substring(0, asIndex);
                if (userIds.contains(impersonator)) {
                    found.merge(impersonator, millis, Math::max);
                }
                asIndex = rowUser.indexOf(" as ", asIndex + 1);
            }
        }
        if (authenticatedAs != null && !authenticatedAs.isEmpty()
                && userIds.contains(authenticatedAs)) {
            found.merge(authenticatedAs, millis, Math::max);
        }
        if (effectiveUser != null && !effectiveUser.isEmpty()
                && userIds.contains(effectiveUser)) {
            found.merge(effectiveUser, millis, Math::max);
        }
    }

    /**
     * Counts all audit records across the entire tree. Note: this performs an unbounded Oak
     * traversal with no day or row cap; avoid calling on request threads on large repositories.
     */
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
        String user = storedUser(values, UNKNOWN_LOWER);
        return new JobDtos.AuditRecord(
                resource.getName(),
                createdMs,
                text(values, KEY_ACTION, UNKNOWN_UPPER),
                user,
                text(values, "role", "none"),
                text(values, KEY_JOB_ID, null),
                text(values, "topic", null),
                text(values, KEY_OUTCOME, UNKNOWN_UPPER),
                text(values, "message", null),
                text(values, "remoteIp", null),
                text(values, "userAgent", null),
                values.get("durationMs", 0L),
                metadata(values.get("metadata", String.class)),
                text(values, KEY_AUTHENTICATED_AS, user),
                text(values, KEY_EFFECTIVE_USER, user));
    }

    private static String storedUser(ValueMap values, String fallback) {
        String user = values.get(KEY_USER, String.class);
        if (user != null && !user.isBlank()) {
            return limit(user);
        }
        String legacy = values.get(LEGACY_USER_PROPERTY, String.class);
        return legacy == null || legacy.isBlank() ? fallback : limit(legacy);
    }

    private Map<String, String> metadata(String value) {
        if (value == null || value.isBlank()) {
            return Map.of();
        }
        try {
            Map<String, String> parsed = new LinkedHashMap<>(
                    Json.MAPPER.readValue(value, new TypeReference<Map<String, String>>() { }));
            // Legacy rows stored the elevation principal as elevationActor; expose only the new key.
            String legacyElevation = parsed.remove("elevationActor");
            if (legacyElevation != null) {
                parsed.putIfAbsent("elevationUser", legacyElevation);
            }
            return parsed;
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
        return limit(value);
    }

    private static String limit(String value) {
        if (value == null || value.length() <= 1000) {
            return value;
        }
        return value.substring(0, safeCutEnd(value, 1000));
    }

    /** Never leave a dangling high or low surrogate at the truncation boundary. */
    private static int safeCutEnd(String value, int end) {
        int cut = Math.min(end, value.length());
        while (cut > 0) {
            char last = value.charAt(cut - 1);
            if (Character.isHighSurrogate(last)) {
                cut--;
            } else if (Character.isLowSurrogate(last)
                    && (cut < 2 || !Character.isHighSurrogate(value.charAt(cut - 2)))) {
                cut--;
            } else {
                break;
            }
        }
        return cut;
    }

    private static void put(Map<String, Object> target, String key, String value) {
        if (value != null && !value.isBlank()) {
            target.put(key, limit(value));
        }
    }
}

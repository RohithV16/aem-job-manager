package io.github.rohithv16.aem.jobmanager.audit;

import com.fasterxml.jackson.core.type.TypeReference;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.service.ConsoleMetrics;
import io.github.rohithv16.aem.jobmanager.util.Json;
import io.github.rohithv16.aem.jobmanager.audit.AuditDates;
import org.apache.jackrabbit.JcrConstants;
import org.apache.sling.api.resource.ModifiableValueMap;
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
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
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
 * bucket, sealing it, writing a receipt and managing holds use the {@code retention} subservice, so
 * no code path that writes a record can also delete one.</p>
 *
 * <p><b>F7.2.</b> Every new record carries {@code prevHash}/{@code recordHash} chained inside its
 * day bucket, plus a {@code _chain} head node updated in the same commit. A closed bucket can be
 * sealed with an HMAC over its count and head. Rows written before the chain existed have no hash
 * and are reported as {@code UNCHAINED}, never as a break.</p>
 */
@Component(service = AuditService.class, immediate = true)
public class AuditServiceImpl implements AuditService {

    private static final Logger LOG = LoggerFactory.getLogger(AuditServiceImpl.class);
    private static final int SCHEMA_VERSION = 2;
    private static final String CHAIN_NODE = "_chain";
    private static final String SEAL_NODE = "sealed";
    private static final int MAX_CHAIN_ATTEMPTS = 3;
    private static final int RECEIPT_SCHEMA = 1;

    /** Serialises chain appends inside one instance; a cluster-conflict commit is retried. */
    private static final Object CHAIN_LOCK = new Object();

    @Reference
    private ResourceResolverFactory resolverFactory;

    @Reference
    private JobManagerSettings settings;

    /** F5.3/H4: stamped centrally so no audit producer can forget the environment. */
    @Reference
    private io.github.rohithv16.aem.jobmanager.service.EnvironmentIdentity environment;

    @Reference
    private AuditKeyService keys;

    /** F7.3: optional so an upgrade that has not run the repoinit yet still writes audit rows. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    private volatile LegalHoldService holds;

    /** F6.1/F6.3: optional so the store still writes when the metric component is absent. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    private volatile ConsoleMetrics metrics;

    /** F6.6: optional so a configuration that only wants the JCR store is unaffected. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    private volatile AuditSinkService sinks;

    /**
     * P6-01: the durable store is the record of truth, so it alone decides whether a write may
     * proceed.
     *
     * <p>When {@code jcr} is configured (the shipped default), a failed commit returns {@code
     * false} no matter what the side sinks said, and the sinks are not even called: a logger line
     * or an enqueued webhook record is not a durable audit row and must never satisfy the
     * fail-closed gate. Sinks are a best-effort fan-out that runs <em>after</em> a successful
     * commit; their failures are counted per sink and surfaced as a health WARN, but they cannot
     * change the outcome of an action.</p>
     *
     * <p>Removing {@code jcr} from {@code auditSinks} is an explicit, supported choice: the
     * deployment then has no durable store and the surviving sinks are the only acknowledgement
     * left. That is a deliberate configuration, documented in {@code docs/permissions.md}, not a
     * side effect of adding a sink.</p>
     */
    @Override
    public boolean record(AuditEvent event) {
        if (event == null) {
            return false;
        }
        event = withEnvironment(event);
        AuditSinkService fanout = sinks;
        boolean jcrEnabled = fanout == null || fanout.jcrEnabled();
        SinkRecord sinkRecord = SinkRecord.of(event, tier(event), settings.regionId());
        if (!jcrEnabled) {
            // Sink-only deployment: the sink acknowledgement is the only record there is.
            boolean acknowledged = fanout != null && fanout.deliver(sinkRecord);
            if (!acknowledged) {
                recordStore(false);
            }
            return acknowledged;
        }
        boolean jcrWritten = writeJcr(event);
        // F6.3: the health check's "audit writes" row describes the durable store, not the
        // best-effort side sinks. A logger ack must not mask a broken JCR write.
        recordStore(jcrWritten);
        if (!jcrWritten) {
            return false;
        }
        // Strictly after the durable commit. A sink that enqueues and later drops, throws, or
        // times out is counted by the dispatcher; it can never turn a refused write into a pass.
        if (fanout != null) {
            fanout.deliver(sinkRecord);
        }
        return true;
    }

    /**
     * The JCR store: one day bucket, one record, one commit, and the chain head advanced in the
     * same commit.
     *
     * <p>A concurrent writer in another cluster node conflicts on {@code _chain/head}; Oak refuses
     * that commit, and the attempt is retried against the new head. If every attempt conflicts the
     * record is not written and the caller's write fails closed - a fork in the chain would be
     * indistinguishable from tampering, which is worse than a refused write.</p>
     */
    private boolean writeJcr(AuditEvent event) {
        for (int attempt = 1; attempt <= MAX_CHAIN_ATTEMPTS; attempt++) {
            Boolean written = writeJcrOnce(event, attempt);
            if (written != null) {
                return written;
            }
        }
        LOG.warn("Audit record for {} was dropped after {} chain conflicts", event.action(),
                MAX_CHAIN_ATTEMPTS);
        return false;
    }

    /** @return true/false on a definitive outcome, null when a chain conflict should be retried. */
    private Boolean writeJcrOnce(AuditEvent event, int attempt) {
        ResourceResolver resolver = auditResolver();
        if (resolver == null) {
            LOG.warn("Audit record dropped because the audit service resolver is unavailable: {}",
                    event.action());
            return false;
        }
        try {
            synchronized (CHAIN_LOCK) {
                long created = event.created() > 0 ? event.created() : System.currentTimeMillis();
                LocalDate day = Instant.ofEpochMilli(created).atZone(ZoneId.systemDefault())
                        .toLocalDate();
                Resource bucket = ensurePath(resolver, dayPath(day));
                // The name has to sort in the order rows are written: verification walks the bucket
                // in name order, so two records written in the same millisecond with random UUIDs
                // could be chained one way and read the other, reporting a break that is not there.
                // The sequence number makes the name monotonic inside a bucket.
                ChainState state = chainState(bucket);
                String name = String.format("%013d-%06d-%s", created, state.count(), UUID.randomUUID());
                Map<String, String> metadata = event.metadata() == null ? Map.of() : event.metadata();
                AuditChain.Row row = new AuditChain.Row(name, created, event.action(),
                        event.actor(), event.role(), event.jobId(), event.topic(), event.outcome(),
                        event.message(), event.remoteIp(), event.userAgent(), event.durationMs(),
                        metadata, state.head, null, keyId());
                String recordHash = AuditChain.recordHash(row);
                Map<String, Object> properties = new LinkedHashMap<>();
                properties.put(JcrConstants.JCR_PRIMARYTYPE, JcrConstants.NT_UNSTRUCTURED);
                properties.put("schemaVersion", (long) SCHEMA_VERSION);
                properties.put("created", Date.from(Instant.ofEpochMilli(created)));
                put(properties, "action", event.action());
                put(properties, "actor", event.actor());
                put(properties, "role", event.role());
                put(properties, "jobId", event.jobId());
                put(properties, "topic", event.topic());
                put(properties, "outcome", event.outcome());
                put(properties, "message", event.message());
                put(properties, "remoteIp", event.remoteIp());
                put(properties, "userAgent", event.userAgent());
                properties.put("durationMs", Math.max(0, event.durationMs()));
                // F7.5: both identities are first-class, not only metadata, so the audit table can
                // render an impersonated write without parsing a blob.
                put(properties, "authenticatedAs", metadata.get("authenticatedAs"));
                put(properties, "effectiveUser", metadata.get("effectiveUser"));
                // F7.2: the chain.
                properties.put("prevHash", state.head);
                properties.put("recordHash", recordHash);
                put(properties, "keyId", keyId());
                if (!metadata.isEmpty()) {
                    properties.put("metadata", Json.MAPPER.writeValueAsString(metadata));
                    String requestId = metadata.get("requestId");
                    if (requestId != null && !requestId.isBlank()) {
                        properties.put("requestId", limit(requestId));
                    }
                }
                resolver.create(bucket, name, properties);
                advanceChain(resolver, bucket, recordHash, state.count + 1);
                resolver.commit();
                return Boolean.TRUE;
            }
        } catch (Exception exception) {
            resolver.revert();
            if (attempt < MAX_CHAIN_ATTEMPTS && isConflict(exception)) {
                LOG.debug("Audit chain head changed under us; retrying the append", exception);
                return null;
            }
            LOG.warn("Unable to write audit event {}", event.action(), exception);
            return false;
        } finally {
            resolver.close();
        }
    }

    /**
     * Oak refuses a commit that would overwrite a property another session changed. That is the
     * cluster-safety signal for {@code _chain/head}; anything else is a real failure.
     */
    private static boolean isConflict(Throwable exception) {
        for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
            if (cause instanceof javax.jcr.InvalidItemStateException) {
                return true;
            }
            String message = cause.getMessage();
            if (message != null && (message.contains("conflict") || message.contains("Conflict")
                    || message.contains("failed to merge") || message.contains("OakConstraint"))) {
                return true;
            }
        }
        return false;
    }

    /** The chain head and the number of chained records in a bucket. */
    private record ChainState(String head, int count) {
    }

    /**
     * Reads {@code _chain}. When the node is missing but chained rows exist, the head is rebuilt
     * from the last chained row and the gap is logged: a deleted head node is exactly the kind of
     * edit the chain exists to make visible.
     */
    private ChainState chainState(Resource bucket) {
        Resource chain = bucket.getChild(CHAIN_NODE);
        if (chain != null) {
            ValueMap values = chain.getValueMap();
            String head = values.get("head", "");
            long count = values.get("count", 0L);
            return new ChainState(head == null ? AuditChain.GENESIS : head, (int) Math.max(0, count));
        }
        String head = AuditChain.GENESIS;
        int count = 0;
        for (Resource child : sortedChildren(bucket)) {
            String hash = child.getValueMap().get("recordHash", String.class);
            if (hash != null && !hash.isBlank()) {
                head = hash;
                count++;
            }
        }
        if (count > 0) {
            LOG.warn("Audit day bucket {} has {} chained record(s) but no {} node; the head was "
                            + "rebuilt from the last record. Verification will report the missing "
                            + "head if the rows disagree.",
                    bucket.getPath(), count, CHAIN_NODE);
        }
        return new ChainState(head, count);
    }

    private void advanceChain(ResourceResolver resolver, Resource bucket, String head, int count)
            throws Exception {
        Resource chain = bucket.getChild(CHAIN_NODE);
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("head", head);
        properties.put("count", (long) count);
        properties.put("updated", Date.from(Instant.now()));
        properties.put("keyId", keyId());
        if (chain == null) {
            properties.put(JcrConstants.JCR_PRIMARYTYPE, JcrConstants.NT_UNSTRUCTURED);
            resolver.create(bucket, CHAIN_NODE, properties);
            return;
        }
        ModifiableValueMap values = chain.adaptTo(ModifiableValueMap.class);
        if (values != null) {
            properties.forEach(values::put);
        }
    }

    private static String tier(AuditEvent event) {
        String value = event.metadata() == null ? null : event.metadata().get("tier");
        return value == null || value.isBlank() ? "unknown" : value;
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
        AuditQuery normalized = (query == null ? AuditQuery.defaults() : query).normalized();
        ResourceResolver resolver = auditResolver();
        if (resolver == null) {
            return new JobDtos.AuditPage(List.of(), 0, false);
        }
        try {
            List<JobDtos.AuditRecord> records = new ArrayList<>();
            for (LocalDate day = normalized.from(); !day.isAfter(normalized.to()); day = day.plusDays(1)) {
                Resource bucket = resolver.getResource(dayPath(day));
                if (bucket == null) {
                    continue;
                }
                for (Resource child : bucket.getChildren()) {
                    if (reserved(child)) {
                        continue;
                    }
                    JobDtos.AuditRecord record = map(child);
                    if (record != null && normalized.matches(record)) {
                        records.add(record);
                    }
                }
            }
            records.sort(Comparator.comparingLong(JobDtos.AuditRecord::created).reversed());
            int total = records.size();
            if (records.size() > normalized.limit()) {
                records = new ArrayList<>(records.subList(0, normalized.limit()));
            }
            return new JobDtos.AuditPage(List.copyOf(records), total, total > records.size());
        } catch (Exception exception) {
            LOG.warn("Unable to read audit records", exception);
            return new JobDtos.AuditPage(List.of(), 0, false);
        } finally {
            resolver.close();
        }
    }

    // --- purge, receipts and holds --------------------------------------------------------------

    @Override
    public JobDtos.PurgeOutcome purge(int olderThanDays, String actor) {
        int days = Math.max(settings.auditRetentionDays(), olderThanDays);
        LocalDate cutoff = AuditDates.today().minusDays(days);
        ResourceResolver resolver = retentionResolver();
        if (resolver == null) {
            return new JobDtos.PurgeOutcome(0, 0, 0, List.of(), null, null, false);
        }
        int deleted = 0;
        long records = 0;
        List<String> blockedDays = new ArrayList<>();
        LocalDate newestDeleted = null;
        try {
            Resource base = resolver.getResource(BASE_PATH);
            if (base == null) {
                return new JobDtos.PurgeOutcome(0, 0, 0, List.of(), null, null, false);
            }
            // Two phases: collect the expired day buckets while the iterators are stable, then
            // delete and prune. Deleting a day (or an emptied parent) inside getChildren() can
            // invalidate the live iterator and abort the whole purge.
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
            java.util.Collections.sort(expired);
            for (String path : expired) {
                Resource day = resolver.getResource(path);
                if (day == null) {
                    continue;
                }
                LocalDate date = parseDay(path);
                LegalHoldService guard = holds;
                LegalHold hold = guard == null || date == null ? null : guard.blockFor(date);
                if (hold != null) {
                    // F7.3: the hold wins over every purge path, and the refusal is a record.
                    blockedDays.add(date.toString());
                    LOG.warn("Audit retention skipped {} because legal hold {} is active",
                            date, hold.id());
                    recordHoldBlocked(actor, date, hold, days);
                    continue;
                }
                long inBucket = countChildren(day);
                resolver.delete(day);
                deleted++;
                records += inBucket;
                if (newestDeleted == null || (date != null && date.isAfter(newestDeleted))) {
                    newestDeleted = date;
                }
            }
            pruneEmptyParents(resolver, base);
            resolver.commit();
            LOG.info("Audit retention removed {} day bucket(s) / {} record(s) older than {}; {} "
                    + "bucket(s) blocked by a hold", deleted, records, cutoff, blockedDays.size());
        } catch (Exception exception) {
            LOG.warn("Audit retention failed", exception);
            resolver.revert();
            return new JobDtos.PurgeOutcome(0, 0, 0, List.of(), null, null, false);
        } finally {
            resolver.close();
        }
        String head = headHash();
        JobDtos.PurgeReceipt receipt = writeReceipt(cutoff, newestDeleted, deleted, records, actor,
                head, blockedDays);
        return new JobDtos.PurgeOutcome(deleted, records, blockedDays.size(), List.copyOf(blockedDays),
                receipt == null ? null : receipt.id(),
                receipt == null ? null : receipt.receiptHash(), receipt != null);
    }

    private void pruneEmptyParents(ResourceResolver resolver, Resource base) throws Exception {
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

    /** The refusal is audited through the append-only user, not the retention one. */
    private void recordHoldBlocked(String actor, LocalDate day, LegalHold hold, int days) {
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("holdId", hold.id());
        metadata.put("holdScope", hold.scope());
        metadata.put("day", day.toString());
        metadata.put("retentionDays", Integer.toString(days));
        Map<String, String> withActor = new LinkedHashMap<>(metadata);
        withActor.put("effectiveUser", actor == null ? "system" : actor);
        record(new AuditEvent("HOLD_BLOCKED", actor == null ? "system" : actor, "system", null, null,
                "BLOCKED", "Purge refused for " + day + ": legal hold " + hold.id() + " is active ("
                + hold.reason() + ").", null, null, 0, withActor, System.currentTimeMillis()));
    }

    /**
     * F7.3: the receipt is written after the delete commits, in its own commit, under a path the
     * retention task never scans. Its hash covers its own fields so a later edit is detectable; it
     * is not a signature (no private key is available) and the docs say so.
     */
    private JobDtos.PurgeReceipt writeReceipt(LocalDate cutoff, LocalDate purgedTo, int buckets,
                                              long records, String actor, String chainHead,
                                              List<String> blockedDays) {
        ResourceResolver resolver = retentionResolver();
        if (resolver == null) {
            return null;
        }
        try {
            String id = String.format("%013d-%s", System.currentTimeMillis(),
                    UUID.randomUUID().toString().substring(0, 8));
            String createdAt = Instant.now().toString();
            String hash = receiptHash(id, cutoff.toString(), purgedTo == null ? null : purgedTo.toString(),
                    buckets, records, actor, chainHead, blockedDays);
            Map<String, Object> properties = new LinkedHashMap<>();
            properties.put(JcrConstants.JCR_PRIMARYTYPE, JcrConstants.NT_UNSTRUCTURED);
            properties.put("schemaVersion", (long) RECEIPT_SCHEMA);
            properties.put("requestedFrom", cutoff.toString());
            if (purgedTo != null) {
                properties.put("purgedTo", purgedTo.toString());
            }
            properties.put("buckets", (long) buckets);
            properties.put("records", records);
            properties.put("actor", actor == null ? "system" : actor);
            if (chainHead != null) {
                properties.put("chainHead", chainHead);
            }
            properties.put("blocked", (long) blockedDays.size());
            if (!blockedDays.isEmpty()) {
                properties.put("blockedDays", blockedDays.toArray(new String[0]));
            }
            properties.put("createdAt", createdAt);
            properties.put("receiptHash", hash);
            Resource parent = ensurePath(resolver, RECEIPT_PATH);
            resolver.create(parent, id, properties);
            resolver.commit();
            return new JobDtos.PurgeReceipt(id, cutoff.toString(),
                    purgedTo == null ? null : purgedTo.toString(), buckets, records, actor, chainHead,
                    blockedDays.size(), List.copyOf(blockedDays), createdAt, hash);
        } catch (Exception exception) {
            LOG.warn("Unable to write the purge receipt", exception);
            resolver.revert();
            return null;
        } finally {
            resolver.close();
        }
    }

    /**
     * Deterministic over the receipt's fields. Exposed so a reviewer can recompute it from the node
     * without trusting this class.
     */
    public static String receiptHash(String id, String requestedFrom, String purgedTo, int buckets,
                                     long records, String actor, String chainHead,
                                     List<String> blockedDays) {
        String blocked = blockedDays == null ? "" : String.join(",", blockedDays);
        String canonical = String.join("\u0001",
                "receipt1", id, requestedFrom == null ? "" : requestedFrom,
                purgedTo == null ? "" : purgedTo, Integer.toString(buckets),
                Long.toString(records), actor == null ? "" : actor,
                chainHead == null ? "" : chainHead, blocked);
        return AuditChain.sha256(canonical);
    }

    @Override
    public List<JobDtos.PurgeReceipt> receipts(int limit) {
        ResourceResolver resolver = retentionResolver();
        if (resolver == null) {
            return List.of();
        }
        try {
            Resource base = resolver.getResource(RECEIPT_PATH);
            if (base == null) {
                return List.of();
            }
            List<JobDtos.PurgeReceipt> receipts = new ArrayList<>();
            for (Resource child : base.getChildren()) {
                receipts.add(mapReceipt(child));
            }
            receipts.sort(Comparator.comparing(JobDtos.PurgeReceipt::id).reversed());
            if (limit > 0 && receipts.size() > limit) {
                return List.copyOf(receipts.subList(0, limit));
            }
            return List.copyOf(receipts);
        } catch (RuntimeException exception) {
            LOG.warn("Unable to read purge receipts", exception);
            return List.of();
        } finally {
            resolver.close();
        }
    }

    private JobDtos.PurgeReceipt mapReceipt(Resource resource) {
        ValueMap values = resource.getValueMap();
        return new JobDtos.PurgeReceipt(
                resource.getName(),
                values.get("requestedFrom", ""),
                values.get("purgedTo", (String) null),
                (int) values.get("buckets", 0L).longValue(),
                values.get("records", 0L),
                values.get("actor", "system"),
                values.get("chainHead", (String) null),
                (int) values.get("blocked", 0L).longValue(),
                List.of(values.get("blockedDays", new String[0])),
                values.get("createdAt", (String) null),
                values.get("receiptHash", (String) null));
    }

    @Override
    public String headHash() {
        LocalDate day = AuditDates.today();
        for (int index = 0; index < 400; index++) {
            ResourceResolver resolver = auditResolver();
            if (resolver == null) {
                return null;
            }
            try {
                Resource bucket = resolver.getResource(dayPath(day));
                if (bucket != null) {
                    ChainState state = chainState(bucket);
                    if (state.head != null && !state.head.isBlank()) {
                        return state.head;
                    }
                }
            } finally {
                resolver.close();
            }
            day = day.minusDays(1);
        }
        return null;
    }

    @Override
    public Map<String, Long> lastActivity(Set<String> userIds, int maxDays) {
        if (userIds == null || userIds.isEmpty()) {
            return Map.of();
        }
        Map<String, Long> found = new LinkedHashMap<>();
        int days = Math.max(1, Math.min(90, maxDays));
        LocalDate day = AuditDates.today();
        for (int index = 0; index < days && found.size() < userIds.size(); index++) {
            ResourceResolver resolver = auditResolver();
            if (resolver == null) {
                return found;
            }
            try {
                Resource bucket = resolver.getResource(dayPath(day));
                if (bucket != null) {
                    for (Resource child : bucket.getChildren()) {
                        if (reserved(child)) {
                            continue;
                        }
                        ValueMap values = child.getValueMap();
                        Date created = values.get("created", Date.class);
                        String actor = values.get("actor", "");
                        String authenticatedAs = values.get("authenticatedAs", "");
                        long millis = created == null ? 0L : created.getTime();
                        for (String user : userIds) {
                            boolean matches = user != null && (user.equals(actor)
                                    || user.equals(authenticatedAs)
                                    || (actor != null && actor.startsWith(user + " as ")));
                            if (matches) {
                                found.merge(user, millis, Math::max);
                            }
                        }
                    }
                }
            } finally {
                resolver.close();
            }
            day = day.minusDays(1);
        }
        return found;
    }

    @Override
    public long count() {
        ResourceResolver resolver = auditResolver();
        if (resolver == null) {
            return 0;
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

    // --- chain verification and sealing --------------------------------------------------------

    @Override
    public JobDtos.AuditVerify verify(LocalDate from, LocalDate to) {
        LocalDate end = to == null ? AuditDates.today() : to;
        LocalDate start = from == null ? end.minusDays(7) : from;
        if (start.isAfter(end)) {
            LocalDate swap = start;
            start = end;
            end = swap;
        }
        ResourceResolver resolver = auditResolver();
        if (resolver == null) {
            return verifyReport(start, end, List.of(), null, List.of("The audit store is unavailable."));
        }
        List<JobDtos.AuditVerifyBucket> buckets = new ArrayList<>();
        AuditBreak first = null;
        String keyId = keyId();
        boolean production = productionKey();
        byte[] key = settings.auditSeal() ? keyBytes() : null;
        List<String> notes = new ArrayList<>();
        int rowsTotal = 0;
        int chainedTotal = 0;
        int unchainedTotal = 0;
        try {
            for (LocalDate day = start; !day.isAfter(end); day = day.plusDays(1)) {
                Resource bucket = resolver.getResource(dayPath(day));
                if (bucket == null) {
                    continue;
                }
                List<AuditChain.Row> rows = rows(bucket);
                AuditChain.Seal seal = mapSeal(bucket.getChild(SEAL_NODE));
                AuditChain.Result result = AuditChain.verify(rows, seal == null ? null : key, seal,
                        production, keyId);
                rowsTotal += result.rows();
                chainedTotal += result.chained();
                unchainedTotal += result.unchained();
                buckets.add(new JobDtos.AuditVerifyBucket(day.toString(), result.status(),
                        result.rows(), result.chained(), result.unchained(),
                        AuditChain.shortHash(result.head()), result.sealStatus()));
                notes.addAll(result.notes());
                if (result.firstBreak() != null && first == null) {
                    first = new AuditBreak(day.toString(), result.firstBreak());
                }
            }
        } catch (RuntimeException exception) {
            LOG.warn("Audit chain verification failed", exception);
            notes.add("Verification stopped early: " + exception.getClass().getSimpleName());
        } finally {
            resolver.close();
        }
        return verifyReport(start, end, buckets, first, notes, rowsTotal, chainedTotal,
                unchainedTotal, keyId, production);
    }

    private record AuditBreak(String day, AuditChain.Break at) {
    }

    private JobDtos.AuditVerify verifyReport(LocalDate from, LocalDate to,
                                             List<JobDtos.AuditVerifyBucket> buckets,
                                             AuditBreak first, List<String> notes) {
        return verifyReport(from, to, buckets, first, notes, 0, 0, 0, null, false);
    }

    private JobDtos.AuditVerify verifyReport(LocalDate from, LocalDate to,
                                             List<JobDtos.AuditVerifyBucket> buckets,
                                             AuditBreak first, List<String> notes, int rows,
                                             int chained, int unchained, String keyId,
                                             boolean production) {
        String status;
        if (first != null) {
            status = "BROKEN";
        } else if (buckets.isEmpty()) {
            status = "EMPTY";
        } else if (buckets.stream().anyMatch(bucket -> "UNVERIFIABLE".equals(bucket.status()))) {
            status = "UNVERIFIABLE";
        } else if (chained == 0) {
            status = "UNCHAINED_ONLY";
        } else {
            status = "OK";
        }
        return new JobDtos.AuditVerify(status, from.toString(), to.toString(), buckets.size(), rows,
                chained, unchained,
                first == null ? null : first.day(),
                first == null ? null : first.at().index(),
                first == null ? null : first.at().id(),
                first == null ? null : first.at().reason(),
                first == null ? null : first.at().expected(),
                first == null ? null : first.at().actual(),
                keyId, production, List.copyOf(buckets), List.copyOf(new LinkedHashSet<>(notes)),
                Instant.now().toString());
    }

    @Override
    public AuditChain.Seal seal(LocalDate day) {
        ResourceResolver resolver = retentionResolver();
        if (resolver == null || day == null || !settings.auditSeal()) {
            return null;
        }
        try {
            Resource bucket = resolver.getResource(dayPath(day));
            if (bucket == null) {
                return null;
            }
            List<AuditChain.Row> rows = rows(bucket);
            int count = 0;
            String head = null;
            for (AuditChain.Row row : rows) {
                if (row.chained()) {
                    count++;
                    head = row.recordHash();
                }
            }
            if (count == 0) {
                return null;
            }
            AuditChain.Seal existing = mapSeal(bucket.getChild(SEAL_NODE));
            if (existing != null && existing.count() == count
                    && Objects.equals(existing.head(), head)) {
                return existing;
            }
            byte[] key = keyBytes();
            if (key == null) {
                LOG.warn("Audit day {} cannot be sealed: no key is available", day);
                return null;
            }
            String hmac = AuditChain.sealHmac(key, day.toString(), count, head);
            String sealedAt = Instant.now().toString();
            Map<String, Object> properties = new LinkedHashMap<>();
            properties.put("day", day.toString());
            properties.put("count", (long) count);
            properties.put("head", head);
            properties.put("hmac", hmac);
            properties.put("keyId", keyId());
            properties.put("sealedAt", sealedAt);
            Resource sealNode = bucket.getChild(SEAL_NODE);
            if (sealNode == null) {
                properties.put(JcrConstants.JCR_PRIMARYTYPE, JcrConstants.NT_UNSTRUCTURED);
                resolver.create(bucket, SEAL_NODE, properties);
            } else {
                ModifiableValueMap values = sealNode.adaptTo(ModifiableValueMap.class);
                if (values == null) {
                    return null;
                }
                properties.forEach(values::put);
            }
            resolver.commit();
            LOG.info("Sealed audit day {} ({} records, head {})", day, count,
                    AuditChain.shortHash(head));
            return new AuditChain.Seal(day.toString(), count, head, hmac, keyId(), sealedAt);
        } catch (Exception exception) {
            LOG.warn("Unable to seal audit day {}", day, exception);
            resolver.revert();
            return null;
        } finally {
            resolver.close();
        }
    }

    @Override
    public AuditChain.Seal sealOf(LocalDate day) {
        if (day == null) {
            return null;
        }
        ResourceResolver resolver = auditResolver();
        if (resolver == null) {
            return null;
        }
        try {
            Resource bucket = resolver.getResource(dayPath(day));
            return bucket == null ? null : mapSeal(bucket.getChild(SEAL_NODE));
        } finally {
            resolver.close();
        }
    }

    private static AuditChain.Seal mapSeal(Resource node) {
        if (node == null) {
            return null;
        }
        ValueMap values = node.getValueMap();
        String hmac = values.get("hmac", String.class);
        if (hmac == null || hmac.isBlank()) {
            return null;
        }
        return new AuditChain.Seal(values.get("day", ""), (int) values.get("count", 0L).longValue(),
                values.get("head", ""), hmac, values.get("keyId", (String) null),
                values.get("sealedAt", (String) null));
    }

    /** Records in storage (name) order, so the chain is walked the same way it was written. */
    private List<AuditChain.Row> rows(Resource bucket) {
        List<AuditChain.Row> rows = new ArrayList<>();
        for (Resource child : sortedChildren(bucket)) {
            rows.add(row(child));
        }
        return rows;
    }

    private AuditChain.Row row(Resource resource) {
        ValueMap values = resource.getValueMap();
        Date created = values.get("created", Date.class);
        long createdMs = created == null ? nameTimestamp(resource.getName()) : created.getTime();
        Map<String, String> metadata = metadata(values.get("metadata", String.class));
        return new AuditChain.Row(resource.getName(), createdMs,
                text(values, "action", "UNKNOWN"), text(values, "actor", "unknown"),
                text(values, "role", "none"), text(values, "jobId", null),
                text(values, "topic", null), text(values, "outcome", "UNKNOWN"),
                text(values, "message", null), text(values, "remoteIp", null),
                text(values, "userAgent", null), values.get("durationMs", 0L), metadata,
                values.get("prevHash", ""), values.get("recordHash", (String) null),
                values.get("keyId", (String) null));
    }

    private static List<Resource> sortedChildren(Resource bucket) {
        List<Resource> children = new ArrayList<>();
        for (Resource child : bucket.getChildren()) {
            if (!reserved(child)) {
                children.add(child);
            }
        }
        children.sort(Comparator.comparing(Resource::getName));
        return children;
    }

    /** {@code _chain}, {@code sealed} and any other housekeeping node is not an audit record. */
    private static boolean reserved(Resource child) {
        String name = child.getName();
        return CHAIN_NODE.equals(name) || SEAL_NODE.equals(name) || name.startsWith("_");
    }

    private static long countChildren(Resource bucket) {
        long count = 0;
        for (Resource child : bucket.getChildren()) {
            if (!reserved(child)) {
                count++;
            }
        }
        return count;
    }

    private JobDtos.AuditRecord map(Resource resource) {
        ValueMap values = resource.getValueMap();
        Date created = values.get("created", Date.class);
        long createdMs = created == null ? nameTimestamp(resource.getName()) : created.getTime();
        String actor = text(values, "actor", "unknown");
        String recordHash = values.get("recordHash", String.class);
        return new JobDtos.AuditRecord(
                resource.getName(),
                createdMs,
                text(values, "action", "UNKNOWN"),
                actor,
                text(values, "role", "none"),
                text(values, "jobId", null),
                text(values, "topic", null),
                text(values, "outcome", "UNKNOWN"),
                text(values, "message", null),
                text(values, "remoteIp", null),
                text(values, "userAgent", null),
                values.get("durationMs", 0L),
                metadata(values.get("metadata", String.class)),
                text(values, "authenticatedAs", actor),
                text(values, "effectiveUser", actor),
                values.get("prevHash", (String) null),
                recordHash,
                recordHash == null || recordHash.isBlank() ? AuditChain.UNCHAINED : "CHAINED");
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

    private Resource ensurePath(ResourceResolver resolver, String path) throws Exception {
        Resource existing = resolver.getResource(path);
        if (existing != null) {
            return existing;
        }
        java.util.Deque<String> missing = new java.util.ArrayDeque<>();
        String parentPath = path;
        Resource current = null;
        while (true) {
            int slash = parentPath.lastIndexOf('/');
            if (slash <= 0) {
                throw new IllegalStateException("No readable ancestor for " + path);
            }
            missing.addFirst(parentPath.substring(slash + 1));
            parentPath = parentPath.substring(0, slash);
            current = resolver.getResource(parentPath);
            if (current != null) {
                break;
            }
        }
        for (String segment : missing) {
            current = resolver.create(current, segment,
                    Map.of(JcrConstants.JCR_PRIMARYTYPE, JcrConstants.NT_UNSTRUCTURED));
        }
        return current;
    }

    private void pruneIfEmpty(ResourceResolver resolver, Resource resource) throws Exception {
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

    /** The key id, or a neutral marker when the key component is absent (a unit-test harness). */
    private String keyId() {
        AuditKeyService service = keys;
        return service == null ? "unconfigured" : service.keyId();
    }

    private boolean productionKey() {
        AuditKeyService service = keys;
        return service != null && service.production();
    }

    /** Null when sealing is off or no key can be derived: verification then reports UNVERIFIABLE. */
    private byte[] keyBytes() {
        AuditKeyService service = keys;
        if (service == null || !settings.auditSeal()) {
            return null;
        }
        return service.key();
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

    /** {@code /var/.../audit/2026/12/11} → 2026-12-11. */
    private LocalDate parseDay(String path) {
        String[] parts = path.split("/");
        if (parts.length < 3) {
            return null;
        }
        return parseDay(parts[parts.length - 3], parts[parts.length - 2], parts[parts.length - 1]);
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

    /** F6.3: consecutive audit failures are what turns the console's own health check red. */
    private void recordStore(boolean success) {
        ConsoleMetrics sink = metrics;
        if (sink != null) {
            sink.increment(success ? ConsoleMetrics.Named.AUDIT_WRITE_OK
                    : ConsoleMetrics.Named.AUDIT_WRITE_FAILED);
            sink.auditResult(success, System.currentTimeMillis());
        }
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

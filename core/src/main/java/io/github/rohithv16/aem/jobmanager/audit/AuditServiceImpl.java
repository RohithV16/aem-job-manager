package io.github.rohithv16.aem.jobmanager.audit;

import com.fasterxml.jackson.core.type.TypeReference;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.service.ConsoleMetrics;
import io.github.rohithv16.aem.jobmanager.util.Json;
import io.github.rohithv16.aem.jobmanager.audit.AuditDates;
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
import java.util.Date;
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
 * <p>Rows are plain unstructured nodes: one record, one commit. Chain-era properties on rows
 * written by an earlier build are left in place, unread; {@code schemaVersion} (now 3) tells a
 * reader which rows predate the chain's removal.</p>
 */
@Component(service = AuditService.class, immediate = true)
public class AuditServiceImpl implements AuditService {

    private static final Logger LOG = LoggerFactory.getLogger(AuditServiceImpl.class);
    private static final int SCHEMA_VERSION = 3;

    @Reference
    private ResourceResolverFactory resolverFactory;

    @Reference
    private JobManagerSettings settings;

    /** F5.3/H4: stamped centrally so no audit producer can forget the environment. */
    @Reference
    private io.github.rohithv16.aem.jobmanager.service.EnvironmentIdentity environment;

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
     * is not a durable audit row and must never satisfy the fail-closed gate. Sinks are a
     * best-effort fan-out that runs <em>after</em> a successful commit; their failures are counted
     * per sink and surfaced as a health WARN, but they cannot change the outcome of an action.</p>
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
            LOG.warn("Audit record dropped because the audit service resolver is unavailable: {}",
                    event.action());
            return false;
        }
        try {
            long created = event.created() > 0 ? event.created() : System.currentTimeMillis();
            LocalDate day = Instant.ofEpochMilli(created).atZone(AuditDates.zone()).toLocalDate();
            Resource bucket = ensurePath(resolver, dayPath(day));
            Map<String, String> metadata = event.metadata() == null ? Map.of() : event.metadata();
            String name = String.format("%013d-%s", created, UUID.randomUUID());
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
            if (!metadata.isEmpty()) {
                properties.put("metadata", Json.MAPPER.writeValueAsString(metadata));
                String requestId = metadata.get("requestId");
                if (requestId != null && !requestId.isBlank()) {
                    properties.put("requestId", limit(requestId));
                }
            }
            resolver.create(bucket, name, properties);
            resolver.commit();
            return true;
        } catch (Exception exception) {
            resolver.revert();
            LOG.warn("Unable to write audit event {}", event.action(), exception);
            return false;
        } finally {
            resolver.close();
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
            // SEC-10: an unavailable audit store is a 503, never an empty page that looks like
            // "no events happened". The audit layer stays HTTP-neutral; the API layer maps this
            // to the 503 AUDIT_UNAVAILABLE envelope.
            throw new AuditUnavailableException(
                    "The audit trail is unavailable, so the audit query could not be answered.");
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
            throw new AuditUnavailableException(
                    "The audit trail could not be read, so the audit query was refused.", exception);
        } finally {
            resolver.close();
        }
    }

    // --- purge -----------------------------------------------------------------------------------

    @Override
    public JobDtos.PurgeOutcome purge(int olderThanDays, String actor) {
        int days = Math.max(settings.auditRetentionDays(), olderThanDays);
        LocalDate cutoff = AuditDates.today().minusDays(days);
        ResourceResolver resolver = retentionResolver();
        if (resolver == null) {
            return new JobDtos.PurgeOutcome(0, 0, 0);
        }
        int deleted = 0;
        long records = 0;
        int failed = 0;
        try {
            Resource base = resolver.getResource(BASE_PATH);
            if (base == null) {
                return new JobDtos.PurgeOutcome(0, 0, 0);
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
                long inBucket = countChildren(day);
                try {
                    resolver.delete(day);
                    deleted++;
                    records += inBucket;
                } catch (Exception exception) {
                    failed++;
                    LOG.warn("Unable to delete the expired audit bucket {}", path, exception);
                }
            }
            pruneEmptyParents(resolver, base);
            resolver.commit();
            LOG.info("Audit retention removed {} day bucket(s) / {} record(s) older than {}; {} "
                    + "bucket(s) failed", deleted, records, cutoff, failed);
        } catch (Exception exception) {
            LOG.warn("Audit retention failed", exception);
            resolver.revert();
            return new JobDtos.PurgeOutcome(0, 0, failed);
        } finally {
            resolver.close();
        }
        return new JobDtos.PurgeOutcome(deleted, records, failed);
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

    /** {@code _chain}, {@code sealed} and any other housekeeping node is not an audit record. */
    private static boolean reserved(Resource child) {
        String name = child.getName();
        return "_chain".equals(name) || "sealed".equals(name) || name.startsWith("_");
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
                text(values, "effectiveUser", actor));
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
            String segmentPath = parentPath + "/" + segment;
            Resource child = resolver.getResource(segmentPath);
            if (child == null) {
                try {
                    child = resolver.create(parent, segment,
                            Map.of(JcrConstants.JCR_PRIMARYTYPE, JcrConstants.NT_UNSTRUCTURED));
                } catch (org.apache.sling.api.resource.PersistenceException exception) {
                    // Another writer created the same day bucket between our read and create.
                    child = resolver.getResource(segmentPath);
                    if (child == null) {
                        throw exception;
                    }
                }
            }
            parent = child;
            parentPath = segmentPath;
        }
        return parent;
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

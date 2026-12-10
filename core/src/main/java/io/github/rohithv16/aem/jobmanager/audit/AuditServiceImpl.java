package io.github.rohithv16.aem.jobmanager.audit;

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
import java.util.UUID;

/**
 * JCR-backed audit store under {@code /var/aem-job-manager/audit/yyyy/MM/dd}.
 *
 * <p>The store is append-only for request users; only the bundle service user can write.
 * Day buckets keep reads index-free and make retention a bounded recursive delete.</p>
 */
@Component(service = AuditService.class, immediate = true)
public class AuditServiceImpl implements AuditService {

    private static final Logger LOG = LoggerFactory.getLogger(AuditServiceImpl.class);
    private static final int SCHEMA_VERSION = 1;

    @Reference
    private ResourceResolverFactory resolverFactory;

    @Reference
    private JobManagerSettings settings;

    @Override
    public boolean record(AuditEvent event) {
        if (event == null) {
            return false;
        }
        ResourceResolver resolver = serviceResolver();
        if (resolver == null) {
            LOG.warn("Audit record dropped because the service resolver is unavailable: {}", event.action());
            return false;
        }
        try {
            long created = event.created() > 0 ? event.created() : System.currentTimeMillis();
            LocalDate day = Instant.ofEpochMilli(created).atZone(ZoneId.systemDefault()).toLocalDate();
            Resource parent = ensurePath(resolver, dayPath(day));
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
            if (event.metadata() != null && !event.metadata().isEmpty()) {
                properties.put("metadata", Json.MAPPER.writeValueAsString(event.metadata()));
            }
            resolver.create(parent, name, properties);
            resolver.commit();
            return true;
        } catch (Exception exception) {
            LOG.warn("Unable to write audit event {}", event.action(), exception);
            resolver.revert();
            return false;
        } finally {
            resolver.close();
        }
    }

    @Override
    public JobDtos.AuditPage query(AuditQuery query) {
        AuditQuery normalized = (query == null ? AuditQuery.defaults() : query).normalized();
        ResourceResolver resolver = serviceResolver();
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

    @Override
    public int purge(int olderThanDays) {
        int days = Math.max(settings.auditRetentionDays(), olderThanDays);
        LocalDate cutoff = LocalDate.now().minusDays(days);
        ResourceResolver resolver = serviceResolver();
        if (resolver == null) {
            return 0;
        }
        int deleted = 0;
        try {
            Resource base = resolver.getResource(BASE_PATH);
            if (base == null) {
                return 0;
            }
            for (Resource year : base.getChildren()) {
                for (Resource month : year.getChildren()) {
                    for (Resource day : month.getChildren()) {
                        LocalDate date = parseDay(year.getName(), month.getName(), day.getName());
                        if (date != null && date.isBefore(cutoff)) {
                            resolver.delete(day);
                            deleted++;
                        }
                    }
                    pruneIfEmpty(resolver, month);
                }
                pruneIfEmpty(resolver, year);
            }
            resolver.commit();
            LOG.info("Audit retention removed {} day buckets older than {}", deleted, cutoff);
        } catch (Exception exception) {
            LOG.warn("Audit retention failed", exception);
            resolver.revert();
            return 0;
        } finally {
            resolver.close();
        }
        return deleted;
    }

    @Override
    public long count() {
        ResourceResolver resolver = serviceResolver();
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
                            for (Resource ignored : day.getChildren()) {
                                count++;
                            }
                        }
                    }
                }
            }
        } finally {
            resolver.close();
        }
        return count;
    }

    private JobDtos.AuditRecord map(Resource resource) {
        ValueMap values = resource.getValueMap();
        Date created = values.get("created", Date.class);
        long createdMs = created == null ? nameTimestamp(resource.getName()) : created.getTime();
        return new JobDtos.AuditRecord(
                resource.getName(),
                createdMs,
                text(values, "action", "UNKNOWN"),
                text(values, "actor", "unknown"),
                text(values, "role", "none"),
                text(values, "jobId", null),
                text(values, "topic", null),
                text(values, "outcome", "UNKNOWN"),
                text(values, "message", null),
                text(values, "remoteIp", null),
                text(values, "userAgent", null),
                values.get("durationMs", 0L),
                metadata(values.get("metadata", String.class)));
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

    private ResourceResolver serviceResolver() {
        try {
            return resolverFactory.getServiceResourceResolver(
                    Map.of(ResourceResolverFactory.SUBSERVICE, settings.serviceSubservice()));
        } catch (Exception exception) {
            LOG.warn("Unable to obtain the audit service resolver", exception);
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

    private static void put(Map<String, Object> target, String key, String value) {
        if (value != null && !value.isBlank()) {
            target.put(key, value.length() > 1000 ? value.substring(0, 1000) : value);
        }
    }
}

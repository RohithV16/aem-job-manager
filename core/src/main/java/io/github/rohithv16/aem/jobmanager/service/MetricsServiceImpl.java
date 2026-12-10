package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.util.Json;
import org.apache.jackrabbit.JcrConstants;
import org.apache.sling.api.resource.Resource;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.apache.sling.api.resource.ValueMap;
import org.apache.sling.event.jobs.Statistics;
import org.apache.sling.event.jobs.TopicStatistics;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Writes at most one snapshot per configured interval while the console is being used.
 * Snapshots are deliberately small: counts and a per-topic JSON blob, never job payloads.
 */
@Component(service = MetricsService.class, immediate = true)
public class MetricsServiceImpl implements MetricsService {

    private static final Logger LOG = LoggerFactory.getLogger(MetricsServiceImpl.class);

    @Reference
    private ResourceResolverFactory resolverFactory;

    @Reference
    private JobManagerSettings settings;

    private final AtomicLong lastWrite = new AtomicLong();
    private final AtomicLong lastPurge = new AtomicLong();

    @Override
    public void recordIfDue(Statistics statistics, Iterable<TopicStatistics> topicStatistics, String instanceId) {
        if (!settings.metricsEnabled() || statistics == null) {
            return;
        }
        long now = System.currentTimeMillis();
        long interval = settings.metricsIntervalSeconds() * 1000L;
        long previous = lastWrite.get();
        if (now - previous < interval || !lastWrite.compareAndSet(previous, now)) {
            return;
        }
        ResourceResolver resolver = serviceResolver();
        if (resolver == null) {
            return;
        }
        try {
            Resource base = ensurePath(resolver, BASE_PATH);
            Map<String, Object> properties = new LinkedHashMap<>();
            properties.put(JcrConstants.JCR_PRIMARYTYPE, JcrConstants.NT_UNSTRUCTURED);
            properties.put("timestamp", Date.from(Instant.ofEpochMilli(now)));
            properties.put("instanceId", instanceId == null ? "" : instanceId);
            properties.put("active", statistics.getNumberOfActiveJobs());
            properties.put("queued", statistics.getNumberOfQueuedJobs());
            properties.put("finished", statistics.getNumberOfFinishedJobs());
            properties.put("failed", statistics.getNumberOfFailedJobs());
            properties.put("cancelled", statistics.getNumberOfCancelledJobs());
            properties.put("processed", statistics.getNumberOfProcessedJobs());
            properties.put("topics", Json.MAPPER.writeValueAsString(topicCounts(topicStatistics)));
            resolver.create(base, Long.toString(now), properties);
            resolver.commit();
            purgeIfDue(resolver, now);
        } catch (Exception exception) {
            LOG.debug("Unable to write metrics snapshot", exception);
            resolver.revert();
        } finally {
            resolver.close();
        }
    }

    @Override
    public List<Map<String, Object>> history(int hours) {
        int bounded = Math.max(1, Math.min(hours, settings.metricsRetentionHours()));
        long cutoff = System.currentTimeMillis() - bounded * 3600_000L;
        ResourceResolver resolver = serviceResolver();
        if (resolver == null) {
            return List.of();
        }
        try {
            Resource base = resolver.getResource(BASE_PATH);
            if (base == null) {
                return List.of();
            }
            List<Map<String, Object>> rows = new ArrayList<>();
            for (Resource child : base.getChildren()) {
                ValueMap values = child.getValueMap();
                Date timestamp = values.get("timestamp", Date.class);
                long created = timestamp == null ? 0 : timestamp.getTime();
                if (created < cutoff) {
                    continue;
                }
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("t", created);
                row.put("active", values.get("active", 0L));
                row.put("queued", values.get("queued", 0L));
                row.put("finished", values.get("finished", 0L));
                row.put("failed", values.get("failed", 0L));
                row.put("cancelled", values.get("cancelled", 0L));
                row.put("processed", values.get("processed", 0L));
                rows.add(row);
            }
            rows.sort(Comparator.comparingLong(row -> (Long) row.get("t")));
            return rows;
        } catch (Exception exception) {
            LOG.debug("Unable to read metrics history", exception);
            return List.of();
        } finally {
            resolver.close();
        }
    }

    private Map<String, Long> topicCounts(Iterable<TopicStatistics> statistics) {
        Map<String, Long> counts = new LinkedHashMap<>();
        if (statistics == null) {
            return counts;
        }
        for (TopicStatistics topic : statistics) {
            if (topic != null && topic.getTopic() != null) {
                counts.put(topic.getTopic(), topic.getNumberOfFinishedJobs());
            }
        }
        return counts;
    }

    private void purgeIfDue(ResourceResolver resolver, long now) throws Exception {
        long day = 24 * 3600_000L;
        long previous = lastPurge.get();
        if (now - previous < day || !lastPurge.compareAndSet(previous, now)) {
            return;
        }
        long cutoff = now - settings.metricsRetentionHours() * 3600_000L;
        Resource base = resolver.getResource(BASE_PATH);
        if (base == null) {
            return;
        }
        for (Resource child : base.getChildren()) {
            long created;
            try {
                created = Long.parseLong(child.getName());
            } catch (NumberFormatException exception) {
                continue;
            }
            if (created < cutoff) {
                resolver.delete(child);
            }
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

    private ResourceResolver serviceResolver() {
        try {
            return resolverFactory.getServiceResourceResolver(
                    Map.of(ResourceResolverFactory.SUBSERVICE, settings.serviceSubservice()));
        } catch (Exception exception) {
            LOG.debug("Metrics service resolver unavailable", exception);
            return null;
        }
    }
}

package io.github.rohithv16.aem.jobmanager.service.impl;

import io.github.rohithv16.aem.jobmanager.service.ConsoleMetrics;
import io.github.rohithv16.aem.jobmanager.service.MetricsSamplerTask;
import io.github.rohithv16.aem.jobmanager.service.MetricsService;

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
 * Writes at most one snapshot per configured interval, driven by {@link MetricsSamplerTask}
 * instead of console traffic.
 *
 * <p>Two guards keep the write count at one per interval. Inside a JVM, {@code lastWrite} plus a
 * compare-and-set rejects a second attempt; across a cluster the snapshot node is named after the
 * interval bucket it belongs to ({@code now / interval}), and an existing child means the interval
 * is already covered. The second pod's write therefore loses the race in the repository instead of
 * adding a duplicate point — no new lock and no cluster-wide singleton scheduler is involved.</p>
 *
 * <p>Snapshots are deliberately small: counts and a per-topic JSON blob, never job payloads.</p>
 */
@Component(service = MetricsService.class, immediate = true)
public class MetricsServiceImpl implements MetricsService {

    private static final Logger LOG = LoggerFactory.getLogger(MetricsServiceImpl.class);

    @Reference
    private ResourceResolverFactory resolverFactory;

    @Reference
    private JobManagerSettings settings;

    /** F6.1/F6.3: snapshot write outcomes feed the console health check and /api/metrics.prom. */
    @Reference
    private ConsoleMetrics consoleMetrics;

    private final AtomicLong lastWrite = new AtomicLong();
    private final AtomicLong lastPurge = new AtomicLong();

    @Override
    public SnapshotOutcome recordIfDue(Statistics statistics, Iterable<TopicStatistics> topicStatistics,
                                       String instanceId) {
        if (!settings.metricsEnabled() || statistics == null) {
            return SnapshotOutcome.SKIPPED;
        }
        long now = now();
        long interval = settings.metricsIntervalSeconds() * 1000L;
        // The interval bucket is both the repository node name and the unit of the in-JVM guard.
        // Comparing against the bucket start instead of "now - interval" keeps a scheduled run that
        // lands microseconds before the boundary from skipping a whole interval.
        long bucketStart = now / interval * interval;
        long previous = lastWrite.get();
        if (previous >= bucketStart || !lastWrite.compareAndSet(previous, now)) {
            return SnapshotOutcome.SKIPPED;
        }
        ResourceResolver resolver = serviceResolver();
        if (resolver == null) {
            LOG.warn("Unable to write metrics snapshot: no service resource resolver for subservice {}",
                    settings.writeSubservice());
            return SnapshotOutcome.FAILED;
        }
        try {
            Resource base = ensurePath(resolver, BASE_PATH);
            // Cluster-wide arbitration: the node name is the interval bucket, so a second pod
            // writing the same interval finds the child (or loses the commit) and writes nothing.
            String bucket = Long.toString(bucketStart);
            if (resolver.getResource(base.getPath() + "/" + bucket) != null) {
                // P6-12: another instance owns this interval. The series is fresh; this pod simply
                // did not write it, which is a success for the snapshot, not an UNKNOWN row.
                consoleMetrics.snapshotObserved(now);
                return SnapshotOutcome.ALREADY_PRESENT;
            }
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
            resolver.create(base, bucket, properties);
            // Purge first: the deletes have to be covered by the commit below, otherwise closing
            // the resolver discards them and retention never runs.
            purgeIfDue(resolver, now);
            resolver.commit();
            consoleMetrics.increment(ConsoleMetrics.Named.METRICS_WRITE_OK);
            consoleMetrics.snapshotWritten(true, now);
            return SnapshotOutcome.WRITTEN;
        } catch (Exception exception) {
            // Once per interval at most, and a silently empty trend chart is much harder to debug
            // than one WARN line naming the cause.
            LOG.warn("Unable to write metrics snapshot", exception);
            consoleMetrics.increment(ConsoleMetrics.Named.METRICS_WRITE_FAILED);
            consoleMetrics.snapshotWritten(false, now);
            resolver.revert();
            return SnapshotOutcome.FAILED;
        } finally {
            resolver.close();
        }
    }

    @Override
    public List<Map<String, Object>> history(int hours) {
        int bounded = Math.max(1, Math.min(hours, settings.metricsRetentionHours()));
        // Use the same clock seam as the writer: a fixed test clock must not age out its own
        // buckets just because the wall clock moved past them.
        long cutoff = now() - bounded * 3600_000L;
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
            // P6-10: the child name is the interval bucket in epoch millis, so the retention
            // decision is made from the name - before any node is read. The default 168 h at 60 s
            // is ~10 080 children; parsing each one's properties (including the topics blob this
            // method never returns) to discard most of them was the cost.
            int cap = (int) Math.min(20_000L,
                    Math.max(1L, bounded * 3600L / Math.max(1, settings.metricsIntervalSeconds())) + 2);
            for (Resource child : base.getChildren()) {
                long bucket = bucketMillis(child.getName());
                if (bucket < cutoff) {
                    continue;
                }
                if (rows.size() >= cap) {
                    break;
                }
                ValueMap values = child.getValueMap();
                Date timestamp = values.get("timestamp", Date.class);
                long created = timestamp == null ? bucket : timestamp.getTime();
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

    /**
     * Test seam: the current time in epoch millis. Unit tests override this to move the clock
     * without sleeping.
     */
    public long now() {
        return System.currentTimeMillis();
    }

    /** P6-10: the bucket node name is its start time in epoch millis; 0 when it is not one. */
    private static long bucketMillis(String name) {
        try {
            return Long.parseLong(name);
        } catch (RuntimeException exception) {
            return 0L;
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
        List<String> stale = new ArrayList<>();
        for (Resource child : base.getChildren()) {
            long created;
            try {
                created = Long.parseLong(child.getName());
            } catch (NumberFormatException exception) {
                continue;
            }
            if (created < cutoff) {
                stale.add(child.getPath());
            }
        }
        for (String path : stale) {
            Resource child = resolver.getResource(path);
            if (child != null) {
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
                    Map.of(ResourceResolverFactory.SUBSERVICE, settings.writeSubservice()));
        } catch (Exception exception) {
            LOG.debug("Metrics service resolver unavailable", exception);
            return null;
        }
    }
}

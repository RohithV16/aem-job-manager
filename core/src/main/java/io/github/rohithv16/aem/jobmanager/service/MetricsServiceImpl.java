package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.util.Json;
import org.apache.jackrabbit.JcrConstants;
import org.apache.sling.api.resource.Resource;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.apache.sling.api.resource.PersistenceException;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.Optional;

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
    private static final String KEY_ACTIVE = "active";
    private static final String KEY_QUEUED = "queued";
    private static final String KEY_FINISHED = "finished";
    private static final String KEY_FAILED = "failed";
    private static final String KEY_CANCELLED = "cancelled";
    private static final String KEY_PROCESSED = "processed";

    @Reference
    private ResourceResolverFactory resolverFactory;

    @Reference
    private JobManagerSettings settings;

    /** F6.1/F6.3: snapshot write outcomes feed the console health check and /api/metrics.prom. */
    @Reference
    private ConsoleMetrics consoleMetrics;

    private final AtomicLong lastWrite = new AtomicLong();
    private final AtomicLong lastPurge = new AtomicLong();

    private record HistoryCache(int hours, long at, List<Map<String, Object>> rows) {
    }

    private volatile HistoryCache historyCache;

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
            properties.put("timestamp", java.util.Date.from(Instant.ofEpochMilli(now)));
            properties.put("instanceId", instanceId == null ? "" : instanceId);
            properties.put(KEY_ACTIVE, statistics.getNumberOfActiveJobs());
            properties.put(KEY_QUEUED, statistics.getNumberOfQueuedJobs());
            properties.put(KEY_FINISHED, statistics.getNumberOfFinishedJobs());
            properties.put(KEY_FAILED, statistics.getNumberOfFailedJobs());
            properties.put(KEY_CANCELLED, statistics.getNumberOfCancelledJobs());
            properties.put(KEY_PROCESSED, statistics.getNumberOfProcessedJobs());
            properties.put("topics", Json.MAPPER.writeValueAsString(topicCounts(topicStatistics)));
            resolver.create(base, bucket, properties);
            resolver.commit();
            historyCache = null;
            consoleMetrics.increment(ConsoleMetrics.Named.METRICS_WRITE_OK);
            consoleMetrics.snapshotWritten(true, now);
            // Retention runs in its own transaction after the snapshot is durable so a purge
            // failure cannot lose the snapshot and cannot suppress retries for 24 hours.
            try {
                purgeIfDue(resolver, now);
            } catch (Exception purgeException) {
                LOG.warn("Unable to purge expired metrics snapshots", purgeException);
                try {
                    resolver.revert();
                } catch (RuntimeException ignored) {
                    // Snapshot was already committed; the purge will retry on the next interval.
                }
            }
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
        int bounded = Math.clamp(hours, 1, Math.max(1, settings.metricsRetentionHours()));
        long cacheNow = now();
        long ttl = Math.max(1_000L, Math.max(1, settings.metricsIntervalSeconds()) * 1000L);
        HistoryCache cached = historyCache;
        if (cached != null && cached.hours() == bounded
                && cacheNow >= cached.at() && cacheNow - cached.at() < ttl) {
            return cached.rows();
        }
        // Use the same clock seam as the writer: a fixed test clock must not age out its own
        // buckets just because the wall clock moved past them.
        long cutoff = cacheNow - bounded * 3600_000L;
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
                if (bucket >= cutoff) {
                    if (rows.size() >= cap) {
                        break;
                    }
                    ValueMap values = child.getValueMap();
                    java.util.Date timestamp = values.get("timestamp", java.util.Date.class);
                    long created = timestamp == null ? bucket : timestamp.getTime();
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("t", created);
                    row.put(KEY_ACTIVE, values.get(KEY_ACTIVE, 0L));
                    row.put(KEY_QUEUED, values.get(KEY_QUEUED, 0L));
                    row.put(KEY_FINISHED, values.get(KEY_FINISHED, 0L));
                    row.put(KEY_FAILED, values.get(KEY_FAILED, 0L));
                    row.put(KEY_CANCELLED, values.get(KEY_CANCELLED, 0L));
                    row.put(KEY_PROCESSED, values.get(KEY_PROCESSED, 0L));
                    rows.add(row);
                }
            }
            rows.sort(Comparator.comparingLong(row -> (Long) row.get("t")));
            List<Map<String, Object>> result = List.copyOf(rows);
            historyCache = new HistoryCache(bounded, cacheNow, result);
            return result;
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

    private void purgeIfDue(ResourceResolver resolver, long now) throws PersistenceException {
        long day = 24 * 3600_000L;
        long previous = lastPurge.get();
        if (now - previous < day) {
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
        int pending = 0;
        for (String path : stale) {
            Resource child = resolver.getResource(path);
            if (child != null) {
                resolver.delete(child);
                pending++;
                if (pending >= 200) {
                    resolver.commit();
                    pending = 0;
                }
            }
        }
        if (pending > 0) {
            resolver.commit();
        }
        lastPurge.set(now);
    }

    private Resource ensurePath(ResourceResolver resolver, String path) throws PersistenceException {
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
        return createMissingPath(resolver, parent, parentPath, missing);
    }

    private Resource createMissingPath(ResourceResolver resolver, Resource parent, String parentPath,
                                       java.util.Deque<String> missing) throws PersistenceException {
        for (String segment : missing) {
            String segmentPath = String.join("/", parentPath, segment);
            Resource child = resolver.getResource(segmentPath);
            if (child == null) {
                try {
                    child = resolver.create(parent, segment,
                            Map.of(JcrConstants.JCR_PRIMARYTYPE, JcrConstants.NT_UNSTRUCTURED));
                } catch (PersistenceException exception) {
                    // Another writer created the same path between our read and create.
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

    private ResourceResolver serviceResolver() {
        Optional<ResourceResolver> opened =
                ServiceResolvers.tryOpen(resolverFactory, settings.writeSubservice());
        if (opened.isEmpty()) {
            LOG.debug("Metrics service resolver unavailable");
            return null;
        }
        return opened.get();
    }
}

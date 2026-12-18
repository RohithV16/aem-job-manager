package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.config.AemRepositoryPaths;
import org.apache.sling.event.jobs.Statistics;
import org.apache.sling.event.jobs.TopicStatistics;

import java.util.List;
import java.util.Map;

/**
 * Lightweight, throttled statistics snapshots used for the dashboard trend charts.
 */
public interface MetricsService {

    String BASE_PATH = AemRepositoryPaths.METRICS_PATH;

    /** P6-12: what this instance did on one sampler tick. */
    enum SnapshotOutcome {
        /** This instance created and committed the interval bucket. */
        WRITTEN,
        /** The bucket already existed (another instance won the cluster-wide race). */
        ALREADY_PRESENT,
        /** No write was due or metrics are disabled. */
        SKIPPED,
        /** This instance tried and failed. */
        FAILED
    }

    SnapshotOutcome recordIfDue(Statistics statistics, Iterable<TopicStatistics> topicStatistics,
                                String instanceId);

    List<Map<String, Object>> history(int hours);
}

package io.github.rohithv16.aem.jobmanager.service;

import org.apache.sling.event.jobs.Statistics;
import org.apache.sling.event.jobs.TopicStatistics;

import java.util.List;
import java.util.Map;

/**
 * Lightweight, throttled statistics snapshots used for the dashboard trend charts.
 */
public interface MetricsService {

    String BASE_PATH = "/var/aem-job-manager/metrics";

    void recordIfDue(Statistics statistics, Iterable<TopicStatistics> topicStatistics, String instanceId);

    List<Map<String, Object>> history(int hours);
}

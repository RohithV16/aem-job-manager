package io.github.rohithv16.aem.jobmanager.service;

import java.util.List;

/**
 * Fixed, immutable label allowlists shared by the metric implementation and public helpers.
 */
final class ConsoleMetricsLabels {

    static final List<String> OPERATIONS = List.of(
            "meta", "health", "stats", "audit", "list", "detail", "action", "elevation",
            "quarantine", "scheduled", "queue", "diagnostics", "metrics", "export", "other");
    static final List<String> OUTCOMES = List.of(
            "success", "denied", "client_error", "error", ConsoleMetrics.UNKNOWN);
    static final List<String> TIERS = List.of("author", "publish", ConsoleMetrics.UNKNOWN);
    static final List<String> SINKS = List.of("jcr", "logger", "webhook", "other");
    static final List<String> SINK_RESULTS = List.of(
            "sent", "failed", "dropped", ConsoleMetrics.UNKNOWN);

    private ConsoleMetricsLabels() {
    }
}

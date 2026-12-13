package io.github.rohithv16.aem.jobmanager.service;

/**
 * Drives {@code MetricsService#recordIfDue} on a timer so the trend history keeps filling up while
 * nobody has the console open.
 *
 * <p>Registered with the Sling Scheduler programmatically (not through the whiteboard) because the
 * period comes from {@code JobManagerSettings#metricsIntervalSeconds()} and therefore has to be a
 * runtime value, not a component property constant.</p>
 *
 * <p>The task fires on every pod. It adds no lock of its own: the single-writer guarantee stays in
 * {@code MetricsService#recordIfDue}, where the interval compare-and-set and the interval-bucket
 * node name make exactly one snapshot per interval win, cluster-wide.</p>
 */
public interface MetricsSamplerTask extends Runnable {

    String JOB_NAME = "io.github.rohithv16.aem.jobmanager.metrics-sampler";

    @Override
    void run();

    void activate();

    void deactivate();
}

package io.github.rohithv16.aem.jobmanager.service;

/**
 * Captures terminal failures into quarantine on a timer (F2.5).
 *
 * <p>It has to be a sampler rather than a query-path write: a list request must not create
 * repository nodes, and evidence is most valuable exactly when nobody is watching the console.
 * Every pod runs it; {@link QuarantineService#sweep()} is idempotent because the node name is
 * the job id, so concurrent pods write one record, not several.</p>
 */
public interface QuarantineSamplerTask extends Runnable {

    public static final String JOB_NAME = "io.github.rohithv16.aem.jobmanager.quarantine-sampler";
    /** Capture is cheap (bounded scan, dedup by node name), so a minute is fine. */
    public static final int PERIOD_SECONDS = 60;

    /** One sampling pass: capture newly seen terminal failures, once the retention is enabled. */
    @Override
    void run();

    /** Scheduler lifecycle, driven by the tests that prove activation arms the schedule. */
    void activate();

    void deactivate();
}

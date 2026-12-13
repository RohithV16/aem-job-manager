package io.github.rohithv16.aem.jobmanager.service;

/**
 * Expires a lapsed break-glass elevation so the end of the write window is a fact in the audit
 * trail instead of something inferred from a timestamp.
 *
 * <p>Scheduled programmatically rather than through the whiteboard: the whiteboard rejects a
 * {@code String} for {@code scheduler.concurrent} and silently drops the task, which is exactly how
 * the nightly audit purge went unregistered. {@code ScheduleOptions#canRunConcurrently(boolean)}
 * has no such trap.</p>
 */
public interface ElevationExpiryTask extends Runnable {

    String JOB_NAME = "io.github.rohithv16.aem.jobmanager.elevation-expiry";

    @Override
    void run();

    void activate();

    void deactivate();
}

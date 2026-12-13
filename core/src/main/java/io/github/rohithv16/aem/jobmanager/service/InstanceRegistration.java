package io.github.rohithv16.aem.jobmanager.service;

/**
 * Records this instance's bundle version and tier under
 * {@code /var/aem-job-manager/instances/<slingId>}.
 *
 * <p>The readiness doctor compares those records: the only way an author can notice that publish
 * is running an older bundle is if both instances wrote down what they are running. This is
 * console metadata, not a job action, so it is written regardless of read-only mode.</p>
 *
 * <p>Registration is also a scheduled task, because the bundle usually starts before the config
 * package has created {@code /var/aem-job-manager/instances}; a single activation-time attempt
 * would silently miss on a fresh install and only a configuration change would retry it.</p>
 */
public interface InstanceRegistration extends Runnable {

    String JOB_NAME = "io.github.rohithv16.aem.jobmanager.instance-registration";

    @Override
    void run();

    void activate();

    void deactivate();
}

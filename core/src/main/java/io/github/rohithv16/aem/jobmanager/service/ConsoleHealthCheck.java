package io.github.rohithv16.aem.jobmanager.service;

import org.apache.sling.hc.api.HealthCheck;
import org.apache.sling.hc.api.Result;

/**
 * F6.3: the console's own health as a Sling health check, under a dedicated tag.
 *
 * <p>Only {@code scope=console} rows are considered: a failed audit write or a missing JobManager
 * turns this CRITICAL, while a slow AEM queue does not - that belongs to
 * {@link PlatformHealthCheck}. {@code UNKNOWN} is reported as WARN, never OK.</p>
 */
@SuppressWarnings("deprecation")
public interface ConsoleHealthCheck extends HealthCheck {

    @Override
    Result execute();
}

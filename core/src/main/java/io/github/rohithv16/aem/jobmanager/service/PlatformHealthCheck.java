package io.github.rohithv16.aem.jobmanager.service;

import org.apache.sling.hc.api.HealthCheck;
import org.apache.sling.hc.api.Result;

/**
 * F6.3: AEM-side health (queue wait SLO, readiness findings) on its own tag, so a slow platform is
 * never confused with a broken console.
 *
 * <p>This check can never return CRITICAL: nothing it measures is the console's failure. UNKNOWN
 * rows (no queue data) are reported as WARN, so an empty board never reads as green.</p>
 */
@SuppressWarnings("deprecation")
public interface PlatformHealthCheck extends HealthCheck {

    @Override
    Result execute();
}

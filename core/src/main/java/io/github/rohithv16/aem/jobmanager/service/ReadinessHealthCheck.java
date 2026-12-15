package io.github.rohithv16.aem.jobmanager.service;

import org.apache.sling.hc.api.HealthCheck;
import org.apache.sling.hc.api.Result;

/**
 * F5.1: the readiness doctor as a real Sling health check, so the same FAIL rows the About
 * panel shows are also visible to the platform's health console and to a monitoring probe.
 *
 * <p>The result message names every broken thing in one line per row; the aggregate status is
 * CRITICAL when any check fails, WARN when only warnings remain, OK otherwise.</p>
 */
@SuppressWarnings("deprecation")
public interface ReadinessHealthCheck extends HealthCheck {

    /** Runs the readiness report and maps its rows onto one Sling {@link Result}. */
    @Override
    Result execute();
}

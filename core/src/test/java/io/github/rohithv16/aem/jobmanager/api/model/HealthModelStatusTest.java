package io.github.rohithv16.aem.jobmanager.api.model;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * P6-06: the health endpoint's status must reflect the console verdict, not only whether the
 * JobManager service exists. An uptime probe on the HTTP code used to stay green through a FAIL.
 *
 * <p>Step-0(a): PASS is the only console status that may report UP. UNKNOWN means every check
 * could not decide; it maps to DEGRADED and the response names that reason in {@code monitor}.</p>
 */
class HealthModelStatusTest {

    @Test
    void aConsoleFailIs503Degraded() {
        assertEquals("DEGRADED", HealthModel.statusFor(true, "FAIL"));
        assertEquals(503, HealthModel.httpStatusFor(true, "FAIL"));
    }

    @Test
    void aConsoleWarnIs200Degraded() {
        assertEquals("DEGRADED", HealthModel.statusFor(true, "WARN"));
        assertEquals(200, HealthModel.httpStatusFor(true, "WARN"));
    }

    @Test
    void aCleanConsoleIsUp() {
        assertEquals("UP", HealthModel.statusFor(true, "PASS"));
        assertEquals(200, HealthModel.httpStatusFor(true, "PASS"));
    }

    /** Step-0(a): a console that cannot decide must not say it is well. */
    @Test
    void anAllUnknownConsoleIs200DegradedNotUp() {
        assertEquals("DEGRADED", HealthModel.statusFor(true, "UNKNOWN"));
        assertEquals(200, HealthModel.httpStatusFor(true, "UNKNOWN"));
    }

    /** Any state this version does not recognize is also less than healthy, never UP. */
    @Test
    void anUnrecognizedConsoleStateIsDegraded() {
        assertEquals("DEGRADED", HealthModel.statusFor(true, "SKIP"));
        assertEquals("DEGRADED", HealthModel.statusFor(true, null));
    }

    @Test
    void aMissingJobManagerIs503WhateverTheConsoleSays() {
        assertEquals("DEGRADED", HealthModel.statusFor(false, "PASS"));
        assertEquals(503, HealthModel.httpStatusFor(false, "PASS"));
    }
}

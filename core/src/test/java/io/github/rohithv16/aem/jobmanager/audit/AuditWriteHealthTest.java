package io.github.rohithv16.aem.jobmanager.audit;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuditWriteHealthTest {

    @Test
    void noAttemptIsAnEmptySnapshot() {
        assertNull(new AuditWriteHealth().snapshot());
    }

    @Test
    void clearForgetsTheSnapshot() {
        AuditWriteHealth health = new AuditWriteHealth();
        health.recordSuccess();
        health.clear();
        assertNull(health.snapshot());
    }

    @Test
    void anEmptyErrorStillHasAReadableDetail() {
        AuditWriteHealth health = new AuditWriteHealth();
        health.recordFailure(null);
        assertEquals("Unknown error", health.snapshot().lastError());
    }

    @Test
    void failuresCountUpAndASuccessResetsThem() {
        AuditWriteHealth health = new AuditWriteHealth();

        health.recordFailure("first");
        assertEquals(1, health.snapshot().consecutiveFailures());
        health.recordFailure("second");
        AuditWriteHealth.Snapshot failed = health.snapshot();
        assertEquals("FAIL", failed.outcome());
        assertEquals(2, failed.consecutiveFailures());
        assertEquals("second", failed.lastError());
        assertTrue(failed.at() > 0);

        health.recordSuccess();
        AuditWriteHealth.Snapshot recovered = health.snapshot();
        assertEquals("PASS", recovered.outcome());
        assertEquals(0, recovered.consecutiveFailures());
        assertNull(recovered.lastError());
    }

    @Test
    void theErrorDetailIsRedactedOneLineAndBounded() {
        String detail = AuditWriteHealth.detail(
                "javax.jcr.LoginException: password=super-secret\n\tat /var/aem-job-manager/audit");

        assertFalse(detail.contains("super-secret"), detail);
        assertFalse(detail.contains("\n"), detail);
        assertTrue(detail.startsWith("javax.jcr.LoginException"), detail);

        String longDetail = AuditWriteHealth.detail("x".repeat(1_000));
        assertTrue(longDetail.length() <= 303, "length " + longDetail.length());
        assertTrue(longDetail.endsWith("..."), longDetail);
    }
}

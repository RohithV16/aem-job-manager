package io.github.rohithv16.aem.jobmanager.audit;

import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** P6-18: the Request column is filterable server-side, not only by eye. */
class AuditQueryTest {

    @Test
    void requestIdIsAnExactMatch() {
        AuditQuery query = new AuditQuery(LocalDate.now().minusDays(1), LocalDate.now(), null, null,
                null, null, "fix-corr-1", 50);

        assertTrue(query.matches(record("fix-corr-1")));
        assertFalse(query.matches(record("fix-corr-2")));
        assertFalse(query.matches(record(null)));
    }

    @Test
    void anAbsentFilterMatchesEverything() {
        assertTrue(AuditQuery.defaults().matches(record("anything")));
    }

    @Test
    void normalizationSwapsDatesClampsTheWindowAndBoundsTheLimit() {
        LocalDate end = LocalDate.of(2026, 1, 31);
        AuditQuery reversed = new AuditQuery(end, end.minusDays(2), " STOP ", " admin ", " job-1 ",
                " ok ", " req ", 0).normalized();

        assertEquals(end.minusDays(2), reversed.from());
        assertEquals(end, reversed.to());
        assertEquals("STOP", reversed.action());
        assertEquals("admin", reversed.actor());
        assertEquals("job-1", reversed.jobId());
        assertEquals("ok", reversed.outcome());
        assertEquals("req", reversed.requestId());
        assertEquals(500, reversed.limit());

        AuditQuery wide = new AuditQuery(end.minusDays(400), end, null, null, null, null, null,
                99999).normalized();
        assertEquals(end.minusDays(90), wide.from());
        assertEquals(5000, wide.limit());

        AuditQuery export = new AuditQuery(end, end, null, null, null, null, null, 8000)
                .normalized(8000);
        assertEquals(8000, export.limit(),
                "an explicit export ceiling above 5,000 must not be clamped to 5,000");
    }

    @Test
    void everyFilterFieldIsAppliedWhenPresent() {
        AuditQuery query = new AuditQuery(LocalDate.now().minusDays(1), LocalDate.now(),
                "STOP", "ADM", "job-1", "OK", null, 50);

        assertTrue(query.matches(record("anything")));
        assertFalse(query.matches(new JobDtos.AuditRecord("n2", System.currentTimeMillis(),
                "START", "someone", "someone", "job-2", "t", "FAILED", "x", "1.2.3.4", "ua", 0L,
                null, "someone", "someone")));
    }

    @Test
    void aRecordWithoutMetadataDoesNotMatchARequestIdFilter() {
        AuditQuery query = new AuditQuery(null, null, null, null, null, null, "req-1", 50)
                .normalized();
        JobDtos.AuditRecord noMetadata = new JobDtos.AuditRecord("n2", System.currentTimeMillis(),
                "STOP", "admin", "admin", "job-1", "t", "OK", "x", "1.2.3.4", "ua", 0L, null, "admin", "admin");

        assertFalse(query.matches(noMetadata));
    }

    private static JobDtos.AuditRecord record(String requestId) {
        Map<String, String> metadata = requestId == null ? Map.of() : Map.of("requestId", requestId);
        return new JobDtos.AuditRecord("n1", System.currentTimeMillis(), "STOP", "admin", "admin",
                "job-1", "com/acme/import", "OK", "stopped", "127.0.0.1", "junit", 0L, metadata, "admin", "admin");
    }
}

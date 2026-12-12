package io.github.rohithv16.aem.jobmanager.audit;

import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.Map;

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

    private static JobDtos.AuditRecord record(String requestId) {
        Map<String, String> metadata = requestId == null ? Map.of() : Map.of("requestId", requestId);
        return new JobDtos.AuditRecord("n1", System.currentTimeMillis(), "STOP", "admin", "admin",
                "job-1", "com/acme/import", "OK", "stopped", "127.0.0.1", "junit", 0L, metadata);
    }
}

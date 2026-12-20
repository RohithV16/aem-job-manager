package io.github.rohithv16.aem.jobmanager.api.servlet;

import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * C1: the Parked payload's write verdict must be the same pair of checks the redrive POST applies.
 *
 * <p>Read-only mode is ON by default on a fresh install, so an administrator must see no Redrive
 * affordance until a break-glass elevation makes the console writable.</p>
 */
class QuarantineServletCapabilityTest {

    /** role, writable, canRequeue — the three inputs the verdict actually reads. */
    private static JobDtos.Capabilities caps(String role, boolean writable, boolean canRequeue) {
        return new JobDtos.Capabilities(role, true,
                canRequeue, canRequeue, true, canRequeue, true, true,
                !writable, writable, null);
    }

    @Test
    void readOnlyConsoleHidesRedriveFromAnAdmin() {
        // readOnlyMode=true, no elevation: the admin role is irrelevant; the console is frozen.
        assertFalse(QuarantineServlet.canRedrive(caps("admin", false, true)));
    }

    @Test
    void elevatedConsoleAllowsRedriveForAnAdmin() {
        assertTrue(QuarantineServlet.canRedrive(caps("admin", true, true)));
    }

    @Test
    void aWriterWithoutTheRequeueSwitchCannotRedrive() {
        assertFalse(QuarantineServlet.canRedrive(caps("admin", true, false)));
    }

    @Test
    void aWritableViewerCannotRedrive() {
        assertFalse(QuarantineServlet.canRedrive(caps("viewer", true, false)));
        assertFalse(QuarantineServlet.canRedrive(caps("none", true, true)));
    }

    @Test
    void thePageCarriesTheVerdictWithoutLosingTheRecords() {
        JobDtos.QuarantinePage page = new JobDtos.QuarantinePage(List.of(), 0, false,
                List.of(), "2026-12-11T10:00:00Z", false, 0);
        assertFalse(page.canRedrive(), "a page built without a verdict defaults to no write");

        JobDtos.QuarantinePage allowed = page.withCanRedrive(true);
        assertTrue(allowed.canRedrive());
        assertTrue(allowed.records().isEmpty());
        assertEquals(page.generatedAt(), page.withCanRedrive(false).generatedAt());
    }
}

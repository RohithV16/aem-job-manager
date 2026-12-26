package io.github.rohithv16.aem.jobmanager.api.model;

import io.github.rohithv16.aem.jobmanager.service.ReadinessService;
import io.github.rohithv16.aem.jobmanager.service.impl.ReadinessServiceImpl;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

    /** readiness detail/fix text is admin-only; viewers receive status counts only. */
class HealthModelReadinessGatingTest {

    @Test
    void aViewerReportHasNoDetailOrFixStringsButKeepsStatusCounts() {
        ReadinessService.Check groups = ReadinessService.Check.fail("groups", "Console groups",
                "group 'ajm-admins' (admin) does not exist in the repository",
                "Set adminGroups to groups your organization manages.");
        ReadinessService.Check prefixes = ReadinessService.Check.warn("prefixes", "Topic prefixes",
                "prefix com/hr/import matches no topic", "Add the missing prefix.");
        ReadinessService.Report full = new ReadinessService.Report("FAIL", 1, 1, 0,
                "2026-06-01T00:00:00Z", List.of(groups, prefixes));

        ReadinessService.Report viewer = ReadinessServiceImpl.forCapabilities(full, false);

        assertEquals("FAIL", viewer.status());
        assertEquals(1, viewer.fail());
        assertEquals(1, viewer.warn());
        assertEquals(2, viewer.checks().size());
        for (ReadinessService.Check check : viewer.checks()) {
            assertNull(check.detail(), "no configuration detail reaches a viewer");
            assertNull(check.fix(), "no configuration fix reaches a viewer");
        }
        assertFalse(viewer.checks().toString().contains("ajm-admins"));
        assertFalse(viewer.checks().toString().contains("com/hr/import"));
    }

    @Test
    void anAdminReportKeepsTheFullDetailAndFixText() {
        ReadinessService.Check check = ReadinessService.Check.fail("groups", "Console groups",
                "group 'ajm-admins' (admin) does not exist", "Fix adminGroups.");
        ReadinessService.Report full = new ReadinessService.Report("FAIL", 1, 0, 0,
                "2026-06-01T00:00:00Z", List.of(check));

        ReadinessService.Report admin = ReadinessServiceImpl.forCapabilities(full, true);

        assertEquals(full, admin);
        assertEquals("group 'ajm-admins' (admin) does not exist", admin.checks().get(0).detail());
        assertEquals("Fix adminGroups.", admin.checks().get(0).fix());
    }
}

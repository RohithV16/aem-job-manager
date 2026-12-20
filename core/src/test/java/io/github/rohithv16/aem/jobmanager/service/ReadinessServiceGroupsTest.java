package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.service.impl.ReadinessServiceImpl;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Groups come from configuration, not from us. The doctor must FAIL (never WARN) when no viewer
 * group is configured, and its wording must name the three keys an operator has to edit.
 */
class ReadinessServiceGroupsTest {

    @Test
    void noViewerGroupIsAFailNamingAllThreeKeys() {
        ReadinessService.Check check = ReadinessServiceImpl.noViewerGroups();
        assertEquals("FAIL", check.status());
        assertEquals("groups", check.id());
        assertTrue(check.detail().contains("viewerGroups"), check.detail());
        assertTrue(check.detail().contains("operatorGroups"), check.detail());
        assertTrue(check.detail().contains("adminGroups"), check.detail());
        assertTrue(check.fix().contains("viewerGroups"), check.fix());
        assertFalse(check.fix().contains("repoinit"), check.fix());
    }

    @Test
    void theMissingGroupFixPointsAtTheConfiguredKeysNotAtShippedGroups() {
        String fix = ReadinessServiceImpl.missingGroupsFix();
        assertTrue(fix.contains("viewerGroups/operatorGroups/adminGroups"), fix);
        assertTrue(fix.contains("creates no principals"), fix);
        assertTrue(fix.contains("docs/security/access-control.md"), fix);
        // The old text told the operator the package's repoinit created the groups. It does not.
        assertFalse(fix.contains("repoinit creates"), fix);
        assertFalse(fix.contains("aem-job-manager-admins"), fix);
    }

    @Test
    void anEmptyPrefixSetIsAWarnAboutAnEmptyScopeNotEverythingIsCustom() {
        ReadinessService.Check check = ReadinessServiceImpl.prefixes(false, Set.of(), Set.of());
        assertEquals("WARN", check.status());
        assertTrue(check.detail().contains("scope=custom"), check.detail());
        assertTrue(check.detail().contains("empty"), check.detail());
        assertTrue(check.fix().contains("topicPrefixes"), check.fix());
        assertFalse(check.detail().contains("every discovered topic is a custom topic"), check.detail());
    }
}

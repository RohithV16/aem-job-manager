package io.github.rohithv16.aem.jobmanager.service;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** F5.6: deterministic precedence, visible conflicts, Platform for unowned OOTB topics. */
class OwnershipRegistryTest {

    private static OwnershipRegistry.Rule rule(String site, int sla, String... patterns) {
        return new OwnershipRegistry.Rule(site, site + " owner", "", "", "", sla, List.of(patterns));
    }

    @Test
    void longestLiteralPrefixWins() {
        List<OwnershipRegistry.Rule> rules = List.of(
                rule("finance", 60, "com/acme/"),
                rule("payroll", 30, "com/acme/payroll/*"));
        OwnershipRegistry.Ownership found = OwnershipRegistry.resolve(rules, "com/acme/payroll/run");
        assertEquals("payroll", found.site());
        assertEquals(30, found.slaMinutes());
        assertEquals("com/acme/payroll/*", found.matchedPattern());
    }

    @Test
    void exactPatternBeatsAWildcardOfTheSamePrefix() {
        List<OwnershipRegistry.Rule> rules = List.of(
                rule("generic", 0, "com/acme/*"),
                rule("exact", 0, "com/acme/sync"));
        assertEquals("exact", OwnershipRegistry.resolve(rules, "com/acme/sync").site());
    }

    @Test
    void overlappingClaimsAreReportedAsConflicts() {
        List<OwnershipRegistry.Rule> rules = List.of(
                rule("finance", 0, "com/acme/*"),
                rule("payroll", 0, "com/acme/payroll/*"));
        assertTrue(OwnershipRegistry.overlapping("com/acme/*", "com/acme/payroll/*"));
        assertFalse(OwnershipRegistry.overlapping("com/acme/*", "org/other/*"));
        // H1: nested prefixes are a hierarchy, not a conflict - the longest prefix wins.
        assertTrue(OwnershipRegistry.conflicts(rules).isEmpty(),
                "site/* plus site/payroll/* is the documented hierarchy");
    }

    @Test
    void aNestedHierarchyIsNotAConflictInEitherOrder() {
        OwnershipRegistry.Rule broad = rule("site", 0, "com/acme/*");
        OwnershipRegistry.Rule narrow = rule("payroll", 0, "com/acme/payroll/*");
        assertTrue(OwnershipRegistry.conflicts(List.of(broad, narrow)).isEmpty());
        assertTrue(OwnershipRegistry.conflicts(List.of(narrow, broad)).isEmpty());
        // Longest prefix wins regardless of list order.
        assertEquals("payroll", OwnershipRegistry.resolve(List.of(broad, narrow), "com/acme/payroll/run").site());
        assertEquals("payroll", OwnershipRegistry.resolve(List.of(narrow, broad), "com/acme/payroll/run").site());
        assertEquals("site", OwnershipRegistry.resolve(List.of(narrow, broad), "com/acme/import").site());
    }

    @Test
    void equalSpecificityOverlappingClaimsAreStillAConflict() {
        List<OwnershipRegistry.Rule> rules = List.of(
                rule("finance", 0, "com/acme/*"),
                rule("payroll", 0, "com/acme/*"));
        assertEquals(1, OwnershipRegistry.conflicts(rules).size());
    }

    @Test
    void anInteriorWildcardIsReportedAsUnsupportedNotScored() {
        List<OwnershipRegistry.Rule> rules = List.of(rule("finance", 0, "com/acme/*/job"));
        assertEquals(1, OwnershipRegistry.unsupportedPatterns(rules).size());
        // The matcher cannot evaluate it, so it must not resolve against a real topic.
        assertNull(OwnershipRegistry.resolve(rules, "com/acme/x/job"));
    }

    @Test
    void aTopicNobodyClaimsHasNoOwnerExcuses() {
        assertNull(OwnershipRegistry.resolve(List.of(), "com/acme/x"));
    }

    @Test
    void platformOwnsUnownedOutOfTheBoxTopics() {
        OwnershipRegistry.Ownership platform = OwnershipRegistry.PLATFORM;
        assertEquals("platform", platform.site());
        assertEquals("Platform", platform.owner());
        assertTrue(platform.platform());
        assertTrue(OwnershipRegistry.orPlatform(null, false).platform(),
                "an unowned OOTB topic belongs to Platform");
        assertNull(OwnershipRegistry.orPlatform(null, true),
                "an unowned application topic has no owner, which is not the same answer");
        OwnershipRegistry.Ownership owned = OwnershipRegistry.resolve(
                List.of(rule("finance", 0, "com/acme/*")), "com/acme/x");
        assertTrue(OwnershipRegistry.orPlatform(owned, true).site().equals("finance"));
    }
}

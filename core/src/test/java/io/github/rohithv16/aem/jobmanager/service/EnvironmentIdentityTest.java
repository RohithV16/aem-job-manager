package io.github.rohithv16.aem.jobmanager.service;


import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** F5.3: a literal $[env:...] is a configuration error, not an environment label. */
class EnvironmentIdentityTest {

    @Test
    void unresolvedPlaceholderIsReportedNotPrinted() {
        EnvironmentIdentity.Identity identity =
                EnvironmentIdentity.of("$[env:AJM_ENVIRONMENT_ID]", "", "");
        assertTrue(identity.unresolved());
        assertTrue(identity.detail().contains("still literal"));
        assertTrue(identity.detail().contains("$[env:AJM_ENVIRONMENT_ID]"));
    }

    @Test
    void placeholderInsideALabelIsAlsoUnresolved() {
        assertTrue(EnvironmentIdentity.of("prod-eu", "eu", "Prod $[env:REGION]").unresolved());
    }

    @Test
    void aResolvedValueIsConfiguredAndNotUnresolved() {
        EnvironmentIdentity.Identity identity = EnvironmentIdentity.of("prod-eu", "eu", "");
        assertTrue(identity.configured());
        assertFalse(identity.unresolved());
        assertEquals("prod-eu", identity.id());
        assertEquals("prod-eu", identity.label(), "the label falls back to the id");
    }

    @Test
    void emptyIsValidAndSaysSo() {
        EnvironmentIdentity.Identity identity = EnvironmentIdentity.of("", "", "");
        assertFalse(identity.configured());
        assertFalse(identity.unresolved());
        assertTrue(identity.detail().contains("No environment id"));
    }

    @Test
    void partialPlaceholderDetection() {
        assertFalse(EnvironmentIdentity.isPlaceholder("env-1"));
        assertFalse(EnvironmentIdentity.isPlaceholder("cost $5"));
        assertTrue(EnvironmentIdentity.isPlaceholder("$[env:X]"));
        assertTrue(EnvironmentIdentity.isPlaceholder("prefix-$[env:X]"));
        assertFalse(EnvironmentIdentity.isPlaceholder(null));
    }

    @Test
    void stampDistinguishesUnresolvedFromConfiguredAndUnconfigured() {
        assertEquals("unresolved", EnvironmentIdentity.of("$[env:ID]", "", "").stamp());
        assertEquals("prod-eu", EnvironmentIdentity.of("prod-eu", "eu", "").stamp());
        assertEquals("unconfigured", EnvironmentIdentity.of("", "", "").stamp());
    }

    @Test
    void nullValuesAreTreatedAsEmptyAndRegionlessDetailHasNoSuffix() {
        EnvironmentIdentity.Identity empty = EnvironmentIdentity.of(null, null, null);
        assertFalse(empty.configured());
        assertTrue(empty.detail().contains("No environment id"));

        EnvironmentIdentity.Identity idOnly = EnvironmentIdentity.of("prod-eu", "", "");
        assertFalse(idOnly.detail().contains(" in "));
        assertEquals("prod-eu", idOnly.stamp());
    }

    @Test
    void aPlaceholderInTheRegionIsReported() {
        EnvironmentIdentity.Identity identity =
                EnvironmentIdentity.of("", "$[env:REGION]", "");
        assertTrue(identity.unresolved());
        assertTrue(identity.detail().contains("$[env:REGION]"));
    }
}

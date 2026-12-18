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
                EnvironmentIdentity.of("$[env:AJM_ENVIRONMENT_LABEL]");
        assertTrue(identity.unresolved());
        assertTrue(identity.detail().contains("still literal"));
        assertTrue(identity.detail().contains("$[env:AJM_ENVIRONMENT_LABEL]"));
    }

    @Test
    void placeholderInsideALabelIsAlsoUnresolved() {
        assertTrue(EnvironmentIdentity.of("Prod $[env:REGION]").unresolved());
    }

    @Test
    void aResolvedValueIsConfiguredAndNotUnresolved() {
        EnvironmentIdentity.Identity identity = EnvironmentIdentity.of("  Production EU  ");
        assertTrue(identity.configured());
        assertFalse(identity.unresolved());
        assertEquals("Production EU", identity.label());
        assertTrue(identity.detail().contains("Production EU"));
    }

    @Test
    void emptyIsValidAndSaysSo() {
        EnvironmentIdentity.Identity identity = EnvironmentIdentity.of("");
        assertFalse(identity.configured());
        assertFalse(identity.unresolved());
        assertTrue(identity.detail().contains("No environment label"));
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
        assertEquals("unresolved", EnvironmentIdentity.of("$[env:ID]").stamp());
        assertEquals("prod-eu", EnvironmentIdentity.of("prod-eu").stamp());
        assertEquals("unconfigured", EnvironmentIdentity.of("").stamp());
    }

    @Test
    void nullValuesAreTreatedAsEmpty() {
        EnvironmentIdentity.Identity empty = EnvironmentIdentity.of(null);
        assertFalse(empty.configured());
        assertTrue(empty.detail().contains("No environment label"));
    }
}

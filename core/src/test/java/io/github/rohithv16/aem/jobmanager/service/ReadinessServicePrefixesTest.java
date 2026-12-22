package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.service.impl.ReadinessServiceImpl;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** H3: an absent topicPrefixes key is a WARN naming the key, never a silent semantics change. */
class ReadinessServicePrefixesTest {

    @Test
    void anAbsentKeyIsAWarnThatNamesTheKey() {
        ReadinessService.Check check = ReadinessServiceImpl.prefixes(true, Set.of(), Set.of("com/acme/x"));
        assertEquals("WARN", check.status());
        assertTrue(check.detail().contains("topicPrefixes"), check.detail());
        assertTrue(check.fix().contains("explicitly"), check.fix());
    }

    @Test
    void anExplicitEmptyListIsAWarnAboutAnEmptyApplicationScope() {
        // Scope honesty: an empty prefix set no longer means "everything is custom" - the
        // application-jobs scope is empty, and the doctor says so instead of passing silently.
        ReadinessService.Check check = ReadinessServiceImpl.prefixes(false, Set.of(), Set.of("com/acme/x"));
        assertEquals("WARN", check.status());
        assertTrue(check.detail().contains("scope=custom"), check.detail());
        assertTrue(check.fix().contains("topicPrefixes"), check.fix());
    }

    @Test
    void aPrefixThatMatchesNothingIsAWarn() {
        ReadinessService.Check check = ReadinessServiceImpl.prefixes(false, Set.of("com/stale/"),
                Set.of("com/acme/x"));
        assertEquals("WARN", check.status());
        assertTrue(check.detail().contains("com/stale/"), check.detail());
    }

    @Test
    void aMatchingPrefixPasses() {
        ReadinessService.Check check = ReadinessServiceImpl.prefixes(false, Set.of("com/acme/"),
                Set.of("com/acme/x"));
        assertEquals("PASS", check.status());
    }

    @Test
    void topicMappingsMakeTheCustomScopeNonEmptyWithoutPrefixes() {
        ReadinessService.Check check = ReadinessServiceImpl.prefixes(false, Set.of(),
                Set.of("com/acme/import"), true);
        assertEquals("PASS", check.status());
        assertTrue(check.detail().contains("topicMappings"), check.detail());
    }
}

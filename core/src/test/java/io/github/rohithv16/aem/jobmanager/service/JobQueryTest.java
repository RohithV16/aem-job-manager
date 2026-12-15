package io.github.rohithv16.aem.jobmanager.service;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Defaults and derived helpers of the normalized list query. */
class JobQueryTest {

    @Test
    void nullAndBlankFieldsFallBackToDefaults() {
        JobQuery query = new JobQuery(null, null, null, null, null, null, null, null, null, 0,
                null, null, null, false, null, null);

        assertEquals(Set.of(), query.topics());
        assertEquals(Set.of(), query.states());
        assertEquals(Set.of(), query.rawStates());
        assertEquals("custom", query.scope());
        assertEquals("", query.search());
        assertEquals("created", query.sort());
        assertEquals("desc", query.order());
        assertEquals(1, query.limit());
        assertNull(query.cursor());
        assertNull(query.group());
        assertNull(query.fingerprint());
    }

    @Test
    void blankOptionalFieldsNormaliseToNull() {
        JobQuery query = new JobQuery("   ", Set.of(), Set.of(), Set.of(), null, null, "",
                null, null, 10, " ", " ", " ", false, " ", " ");

        assertEquals("custom", query.scope());
        assertEquals("created", query.sort());
        assertEquals("desc", query.order());
        assertNull(query.cursor());
        assertNull(query.group());
        assertNull(query.fingerprint());
        assertFalse(query.grouping());
    }

    @Test
    void valuesAreTrimmedAndPrefixedFieldsArePreserved() {
        JobQuery query = new JobQuery(" site:a ", Set.of("t"), Set.of("s"), Set.of("r"),
                null, null, " invoice ", null, null, 50, " cur ", " duration ", " asc ", true,
                " fingerprint ", " fp ");

        assertEquals("site:a", query.scope());
        assertEquals("invoice", query.search());
        assertEquals("duration", query.sort());
        assertEquals("asc", query.order());
        assertEquals("cur", query.cursor());
        assertEquals("fingerprint", query.group());
        assertEquals("fp", query.fingerprint());
        assertTrue(query.grouping());
        assertEquals("a", query.siteScope());
    }

    @Test
    void backwardCompatibleConstructorLeavesGroupingUnset() {
        JobQuery query = new JobQuery("site:abc", Set.of(), Set.of(), Set.of(),
                null, null, "", null, null, 10, null, "created", "desc", false);

        assertNull(query.group());
        assertNull(query.fingerprint());
        assertEquals("abc", query.siteScope());
    }

    @Test
    void siteScopeIsCaseInsensitiveAndBlankWithoutASite() {
        JobQuery upper = new JobQuery("SITE: a", Set.of(), Set.of(), Set.of(), null, null, "",
                null, null, 1, null, "created", "desc", false, null, null);
        JobQuery emptySite = new JobQuery("site:", Set.of(), Set.of(), Set.of(), null, null, "",
                null, null, 1, null, "created", "desc", false, null, null);
        JobQuery custom = new JobQuery("custom", Set.of(), Set.of(), Set.of(), null, null, "",
                null, null, 1, null, "created", "desc", false, null, null);

        assertEquals("a", upper.siteScope());
        assertEquals("", emptySite.siteScope());
        assertNull(custom.siteScope());
    }

    @Test
    void groupingOnlyMatchesFingerprint() {
        JobQuery fingerprint = new JobQuery("custom", Set.of(), Set.of(), Set.of(), null, null, "",
                null, null, 1, null, "created", "desc", false, "FINGERPRINT", null);
        JobQuery topic = new JobQuery("custom", Set.of(), Set.of(), Set.of(), null, null, "",
                null, null, 1, null, "created", "desc", false, "topic", null);

        assertTrue(fingerprint.grouping());
        assertFalse(topic.grouping());
    }
}

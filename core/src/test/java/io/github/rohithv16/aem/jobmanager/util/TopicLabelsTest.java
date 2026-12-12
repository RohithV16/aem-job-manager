package io.github.rohithv16.aem.jobmanager.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TopicLabelsTest {

    @Test
    void formatsTheLastSegmentAsATitle() {
        assertEquals("Import", TopicLabels.format("com/mandg/import"));
        assertEquals("Oag Import", TopicLabels.format("com/mandg/oag-import"));
        assertEquals("Unnamed job", TopicLabels.format(""));
    }

    @Test
    void matchesExactTopics() {
        assertTrue(TopicLabels.matches("com/mandg/import", "com/mandg/import"));
        assertFalse(TopicLabels.matches("com/mandg/import", "com/mandg/imported"));
    }

    @Test
    void matchesPrefixPatternsOnlyAtTheBoundary() {
        assertTrue(TopicLabels.matches("com/mandg/*", "com/mandg/import"));
        assertTrue(TopicLabels.matches("com/mandg/*", "com/mandg/oag/import"));
        assertFalse(TopicLabels.matches("com/mandg/*", "com/mandgx/import"));
        assertFalse(TopicLabels.matches("", "com/mandg/import"));
    }

    @Test
    void onlyATrailingWildcardIsASupportedPattern() {
        assertTrue(TopicLabels.isSupportedPattern("com/acme/*"));
        assertTrue(TopicLabels.isSupportedPattern("com/acme/import"));
        assertFalse(TopicLabels.isSupportedPattern("com/acme/*/job"));
        assertFalse(TopicLabels.isSupportedPattern("com/acme/*-job"));
        assertFalse(TopicLabels.isSupportedPattern(""));
        assertFalse(TopicLabels.isSupportedPattern(null));
    }
}

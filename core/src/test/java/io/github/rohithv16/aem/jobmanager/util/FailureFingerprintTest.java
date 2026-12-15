package io.github.rohithv16.aem.jobmanager.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * F2.4: identical failures collapse; different failures do not.
 */
class FailureFingerprintTest {

    @Test
    void twentyIdenticalFailuresShareOneFingerprint() {
        String fingerprint = FailureFingerprint.of("com/acme/import", "default",
                "java.io.IOException: Asset 12345 not found");
        for (int index = 0; index < 20; index++) {
            assertEquals(fingerprint, FailureFingerprint.of("com/acme/import", "default",
                    "java.io.IOException: Asset " + (1000 + index) + " not found"));
        }
    }

    @Test
    void differentExceptionClassesStaySeparate() {
        String io = FailureFingerprint.of("com/acme/import", "default",
                "java.io.IOException: timeout");
        String illegal = FailureFingerprint.of("com/acme/import", "default",
                "java.lang.IllegalStateException: timeout");
        assertNotEquals(io, illegal);
    }

    @Test
    void differentTopicsAndQueuesStaySeparate() {
        String base = FailureFingerprint.of("com/acme/a", "q1", "boom");
        assertNotEquals(base, FailureFingerprint.of("com/acme/b", "q1", "boom"));
        assertNotEquals(base, FailureFingerprint.of("com/acme/a", "q2", "boom"));
    }

    @Test
    void timestampsUuidsContentPathsAndNumbersAreNormalised() {
        String left = FailureFingerprint.of("t", "q",
                "Failed 2026-12-11T04:00:00Z /content/dam/a/b.jpg id 550e8400-e29b-41d4-a716-446655440000 attempt 3");
        String right = FailureFingerprint.of("t", "q",
                "Failed 2026-12-12T09:31:12Z /content/dam/x/y.png id 11111111-2222-3333-4444-555555555555 attempt 7");
        assertEquals(left, right);
    }

    @Test
    void exceptionClassIsExtractedFromTheMessage() {
        assertEquals("java.io.IOException",
                FailureFingerprint.exceptionClass("Caused by: java.io.IOException: disk full"));
        assertEquals("", FailureFingerprint.exceptionClass("no type here"));
    }

    @Test
    void theHashIsTwelveHexCharacters() {
        String hash = FailureFingerprint.hash("anything");
        assertEquals(12, hash.length());
        assertTrue(hash.matches("[0-9a-f]{12}"));
    }

    @Test
    void fingerprintsAreComputedFromTheRedactedMessage() {
        String withSecret = FailureFingerprint.of("com/acme/import", "default",
                "POST failed password=hunter2");
        String withOtherSecret = FailureFingerprint.of("com/acme/import", "default",
                "POST failed password=other-secret");
        assertEquals(withSecret, withOtherSecret,
                "secret values must not change the fingerprint");
        assertEquals(FailureFingerprint.of("com/acme/import", "default",
                        "POST failed password=[redacted]"),
                withSecret);
    }

    @Test
    void normalisationKeepsDifferentWordingApart() {
        assertNotEquals(FailureFingerprint.normalise("asset not found"),
                FailureFingerprint.normalise("permission denied"));
    }

    @Test
    void blankInputsProduceEmptyNormalisedTextAndNoExceptionClass() {
        assertEquals("", FailureFingerprint.exceptionClass(null));
        assertEquals("", FailureFingerprint.exceptionClass("   "));
        assertEquals("", FailureFingerprint.normalise(null));
        assertEquals("", FailureFingerprint.normalise("   "));
    }

    @Test
    void theLongerExceptionClassWinsAndRepeatedClassesKeepTheFirst() {
        assertEquals("java.io.IOException", FailureFingerprint.exceptionClass(
                "caused by io.IOException and java.io.IOException"));
        assertEquals("java.io.IOException", FailureFingerprint.exceptionClass(
                "java.io.IOException then io.IOException"));
    }

    @Test
    void normalisedMessagesAreCappedAtFourHundredCharacters() {
        String normalised = FailureFingerprint.normalise("word ".repeat(200));
        assertEquals(400, normalised.length());
    }

    @Test
    void falsePositiveLookingTextStillMatchesNothing() {
        assertEquals("", FailureFingerprint.exceptionClass("no exception type here"));
        assertEquals("", FailureFingerprint.exceptionClass("contains Error: but no class"));
    }
}

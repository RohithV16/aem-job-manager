package io.github.rohithv16.aem.jobmanager.util;

import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.service.JobQuery;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The cursor is opaque, keyset-based and bound to the query that minted it.
 */
class CursorCodecTest {

    private static JobQuery query(String scope, Set<String> states, String sort, String order) {
        return new JobQuery(scope, Set.of(), states, Set.of(), null, "", null, null, 50,
                null, sort, order, false, null, null);
    }

    @Test
    void aCursorRoundTripsWithItsKeyAndJobId() {
        JobQuery query = query("custom", Set.of(), "created", "desc");
        String token = CursorCodec.encode(query, "1700000000000", "job-42");

        CursorCodec.Decoded decoded = CursorCodec.decode(token);

        assertEquals("created", decoded.sort());
        assertEquals("desc", decoded.order());
        assertEquals("1700000000000", decoded.key());
        assertEquals("job-42", decoded.jobId());
        assertTrue(CursorCodec.sameQuery(decoded, query));
    }

    @Test
    void theTokenIsOpaqueBase64NotAnOffset() {
        String token = CursorCodec.encode(query("custom", Set.of(), "created", "desc"), "1", "j");
        assertFalse(token.matches("^\\d+$"));
        assertEquals(3, CursorCodec.peek(token).get("v"));
    }

    @Test
    void anIntegerOffsetIsRefusedRatherThanReinterpreted() {
        ApiException exception = assertThrows(ApiException.class, () -> CursorCodec.decode("100"));
        assertEquals(400, exception.status());
        assertTrue(exception.getMessage().contains("Integer offsets"));
    }

    @Test
    void aCursorFromAnotherFilterIsExpiredNotApplied() {
        JobQuery first = query("custom", Set.of("FAILED"), "created", "desc");
        JobQuery second = query("custom", Set.of("SUCCEEDED"), "created", "desc");
        String token = CursorCodec.encode(first, "1", "job-1");

        CursorCodec.Decoded decoded = CursorCodec.decode(token);

        assertFalse(CursorCodec.sameQuery(decoded, second),
                "a cursor from a different filter must not seek into this window");
        assertTrue(CursorCodec.sameQuery(decoded, first));
    }

    @Test
    void aSortChangeExpiresTheCursor() {
        String token = CursorCodec.encode(query("custom", Set.of(), "created", "desc"), "1", "job-1");
        CursorCodec.Decoded decoded = CursorCodec.decode(token);

        assertFalse(CursorCodec.sameQuery(decoded, query("custom", Set.of(), "duration", "desc")));
        assertFalse(CursorCodec.sameQuery(decoded, query("custom", Set.of(), "created", "asc")));
    }

    @Test
    void aNullSortKeyIsPreserved() {
        // An unreadable created date has no key; the cursor still has to remember the position.
        String token = CursorCodec.encode(query("custom", Set.of(), "created", "desc"), null, "job-x");
        CursorCodec.Decoded decoded = CursorCodec.decode(token);

        assertNull(decoded.key());
        assertEquals("job-x", decoded.jobId());
    }

    @Test
    void garbageIsRefusedWithAReadableError() {
        ApiException exception = assertThrows(ApiException.class, () -> CursorCodec.decode("!!!not-a-cursor"));
        assertEquals("The cursor is not valid. Reload the list to start again.", exception.getMessage());
    }

    @Test
    void theFilterSignatureIgnoresLimitButNotSearch() {
        JobQuery base = query("custom", Set.of("FAILED"), "created", "desc");
        JobQuery wider = new JobQuery("custom", Set.of(), Set.of("FAILED"), Set.of(), null, "",
                null, null, 200, null, "created", "desc", false, null, null);
        JobQuery searched = new JobQuery("custom", Set.of(), Set.of("FAILED"), Set.of(), null,
                "invoice", null, null, 50, null, "created", "desc", false, null, null);

        assertEquals(CursorCodec.filterSignature(base), CursorCodec.filterSignature(wider));
        assertNotEquals(CursorCodec.filterSignature(base), CursorCodec.filterSignature(searched));
    }

    @Test
    void aSlidingTimeWindowKeepsTheCursorValid() {
        Instant from = Instant.parse("2026-12-26T13:45:52.799Z");
        Instant to = Instant.parse("2026-12-27T13:45:52.799Z");
        JobQuery window = new JobQuery("custom", Set.of(), Set.of(), Set.of(), null, "",
                from, to, 50, null, "created", "desc", false, null, null);
        JobQuery shifted = new JobQuery("custom", Set.of(), Set.of(), Set.of(), null, "",
                from.plusSeconds(20), to, 50, null, "created", "desc", false, null, null);
        JobQuery otherSearch = new JobQuery("custom", Set.of(), Set.of(), Set.of(), null, "other",
                from, to, 50, null, "created", "desc", false, null, null);

        String signature = CursorCodec.filterSignature(window);
        assertTrue(signature.matches("^[0-9a-f]{16}$"), signature);
        assertEquals(signature, CursorCodec.filterSignature(window));
        assertEquals(signature, CursorCodec.filterSignature(shifted),
                "a rolling relative window advances between pages and must not expire the cursor");
        assertNotEquals(signature, CursorCodec.filterSignature(otherSearch));
        String token = CursorCodec.encode(window, "1", "job-1");
        assertTrue(CursorCodec.sameQuery(CursorCodec.decode(token), shifted));
    }

    @Test
    void asOfIsExposedForTheExpiryReport() {
        String token = CursorCodec.encode(query("custom", Set.of(), "created", "desc"), "1", "j");
        Instant asOf = CursorCodec.asOf(CursorCodec.decode(token));
        assertTrue(asOf != null && asOf.isBefore(Instant.now().plusSeconds(1)));
    }

    private static String token(String json) {
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(json.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void blankTokensDecodeToNull() {
        assertNull(CursorCodec.decode(null));
        assertNull(CursorCodec.decode("  "));
    }

    @Test
    void aCursorWithTheWrongVersionIsRefused() {
        ApiException exception = assertThrows(ApiException.class,
                () -> CursorCodec.decode(token("{\"v\":1,\"s\":\"created\",\"o\":\"desc\",\"id\":\"j\"}")));
        assertEquals(400, exception.status());
        assertTrue(exception.getMessage().contains("not valid"));
    }

    @Test
    void aMissingBodyOrMissingFieldsAreRefused() {
        ApiException missingBody = assertThrows(ApiException.class,
                () -> CursorCodec.decode(token("null")));
        assertEquals(400, missingBody.status());

        ApiException missingFields = assertThrows(ApiException.class,
                () -> CursorCodec.decode(token("{\"v\":3,\"s\":\" \",\"o\":\"desc\"}")));
        assertEquals(400, missingFields.status());
        assertTrue(missingFields.getMessage().contains("incomplete"));

        ApiException notAnObject = assertThrows(ApiException.class,
                () -> CursorCodec.decode(token("[]")));
        assertEquals("The cursor is not valid. Reload the list to start again.", notAnObject.getMessage());
    }

    @Test
    void anOldOrMissingTimestampExpiresTheCursor() {
        CursorCodec.Decoded old = CursorCodec.decode(token(
                "{\"v\":3,\"s\":\"created\",\"o\":\"desc\",\"id\":\"j\",\"t\":1}"));
        assertTrue(old.expired());
        assertFalse(CursorCodec.sameQuery(old, query("custom", Set.of(), "created", "desc")));

        CursorCodec.Decoded noTimestamp = CursorCodec.decode(token(
                "{\"v\":3,\"s\":\"created\",\"o\":\"desc\",\"id\":\"j\"}"));
        assertTrue(noTimestamp.expired());
        assertNull(CursorCodec.asOf(noTimestamp));
    }

    @Test
    void asOfIsNullForANullCursor() {
        assertNull(CursorCodec.asOf(null));
    }

    @Test
    void peekAndDescribeHandleMalformedAndNullValues() {
        assertTrue(CursorCodec.peek("!!!").isEmpty());
        assertEquals("no cursor", CursorCodec.describe(null));

        CursorCodec.Decoded decoded = new CursorCodec.Decoded("created", "desc", null, "job-1",
                1_700_000_000_000L, "sig", false);
        assertTrue(CursorCodec.describe(decoded).contains("null/job-1"));

        CursorCodec.Decoded withKey = new CursorCodec.Decoded("created", "desc", "k", "job-2",
                1_700_000_000_000L, "sig", false);
        assertTrue(CursorCodec.describe(withKey).contains("k/job-2"));
    }

    @Test
    void utf8EncodesText() {
        assertEquals("abc", new String(CursorCodec.utf8("abc"), StandardCharsets.UTF_8));
    }

    @Test
    void aNullCursorIsNeverTheSameQuery() {
        assertFalse(CursorCodec.sameQuery(null, query("custom", Set.of(), "created", "desc")));
    }

    @Test
    void filterSignaturesAre16HexCharsAndCannotBeInjectedByDelimiters() {
        JobQuery first = new JobQuery("custom", Set.of(), Set.of(), Set.of(), null,
                "a|b", null, null, 50, null, "created", "desc", false, null, null);
        JobQuery second = new JobQuery("custom", Set.of(), Set.of(), Set.of(), null,
                "a", null, null, 50, null, "created", "desc", false, "b", null);
        String signature = CursorCodec.filterSignature(first);
        assertTrue(signature.matches("^[0-9a-f]{16}$"), signature);
        assertNotEquals(signature, CursorCodec.filterSignature(second),
                "canonical JSON must keep delimiter-bearing values distinct");
    }
}

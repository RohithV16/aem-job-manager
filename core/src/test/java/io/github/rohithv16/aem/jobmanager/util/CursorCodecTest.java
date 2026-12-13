package io.github.rohithv16.aem.jobmanager.util;

import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.service.JobQuery;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * F2.3: the cursor is opaque, keyset-based and bound to the query that minted it.
 */
class CursorCodecTest {

    private static JobQuery query(String scope, Set<String> states, String sort, String order) {
        return new JobQuery(scope, Set.of(), states, Set.of(), null, null, "", null, null, 50,
                null, sort, order, false);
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
        assertEquals(2, CursorCodec.peek(token).get("v"));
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
        JobQuery wider = new JobQuery("custom", Set.of(), Set.of("FAILED"), Set.of(), null, null, "",
                null, null, 200, null, "created", "desc", false);
        JobQuery searched = new JobQuery("custom", Set.of(), Set.of("FAILED"), Set.of(), null, null,
                "invoice", null, null, 50, null, "created", "desc", false);

        assertEquals(CursorCodec.filterSignature(base), CursorCodec.filterSignature(wider));
        assertNotEquals(CursorCodec.filterSignature(base), CursorCodec.filterSignature(searched));
    }

    @Test
    void asOfIsExposedForTheExpiryReport() {
        String token = CursorCodec.encode(query("custom", Set.of(), "created", "desc"), "1", "j");
        Instant asOf = CursorCodec.asOf(CursorCodec.decode(token));
        assertTrue(asOf != null && asOf.isBefore(Instant.now().plusSeconds(1)));
    }
}

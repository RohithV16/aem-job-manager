package io.github.rohithv16.aem.jobmanager.audit;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * F7.2: the chain's contract. Hashing must be deterministic, a mutation must be reported at the
 * index it happened, legacy rows must count as UNCHAINED, and a seal that cannot be checked must
 * never verify as OK.
 */
class AuditChainTest {

    private static final byte[] KEY = "unit-test-key".getBytes(StandardCharsets.UTF_8);

    @Test
    void theSameRowHashesTheSameRegardlessOfMetadataOrder() {
        AuditChain.Row first = row("a", 1L, "STOP", metadata("b", "2", "a", "1"));
        AuditChain.Row second = row("a", 1L, "STOP", metadata("a", "1", "b", "2"));

        assertEquals(AuditChain.recordHash(first), AuditChain.recordHash(second),
                "a map re-serialised in a different order is the same record, not tampering");
        assertEquals(AuditChain.recordHash(first), AuditChain.recordHash(first));
    }

    @Test
    void aDifferentFieldChangesTheHash() {
        String base = AuditChain.recordHash(row("a", 1L, "STOP", Map.of()));
        String actor = AuditChain.recordHash(row("a", 1L, "STOP", Map.of(), "someone-else"));
        assertFalse(base.equals(actor));
    }

    @Test
    void aCleanChainVerifies() {
        List<AuditChain.Row> rows = chain(3);
        AuditChain.Result result = AuditChain.verify(rows, KEY, null, false, "k-test");

        assertEquals("OK", result.status());
        assertEquals(3, result.chained());
        assertEquals(0, result.unchained());
        assertEquals(rows.get(2).recordHash(), result.head());
        assertNull(result.firstBreak());
    }

    @Test
    void aMutatedRowInTheMiddleIsDetectedAtItsIndexWithExpectedAndActual() {
        List<AuditChain.Row> rows = new ArrayList<>(chain(3));
        AuditChain.Row original = rows.get(1);
        // The attacker edits the message but leaves recordHash as it was.
        rows.set(1, new AuditChain.Row(original.id(), original.created(), original.action(),
                original.actor(), original.role(), original.jobId(), original.topic(),
                original.outcome(), "the message was edited", original.remoteIp(),
                original.userAgent(), original.durationMs(), original.metadata(),
                original.prevHash(), original.recordHash(), original.keyId()));

        AuditChain.Result result = AuditChain.verify(rows, KEY, null, false, "k-test");

        assertEquals("BROKEN", result.status());
        assertNotNull(result.firstBreak());
        assertEquals(1, result.firstBreak().index(), "the break is reported at the edited row");
        assertEquals("RECORD_HASH_MISMATCH", result.firstBreak().reason());
        assertEquals(original.recordHash(), result.firstBreak().actual());
        assertFalse(original.recordHash().equals(result.firstBreak().expected()));
        assertEquals(AuditChain.recordHash(rows.get(1)), result.firstBreak().expected());
    }

    @Test
    void aRemovedRowIsDetectedAtTheNextRowAsAPrevHashMismatch() {
        List<AuditChain.Row> rows = new ArrayList<>(chain(3));
        rows.remove(1); // deleting the middle record leaves row 2 pointing at row 0's hash

        AuditChain.Result result = AuditChain.verify(rows, KEY, null, false, "k-test");

        assertEquals("BROKEN", result.status());
        assertEquals(1, result.firstBreak().index());
        assertEquals("PREV_HASH_MISMATCH", result.firstBreak().reason());
    }

    @Test
    void aHashFieldDeletedAfterTheChainStartedIsTampering() {
        List<AuditChain.Row> rows = new ArrayList<>(chain(3));
        AuditChain.Row last = rows.get(2);
        rows.set(2, new AuditChain.Row(last.id(), last.created(), last.action(), last.actor(),
                last.role(), last.jobId(), last.topic(), last.outcome(), last.message(),
                last.remoteIp(), last.userAgent(), last.durationMs(), last.metadata(),
                last.prevHash(), null, null));

        AuditChain.Result result = AuditChain.verify(rows, KEY, null, false, "k-test");

        assertEquals("BROKEN", result.status());
        assertEquals(2, result.firstBreak().index());
        assertEquals("MISSING_RECORD_HASH", result.firstBreak().reason());
    }

    @Test
    void rowsWrittenBeforeTheChainAreUnchainedNotTampering() {
        List<AuditChain.Row> rows = new ArrayList<>();
        rows.add(legacy("0000000000001-aaaaaaaa"));
        rows.add(legacy("0000000000002-bbbbbbbb"));

        AuditChain.Result result = AuditChain.verify(rows, KEY, null, false, "k-test");

        assertEquals("UNCHAINED_ONLY", result.status());
        assertEquals(0, result.chained());
        assertEquals(2, result.unchained());
        assertNull(result.firstBreak(), "a legacy row is not a break");
    }

    @Test
    void aLegacyPrefixFollowedByAChainVerifiesWithTheCountReported() {
        List<AuditChain.Row> rows = new ArrayList<>();
        rows.add(legacy("0000000000001-aaaaaaaa"));
        rows.addAll(chained(2, AuditChain.GENESIS));

        AuditChain.Result result = AuditChain.verify(rows, KEY, null, false, "k-test");

        assertEquals("OK", result.status());
        assertEquals(2, result.chained());
        assertEquals(1, result.unchained());
        assertTrue(result.notes().stream().anyMatch(note -> note.contains("UNCHAINED")));
    }

    @Test
    void aSealWithNoKeyIsUnverifiableNeverOk() {
        List<AuditChain.Row> rows = chain(2);
        AuditChain.Seal seal = sealFor(rows, KEY);

        AuditChain.Result result = AuditChain.verify(rows, null, seal, true, "k-prod");

        assertEquals("UNVERIFIABLE", result.status(),
                "a seal the build cannot check must not be reported as OK");
        assertEquals("UNVERIFIABLE", result.sealStatus());
    }

    @Test
    void aMatchingSealVerifiesAndADevKeyIsLabelled() {
        List<AuditChain.Row> rows = chain(2);
        AuditChain.Seal seal = sealFor(rows, KEY);

        assertEquals("OK", AuditChain.verify(rows, KEY, seal, true, "k-prod").status());
        AuditChain.Result dev = AuditChain.verify(rows, KEY, seal, false, "dev-123");
        assertEquals("OK", dev.status());
        assertEquals("SEALED_DEV_KEY", dev.sealStatus());
        assertTrue(dev.notes().stream().anyMatch(note -> note.contains("development key")));
    }

    @Test
    void aSealCoveringAPrefixVerifiesAndSaysSo() {
        List<AuditChain.Row> rows = chain(2);
        // Seal only the first chained record, then append a second one - what happens when a
        // bucket is sealed and the same day still receives a record.
        AuditChain.Seal prefix = new AuditChain.Seal("2026-12-11", 1, rows.get(0).recordHash(),
                AuditChain.sealHmac(KEY, "2026-12-11", 1, rows.get(0).recordHash()), "k-test",
                "2026-12-11T00:20:00Z");

        AuditChain.Result result = AuditChain.verify(rows, KEY, prefix, true, "k-prod");

        assertEquals("OK", result.status());
        assertEquals("SEALED_PREFIX", result.sealStatus());
        assertTrue(result.notes().stream().anyMatch(note -> note.contains("after the seal")));
    }

    @Test
    void aSealThatCoversMoreRecordsThanExistIsTampering() {
        List<AuditChain.Row> rows = chain(2);
        AuditChain.Seal seal = new AuditChain.Seal("2026-12-11", 5, rows.get(1).recordHash(),
                AuditChain.sealHmac(KEY, "2026-12-11", 5, rows.get(1).recordHash()), "k-test",
                "2026-12-11T00:20:00Z");

        AuditChain.Result result = AuditChain.verify(rows, KEY, seal, true, "k-prod");

        assertEquals("BROKEN", result.status());
        assertEquals("SEALED_RECORDS_MISSING", result.firstBreak().reason());
    }

    @Test
    void anEditedSealIsDetected() {
        List<AuditChain.Row> rows = chain(2);
        AuditChain.Seal seal = sealFor(rows, KEY);
        AuditChain.Seal forged = new AuditChain.Seal(seal.day(), seal.count(), seal.head(),
                "00" + seal.hmac().substring(2), seal.keyId(), seal.sealedAt());

        AuditChain.Result result = AuditChain.verify(rows, KEY, forged, true, "k-prod");

        assertEquals("BROKEN", result.status());
        assertEquals("SEAL_MISMATCH", result.firstBreak().reason());
    }

    @Test
    void aSealWithTheWrongCountIsDetected() {
        List<AuditChain.Row> rows = chain(2);
        AuditChain.Seal seal = sealFor(rows, KEY);
        // Recomputing the HMAC for a different count is what a forger would try; either the count
        // check or the HMAC catches it.
        AuditChain.Seal shifted = new AuditChain.Seal(seal.day(), 99, seal.head(), seal.hmac(),
                seal.keyId(), seal.sealedAt());

        AuditChain.Result result = AuditChain.verify(rows, KEY, shifted, true, "k-prod");

        assertEquals("BROKEN", result.status());
        assertNotNull(result.firstBreak());
    }

    // --- the remaining condition arms ------------------------------------------------------------

    @Test
    void aBlankRecordHashCountsAsUnchainedRatherThanAsAHash() {
        assertFalse(new AuditChain.Row("id", 1L, "A", "admin", "admin", null, null, "OK", "m",
                null, null, 0L, Map.of(), null, "", null).chained(),
                "an empty hash is a missing hash, not a valid one");
        assertTrue(legacy("0000000000001-aaaaaaaa").recordHash() == null);

        List<AuditChain.Row> rows = new ArrayList<>();
        rows.add(new AuditChain.Row("id", 1L, "A", "admin", "admin", null, null, "OK", "m",
                null, null, 0L, Map.of(), null, "   ", null));

        assertEquals("UNCHAINED_ONLY", AuditChain.verify(rows, KEY, null, false, "k").status(),
                "whitespace is not a chain");
    }

    @Test
    void canonicalMetadataOfNoMetadataIsEmptySoAnAbsentMapMatchesAnEmptyOne() {
        assertEquals("", AuditChain.canonicalMetadata(null));
        assertEquals("", AuditChain.canonicalMetadata(Map.of()));
        assertEquals(AuditChain.recordHash(row("a", 1L, "STOP", Map.of())),
                AuditChain.recordHash(row("a", 1L, "STOP", null)),
                "a null metadata map and an empty one are the same record");
    }

    @Test
    void aSealOverANullHeadHashesTheSameAsAnEmptyHead() {
        assertEquals(AuditChain.sealHmac(KEY, "2026-12-11", 1, null),
                AuditChain.sealHmac(KEY, "2026-12-11", 1, ""));
    }

    @Test
    void anEmptyBucketsAnswerDependsOnWhetherItWasSealed() {
        AuditChain.Result unsealed = AuditChain.verify(null, KEY, null, false, "k");
        assertEquals("EMPTY", unsealed.status());
        assertEquals("UNSEALED", unsealed.sealStatus());
        assertFalse(unsealed.sealed());

        AuditChain.Seal seal = new AuditChain.Seal("2026-12-11", 0, null,
                AuditChain.sealHmac(KEY, "2026-12-11", 0, null), "k", "2026-12-12T00:00:00Z");
        AuditChain.Result sealed = AuditChain.verify(List.of(), KEY, seal, true, "k");

        assertEquals("EMPTY", sealed.status());
        assertTrue(sealed.sealed());
        assertEquals("UNVERIFIED", sealed.sealStatus(),
                "a seal over an empty day cannot be checked, so it is not OK");
    }

    @Test
    void onlyTheFirstBreakIsReportedEvenWhenLaterRowsBreakToo() {
        List<AuditChain.Row> rows = new ArrayList<>(chain(2));
        AuditChain.Row first = rows.get(0);
        // A replaced prevHash on row 0 breaks it; row 1 therefore also mismatches.
        rows.set(0, new AuditChain.Row(first.id(), first.created(), first.action(), first.actor(),
                first.role(), first.jobId(), first.topic(), first.outcome(), first.message(),
                first.remoteIp(), first.userAgent(), first.durationMs(), first.metadata(),
                "tampered-prev", first.recordHash(), first.keyId()));

        AuditChain.Result result = AuditChain.verify(rows, KEY, null, false, "k");

        assertEquals("PREV_HASH_MISMATCH", result.firstBreak().reason());
        assertEquals(0, result.firstBreak().index(), "the first break is the one an operator acts on");
        assertEquals(2, result.chained(), "later rows are still counted, the walk does not stop");
    }

    @Test
    void aHashFieldDeletedAfterAnEarlierBreakKeepsTheFirstBreak() {
        List<AuditChain.Row> rows = new ArrayList<>(chain(3));
        AuditChain.Row first = rows.get(0);
        rows.set(0, new AuditChain.Row(first.id(), first.created(), first.action(), first.actor(),
                first.role(), first.jobId(), first.topic(), first.outcome(), first.message(),
                first.remoteIp(), first.userAgent(), first.durationMs(), first.metadata(),
                "tampered-prev", first.recordHash(), first.keyId()));
        AuditChain.Row last = rows.get(2);
        rows.set(2, new AuditChain.Row(last.id(), last.created(), last.action(), last.actor(),
                last.role(), last.jobId(), last.topic(), last.outcome(), last.message(),
                last.remoteIp(), last.userAgent(), last.durationMs(), last.metadata(),
                last.prevHash(), null, null));

        AuditChain.Result result = AuditChain.verify(rows, KEY, null, false, "k");

        assertEquals("BROKEN", result.status());
        assertEquals("PREV_HASH_MISMATCH", result.firstBreak().reason(),
                "the second defect (a deleted hash) must not replace the first one");
        assertEquals(1, result.unchained());
    }

    @Test
    void aChainedRowWithoutAPrevHashStartsTheChainAtGenesis() {
        AuditChain.Row unhashed = new AuditChain.Row("a", 1L, "STOP", "admin", "admin", "job-1",
                "com/acme/import", "OK", "m", "127.0.0.1", "junit", 1L, Map.of(), null, null,
                "k-test");
        AuditChain.Row row = new AuditChain.Row(unhashed.id(), unhashed.created(), unhashed.action(),
                unhashed.actor(), unhashed.role(), unhashed.jobId(), unhashed.topic(),
                unhashed.outcome(), unhashed.message(), unhashed.remoteIp(), unhashed.userAgent(),
                unhashed.durationMs(), unhashed.metadata(), null,
                AuditChain.recordHash(unhashed), "k-test");

        AuditChain.Result result = AuditChain.verify(List.of(row), KEY, null, false, "k");

        assertEquals("OK", result.status(), "a null prevHash on the first row means genesis");
        assertEquals(row.recordHash(), result.head());
    }

    @Test
    void aSealOverALegacyPrefixAndAChainCountsOnlyTheHashedRows() {
        List<AuditChain.Row> rows = new ArrayList<>();
        rows.add(legacy("0000000000001-aaaaaaaa"));
        rows.addAll(chained(2, AuditChain.GENESIS));
        String head = rows.get(rows.size() - 1).recordHash();
        AuditChain.Seal seal = new AuditChain.Seal("2026-12-11", 2, head,
                AuditChain.sealHmac(KEY, "2026-12-11", 2, head), "k-test", "2026-12-12T00:20:00Z");

        AuditChain.Result result = AuditChain.verify(rows, KEY, seal, true, "k-prod");

        assertEquals("OK", result.status());
        assertEquals("SEALED", result.sealStatus());
        assertEquals(1, result.unchained());
        assertTrue(result.notes().stream().anyMatch(note -> note.contains("predate the chain")),
                "a legacy row must still be disclosed next to a valid seal: " + result.notes());
    }

    @Test
    void aSealWithoutAHeadHashIsCheckedOnItsCountAndHmacAlone() {
        List<AuditChain.Row> rows = chain(2);
        AuditChain.Seal seal = new AuditChain.Seal("2026-12-11", 2, null,
                AuditChain.sealHmac(KEY, "2026-12-11", 2, null), "k-test", "2026-12-12T00:20:00Z");

        AuditChain.Result result = AuditChain.verify(rows, KEY, seal, true, "k-prod");

        assertEquals("OK", result.status(), "a seal that carries no head can still be verified");
        assertEquals("SEALED", result.sealStatus());
    }

    @Test
    void theShortHashOfNothingIsNullAndAShortOneIsNotPadded() {
        assertNull(AuditChain.shortHash(null));
        assertNull(AuditChain.shortHash("   "));
        assertEquals("abcdef", AuditChain.shortHash("abcdef"));
        assertEquals(12, AuditChain.shortHash("abcdef0123456789").length());
    }

    // --- fixtures -------------------------------------------------------------------------------

    private static AuditChain.Seal sealFor(List<AuditChain.Row> rows, byte[] key) {
        String head = rows.get(rows.size() - 1).recordHash();
        return new AuditChain.Seal("2026-12-11", rows.size(), head,
                AuditChain.sealHmac(key, "2026-12-11", rows.size(), head), "k-test",
                "2026-12-12T00:20:00Z");
    }

    private static List<AuditChain.Row> chain(int size) {
        return new ArrayList<>(chained(size, AuditChain.GENESIS));
    }

    private static List<AuditChain.Row> chained(int size, String initialPrev) {
        List<AuditChain.Row> rows = new ArrayList<>();
        String prev = initialPrev;
        for (int index = 0; index < size; index++) {
            AuditChain.Row unhashed = new AuditChain.Row(
                    String.format("%013d-%08d", 1000L + index, index), 1000L + index, "STOP",
                    "admin", "admin", "job-" + index, "com/acme/import", "OK",
                    "Action recorded " + index, "127.0.0.1", "junit", 12L,
                    Map.of("step", Integer.toString(index)), prev, null, "k-test");
            String hash = AuditChain.recordHash(unhashed);
            rows.add(new AuditChain.Row(unhashed.id(), unhashed.created(), unhashed.action(),
                    unhashed.actor(), unhashed.role(), unhashed.jobId(), unhashed.topic(),
                    unhashed.outcome(), unhashed.message(), unhashed.remoteIp(),
                    unhashed.userAgent(), unhashed.durationMs(), unhashed.metadata(), prev, hash,
                    "k-test"));
            prev = hash;
        }
        return rows;
    }

    private static AuditChain.Row legacy(String id) {
        return new AuditChain.Row(id, 1L, "LIST", "legacy-user", "viewer", null, null, "OK",
                "written before the chain existed", "127.0.0.1", "junit", 3L, Map.of(), null, null,
                null);
    }

    private static AuditChain.Row row(String id, long created, String action,
                                      Map<String, String> metadata) {
        return row(id, created, action, metadata, "admin");
    }

    private static AuditChain.Row row(String id, long created, String action,
                                      Map<String, String> metadata, String actor) {
        return new AuditChain.Row(id, created, action, actor, "admin", "job-1", "com/acme/import",
                "OK", "message", "127.0.0.1", "junit", 5L, metadata, AuditChain.GENESIS,
                "existing", "k-test");
    }

    private static Map<String, String> metadata(String... pairs) {
        Map<String, String> map = new LinkedHashMap<>();
        for (int index = 0; index + 1 < pairs.length; index += 2) {
            map.put(pairs[index], pairs[index + 1]);
        }
        return map;
    }
}

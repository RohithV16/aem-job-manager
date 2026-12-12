package io.github.rohithv16.aem.jobmanager.audit;

import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * F7.3: a purge receipt must carry the facts an auditor needs (counts, range, actor, chain head,
 * blocked days) and a hash that is deterministic over exactly those facts.
 */
class PurgeReceiptTest {

    private static final String HEAD = "a".repeat(64);

    @Test
    void theHashIsDeterministicForTheSameReceipt() {
        String first = receiptHash("2026121100000000-abcd1234", 2L, 44L, List.of("2026-09-01"));
        String second = receiptHash("2026121100000000-abcd1234", 2L, 44L, List.of("2026-09-01"));
        assertEquals(first, second);
        assertEquals(64, first.length());
    }

    @Test
    void everyReceiptFieldChangesTheHash() {
        String base = receiptHash("receipt-1", 3L, 10L, List.of());
        assertNotEquals(base, receiptHash("receipt-2", 3L, 10L, List.of()));
        assertNotEquals(base, receiptHash("receipt-1", 4L, 10L, List.of()));
        assertNotEquals(base, receiptHash("receipt-1", 3L, 11L, List.of()));
        assertNotEquals(base, receiptHash("receipt-1", 3L, 10L, List.of("2026-09-01")));
    }

    @Test
    void blockedDaysArePartOfTheHashInOrder() {
        assertNotEquals(receiptHash("receipt-1", 1L, 1L, List.of("2026-09-01", "2026-09-02")),
                receiptHash("receipt-1", 1L, 1L, List.of("2026-09-02", "2026-09-01")));
    }

    @Test
    void theReceiptRecordCarriesEverythingAnAuditorNeeds() {
        JobDtos.PurgeReceipt receipt = new JobDtos.PurgeReceipt("2026121100000000-abcd1234",
                "2026-09-12", "2026-09-11", 2, 44L, "admin", HEAD, 1,
                List.of("2026-09-01"), "2026-12-11T10:00:00Z",
                receiptHash("2026121100000000-abcd1234", 2L, 44L, List.of("2026-09-01")));

        assertEquals(2, receipt.buckets());
        assertEquals(44L, receipt.records());
        assertEquals("admin", receipt.actor());
        assertEquals(HEAD, receipt.chainHead());
        assertEquals(1, receipt.blocked());
        assertEquals(List.of("2026-09-01"), receipt.blockedDays());
        assertTrue(receipt.requestedFrom().compareTo(receipt.purgedTo()) > 0,
                "requestedFrom is the retention boundary; purgedTo is the newest bucket actually removed");
        assertEquals(64, receipt.receiptHash().length());
    }

    @Test
    void aReceiptWithNoDeletedBucketStillHashes() {
        String hash = receiptHash("receipt-empty", 0L, 0L, List.of());
        assertFalse(hash.isBlank());
    }

    private static String receiptHash(String id, long buckets, long records, List<String> blocked) {
        return AuditServiceImpl.receiptHash(id, "2026-09-12", "2026-09-11", (int) buckets, records,
                "admin", HEAD, blocked);
    }
}

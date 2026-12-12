package io.github.rohithv16.aem.jobmanager.audit;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * F7.2: the tamper-evident audit chain.
 *
 * <p><b>What it proves.</b> Each record carries {@code prevHash} (the previous record's hash in the
 * same day bucket) and {@code recordHash} (SHA-256 over the canonical field set plus
 * {@code prevHash}). An edit, insertion, deletion or reorder inside a bucket therefore changes the
 * recomputed hash of at least one record, and verification reports the first index where the stored
 * chain and the recomputed one diverge.</p>
 *
 * <p><b>What it does not prove.</b> The chain is unkeyed. A principal with write access to
 * {@code /var/aem-job-manager/audit} can recompute every hash and produce a self-consistent
 * forgery. The chain detects casual edits, accidental corruption and partial tampering, and it is
 * the input an external anchor (a sealed HMAC with a key the JCR writer does not hold, or a copy
 * shipped to a SIEM) turns into real evidence. That limitation is stated in
 * {@code docs/permissions.md}; it is not papered over here.</p>
 *
 * <p><b>Legacy rows.</b> Rows written before the chain existed have no {@code recordHash}. They are
 * counted as {@code UNCHAINED} and never reported as a break: adding a chain must not retroactively
 * accuse the history it was added to.</p>
 *
 * <p>Everything in this class is pure and deterministic so the hashing contract can be asserted by
 * a unit test rather than inferred from a live repository.</p>
 */
public final class AuditChain {

    /** Version of the canonical field set. A change here invalidates every stored hash. */
    public static final int CANONICAL_VERSION = 1;
    public static final String GENESIS = "";
    public static final String UNCHAINED = "UNCHAINED";

    private static final char SEPARATOR = '\u0001';
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private AuditChain() {
    }

    /**
     * One audit row as the verifier sees it. {@code metadata} is the parsed metadata map; it is
     * canonicalised (sorted keys) so a JCR re-serialisation that reorders keys is not tampering.
     */
    public record Row(String id, long created, String action, String actor, String role,
                      String jobId, String topic, String outcome, String message,
                      String remoteIp, String userAgent, long durationMs,
                      Map<String, String> metadata, String prevHash, String recordHash,
                      String keyId) {

        public boolean chained() {
            return recordHash != null && !recordHash.isBlank();
        }
    }

    /** The first divergence: which row, why, and the two hashes that disagree. */
    public record Break(int index, String id, String reason, String expected, String actual) {
    }

    /**
     * @param status   {@code OK} (every row chained and consistent), {@code BROKEN},
     *                 {@code UNCHAINED_ONLY} (nothing to verify), or {@code EMPTY}.
     * @param chained  rows that carried a hash
     * @param unchained legacy rows with no hash (a prefix, by construction)
     * @param head     the last chained row's hash
     */
    public record Result(String status, int rows, int chained, int unchained, String head,
                         Break firstBreak, boolean sealed, String sealStatus, String keyId,
                         boolean productionKey, List<String> notes) {

        public boolean ok() {
            return "OK".equals(status);
        }
    }

    // --- hashing --------------------------------------------------------------------------------

    /** SHA-256 hex over the canonical field set. Deterministic for the same row. */
    public static String recordHash(Row row) {
        return sha256(canonical(row));
    }

    public static String canonical(Row row) {
        StringBuilder builder = new StringBuilder(512);
        field(builder, "canonical", Integer.toString(CANONICAL_VERSION));
        field(builder, "created", Long.toString(row.created()));
        field(builder, "action", row.action());
        field(builder, "actor", row.actor());
        field(builder, "role", row.role());
        field(builder, "jobId", row.jobId());
        field(builder, "topic", row.topic());
        field(builder, "outcome", row.outcome());
        field(builder, "message", row.message());
        field(builder, "remoteIp", row.remoteIp());
        field(builder, "userAgent", row.userAgent());
        field(builder, "durationMs", Long.toString(Math.max(0, row.durationMs())));
        field(builder, "metadata", canonicalMetadata(row.metadata()));
        field(builder, "prevHash", row.prevHash());
        return builder.toString();
    }

    /** Length-prefixed and sorted, so neither a delimiter inside a value nor key order matters. */
    public static String canonicalMetadata(Map<String, String> metadata) {
        if (metadata == null || metadata.isEmpty()) {
            return "";
        }
        StringBuilder builder = new StringBuilder(256);
        for (Map.Entry<String, String> entry : new TreeMap<>(metadata).entrySet()) {
            field(builder, entry.getKey(), entry.getValue());
        }
        return builder.toString();
    }

    private static void field(StringBuilder builder, String name, String value) {
        String safe = value == null ? "" : value;
        builder.append(name).append('=').append(safe.length()).append(':').append(safe)
                .append(SEPARATOR);
    }

    public static String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return hex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new IllegalStateException("SHA-256 is not available", exception);
        }
    }

    // --- sealing --------------------------------------------------------------------------------

    /**
     * HMAC-SHA256 over the day, record count and head hash. The key belongs to
     * {@link AuditKeyService}; a day sealed with a different key reports a mismatch, and a day with
     * no key at all is {@code UNVERIFIABLE} - never {@code OK}.
     */
    public static String sealHmac(byte[] key, String day, int count, String head) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            String payload = "seal2" + SEPARATOR + day + SEPARATOR + count + SEPARATOR
                    + (head == null ? "" : head);
            return hex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new IllegalStateException("HMAC-SHA256 is not available", exception);
        }
    }

    // --- verification ---------------------------------------------------------------------------

    /**
     * Recomputes the whole chain for one day bucket, in storage order.
     *
     * @param rows       records in name order (the name prefix is the creation timestamp)
     * @param key        the seal key, or null when none is available
     * @param seal       the stored seal, or null when the bucket was not sealed
     */
    public static Result verify(List<Row> rows, byte[] key, Seal seal, boolean productionKey,
                                String keyId) {
        List<String> notes = new ArrayList<>();
        List<Row> ordered = rows == null ? List.of() : rows;
        if (ordered.isEmpty()) {
            return new Result("EMPTY", 0, 0, 0, null, null, seal != null,
                    seal == null ? "UNSEALED" : "UNVERIFIED", keyId, productionKey, notes);
        }
        int chained = 0;
        int unchained = 0;
        boolean chainStarted = false;
        String expectedPrev = GENESIS;
        String head = null;
        Break firstBreak = null;
        for (int index = 0; index < ordered.size(); index++) {
            Row row = ordered.get(index);
            if (!row.chained()) {
                if (chainStarted) {
                    // A row without a hash after the chain began is a removed hash field, not a
                    // legacy row: legacy rows are, by construction, a prefix of the bucket.
                    if (firstBreak == null) {
                        firstBreak = new Break(index, row.id(), "MISSING_RECORD_HASH",
                                expectedPrev, null);
                    }
                    unchained++;
                    continue;
                }
                unchained++;
                continue;
            }
            chainStarted = true;
            chained++;
            String storedPrev = row.prevHash() == null ? GENESIS : row.prevHash();
            if (!storedPrev.equals(expectedPrev)) {
                if (firstBreak == null) {
                    firstBreak = new Break(index, row.id(), "PREV_HASH_MISMATCH",
                            expectedPrev, storedPrev);
                }
                // Keep walking with the stored value so a later, deeper break is still computable.
            }
            String expected = recordHash(new Row(row.id(), row.created(), row.action(), row.actor(),
                    row.role(), row.jobId(), row.topic(), row.outcome(), row.message(),
                    row.remoteIp(), row.userAgent(), row.durationMs(), row.metadata(), storedPrev,
                    row.recordHash(), row.keyId()));
            if (!expected.equals(row.recordHash()) && firstBreak == null) {
                firstBreak = new Break(index, row.id(), "RECORD_HASH_MISMATCH", expected,
                        row.recordHash());
            }
            expectedPrev = row.recordHash();
            head = row.recordHash();
        }
        if (firstBreak != null) {
            return new Result("BROKEN", ordered.size(), chained, unchained, head, firstBreak,
                    seal != null, "UNVERIFIED", keyId, productionKey, notes);
        }
        if (chained == 0) {
            notes.add(unchained + " row(s) predate the chain and carry no hash; they are counted as "
                    + "UNCHAINED, not as tampering.");
            return new Result("UNCHAINED_ONLY", ordered.size(), 0, unchained, null, null,
                    seal != null, seal == null ? "UNSEALED" : "UNVERIFIED", keyId, productionKey,
                    notes);
        }
        String sealStatus = "UNSEALED";
        if (seal != null) {
            if (key == null || key.length == 0) {
                // The honest answer: this build cannot check the seal, so it must not claim OK.
                sealStatus = "UNVERIFIABLE";
                notes.add("A seal exists for this bucket but no audit key is available, so the seal "
                        + "cannot be verified. Chain hashes were verified; the seal was not.");
                return new Result("UNVERIFIABLE", ordered.size(), chained, unchained, head, null,
                        true, sealStatus, keyId, productionKey, notes);
            }
            String expected = sealHmac(key, seal.day(), seal.count(), seal.head());
            if (!expected.equals(seal.hmac())) {
                firstBreak = new Break(-1, "seal", "SEAL_MISMATCH", expected, seal.hmac());
                return new Result("BROKEN", ordered.size(), chained, unchained, head, firstBreak,
                        true, "MISMATCH", keyId, productionKey, notes);
            }
            // A seal covers the first N chained records. Appending after the seal is legitimate
            // (the seal was written at a point in time); losing records is not.
            List<String> hashes = new ArrayList<>();
            for (Row row : ordered) {
                if (row.chained()) {
                    hashes.add(row.recordHash());
                }
            }
            if (seal.count() > hashes.size()) {
                firstBreak = new Break(-1, "seal", "SEALED_RECORDS_MISSING",
                        Integer.toString(hashes.size()), Integer.toString(seal.count()));
                return new Result("BROKEN", ordered.size(), chained, unchained, head, firstBreak,
                        true, "MISMATCH", keyId, productionKey, notes);
            }
            String headAtSeal = hashes.get(Math.max(0, seal.count() - 1));
            if (seal.head() != null && !seal.head().equals(headAtSeal)) {
                firstBreak = new Break(-1, "seal", "SEAL_HEAD_MISMATCH", headAtSeal, seal.head());
                return new Result("BROKEN", ordered.size(), chained, unchained, head, firstBreak,
                        true, "MISMATCH", keyId, productionKey, notes);
            }
            sealStatus = productionKey ? "SEALED" : "SEALED_DEV_KEY";
            if (seal.count() < hashes.size()) {
                sealStatus = "SEALED_PREFIX";
                notes.add("The seal covers the first " + seal.count() + " of " + hashes.size()
                        + " chained record(s); " + (hashes.size() - seal.count())
                        + " record(s) were written after the seal and are covered by the chain but "
                        + "not by that seal.");
            }
            if (!productionKey) {
                notes.add("The seal was written with a generated development key. It detects edits "
                        + "inside this repository; it is not an external anchor.");
            }
            if (unchained > 0) {
                notes.add(unchained + " row(s) predate the chain and are counted as UNCHAINED.");
            }
            return new Result("OK", ordered.size(), chained, unchained, head, null, true,
                    sealStatus, keyId, productionKey, notes);
        }
        if (unchained > 0) {
            notes.add(unchained + " row(s) predate the chain and are counted as UNCHAINED.");
        }
        return new Result("OK", ordered.size(), chained, unchained, head, null, false, sealStatus,
                keyId, productionKey, notes);
    }

    /** A stored seal node. {@code day} is {@code yyyy-MM-dd}. */
    public record Seal(String day, int count, String head, String hmac, String keyId,
                       String sealedAt) {
    }

    /** The truncated head for a dashboard/CSV column: never a misleading short prefix alone. */
    public static String shortHash(String hash) {
        if (hash == null || hash.isBlank()) {
            return null;
        }
        return hash.length() <= 12 ? hash : hash.substring(0, 12);
    }

    static String hex(byte[] bytes) {
        char[] out = new char[bytes.length * 2];
        for (int index = 0; index < bytes.length; index++) {
            int value = bytes[index] & 0xFF;
            out[index * 2] = HEX[value >>> 4];
            out[index * 2 + 1] = HEX[value & 0x0F];
        }
        return new String(out);
    }
}

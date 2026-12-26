package io.github.rohithv16.aem.jobmanager.service.impl;

import io.github.rohithv16.aem.jobmanager.service.JobLineage;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Set;


/**
 * Single registry of the property names this console owns.
 *
 * <p>Every derived job (retry, requeue clone, trigger, quarantine redrive) strips these keys from
 * its source payload before adding its own stamps. Keeping one list here prevents a lineage or
 * recovery stamp from one feature leaking into another feature's job: a clone of a triggered job
 * must not inherit {@code ajm:triggerRequestId}, and a redrive must not inherit
 * {@code ajm:requeueClaim}.</p>
 */
public final class AjmProperties {

    /** Written on triggered jobs so a lost completion write can recover the created id. */
    public static final String KEY_TRIGGER_REQUEST_ID = "ajm:triggerRequestId";
    public static final String KEY_TRIGGER_FINGERPRINT = "ajm:triggerFingerprint";

    /** Written on redriven jobs so a lost completion write can recover the created id. */
    public static final String KEY_REDRIVE_REQUEST_ID = "ajm:redriveRequestId";
    public static final String KEY_REDRIVE_QUARANTINE_ID = "ajm:redriveQuarantineId";

    /** Deterministic key stamped on every requeue clone, derived from the source job id. */
    public static final String KEY_REQUEUE_CLAIM = "ajm:requeueClaim";

            /** Platform-owned prefixes that no operator or derived-job payload may carry. */
    private static final Set<String> PLATFORM_PREFIXES =
            Set.of("event.job.", "slingevent:", "sling:", "jcr:", "rep:");

            /** Console-internal stamps, stripped from every derived job's copied properties. */
    public static final Set<String> CONSOLE_INTERNAL_KEYS = Set.of(
            JobLineage.REQUEUED_FROM,
            JobLineage.REQUEUED_BY,
            JobLineage.REQUEUED_AT,
            JobLineage.ROOT_JOB_ID,
            KEY_TRIGGER_REQUEST_ID,
            KEY_TRIGGER_FINGERPRINT,
            KEY_REDRIVE_REQUEST_ID,
            KEY_REDRIVE_QUARANTINE_ID,
            KEY_REQUEUE_CLAIM);

    private AjmProperties() {
    }

        /** True for a platform-owned prefix or any console-internal lineage/recovery stamp. */
    public static boolean isPlatformKey(String name) {
        if (name == null || name.isBlank()) {
            return false;
        }
        if (CONSOLE_INTERNAL_KEYS.contains(name)) {
            return true;
        }
        for (String prefix : PLATFORM_PREFIXES) {
            if (name.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

        /** True only for the console's own stamps (not for Sling/JCR platform prefixes). */
    public static boolean isConsoleInternal(String name) {
        return name != null && CONSOLE_INTERNAL_KEYS.contains(name);
    }


    /**
     * Path-safe, deterministic claim key for one source job id. Both the JCR requeue claim node
     * and the created clone carry this key, so recovery can correlate them without a bounded scan.
     */
    public static String requeueClaimKey(String sourceJobId) {
        String seed = sourceJobId == null ? "" : sourceJobId;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(seed.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder("requeue-");
            for (byte value : digest) {
                hex.append(Character.forDigit((value >> 4) & 0xF, 16));
                hex.append(Character.forDigit(value & 0xF, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException exception) {
            // SHA-256 is required of every Java runtime; a deterministic non-crypto fallback
        // keeps the claim functional if a stripped runtime ever lacks it.
            return "requeue-" + Integer.toHexString(seed.hashCode());
        }
    }
}

package io.github.rohithv16.aem.jobmanager.util;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Groups identical failures so an operator sees one issue row with a count instead of twenty copies
 * Of the same stack trace.
 *
 * <p>A fingerprint is {@code topic + exception class + normalised message + queue}. The message is
 * normalised before hashing because the useful signal is the shape of the failure, not the id or
 * timestamp it happened to mention: two "Asset 12345 not found" lines are the same bug.</p>
 *
 * <p>The hash is truncated to 12 hex characters. It is an identifier, not a security boundary -
 * topic and message are never reversed out of it.</p>
 */
public final class FailureFingerprint {

    private static final Pattern EXCEPTION = Pattern.compile(
            // Bounded on purpose: a nested (X+\\.)+ over an unbounded class is the shape that
            // overflows the matcher's stack on a long, non-matching message.
            "(?:^|[\\s:(])((?:[A-Za-z_$][\\w$]{0,60}\\.){1,10}[A-Za-z_$][\\w$]{0,60}"
                    + "(?:Exception|Error|Throwable))");
    /** UUIDs, long hex ids and standalone numbers all collapse to one placeholder. */
    private static final Pattern UUID = Pattern.compile(
            "\\b[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}\\b");
    /** Bounded to the characters a timestamp or counter can contain; no nested quantifiers. */
    private static final Pattern NUMBER = Pattern.compile("(?<![\\w.])\\d[\\d._:-]{0,40}(?![\\w.])");
    /** Same fix: one bounded segment repeated a bounded number of times, never (X+)+. */
    private static final Pattern CONTENT_PATH =
            Pattern.compile("/content(?:/[^\\s,;:]{1,200}){1,20}");
    private static final Pattern ISO = Pattern.compile(
            "\\b\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(?:\\.\\d+)?(?:Z|[+-]\\d{2}:\\d{2})?\\b");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    private FailureFingerprint() {
    }

    public static String of(String topic, String queue, String resultMessage) {
        // Fingerprint the redacted message, never the raw one: hashing raw secrets would let a
        // caller probe credential values through the group fingerprint. Redacting here also covers
        // every caller that did not remember to scrub the message first.
        String redacted = JobMapper.redactText(resultMessage);
        String exceptionClass = exceptionClass(redacted);
        String normalised = normalise(redacted);
        // Canonical JSON, not a `|` join: an attacker-controlled `|` in a message or topic must
            // not be able to shift field boundaries and collide two distinct failures.
        try {
            String canonical = Json.MAPPER.writeValueAsString(
                    java.util.List.of(topic, exceptionClass, normalised, queue));
            return hash(canonical);
        } catch (Exception exception) {
            return hash(java.util.List.of(topic, exceptionClass, normalised, queue).toString());
    }
    }

    /**
     * The exception type named in a result message or stack, or an empty string. This is taken from
     * the message because the Sling Job API does not expose the thrown class itself.
     */
    public static String exceptionClass(String message) {
        if (message == null || message.isBlank()) {
            return "";
        }
        Matcher matcher = EXCEPTION.matcher(message);
        String best = "";
        while (matcher.find()) {
            String candidate = matcher.group(1);
            // Prefer the most specific (longest) match: java.io.IOException beats IOException.
            if (candidate.length() > best.length()) {
                best = candidate;
            }
        }
        return best;
    }

    /**
     * Strips the parts of a message that change on every failure: timestamps, UUIDs, content paths
     * and numbers. Everything else, including words and punctuation, is preserved (lower-cased) so
     * two genuinely different messages do not collide.
     */
    public static String normalise(String message) {
        if (message == null || message.isBlank()) {
            return "";
        }
        String value = message;
        value = ISO.matcher(value).replaceAll("<ts>");
        value = UUID.matcher(value).replaceAll("<id>");
        value = CONTENT_PATH.matcher(value).replaceAll("<path>");
        value = NUMBER.matcher(value).replaceAll("#");
        value = WHITESPACE.matcher(value).replaceAll(" ").trim();
        if (value.length() > 400) {
            value = value.substring(0, 400);
        }
        return value.toLowerCase(Locale.ROOT);
    }

    /** 12 lowercase hex characters of. */
    public static String hash(String canonical) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(12);
            for (byte b : digest) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16));
                hex.append(Character.forDigit(b & 0xF, 16));
                if (hex.length() >= 12) {
                    break;
                }
            }
            return hex.substring(0, 12);
        } catch (Exception exception) {
            // Keep the documented 12-hex shape even on the impossible JDK digest failure.
            return String.format(Locale.ROOT, "%012x", canonical.hashCode() & 0xffffffffL);
        }
    }
}

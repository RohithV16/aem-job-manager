package io.github.rohithv16.aem.jobmanager.util;

import com.fasterxml.jackson.core.type.TypeReference;
import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.service.JobQuery;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Opaque keyset cursor for the job list.
 *
 * <p>Offset pagination shifts when the underlying window mutates: a job that appears while the
 * operator is on page 2 pushes every later row down, so the next page repeats a job and skips
 * another. A keyset cursor records the sort key and job id of the last row on the page and the scan
 * seeks past it, so a mutation can only add or remove rows, never shift the page.</p>
 *
 * <p>The token also carries a hash of the filters and sort. A cursor from a different query is not
 * silently applied to this one - that is exactly how a page appears to skip jobs - it is reported as
 * {@code cursorExpired} and the response restarts at the top.</p>
 *
 * <p>The token is base64url of a compact JSON object, not encrypted: it contains no payload, only a
 * sort key (a timestamp or a label) and a job id. A hostile cursor cannot widen a query, because the
 * filters are always those of the request, and the hash only decides whether the cursor applies.</p>
 */
public final class CursorCodec {

    private static final int VERSION = 3;
    /** A cursor older than this is refused: the scan it pointed into has long been recycled. */
    static final long MAX_AGE_MS = 60 * 60 * 1000L;

    private CursorCodec() {
    }

    /** Decoded cursor. {@code key} is null for a job whose sort value is null (unreadable created). */
    public record Decoded(String sort, String order, String key, String jobId, long asOf,
                          String filters, boolean expired) {
    }

    public static String encode(JobQuery query, String sortKey, String jobId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("v", VERSION);
        body.put("s", query.sort().toLowerCase(Locale.ROOT));
        body.put("o", query.order().toLowerCase(Locale.ROOT));
        body.put("k", sortKey);
        body.put("id", jobId);
        body.put("t", System.currentTimeMillis());
        body.put("f", filterSignature(query));
        try {
            byte[] json = Json.MAPPER.writeValueAsBytes(body);
            return Base64.getUrlEncoder().withoutPadding().encodeToString(json);
        } catch (Exception exception) {
            throw new IllegalStateException("Unable to encode the list cursor", exception);
        }
    }

    /**
     * @throws ApiException 400 for a token that is not ours, or for an integer offset. An integer
     *                      is refused loudly rather than reinterpreted as a job id.
     */
    public static Decoded decode(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        String value = token.trim();
        if (value.matches("^-?\\d+$")) {
            throw ApiException.badRequest("Integer offsets are not supported. "
                    + "Pass the nextCursorToken from the previous page instead.");
        }
        Map<String, Object> body;
        try {
            byte[] json = Base64.getUrlDecoder().decode(pad(value));
            body = Json.MAPPER.readValue(json, new TypeReference<Map<String, Object>>() { });
        } catch (RuntimeException | java.io.IOException exception) {
            throw ApiException.badRequest("The cursor is not valid. Reload the list to start again.");
        }
        if (body == null || !(body.get("v") instanceof Number version) || version.intValue() != VERSION) {
            throw ApiException.badRequest("The cursor is not valid. Reload the list to start again.");
        }
        String sort = text(body.get("s"));
        String order = text(body.get("o"));
        String jobId = text(body.get("id"));
        if (sort == null || order == null || jobId == null) {
            throw ApiException.badRequest("The cursor is incomplete. Reload the list to start again.");
        }
        long asOf = body.get("t") instanceof Number time ? time.longValue() : 0L;
        boolean expired = asOf <= 0 || System.currentTimeMillis() - asOf > MAX_AGE_MS;
        return new Decoded(sort, order, text(body.get("k")), jobId, asOf, text(body.get("f")), expired);
    }

    /** True when the cursor was minted for exactly this filter and sort combination. */
    public static boolean sameQuery(Decoded cursor, JobQuery query) {
        return cursor != null && !cursor.expired()
                && cursor.sort().equals(query.sort().toLowerCase(Locale.ROOT))
                && cursor.order().equals(query.order().toLowerCase(Locale.ROOT))
                && java.util.Objects.equals(cursor.filters(), filterSignature(query));
    }

    /**
     * A stable hash of everything that changes which rows are in the window or their order. The
     * limit and the cursor itself are deliberately excluded.
     */
    public static String filterSignature(JobQuery query) {
        // Canonical JSON (sorted map keys) escapes every delimiter, so no "|" or "," injection can
        // make two different filters sign identically; SHA-256 avoids 32-bit hash collisions.
        Map<String, Object> canonical = new LinkedHashMap<>();
        canonical.put("scope", query.scope());
        canonical.put("topics", new TreeMap<>(unique(query.topics())));
        canonical.put("states", new TreeMap<>(unique(query.states())));
        canonical.put("rawStates", new TreeMap<>(unique(query.rawStates())));
        canonical.put("queue", query.queue());
        canonical.put("search", query.search());
        // Relative windows resolve their start again on every request, so a rolling "last 24
        // hours" can never match an exact instant from an earlier page. The keyset seek only needs
        // the sort key and job id to stay valid as rows enter or leave the window.
        canonical.put("group", query.group());
        canonical.put("fingerprint", query.fingerprint());
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(Json.MAPPER.writeValueAsBytes(canonical));
            StringBuilder hex = new StringBuilder(16);
            for (int index = 0; index < 8; index++) {
                int value = digest[index] & 0xff;
                hex.append(Character.forDigit(value >>> 4, 16))
                        .append(Character.forDigit(value & 0x0f, 16));
            }
            return hex.toString();
        } catch (Exception exception) {
            throw new IllegalStateException("Unable to sign the list cursor", exception);
        }
    }

    private static Map<String, String> unique(Set<String> values) {
        Map<String, String> map = new LinkedHashMap<>();
        values.forEach(value -> map.put(value, value));
        return map;
    }

    private static String pad(String value) {
        int remainder = value.length() % 4;
        return remainder == 0 ? value : value + "=".repeat(4 - remainder);
    }

    private static String text(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value);
        return text.isBlank() ? null : text;
    }

    /** The {@code asOf} instant for a decoded cursor, or null. */
    public static Instant asOf(Decoded cursor) {
        return cursor == null || cursor.asOf() <= 0 ? null : Instant.ofEpochMilli(cursor.asOf());
    }

    /** Test/debug helper: the plain body of a token. */
    static Map<String, Object> peek(String token) {
        try {
            byte[] decoded = Base64.getUrlDecoder().decode(pad(token.trim()));
            return Json.MAPPER.readValue(decoded, new TypeReference<Map<String, Object>>() { });
        } catch (Exception exception) {
            return Map.of();
        }
    }

    static String describe(Decoded cursor) {
        if (cursor == null) {
            return "no cursor";
        }
        return cursor.sort() + " " + cursor.order() + " after " + (cursor.key() == null ? "null" : cursor.key())
                + "/" + cursor.jobId() + " as of " + Instant.ofEpochMilli(cursor.asOf());
    }

    static byte[] utf8(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }
}

package io.github.rohithv16.aem.jobmanager.service;

import java.time.Instant;
import java.util.Set;

/**
 * Normalized list query. All fields are optional; the service applies configured defaults.
 *
 * <p>{@code cursor} is the opaque keyset token from the previous page (F2.3), never an offset;
 * {@code group}/{@code fingerprint} are F2.4's failure clustering selectors.</p>
 */
public record JobQuery(String scope, Set<String> topics, Set<String> states, Set<String> rawStates,
                       String queue,
                       String search, Instant from, Instant to, int limit, String cursor,
                       String sort, String order, boolean includeDetails, String group,
                       String fingerprint) {

    public JobQuery {
        topics = copySet(topics);
        states = copySet(states);
        rawStates = copySet(rawStates);
        scope = normalizeScope(scope);
        search = normalizeSearch(search);
        sort = normalizeDefault(sort, "created");
        order = normalizeDefault(order, "desc");
        limit = Math.max(1, limit);
        cursor = normalizeOptional(cursor);
        group = normalizeOptional(group);
        fingerprint = normalizeOptional(fingerprint);
    }

    private static Set<String> copySet(Set<String> values) {
        return values == null ? Set.of() : Set.copyOf(values);
    }

    private static String normalizeScope(String value) {
        return value == null || value.isBlank() ? "custom" : value.trim();
    }

    private static String normalizeSearch(String value) {
        return value == null ? "" : value.trim();
    }

    private static String normalizeDefault(String value, String defaultValue) {
        return value == null || value.isBlank() ? defaultValue : value.trim();
    }

    private static String normalizeOptional(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    /** Backwards-compatible shape for callers that predate grouping. */
    public JobQuery(String scope, Set<String> topics, Set<String> states, Set<String> rawStates,
                    String queue, String search, Instant from, Instant to, int limit,
                    String cursor, String sort, String order, boolean includeDetails) {
        this(scope, topics, states, rawStates, queue, search, from, to, limit, cursor, sort,
                order, includeDetails, null, null);
    }

    /** The id of a {@code scope=site:<id>} filter, or null when the scope is not site-scoped. */
    public String siteScope() {
        String value = scope == null ? "" : scope.trim();
        return value.toLowerCase(java.util.Locale.ROOT).startsWith("site:")
                ? value.substring("site:".length()).trim() : null;
    }

    public boolean grouping() {
        return "fingerprint".equalsIgnoreCase(group);
    }
}

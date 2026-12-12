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
                       String vendor, String queue,
                       String search, Instant from, Instant to, int limit, String cursor,
                       String sort, String order, boolean includeDetails, String group,
                       String fingerprint) {

    public JobQuery {
        topics = topics == null ? Set.of() : Set.copyOf(topics);
        states = states == null ? Set.of() : Set.copyOf(states);
        rawStates = rawStates == null ? Set.of() : Set.copyOf(rawStates);
        scope = scope == null || scope.isBlank() ? "custom" : scope.trim();
        search = search == null ? "" : search.trim();
        sort = sort == null || sort.isBlank() ? "created" : sort.trim();
        order = order == null || order.isBlank() ? "desc" : order.trim();
        limit = Math.max(1, limit);
        cursor = cursor == null || cursor.isBlank() ? null : cursor.trim();
        group = group == null || group.isBlank() ? null : group.trim();
        fingerprint = fingerprint == null || fingerprint.isBlank() ? null : fingerprint.trim();
    }

    /** Backwards-compatible shape for callers that predate grouping. */
    public JobQuery(String scope, Set<String> topics, Set<String> states, Set<String> rawStates,
                    String vendor, String queue, String search, Instant from, Instant to, int limit,
                    String cursor, String sort, String order, boolean includeDetails) {
        this(scope, topics, states, rawStates, vendor, queue, search, from, to, limit, cursor, sort,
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

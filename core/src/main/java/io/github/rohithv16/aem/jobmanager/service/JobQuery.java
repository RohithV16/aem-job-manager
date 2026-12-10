package io.github.rohithv16.aem.jobmanager.service;

import java.time.Instant;
import java.util.Set;

/**
 * Normalized list query. All fields are optional; the service applies configured defaults.
 */
public record JobQuery(String scope, Set<String> topics, Set<String> states, String vendor, String queue,
                       String search, Instant from, Instant to, int limit, int cursor,
                       String sort, String order, boolean includeDetails) {

    public JobQuery {
        topics = topics == null ? Set.of() : Set.copyOf(topics);
        states = states == null ? Set.of() : Set.copyOf(states);
        scope = scope == null || scope.isBlank() ? "custom" : scope.trim();
        search = search == null ? "" : search.trim();
        sort = sort == null || sort.isBlank() ? "created" : sort.trim();
        order = order == null || order.isBlank() ? "desc" : order.trim();
        limit = Math.max(1, limit);
        cursor = Math.max(0, cursor);
    }
}

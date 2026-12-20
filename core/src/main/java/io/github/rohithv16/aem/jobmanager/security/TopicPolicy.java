package io.github.rohithv16.aem.jobmanager.security;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Topic-scoped operator permissions.
 *
 * <p>The returned list is what the caller may operate on: {@code null} means "no restriction"
 * (nothing configured, or the caller is an administrator), an empty list means "this operator is
 * scoped to prefixes that do not exist" — which denies everything rather than allowing
 * everything.</p>
 *
 * <p>Matching is on the Sling topic and is prefix-shaped, not glob-shaped: {@code com/acme} covers
 * {@code com/acme} and {@code com/acme/import}, and nothing else. A customer whose topic taxonomy is
 * not prefix-structured configures one entry per exact topic. Prefixes are compared after the
 * separator so {@code com/acme} never matches {@code com/acmex/import}.</p>
 *
 * <p>This class answers "which prefixes" and "does this topic match them". The authorization
 * decision itself stays in {@code JobActionPolicy}, which is the only place a write is refused.</p>
 */
@Component(service = TopicPolicy.class, immediate = true)
public class TopicPolicy {

    @Reference
    private JobManagerSettings settings;

    /** For the DS lifecycle; tests use {@link #TopicPolicy(JobManagerSettings)}. */
    public TopicPolicy() {
    }

    TopicPolicy(JobManagerSettings settings) {
        this.settings = settings;
    }

    /**
     * Prefixes this caller may operate on, or null when unrestricted.
     *
     * @param role   the caller's role; {@link Role#ADMIN} and above are never scoped
     * @param groups the caller's direct and inherited group ids; null behaves as "no groups", which
     *               denies rather than widens when rules are configured
     */
    public List<String> prefixesFor(Role role, Set<String> groups) {
        return resolvePrefixes(role, groups).orElse(null);
    }

    private Optional<List<String>> resolvePrefixes(Role role, Set<String> groups) {
        Map<String, Set<String>> rules = settings == null ? null : settings.topicOperatorGroups();
        if (role != null && role.atLeast(Role.ADMIN)) {
            return Optional.empty();
        }
        if (rules == null || rules.isEmpty()) {
            if (settings != null && settings.topicOperatorGroupsConfigured()) {
                // Non-blank rules were configured but none parsed: fail closed.
                return Optional.of(List.of());
            }
            return Optional.empty();
        }
        if (groups == null || groups.isEmpty()) {
            // Rules exist and we could not read the caller's groups: nothing is in scope.
            return Optional.of(List.of());
        }
        List<String> prefixes = matchingPrefixes(rules, groups);
        return Optional.of(List.copyOf(prefixes));
    }

    private static List<String> matchingPrefixes(Map<String, Set<String>> rules,
                                                  Set<String> groups) {
        List<String> prefixes = new ArrayList<>();
        for (Map.Entry<String, Set<String>> rule : rules.entrySet()) {
            if (ruleMatches(rule.getValue(), groups)) {
                prefixes.add(rule.getKey());
            }
        }
        return prefixes;
    }

    private static boolean ruleMatches(Set<String> groups, Set<String> memberGroups) {
        if (groups == null) {
            return false;
        }
        for (String group : groups) {
            // JCR authorizable ids are case-sensitive; compare the exact configured spelling.
            if (group != null && memberGroups.contains(group)) {
                return true;
            }
        }
        return false;
    }

    /** Whether {@code topic} is inside the scope. A null prefix list allows everything. */
    public static boolean allows(List<String> prefixes, String topic) {
        if (prefixes == null) {
            return true;
        }
        if (topic == null) {
            // No topic is not evidence of a permitted topic.
            return false;
        }
        for (String prefix : prefixes) {
            if (prefix != null && !prefix.isEmpty()) {
                // A configured entry may carry trailing separators; strip all of them so
                // "com/acme//" and "com/acme" are the same rule.
                String base = prefix;
                while (base.endsWith("/")) {
                    base = base.substring(0, base.length() - 1);
                }
                if (!base.isEmpty() && (topic.equals(base) || topic.startsWith(base + "/"))) {
                    return true;
                }
            }
        }
        return false;
    }
}

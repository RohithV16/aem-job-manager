package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.util.TopicLabels;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * F5.6: who owns a topic.
 *
 * <p>Rules live under {@code /conf/aem-job-manager/ownership/<site>} with a
 * {@code topicPatterns} multi-value property. Resolution is deterministic: the longest literal
 * prefix wins, then the pattern with fewer wildcards, then the pattern string itself, so two
 * operators asking about the same topic always get the same owner. A tie at the same specificity
 * is a configuration conflict and is reported by the readiness doctor.</p>
 *
 * <p>The registry is annotation only. It never grants or denies an action; {@link
 * io.github.rohithv16.aem.jobmanager.api.support.JobActionPolicy} remains the single write gate.</p>
 */
public interface OwnershipRegistry {

    public static final String ROOT = "/conf/aem-job-manager/ownership";

    public record Rule(String site, String owner, String contact, String businessUnit,
                       String costCenter, int slaMinutes, List<String> patterns) {
    }

    /** @param platform true for the fallback that owns out-of-the-box Sling topics */
    public record Ownership(String site, String owner, String contact, String businessUnit,
                            String costCenter, int slaMinutes, String matchedPattern,
                            boolean platform) {
    }

    public static final Ownership PLATFORM =
            new Ownership("platform", "Platform", "", "", "", 0, null, true);

    List<Rule> rules();

    /**
     * @param custom whether the topic is an application topic. An unowned out-of-the-box topic
     *               belongs to Platform; an unowned application topic belongs to nobody, which is
     *               a different answer ("no owner configured") from "Platform owns it".
     */
    Ownership forTopic(String topic, boolean custom);

    /** Patterns that resolve to two different sites with the same precedence. */
    List<String> conflicts();

    /**
     * M6: patterns the matcher cannot evaluate. {@link TopicLabels#matches} supports an exact
     * topic or a trailing {@code *}; {@code com/acme/*} is fine, {@code com/acme/*&#47;job} is not.
     */
    List<String> unsupportedPatterns();

    /** Pure fallback, so "an unowned OOTB topic belongs to Platform" is testable. */
    public static Ownership orPlatform(Ownership resolved, boolean custom) {
        if (resolved != null) {
            return resolved;
        }
        return custom ? null : PLATFORM;
    }

    /** Pure resolution, so precedence is testable without a repository. */
    public static Ownership resolve(List<Rule> rules, String topic) {
        Rule best = best(rules, topic);
        if (best == null) {
            return null;
        }
        String matched = null;
        int bestLength = -1;
        for (String pattern : best.patterns()) {
            if (TopicLabels.matches(pattern, topic) && specificity(pattern) > bestLength) {
                matched = pattern;
                bestLength = specificity(pattern);
            }
        }
        return new Ownership(best.site(), best.owner(), best.contact(), best.businessUnit(),
                best.costCenter(), best.slaMinutes(), matched, false);
    }

    /** Longest literal prefix; then fewest wildcards; then the pattern string. */
    public static Rule best(List<Rule> rules, String topic) {
        Rule best = null;
        int bestScore = -1;
        String bestPattern = null;
        for (Rule rule : rules) {
            for (String pattern : rule.patterns()) {
                if (!TopicLabels.matches(pattern, topic)) {
                    continue;
                }
                int score = specificity(pattern);
                String key = rule.site() + "|" + pattern;
                if (score > bestScore || (score == bestScore && bestPattern != null
                        && key.compareTo(bestPattern) < 0)) {
                    best = rule;
                    bestScore = score;
                    bestPattern = key;
                }
            }
        }
        return best;
    }

    /**
     * Characters before the wildcard: a longer literal prefix is more specific, and an exact
     * pattern beats a wildcard with the same literal prefix (for topic {@code com/acme/sync},
     * {@code com/acme/sync} wins over {@code com/acme/sync*}).
     */
    public static int specificity(String pattern) {
        if (pattern == null) {
            return -1;
        }
        String cleaned = pattern.trim();
        int star = cleaned.indexOf('*');
        return star < 0 ? cleaned.length() * 2 + 1 : star * 2;
    }

    /** Pure, so "a nested hierarchy is legal in both orders" is a unit test. */
    public static List<String> conflicts(List<Rule> rules) {
        Set<String> conflicts = new LinkedHashSet<>();
        for (int i = 0; i < rules.size(); i++) {
            for (int j = i + 1; j < rules.size(); j++) {
                addRuleConflicts(conflicts, rules.get(i), rules.get(j));
            }
        }
        return List.copyOf(conflicts);
    }

    private static void addRuleConflicts(Set<String> conflicts, Rule left, Rule right) {
        if (left.site().equals(right.site())) {
            return;
        }
        for (String pattern : left.patterns()) {
            for (String other : right.patterns()) {
                // H1: a nested prefix (site/* + site/payroll/*) is the documented
                // hierarchy, not a conflict — the longest prefix wins deterministically.
                // Only two claims of EQUAL specificity can be ambiguous.
                if (patternsConflict(pattern, other)) {
                    conflicts.add(pattern + " (" + left.site() + ") vs " + other
                            + " (" + right.site() + ")");
                }
            }
        }
    }

    private static boolean patternsConflict(String pattern, String other) {
        return pattern.equals(other)
                || (specificity(pattern) == specificity(other) && overlapping(pattern, other));
    }

    public static List<String> unsupportedPatterns(List<Rule> rules) {
        Set<String> unsupported = new LinkedHashSet<>();
        for (Rule rule : rules) {
            for (String pattern : rule.patterns()) {
                if (!TopicLabels.isSupportedPattern(pattern)) {
                    unsupported.add(pattern + " (" + rule.site() + ")");
                }
            }
        }
        return List.copyOf(unsupported);
    }

    public static boolean overlapping(String left, String right) {
        if (left.equals(right)) {
            return true;
        }
        String a = left.endsWith("*") ? left.substring(0, left.length() - 1) : left;
        String b = right.endsWith("*") ? right.substring(0, right.length() - 1) : right;
        if (!left.endsWith("*") && !right.endsWith("*")) {
            return false;
        }
        return a.startsWith(b) || b.startsWith(a);
    }
}

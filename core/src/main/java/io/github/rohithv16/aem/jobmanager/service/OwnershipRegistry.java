package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.util.TopicLabels;
import org.apache.sling.api.resource.Resource;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.apache.sling.api.resource.ValueMap;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Comparator;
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
 * io.github.rohithv16.aem.jobmanager.api.JobActionPolicy} remains the single write gate.</p>
 */
@Component(service = OwnershipRegistry.class, immediate = true)
public class OwnershipRegistry {

    private static final Logger LOG = LoggerFactory.getLogger(OwnershipRegistry.class);

    public static final String ROOT = "/conf/aem-job-manager/ownership";
    private static final long SNAPSHOT_MS = 30_000L;

    @Reference
    private JobManagerSettings settings;

    @Reference
    private ResourceResolverFactory resolverFactory;

    private volatile List<Rule> snapshot = List.of();
    private volatile long snapshotAt;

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

    public List<Rule> rules() {
        long now = System.currentTimeMillis();
        if (snapshotAt != 0 && now - snapshotAt < SNAPSHOT_MS) {
            return snapshot;
        }
        List<Rule> loaded = List.of();
        try (ResourceResolver resolver = ServiceResolvers.open(resolverFactory, settings.readSubservice())) {
            if (resolver != null) {
                loaded = load(resolver);
            }
        } catch (RuntimeException exception) {
            LOG.debug("Unable to read ownership rules", exception);
        }
        snapshot = loaded;
        snapshotAt = now;
        return loaded;
    }

    /**
     * @param custom whether the topic is an application topic. An unowned out-of-the-box topic
     *               belongs to Platform; an unowned application topic belongs to nobody, which is
     *               a different answer ("no owner configured") from "Platform owns it".
     */
    public Ownership forTopic(String topic, boolean custom) {
        return orPlatform(resolve(rules(), topic), custom);
    }

    /** Pure fallback, so "an unowned OOTB topic belongs to Platform" is testable. */
    static Ownership orPlatform(Ownership resolved, boolean custom) {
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
    static Rule best(List<Rule> rules, String topic) {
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

    /** Characters before the wildcard: a longer literal prefix is more specific. */
    static int specificity(String pattern) {
        if (pattern == null) {
            return -1;
        }
        String cleaned = pattern.trim();
        int star = cleaned.indexOf('*');
        return star < 0 ? cleaned.length() * 2 : star * 2 + 1;
    }

    /** Patterns that resolve to two different sites with the same precedence. */
    public List<String> conflicts() {
        return conflicts(rules());
    }

    /** Pure, so "a nested hierarchy is legal in both orders" is a unit test. */
    static List<String> conflicts(List<Rule> rules) {
        Set<String> conflicts = new LinkedHashSet<>();
        for (int i = 0; i < rules.size(); i++) {
            for (int j = i + 1; j < rules.size(); j++) {
                Rule left = rules.get(i);
                Rule right = rules.get(j);
                if (left.site().equals(right.site())) {
                    continue;
                }
                for (String pattern : left.patterns()) {
                    for (String other : right.patterns()) {
                        // H1: a nested prefix (site/* + site/payroll/*) is the documented
                        // hierarchy, not a conflict — the longest prefix wins deterministically.
                        // Only two claims of EQUAL specificity can be ambiguous.
                        if (pattern.equals(other)
                                || (specificity(pattern) == specificity(other) && overlapping(pattern, other))) {
                            conflicts.add(pattern + " (" + left.site() + ") vs " + other
                                    + " (" + right.site() + ")");
                        }
                    }
                }
            }
        }
        return List.copyOf(conflicts);
    }

    /**
     * M6: patterns the matcher cannot evaluate. {@link TopicLabels#matches} supports an exact
     * topic or a trailing {@code *}; {@code com/acme/*} is fine, {@code com/acme/*&#47;job} is not.
     */
    public List<String> unsupportedPatterns() {
        return unsupportedPatterns(rules());
    }

    static List<String> unsupportedPatterns(List<Rule> rules) {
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

    static boolean overlapping(String left, String right) {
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

    private List<Rule> load(ResourceResolver resolver) {
        Resource root = resolver.getResource(ROOT);
        if (root == null) {
            return List.of();
        }
        List<Rule> rules = new ArrayList<>();
        for (Resource child : root.getChildren()) {
            if (child.getName().startsWith("sling:") || child.getName().startsWith("rep:")) {
                continue;
            }
            ValueMap values = child.getValueMap();
            List<String> patterns = patterns(values.get("topicPatterns"));
            if (patterns.isEmpty()) {
                continue;
            }
            rules.add(new Rule(child.getName(),
                    text(values.get("owner"), child.getName()),
                    text(values.get("supportContact"), ""),
                    text(values.get("businessUnit"), ""),
                    text(values.get("costCenter"), ""),
                    number(values.get("slaMinutes")),
                    patterns));
        }
        rules.sort(Comparator.comparing(Rule::site, String.CASE_INSENSITIVE_ORDER));
        return List.copyOf(rules);
    }

    private static List<String> patterns(Object raw) {
        List<String> values = new ArrayList<>();
        if (raw instanceof String[] array) {
            for (String value : array) {
                if (value != null && !value.isBlank()) {
                    values.add(value.trim());
                }
            }
        } else if (raw instanceof String text) {
            for (String value : text.split(",")) {
                if (!value.isBlank()) {
                    values.add(value.trim());
                }
            }
        }
        return List.copyOf(values);
    }

    private static int number(Object raw) {
        return raw instanceof Number number ? number.intValue() : 0;
    }

    private static String text(Object raw, String fallback) {
        return raw instanceof String text && !text.isBlank() ? text.trim() : fallback;
    }
}

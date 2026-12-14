package io.github.rohithv16.aem.jobmanager.security;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Phase 7 (Gap #3): topic-scoped operator permissions.
 *
 * <p>The list the policy returns is the whole contract the rest of the bundle sees, so both of its
 * degenerate cases are pinned here: {@code null} is "unrestricted" and an empty list is
 * "deny everything". Only the first may ever be produced by an unreadable configuration.</p>
 */
class TopicPolicyTest {

    private static final String PREFIX = "com/acme";

    private static JobManagerSettings settings(Map<String, Set<String>> rules) {
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.topicOperatorGroups()).thenReturn(rules);
        return settings;
    }

    private static TopicPolicy policy(Map<String, Set<String>> rules) {
        return new TopicPolicy(settings(rules));
    }

    // --- prefix matching -------------------------------------------------------------------------

    @Test
    void nullPrefixesAllowEveryTopic() {
        assertTrue(TopicPolicy.allows(null, "com/acme/import"));
        assertTrue(TopicPolicy.allows(null, "com/day/cq/replication"));
        assertTrue(TopicPolicy.allows(null, null), "unrestricted means the topic is not consulted");
    }

    @Test
    void anEmptyPrefixListDeniesEveryTopic() {
        assertFalse(TopicPolicy.allows(List.of(), "com/acme/import"),
                "a scope that matches nothing must deny, not widen");
        assertFalse(TopicPolicy.allows(List.of(), null));
    }

    @Test
    void aPrefixMatchesItselfAndItsChildrenButNotALookalikeSibling() {
        List<String> prefixes = List.of(PREFIX);

        assertTrue(TopicPolicy.allows(prefixes, PREFIX), "the prefix itself is in scope");
        assertTrue(TopicPolicy.allows(prefixes, PREFIX + "/import"), "children are in scope");
        assertTrue(TopicPolicy.allows(prefixes, PREFIX + "/a/b"), "any depth is in scope");
        assertFalse(TopicPolicy.allows(prefixes, "com/acmex/import"),
                "a shared prefix without the separator is a different team's topic");
        assertFalse(TopicPolicy.allows(prefixes, "com/other/import"));
    }

    @Test
    void aTrailingSlashInTheConfiguredPrefixDoesNotChangeTheMatch() {
        List<String> prefixes = List.of(PREFIX + "/");

        assertTrue(TopicPolicy.allows(prefixes, PREFIX));
        assertTrue(TopicPolicy.allows(prefixes, PREFIX + "/import"));
        assertFalse(TopicPolicy.allows(prefixes, "com/acmex/import"));
    }

    @Test
    void aRestrictedCallerIsDeniedAJobWithNoReadableTopic() {
        assertFalse(TopicPolicy.allows(List.of(PREFIX), null),
                "no topic is not evidence of a permitted topic");
    }

    // --- deriving the scope ----------------------------------------------------------------------

    @Test
    void noConfiguredRulesLeaveEveryRoleUnrestricted() {
        assertNull(policy(Map.of()).prefixesFor(Role.OPERATOR, Set.of("anything")));
    }

    @Test
    void anAdministratorIsUnrestrictedEvenWhenRulesExist() {
        Map<String, Set<String>> rules = Map.of("com/other", Set.of("team-b"));

        assertNull(policy(rules).prefixesFor(Role.ADMIN, Set.of("team-a")),
                "administrators are unrestricted by design");
    }

    @Test
    void anOperatorGetsThePrefixesOfTheGroupsTheyBelongTo() {
        Map<String, Set<String>> rules = Map.of(
                "com/acme", Set.of("team-a", "team-c"),
                "com/other", Set.of("team-b"));

        assertEquals(List.of("com/acme"), policy(rules).prefixesFor(Role.OPERATOR, Set.of("team-a")),
                "only the entry whose group the caller is in");
        assertEquals(List.of("com/acme"), policy(rules).prefixesFor(Role.OPERATOR, Set.of("team-c")));
    }

    @Test
    void anOperatorInNoMappedGroupIsScopedToNothingRatherThanEverything() {
        Map<String, Set<String>> rules = Map.of("com/acme", Set.of("team-a"));

        assertEquals(List.of(), policy(rules).prefixesFor(Role.OPERATOR, Set.of("team-z")),
                "empty means deny: an unmapped operator must not inherit the global permission");
        assertEquals(List.of(), policy(rules).prefixesFor(Role.OPERATOR, Set.of()));
        assertEquals(List.of(), policy(rules).prefixesFor(Role.OPERATOR, null),
                "missing group information must not widen the scope");
    }

    @Test
    void anUnreadableRuleMapIsTreatedAsNoRulesRatherThanAsADenialOfEveryone() {
        JobManagerSettings unreadable = mock(JobManagerSettings.class);
        when(unreadable.topicOperatorGroups()).thenReturn(null);

        assertNull(new TopicPolicy(unreadable).prefixesFor(Role.OPERATOR, Set.of("team-a")),
                "no rules configured is the global behaviour this phase keeps");
    }
}

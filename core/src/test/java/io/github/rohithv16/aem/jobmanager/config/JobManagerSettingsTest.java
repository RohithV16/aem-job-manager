package io.github.rohithv16.aem.jobmanager.config;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests {@link JobManagerSettings} normalization, defaults, and revision tracking against the
 * slimmed {@link JobManagerConfig}.
 */
class JobManagerSettingsTest {

    /** Keys whose absence from the PID changes behaviour and is tracked separately (H3). */
    private static final Map<String, Object> EXPLICIT = Map.of(
            "topicPrefixes", new String[0],
            "allowOotbOperations", Boolean.FALSE);

    @Test
    void theShippedDefaultsAreAReadOnlyConsoleWithNoGroupsAndHardcodedGuardrails() {
        JobManagerSettings settings = settings(EXPLICIT);

        assertTrue(settings.readOnlyMode(), "a freshly installed console must not write");
        assertFalse(settings.allowOotbOperations(), "platform jobs stay out of scope by default");
        assertTrue(settings.requireReason());
        assertEquals(100, settings.defaultLimit());
        assertEquals(500, settings.maxLimit());
        assertEquals(1000, settings.maxQueryLimit());
        assertEquals("custom", settings.defaultScope());
        assertTrue(settings.viewerGroups().isEmpty(), "the add-on ships no principals");
        assertTrue(settings.operatorGroups().isEmpty());
        assertTrue(settings.adminGroups().isEmpty());
        assertTrue(settings.topicPrefixes().isEmpty());
        assertEquals(Set.of("jcr"), settings.auditSinks(), "the durable store is on by default");
        assertEquals("aem-job-manager-audit", settings.auditSubservice());
        assertEquals("x-ims-org", settings.imsOrgHeader());
        assertEquals("", settings.relaySlackWebhookUrl());
        assertEquals("", settings.relayTeamsWebhookUrl());
        assertTrue(settings.relayEnabled(), "notifications are on by default, with email as the channel");
    }

    @Test
    void retentionDayCountsRespectQuarantineFloorAndAuditComplianceFloor() {
        JobManagerSettings settings = settings(Map.of(
                "quarantineRetentionDays", 0,
                "auditRetentionDays", 0));

        assertEquals(1, settings.quarantineRetentionDays());
        assertEquals(7, settings.auditRetentionDays(),
                "audit retention is clamped to the 7-day compliance floor");
    }

    @Test
    void blankStringsBecomeEmptyRatherThanWhitespaceLabels() {
        JobManagerSettings settings = settings(cfg(
                "environmentId", "   ",
                "regionId", "  eu-west  ",
                "environmentLabel", "   ",
                "relaySlackWebhookUrl", "   ",
                "relayTeamsWebhookUrl", "   ",
                "allowedImsOrg", "  ORG@Adobe.Org  ",
                "relayConsoleUrl", "  https://author.example.com  "));

        assertEquals("", settings.environmentId());
        assertEquals("eu-west", settings.regionId());
        assertEquals("", settings.environmentLabel());
        assertEquals("", settings.relaySlackWebhookUrl());
        assertEquals("", settings.relayTeamsWebhookUrl());
        assertEquals("ORG@Adobe.Org", settings.allowedImsOrg());
        assertEquals("https://author.example.com", settings.relayConsoleUrl());
    }

    @Test
    void groupListsDropBlanksAndTrimWhatSurvives() {
        JobManagerSettings settings = settings(Map.of(
                "viewerGroups", new String[] { "  viewers ", "", "   ", null, "ops" },
                "operatorGroups", new String[] { "operators" },
                "adminGroups", new String[] { "  admins  ", "" }));

        assertEquals(Set.of("viewers", "ops"), settings.viewerGroups());
        assertEquals(Set.of("operators"), settings.operatorGroups());
        assertEquals(Set.of("admins"), settings.adminGroups());
    }

    @Test
    void anEmptyPrefixListMeansNoTopicIsCustomRatherThanEveryTopic() {
        JobManagerSettings settings = settings(Map.of("topicPrefixes", new String[] { }));

        assertTrue(settings.topicPrefixes().isEmpty());
        assertFalse(settings.topicPrefixesAbsent(),
                "the key was set, so an empty list is the operator's explicit choice");
    }

    @Test
    void aMissingPrefixKeyIsRecordedSoTheDoctorCanNameIt() {
        JobManagerSettings settings = settings(Map.of("allowOotbOperations", Boolean.TRUE));

        assertTrue(settings.topicPrefixesAbsent(),
                "an absent key must be distinguishable from an explicit empty list");
        assertFalse(settings.ootbOperationsAbsent());
        assertTrue(settings.allowOotbOperations());
    }

    @Test
    void aMissingOotbKeyKeepsPlatformOperationsDisabledAndIsRecorded() {
        JobManagerSettings settings = settings(Map.of("topicPrefixes", new String[] { "com/acme" }));

        assertTrue(settings.ootbOperationsAbsent());
        assertFalse(settings.allowOotbOperations(),
                "the historical default stays: absence must not enable platform writes");
        assertFalse(settings.topicPrefixesAbsent());
    }

    @Test
    void nullArraysAreTreatedAsEmptyRatherThanCrashingActivation() {
        Map<String, Object> overrides = new LinkedHashMap<>();
        overrides.put("topicMappings", null);
        overrides.put("hiddenTopics", null);
        overrides.put("allowedEmailDomains", null);
        overrides.put("relayEmailRecipients", null);

        JobManagerSettings settings = settings(overrides);

        assertEquals(0, settings.topicMappings().length);
        assertTrue(settings.hiddenTopics().isEmpty());
        assertTrue(settings.allowedEmailDomains().isEmpty());
        assertEquals(List.of(), settings.relayEmailRecipients());
    }

    @Test
    void theRevisionChangesOnEveryActivationSoCachesCannotServeStaleConfiguration() {
        JobManagerSettings settings = settings(EXPLICIT);
        long first = settings.revision();

        settings.activate(config(Map.of("environmentLabel", "Production")), EXPLICIT);

        assertTrue(settings.revision() > first, "a cache keyed on the revision must see the change");
        assertEquals("Production", settings.environmentLabel());
    }

    @Test
    void anArrayHandedOutCannotBeUsedToMutateTheSharedConfiguration() {
        JobManagerSettings settings = settings(Map.of("topicMappings",
                new String[] { "com/acme/import|Import" }));

        String[] handedOut = settings.topicMappings();
        handedOut[0] = "tampered";

        assertArrayEquals(new String[] { "com/acme/import|Import" }, settings.topicMappings());
    }

    @Test
    void capabilitiesFlagsAreReadAsConfigured() {
        JobManagerSettings settings = settings(cfg(
                "readOnlyMode", Boolean.FALSE,
                "allowRerun", Boolean.TRUE,
                "auditReadOperations", Boolean.TRUE,
                "enableDynamicDiscovery", Boolean.FALSE,
                "blockWritesWhileImpersonating", Boolean.TRUE,
                "relayEnabled", Boolean.TRUE,
                "allowElevation", Boolean.FALSE));

        assertFalse(settings.readOnlyMode());
        assertTrue(settings.allowRerun());
        assertTrue(settings.auditReadOperations());
        assertFalse(settings.dynamicDiscovery());
        assertTrue(settings.blockWritesWhileImpersonating());
        assertTrue(settings.relayEnabled());
        assertFalse(settings.allowElevation());
    }

    @Test
    void topicOperatorRulesAreParsedFromPrefixBarGroupsEntries() {
        JobManagerSettings settings = settings(Map.of("topicOperatorGroups", new String[] {
                "com/acme|team-a,team-b",
                "  com/other  |  team-c  ",
                "com/no-separator",
                "|only-groups",
                "com/no-groups|",
                "com/blank-groups| , ",
                "   ",
                null }));

        assertEquals(Map.of(
                        "com/acme", Set.of("team-a", "team-b"),
                        "com/other", Set.of("team-c")),
                settings.topicOperatorGroups(),
                "an entry without a prefix, a separator or a group is not a rule");
    }

    @Test
    void noTopicOperatorRulesKeepsTheGlobalOperatorBehaviour() {
        JobManagerSettings settings = settings(EXPLICIT);

        assertTrue(settings.topicOperatorGroups().isEmpty(),
                "no rules means an operator is unrestricted, which is what the phase preserves");
    }

    @Test
    void aLaterEntryForTheSamePrefixReplacesTheEarlierOne() {
        assertEquals(Map.of("com/acme", Set.of("team-b")),
                settings(Map.of("topicOperatorGroups", new String[] {
                        "com/acme|team-a", "com/acme|team-b" })).topicOperatorGroups());
    }

    @Test
    void redactionPatternsDefaultToTheShippedCredentialGlobs() {
        JobManagerSettings settings = settings(EXPLICIT);

        List<java.util.regex.Pattern> patterns = settings.redactPropertyPatterns();
        assertEquals(10, patterns.size(), "the ten documented defaults ship in the config");
        assertTrue(matches(patterns, "apiToken"));
        assertTrue(matches(patterns, "DB_PASSWORD"));
        assertTrue(matches(patterns, "clientSecret"));
        assertTrue(matches(patterns, "privateKey"));
        assertTrue(matches(patterns, "credentials"));
        assertTrue(matches(patterns, "authToken"), "the token rule survives the narrowed auth glob");
        assertTrue(matches(patterns, "Authorization"), "the header name is still a credential");
        assertFalse(matches(patterns, "author"), "an author name is attribution, not a secret");
        assertFalse(matches(patterns, "authorEmail"));
        assertFalse(matches(patterns, "orderId"), "an ordinary name is not redacted");
        assertFalse(matches(patterns, "com/acme/import"));
    }

    @Test
    void aConfiguredPatternListReplacesTheDefaults() {
        JobManagerSettings settings = settings(cfg("redactPropertyPatterns",
                new String[] { "*payload*", "*card*" }));

        List<java.util.regex.Pattern> patterns = settings.redactPropertyPatterns();
        assertEquals(2, patterns.size());
        assertTrue(matches(patterns, "customerPayload"));
        assertTrue(matches(patterns, "CARD_NUMBER"));
        assertFalse(matches(patterns, "apiToken"), "the operator's list is the list");
    }

    @Test
    void aGlobIsAGlobAndNotARegularExpression() {
        List<java.util.regex.Pattern> patterns = settings(cfg("redactPropertyPatterns",
                new String[] { "a.c" })).redactPropertyPatterns();

        assertTrue(matches(patterns, "a.c"), "a dot matches a literal dot");
        assertFalse(matches(patterns, "abc"), "a dot is not a wildcard");
    }

    @Test
    void anEmptyPatternListTurnsConfiguredRedactionOffButNotTheBuiltInRule() {
        JobManagerSettings settings = settings(cfg("redactPropertyPatterns", new String[] { }));

        assertTrue(settings.redactPropertyPatterns().isEmpty(),
                "the built-in credential rule still applies in JobMapper");
    }

    private static boolean matches(List<java.util.regex.Pattern> patterns, String name) {
        return patterns.stream().anyMatch(pattern -> pattern.matcher(name).matches());
    }

    private static Map<String, Object> cfg(Object... pairs) {
        Map<String, Object> values = new LinkedHashMap<>();
        for (int index = 0; index < pairs.length; index += 2) {
            values.put((String) pairs[index], pairs[index + 1]);
        }
        return values;
    }

    private static JobManagerSettings settings(Map<String, Object> overrides) {
        JobManagerSettings settings = new JobManagerSettings();
        settings.activate(config(overrides), new LinkedHashMap<>(overrides));
        return settings;
    }

    private static JobManagerConfig config(Map<String, Object> overrides) {
        return (JobManagerConfig) Proxy.newProxyInstance(
                JobManagerConfig.class.getClassLoader(),
                new Class<?>[] { JobManagerConfig.class },
                (proxy, method, args) -> {
                    if ("toString".equals(method.getName())) {
                        return "JobManagerConfig";
                    }
                    if (overrides.containsKey(method.getName())) {
                        return coerce(overrides.get(method.getName()), method);
                    }
                    return method.getDefaultValue();
                });
    }

    private static Object coerce(Object value, Method method) {
        Class<?> type = method.getReturnType();
        if (type == int.class && value instanceof Number number) {
            return number.intValue();
        }
        if (type == long.class && value instanceof Number number) {
            return number.longValue();
        }
        if (type == boolean.class && value instanceof Boolean bool) {
            return bool;
        }
        return value;
    }
}

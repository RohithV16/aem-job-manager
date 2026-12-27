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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests {@link JobManagerSettings} normalization, defaults, and revision tracking against the
 * slimmed {@link JobManagerConfig}.
 */
class JobManagerSettingsTest {

    /** Keys whose absence from the PID changes behaviour and is tracked separately. */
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
        assertEquals("", settings.relaySlackWebhookUrl());
        assertEquals("", settings.relayTeamsWebhookUrl());
        assertTrue(settings.relayEnabled(), "notifications are on by default, with email as the channel");
        assertTrue(settings.relayNotifyFailures(), "failures are immediate and on by default");
        assertTrue(settings.relayNotifyOperations(), "write operations are immediate and on by default");
        assertFalse(settings.relayNotifySuccesses(), "the cron success digest is opt-in");
        assertEquals("", settings.relaySuccessCron(), "no success digest cron is shipped by default");
        assertFalse(settings.relaySuccessCronValid(), "a blank cron is not schedulable");
    }

    @Test
    void tuningBoundsAreConfigurableAndFloorAtOne() {
        JobManagerSettings defaults = settings(EXPLICIT);
        assertEquals(1000, defaults.maxQueryLimit());
        assertEquals(5000, defaults.maxExportRows());
        assertEquals(64, defaults.quarantineMaxMegabytes());

        JobManagerSettings custom = settings(cfg(
                "maxQueryLimit", 250, "maxExportRows", 750,
                "quarantineMaxMegabytes", 128));
        assertEquals(250, custom.maxQueryLimit());
        assertEquals(750, custom.maxExportRows());
        assertEquals(128, custom.quarantineMaxMegabytes());

        JobManagerSettings floored = settings(cfg(
                "maxQueryLimit", 0, "maxExportRows", -1,
                "quarantineMaxMegabytes", 0));
        assertEquals(1, floored.maxQueryLimit());
        assertEquals(1, floored.maxExportRows());
        assertEquals(1, floored.quarantineMaxMegabytes());
    }

    @Test
    void queueSloAndStalenessAreConfigurableWithFloorsAndCeilings() {
        JobManagerSettings defaults = settings(EXPLICIT);
        assertEquals(300_000L, defaults.queueWaitSloMs());
        assertEquals(180, defaults.queueBoardStaleAfterSeconds());

        JobManagerSettings custom = settings(cfg(
                "queueWaitSloMs", 120_000L, "queueBoardStaleAfterSeconds", 60));
        assertEquals(120_000L, custom.queueWaitSloMs());
        assertEquals(60, custom.queueBoardStaleAfterSeconds());

        JobManagerSettings floored = settings(cfg(
                "queueWaitSloMs", 0L, "queueBoardStaleAfterSeconds", 0));
        assertEquals(1_000L, floored.queueWaitSloMs());
        assertEquals(30, floored.queueBoardStaleAfterSeconds());

        JobManagerSettings capped = settings(cfg(
                "queueWaitSloMs", Long.MAX_VALUE, "queueBoardStaleAfterSeconds", Integer.MAX_VALUE));
        assertEquals(86_400_000L, capped.queueWaitSloMs());
        assertEquals(86_400, capped.queueBoardStaleAfterSeconds());
    }

    @Test
    void theRetentionCronIsValidatedAndFailsClosed() {
        JobManagerSettings defaults = settings(EXPLICIT);
        assertEquals("0 30 3 * * ?", defaults.auditRetentionCron());
        assertTrue(defaults.auditRetentionCronValid());

        JobManagerSettings custom = settings(cfg("auditRetentionCron", " 0 15 2 * * ? "));
        assertEquals("0 15 2 * * ?", custom.auditRetentionCron());
        assertTrue(custom.auditRetentionCronValid());

        JobManagerSettings invalid = settings(cfg("auditRetentionCron", "not a cron"));
        assertFalse(invalid.auditRetentionCronValid());

        JobManagerSettings blank = settings(cfg("auditRetentionCron", " "));
        assertEquals("", blank.auditRetentionCron());
        assertFalse(blank.auditRetentionCronValid(), "a blank cron is not schedulable");
    }

    @Test
    void cronExpressionsAreValidatedAndFailClosed() {
        assertTrue(JobManagerSettings.validCron("0 0 8 * * ?"));
        assertTrue(JobManagerSettings.validCron("0 0 8 ? * MON-FRI *"));
        assertFalse(JobManagerSettings.validCron(null));
        assertFalse(JobManagerSettings.validCron(""));
        assertTrue(JobManagerSettings.validCron("0 0 8 L * ?"));
        assertTrue(JobManagerSettings.validCron("0 0 8 15W * ?"));
        assertTrue(JobManagerSettings.validCron("0 0 8 ? * MON#2"));
        assertFalse(JobManagerSettings.validCron("0 0 8 * *"));
        assertFalse(JobManagerSettings.validCron("every morning"));
        assertFalse(JobManagerSettings.validCron("0 0 25 * * ?"), "hour must be 0-23");
        assertFalse(JobManagerSettings.validCron("0 60 8 * * ?"), "minute must be 0-59");
        assertFalse(JobManagerSettings.validCron("0 0 8 32 * ?"), "day-of-month must be 1-31");
        assertFalse(JobManagerSettings.validCron("0 0 8 * 13 ?"), "month must be 1-12");
        assertFalse(JobManagerSettings.validCron("0 0 8 * * 8"), "day-of-week must be 1-7");
        assertFalse(JobManagerSettings.validCron("0 0 8 * * ? 1969"), "year must be >= 1970");
        assertFalse(JobManagerSettings.validCron("0 0 8 * * */0"), "step must be positive");
        assertTrue(JobManagerSettings.validCron("0 0 8 ? * *"), "day-of-week wildcard with day '?' is valid");
        assertTrue(JobManagerSettings.validCron("0 0 8 L-3W * ?"), "last-minus-N weekday is valid");
        assertTrue(JobManagerSettings.validCron("0 0 8 ? * 6L"), "last Saturday with day '?' is valid");
        assertTrue(JobManagerSettings.validCron("0 0 8 * * ? 2100"), "four-digit years beyond 2099 are valid");
        assertFalse(JobManagerSettings.validCron("0 0 8 * * *"),
                "Quartz rejects both day-of-month and day-of-week specified");
        assertFalse(JobManagerSettings.validCron("0 0 8 * * 1-5"),
                "weekday range without day-of-month '?' is rejected by Quartz");
        assertFalse(JobManagerSettings.validCron("0 0 8 1 * 2"),
                "both day fields specified is rejected by Quartz");
        assertFalse(JobManagerSettings.validCron("0 0 8 ? * ?"),
                "'?' cannot be used in both day fields");
        assertFalse(JobManagerSettings.validCron("0 0 8 * * 6L"),
                "day-of-week L form also requires day-of-month '?'");

        JobManagerSettings settings = settings(cfg("relaySuccessCron", "not a cron"));
        assertFalse(settings.relaySuccessCronValid(),
                "an invalid cron fails closed and is reported to readiness");
    }

    @Test
    void malformedCronFieldsAndSpecialDayFormsAreRejected() throws Exception {
        // '?' outside the two day fields, or embedded inside a field, is not allowed.
        assertFalse(JobManagerSettings.validCron("0 0 8 ? ? *"));
        assertFalse(JobManagerSettings.validCron("0 0 8 ? 1? *"));
        // Empty comma-separated parts and malformed ranges/steps.
        assertFalse(JobManagerSettings.validCron("0 0 8 ? 1,,2 *"));
        assertFalse(JobManagerSettings.validCron("*/2/3 0 8 ? * *"));
        assertFalse(JobManagerSettings.validCron("*/x 0 8 ? * *"));
        assertFalse(JobManagerSettings.validCron("*/0 0 8 ? * *"));
        assertFalse(JobManagerSettings.validCron("*/60 0 8 ? * *"));
        assertTrue(JobManagerSettings.validCron("*/5 0 8 ? * *"));
        assertFalse(JobManagerSettings.validCron("0 0 8 ? 1-2-3 *"));
        assertFalse(JobManagerSettings.validCron("0 0 8 ? DEC-JAN *"));
        assertFalse(JobManagerSettings.validCron("5-1 0 8 ? * *"));
        assertFalse(JobManagerSettings.validCron("0 0 8 ? 0-5 *"));
        // Day-of-month special forms.
        assertTrue(JobManagerSettings.validCron("0 0 8 LW * ?"));
        assertTrue(JobManagerSettings.validCron("0 0 8 L-2 * ?"));
        assertFalse(JobManagerSettings.validCron("0 0 8 L-x * ?"));
        assertFalse(JobManagerSettings.validCron("0 0 8 L-32 * ?"));
        assertFalse(JobManagerSettings.validCron("0 0 8 L-2W32 * ?"));
        assertFalse(JobManagerSettings.validCron("0 0 8 0W * ?"));
        assertFalse(JobManagerSettings.validCron("0 0 8 32W * ?"));
        // Day-of-week special forms.
        assertTrue(JobManagerSettings.validCron("0 0 8 ? * L"));
        assertFalse(JobManagerSettings.validCron("0 0 8 ? * 8L"));
        assertFalse(JobManagerSettings.validCron("0 0 8 ? * MON#2#3"));
        assertFalse(JobManagerSettings.validCron("0 0 8 ? * MON#6"));
        assertFalse(JobManagerSettings.validCron("0 0 8 ? * MON#0"));
        // Unknown names, empty range bounds and overflowed integers fail closed.
        assertFalse(JobManagerSettings.validCron("0 0 8 ? * FOO"));
        assertFalse(JobManagerSettings.validCron("0 0 8 ? JAN- *"));
        assertFalse(JobManagerSettings.validCron("0 0 8 ? * * 99999999999999999999"));

        Method field = JobManagerSettings.class.getDeclaredMethod("validCronField",
                String.class, int.class, int.class, Map.class, boolean.class);
        field.setAccessible(true);
        assertFalse((Boolean) field.invoke(null, null, 0, 59, null, false));
        assertFalse((Boolean) field.invoke(null, "", 0, 59, null, false));

        Method dayOfMonth = JobManagerSettings.class.getDeclaredMethod(
                "validCronDayOfMonth", String.class);
        dayOfMonth.setAccessible(true);
        assertFalse((Boolean) dayOfMonth.invoke(null, ""));
        assertFalse((Boolean) dayOfMonth.invoke(null, (String) null));

        Method dayOfWeek = JobManagerSettings.class.getDeclaredMethod(
                "validCronDayOfWeek", String.class);
        dayOfWeek.setAccessible(true);
        assertFalse((Boolean) dayOfWeek.invoke(null, ""));
        assertFalse((Boolean) dayOfWeek.invoke(null, (String) null));
    }

    @Test
    void everyConfiguredGetterExposesTheSnapshot() {
        JobManagerSettings settings = settings(EXPLICIT);

        assertEquals("Jobs", settings.consoleTitle());
        assertArrayEquals(new String[0], settings.topicMappings());
        assertTrue(settings.dynamicDiscovery());
        assertTrue(settings.hiddenTopics().isEmpty());
        assertEquals(3, settings.queryCacheSeconds());
        assertTrue(settings.topicOperatorGroups().isEmpty());
        assertFalse(settings.redactPropertyPatterns().isEmpty());
        assertFalse(settings.topicPrefixesAbsent());
        assertFalse(settings.ootbOperationsAbsent());
        assertEquals("", settings.topologyOverride());
        assertTrue(settings.allowStop());
        assertTrue(settings.allowRetry());
        assertTrue(settings.allowRemove());
        assertTrue(settings.allowRequeue());
        assertFalse(settings.allowRerun());
        assertEquals(14, settings.quarantineRetentionDays());
        assertEquals(64, settings.quarantineMaxMegabytes());
        assertEquals(24, settings.requestRetentionHours());
        assertEquals(3, settings.minReasonLength());
        assertFalse(settings.auditReadOperations());
        assertTrue(settings.auditExports());
        assertEquals(120, settings.maxElevationMinutes());
        assertEquals(null, settings.elevationTicketPattern());
        assertEquals("", settings.elevationTicketPatternRaw());
        assertEquals(5000, settings.maxExportRows());
        assertEquals(300000L, settings.queueWaitSloMs());
        assertEquals(180, settings.queueBoardStaleAfterSeconds());
        assertEquals(2000, settings.auditSinkTimeoutMs());
        assertEquals("aem-job-manager-read", settings.readSubservice());
        assertEquals("aem-job-manager-write", settings.writeSubservice());
        assertEquals("aem-job-manager-retention", settings.retentionSubservice());
    }

    @Test
    void missingUpgradeKeysInvalidTicketPatternAndPlaceholdersAreHandled() {
        JobManagerSettings missing = settings(Map.of());
        assertTrue(missing.topicPrefixesAbsent());
        assertTrue(missing.ootbOperationsAbsent());

        JobManagerSettings placeholders = settings(cfg(
                "environmentLabel", "$[env:AJM_ENVIRONMENT_LABEL]"));
        assertEquals("$[env:AJM_ENVIRONMENT_LABEL]", placeholders.environmentLabel());

        JobManagerSettings invalid = settings(cfg("elevationTicketPattern", "["));
        assertNotNull(invalid.elevationTicketPattern(),
                "an invalid ticket pattern must fail closed rather than switch the check off");
    }

    @Test
    void malformedTopicRulesAreDroppedRatherThanMatchingEverything() {
        Map<String, Set<String>> rules = JobManagerSettings.parseTopicRules(
                new String[] {null, " ", "|group", "prefix|", " |group", "prefix| , ",
                        "com/acme|operators"});

        assertEquals(Map.of("com/acme", Set.of("operators")), rules);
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
                "environmentLabel", "   ",
                "relaySlackWebhookUrl", "   ",
                "relayTeamsWebhookUrl", "   ",
                "environmentAuthorDomain", "  https://author.example.com  "));

        assertEquals("", settings.environmentLabel());
        assertEquals("", settings.relaySlackWebhookUrl());
        assertEquals("", settings.relayTeamsWebhookUrl());
        assertEquals("https://author.example.com", settings.environmentAuthorDomain());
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
                "the false default applies: absence must not enable platform writes");
        assertFalse(settings.topicPrefixesAbsent());
    }

    @Test
    void nullArraysAreTreatedAsEmptyRatherThanCrashingActivation() {
        Map<String, Object> overrides = new LinkedHashMap<>();
        overrides.put("topicMappings", null);
        overrides.put("hiddenTopics", null);
        overrides.put("relayEmailRecipients", null);

        JobManagerSettings settings = settings(overrides);

        assertEquals(0, settings.topicMappings().length);
        assertTrue(settings.hiddenTopics().isEmpty());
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
    void topicMappingsKeepValidEntriesAndRecordMalformedOnesForReadiness() {
        JobManagerSettings settings = settings(Map.of("topicMappings", new String[] {
                "com/acme/import|Import",
                "com/acme/alpha",
                "   ",
                null,
                "com/acme/extra|Extra|unexpected",
                "|Only a label",
                "  com/acme/blank  |Label|still extra  ",
                "com/acme/nolabel|"}));

        assertArrayEquals(new String[] {
                "com/acme/import|Import", "com/acme/alpha", "com/acme/nolabel|" },
                settings.topicMappings(),
                "valid topic and topic|Label entries stay verbatim; blanks are ignored");
        assertEquals(List.of(
                        "com/acme/extra|Extra|unexpected",
                        "|Only a label",
                        "com/acme/blank  |Label|still extra"),
                settings.invalidTopicMappings(),
                "raw non-blank malformed entries are surfaced for the readiness check");
    }

    @Test
    void emptyOrAbsentTopicMappingsAreValidAndReportNoInvalidEntries() {
        Map<String, Object> nullOverride = new LinkedHashMap<>();
        nullOverride.put("topicMappings", null);
        for (JobManagerSettings settings : List.of(
                settings(Map.of("topicMappings", new String[] { })),
                settings(Map.of()),
                settings(nullOverride))) {
            assertEquals(0, settings.topicMappings().length);
            assertEquals(List.of(), settings.invalidTopicMappings());
        }
        JobManagerSettings blank = settings(Map.of("topicMappings",
                new String[] { " ", null, "" }));
        assertEquals(0, blank.topicMappings().length);
        assertEquals(List.of(), blank.invalidTopicMappings(),
                "blank entries are ignored, not reported as malformed");
    }

    @Test
    void capabilitiesFlagsAreReadAsConfigured() {
        JobManagerSettings settings = settings(cfg(
                "readOnlyMode", Boolean.FALSE,
                "allowRerun", Boolean.TRUE,
                "auditReadOperations", Boolean.TRUE,
                "enableDynamicDiscovery", Boolean.FALSE,
                "relayEnabled", Boolean.TRUE));

        assertFalse(settings.readOnlyMode());
        assertTrue(settings.allowRerun());
        assertTrue(settings.auditReadOperations());
        assertFalse(settings.dynamicDiscovery());
        assertTrue(settings.relayEnabled());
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
    void duplicateEntriesForTheSamePrefixMergeTheirGroups() {
        assertEquals(Map.of("com/acme", Set.of("team-a", "team-b")),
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

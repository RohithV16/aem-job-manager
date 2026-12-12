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
 * The configuration snapshot is the only place a bad number stops being dangerous, so its
 * normalisation is behaviour, not boilerplate: every bound here is a refusal that would otherwise
 * surface as a query that times out or an action that ignores its own limit.
 *
 * <p>These tests build the {@link JobManagerConfig} the way the OSGi metatype layer does - from the
 * annotation defaults, overridden per test - so "default" means the shipped default, not a copy of
 * it maintained by hand in the test.</p>
 */
class JobManagerSettingsTest {

    /** Keys whose absence from the PID changes behaviour and is tracked separately (H3). */
    private static final Map<String, Object> EXPLICIT = Map.of(
            "topicPrefixes", new String[0],
            "allowOotbOperations", Boolean.FALSE);

    @Test
    void theShippedDefaultsAreAReadOnlyConsoleWithNoGroups() {
        JobManagerSettings settings = settings(EXPLICIT);

        assertTrue(settings.readOnlyMode(), "a freshly installed console must not write");
        assertFalse(settings.allowOotbOperations(), "platform jobs stay out of scope by default");
        assertTrue(settings.requireReason());
        assertEquals(100, settings.defaultLimit());
        assertEquals(500, settings.maxLimit());
        assertEquals("custom", settings.defaultScope());
        assertTrue(settings.viewerGroups().isEmpty(), "the add-on ships no principals");
        assertTrue(settings.operatorGroups().isEmpty());
        assertTrue(settings.adminGroups().isEmpty());
        assertTrue(settings.topicPrefixes().isEmpty());
        assertEquals(Set.of("jcr"), settings.auditSinks(), "the durable store is on by default");
        assertTrue(settings.auditSeal());
        assertEquals("aem-job-manager-audit", settings.auditSubservice());
    }

    @Test
    void aPageSizeOfZeroIsRaisedToOneInsteadOfEmptyingEveryPage() {
        assertEquals(1, settings(Map.of("defaultLimit", 0)).defaultLimit());
    }

    @Test
    void theMaximumPageSizeCanNeverBeBelowTheDefaultPageSize() {
        JobManagerSettings settings = settings(Map.of("defaultLimit", 400, "maxLimit", 50));

        assertEquals(400, settings.maxLimit(),
                "maxLimit is clamped up to defaultLimit, or the default page could never be served");
        assertEquals(400, settings.defaultLimit());
    }

    @Test
    void thePerTopicQueryCeilingIsNeverBelowThePageCeiling() {
        JobManagerSettings settings = settings(Map.of("defaultLimit", 10, "maxLimit", 900,
                "maxQueryLimit", 50));

        assertEquals(900, settings.maxQueryLimit(),
                "a query ceiling under the page ceiling would truncate every full page");
    }

    @Test
    void aNegativeListCacheIsTreatedAsNoCache() {
        assertEquals(0, settings(Map.of("queryCacheSeconds", -30)).queryCacheSeconds());
    }

    @Test
    void theMetricsIntervalHasAFifteenSecondFloor() {
        assertEquals(15, settings(Map.of("metricsIntervalSeconds", 1)).metricsIntervalSeconds());
        assertEquals(15, settings(Map.of("metricsIntervalSeconds", -1)).metricsIntervalSeconds());
        assertEquals(120, settings(Map.of("metricsIntervalSeconds", 120)).metricsIntervalSeconds());
    }

    @Test
    void anElevationIsBoundedToFiveMinutesAtLeastAndFourHoursAtMost() {
        assertEquals(5, settings(Map.of("maxElevationMinutes", 0)).maxElevationMinutes());
        assertEquals(5, settings(Map.of("maxElevationMinutes", -120)).maxElevationMinutes());
        assertEquals(240, settings(Map.of("maxElevationMinutes", 100_000)).maxElevationMinutes());
        assertEquals(45, settings(Map.of("maxElevationMinutes", 45)).maxElevationMinutes());
    }

    @Test
    void webhookTimeoutsAndQueueSizesAreClampedToTheirDocumentedBounds() {
        JobManagerSettings tooSmall = settings(Map.of("webhookTimeoutMs", 1, "webhookQueueSize", 1,
                "webhookRetries", -1));
        assertEquals(250, tooSmall.webhookTimeoutMs());
        assertEquals(10, tooSmall.webhookQueueSize());
        assertEquals(0, tooSmall.webhookRetries());

        JobManagerSettings tooLarge = settings(Map.of("webhookTimeoutMs", 999_999,
                "webhookQueueSize", 999_999, "webhookRetries", 99));
        assertEquals(30_000, tooLarge.webhookTimeoutMs());
        assertEquals(10_000, tooLarge.webhookQueueSize());
        assertEquals(5, tooLarge.webhookRetries());
    }

    @Test
    void aSinkTimeoutHasAHundredMillisecondFloorSoASlowSinkCannotStallTheWriteGate() {
        assertEquals(100, settings(Map.of("auditSinkTimeoutMs", 0)).auditSinkTimeoutMs());
        assertEquals(30_000, settings(Map.of("auditSinkTimeoutMs", 60_000)).auditSinkTimeoutMs());
    }

    @Test
    void theQueueWaitSloCannotBeSetBelowOneMinute() {
        assertEquals(60_000L, settings(Map.of("queueWaitSloMs", 0)).queueWaitSloMs());
        assertEquals(60_000L, settings(Map.of("queueWaitSloMs", -1)).queueWaitSloMs());
        assertEquals(90_000L, settings(Map.of("queueWaitSloMs", 90_000L)).queueWaitSloMs());
    }

    @Test
    void theQueueBoardStalenessBoundIsNeverZero() {
        assertEquals(30, settings(Map.of("queueBoardStaleAfterSeconds", 0)).queueBoardStaleAfterSeconds());
    }

    @Test
    void relayBoundsAreClampedSoTheRateLimitCannotBeDisabledByAccident() {
        JobManagerSettings small = settings(Map.of("relayTimeoutMs", 1, "relayMaxPerInterval", 0,
                "relayIntervalSeconds", 0, "relayQueueSize", 0));
        assertEquals(250, small.relayTimeoutMs());
        assertEquals(1, small.relayMaxPerInterval());
        assertEquals(5, small.relayIntervalSeconds());
        assertEquals(1, small.relayQueueSize());

        JobManagerSettings large = settings(Map.of("relayTimeoutMs", 100_000,
                "relayMaxPerInterval", 100_000, "relayIntervalSeconds", 1_000_000,
                "relayQueueSize", 100_000));
        assertEquals(30_000, large.relayTimeoutMs());
        assertEquals(1000, large.relayMaxPerInterval());
        assertEquals(86_400, large.relayIntervalSeconds());
        assertEquals(10_000, large.relayQueueSize());
    }

    @Test
    void retentionAndDayCountsAreAtLeastOne() {
        JobManagerSettings settings = settings(Map.of("scheduleHorizonDays", 0,
                "quarantineRetentionDays", 0, "quarantineMaxMegabytes", 0, "maxBulkActions", 0,
                "minReasonLength", 0, "auditRetentionDays", 0, "metricsRetentionHours", 0,
                "maxExportRows", 0));

        assertEquals(1, settings.scheduleHorizonDays());
        assertEquals(1, settings.quarantineRetentionDays());
        assertEquals(1, settings.quarantineMaxMegabytes());
        assertEquals(1, settings.maxBulkActions());
        assertEquals(1, settings.minReasonLength());
        assertEquals(1, settings.auditRetentionDays());
        assertEquals(1, settings.metricsRetentionHours());
        assertEquals(1, settings.maxExportRows());
    }

    @Test
    void aVendorSlaOfZeroIsAllowedBecauseItMeansHighlightingIsOff() {
        assertEquals(0, settings(Map.of("vendorSlaMinutes", -5)).vendorSlaMinutes());
        assertEquals(0, settings(Map.of("vendorSlaMinutes", 0)).vendorSlaMinutes());
        assertEquals(30, settings(Map.of("vendorSlaMinutes", 30)).vendorSlaMinutes());
    }

    @Test
    void blankStringsBecomeEmptyRatherThanWhitespaceLabels() {
        JobManagerSettings settings = settings(cfg(
                "environmentId", "   ",
                "regionId", "  eu-west  ",
                "environmentLabel", "   ",
                "topologyOverride", "  publish ",
                "edgeProbeUrl", "   ",
                "vendorId", "  acme  ",
                "vendorName", "   ",
                "vendorOwner", "   ",
                "vendorContact", "  ops@acme  ",
                "webhookUrl", "   ",
                "auditKeySecret", "  key  ",
                "allowedImsOrg", "  ORG@Adobe.Org  "));

        assertEquals("", settings.environmentId());
        assertEquals("eu-west", settings.regionId());
        assertEquals("", settings.environmentLabel());
        assertEquals("publish", settings.topologyOverride());
        assertEquals("", settings.edgeProbeUrl());
        assertEquals("acme", settings.vendorId());
        assertEquals("", settings.vendorName());
        assertEquals("", settings.vendorOwner());
        assertEquals("ops@acme", settings.vendorContact());
        assertEquals("", settings.webhookUrl());
        assertEquals("key", settings.auditKeySecret());
        assertEquals("ORG@Adobe.Org", settings.allowedImsOrg());
    }

    @Test
    void aBlankSubserviceNameFallsBackToTheShippedName() {
        JobManagerSettings settings = settings(cfg(
                "readSubservice", "  ",
                "writeSubservice", "",
                "auditSubservice", "   ",
                "retentionSubservice", "  custom-retention  ",
                "imsOrgHeader", "",
                "imsEmailHeader", "  ",
                "impersonatorHeader", "",
                "relaySlackWebhookEnv", "   ",
                "relayTeamsWebhookEnv", ""));

        assertEquals("aem-job-manager-read", settings.readSubservice());
        assertEquals("aem-job-manager-write", settings.writeSubservice());
        assertEquals("aem-job-manager-audit", settings.auditSubservice());
        assertEquals("custom-retention", settings.retentionSubservice());
        assertEquals("x-ims-org", settings.imsOrgHeader());
        assertEquals("x-ims-email", settings.imsEmailHeader());
        assertEquals("x-ims-impersonator", settings.impersonatorHeader());
        assertEquals("AJM_RELAY_SLACK_WEBHOOK", settings.relaySlackWebhookEnv());
        assertEquals("AJM_RELAY_TEAMS_WEBHOOK", settings.relayTeamsWebhookEnv());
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
        overrides.put("vendorTopicPatterns", null);
        overrides.put("hiddenTopics", null);
        overrides.put("allowedEmailDomains", null);

        JobManagerSettings settings = settings(overrides);

        assertEquals(0, settings.topicMappings().length);
        assertEquals(0, settings.vendorTopicPatterns().length);
        assertTrue(settings.hiddenTopics().isEmpty());
        assertTrue(settings.allowedEmailDomains().isEmpty());
    }

    @Test
    void theRevisionChangesOnEveryActivationSoCachesCannotServeStaleConfiguration() {
        JobManagerSettings settings = settings(EXPLICIT);
        long first = settings.revision();

        settings.activate(config(Map.of("consoleTitle", "Changed")), EXPLICIT);

        assertTrue(settings.revision() > first, "a cache keyed on the revision must see the change");
        assertEquals("Changed", settings.consoleTitle());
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
    void capabilitiesFlagsAreReadAsConfiguredNotDerived() {
        JobManagerSettings settings = settings(cfg(
                "readOnlyMode", Boolean.FALSE,
                "allowStop", Boolean.FALSE, "allowRetry", Boolean.FALSE, "allowRemove", Boolean.FALSE,
                "allowRequeue", Boolean.FALSE, "allowRerun", Boolean.TRUE, "allowSchedule", Boolean.FALSE,
                "auditReadOperations", Boolean.TRUE, "auditExports", Boolean.FALSE,
                "metricsEnabled", Boolean.FALSE, "enableDynamicDiscovery", Boolean.FALSE,
                "blockWritesWhileImpersonating", Boolean.TRUE, "managedGroups", Boolean.TRUE,
                "relayEnabled", Boolean.TRUE,
                "vendorEnabled", Boolean.TRUE, "allowElevation", Boolean.FALSE,
                "allowImsBypass", Boolean.TRUE));

        assertFalse(settings.readOnlyMode());
        assertFalse(settings.allowStop());
        assertFalse(settings.allowRetry());
        assertFalse(settings.allowRemove());
        assertFalse(settings.allowRequeue());
        assertTrue(settings.allowRerun());
        assertFalse(settings.allowSchedule());
        assertTrue(settings.auditReadOperations());
        assertFalse(settings.auditExports());
        assertFalse(settings.metricsEnabled());
        assertFalse(settings.dynamicDiscovery());
        assertTrue(settings.blockWritesWhileImpersonating());
        assertTrue(settings.managedGroups());
        assertTrue(settings.relayEnabled());
        assertTrue(settings.vendorEnabled());
        assertFalse(settings.allowElevation());
        assertTrue(settings.allowImsBypass());
    }

    // --- harness ------------------------------------------------------------------------------

    /** Pairs into a map: the twelve-clamp cases exceed {@code Map.of}'s arity. */
    private static Map<String, Object> cfg(Object... pairs) {
        Map<String, Object> values = new LinkedHashMap<>();
        for (int index = 0; index < pairs.length; index += 2) {
            values.put((String) pairs[index], pairs[index + 1]);
        }
        return values;
    }

    private static JobManagerSettings settings(Map<String, Object> overrides) {
        JobManagerSettings settings = new JobManagerSettings();
        settings.activate(config(overrides), new LinkedHashMap<>(merged(overrides)));
        return settings;
    }

    /** The PID as OSGi would see it: only the keys the test set. An omitted key is absent. */
    private static Map<String, Object> merged(Map<String, Object> overrides) {
        return new LinkedHashMap<>(overrides);
    }

    /**
     * An annotation instance backed by the shipped defaults, with per-test overrides - the same
     * shape metatype hands to {@code activate()}.
     */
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
        if (type == boolean.class && value instanceof Boolean flag) {
            return flag;
        }
        if (type == String[].class && value instanceof List<?> list) {
            return list.toArray(new String[0]);
        }
        return value;
    }
}

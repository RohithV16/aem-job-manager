package io.github.rohithv16.aem.jobmanager.config;

import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Modified;
import org.osgi.service.metatype.annotations.Designate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

/**
 * Immutable snapshot of the main configuration, shared by all services.
 */
@Component(service = JobManagerSettings.class, immediate = true,
        configurationPid = "io.github.rohithv16.aem.jobmanager.config.JobManagerConfig")
@Designate(ocd = JobManagerConfig.class)
public class JobManagerSettings {

    private static final Logger LOG = LoggerFactory.getLogger(JobManagerSettings.class);

    /** Compliance floor for the audit retention window (days). */
    public static final int MIN_AUDIT_RETENTION_DAYS = 7;

    /**
     * A pattern that matches no input. Returned for an invalid configured ticket pattern so the
     * ticket check fails closed instead of silently switching off.
     */
    private static final java.util.regex.Pattern NEVER_MATCHES =
            java.util.regex.Pattern.compile("[^\\s\\S]");

    private volatile String consoleTitle = "Jobs";
    private final AtomicReference<String[]> topicMappings = new AtomicReference<>(new String[0]);
    private final AtomicReference<Set<String>> topicPrefixes = new AtomicReference<>(Set.of());
    private volatile boolean dynamicDiscovery = true;
    private final AtomicReference<Set<String>> hiddenTopics = new AtomicReference<>(Set.of());
    private volatile String defaultScope = "custom";
    private volatile int defaultLimit = 100;
    private volatile int maxLimit = 500;
    private volatile int maxQueryLimit = 1000;
    private volatile int queryCacheSeconds = 3;
    // BYO principals: the add-on ships none. With every list empty, only `admin` and members of a
    // configured admin group can read data; everyone else gets the 403 that names these keys.
    private final AtomicReference<Set<String>> viewerGroups = new AtomicReference<>(Set.of());
    private final AtomicReference<Set<String>> operatorGroups = new AtomicReference<>(Set.of());
    private final AtomicReference<Set<String>> adminGroups = new AtomicReference<>(Set.of());
    // Phase 7: prefix -> the groups allowed to operate on it. Empty keeps the global behaviour.
    private final AtomicReference<Map<String, Set<String>>> topicOperatorGroups = new AtomicReference<>(Map.of());
    // Phase 9: compiled glob patterns for sensitive property names, applied before the DTO exists.
    private final AtomicReference<List<java.util.regex.Pattern>> redactPropertyPatterns = new AtomicReference<>(List.of());
    private volatile boolean managedGroups;
    private volatile boolean topicPrefixesAbsent;
    private volatile boolean ootbOperationsAbsent;
    private volatile String environmentId = "";
    private volatile String regionId = "";
    private volatile String environmentLabel = "";
    private volatile String topologyOverride = "";
    private volatile boolean readOnlyMode = true;
    private volatile boolean allowStop = true;
    private volatile boolean allowRetry = true;
    private volatile boolean allowRemove = true;
    private volatile boolean allowRequeue = true;
    private volatile boolean allowRerun;
    private volatile boolean allowSchedule = true;
    private volatile int scheduleHorizonDays = 30;
    private volatile int quarantineRetentionDays = 14;
    private volatile int quarantineMaxMegabytes = 64;
    private volatile int requestRetentionHours = 24;
    private volatile String quarantinePath = "";
    private volatile String idempotencyPath = "";
    private volatile boolean allowOotbOperations;
    private volatile boolean requireReason = true;
    private volatile int minReasonLength = 3;
    private volatile int auditRetentionDays = 90;
    // Writes only by default: a page view is not a security event, and one JCR write per view does
    // not scale past a handful of operators.
    private volatile boolean auditReadOperations;
    private volatile boolean auditExports = true;
    private volatile boolean metricsEnabled = true;
    private volatile int metricsIntervalSeconds = 60;
    private volatile int metricsRetentionHours = 168;
    private volatile boolean allowElevation = true;
    private volatile int maxElevationMinutes = 120;
    /** Null when no pattern is configured (or the configured one does not compile). */
    private final AtomicReference<java.util.regex.Pattern> elevationTicketPattern = new AtomicReference<>();
    /** The raw configured ticket pattern, kept so readiness can WARN about an invalid regex. */
    private volatile String elevationTicketPatternRaw = "";
    private volatile boolean vendorEnabled;
    private volatile String vendorId = "";
    private volatile String vendorName = "";
    private final AtomicReference<String[]> vendorTopicPatterns = new AtomicReference<>(new String[0]);
    private volatile String vendorOwner = "";
    private volatile String vendorContact = "";
    private volatile int vendorSlaMinutes;
    private volatile int maxExportRows = 5000;
    private volatile long queueWaitSloMs = 300000;
    private volatile int queueBoardStaleAfterSeconds = 180;
    private final AtomicReference<Set<String>> auditSinks = new AtomicReference<>(Set.of("jcr"));
    private volatile int auditSinkTimeoutMs = 2000;
    private volatile String readSubservice = "aem-job-manager-read";
    private volatile String writeSubservice = "aem-job-manager-write";
    private volatile String auditSubservice = "aem-job-manager-audit";
    private volatile String retentionSubservice = "aem-job-manager-retention";
    private volatile String allowedImsOrg = "";
    private final AtomicReference<Set<String>> allowedEmailDomains = new AtomicReference<>(Set.of());
    private volatile boolean allowImsBypass;
    private volatile String imsOrgHeader = "x-ims-org";
    private volatile String imsEmailHeader = "x-ims-email";
    private volatile String impersonatorHeader = "x-ims-impersonator";
    private volatile boolean blockWritesWhileImpersonating;
    // F8.11: outbound notifications. On by default; email is the default channel, and the Slack
    // and Teams URLs are opt-in OSGi properties. Recipients and URLs are never echoed by status().
    private volatile boolean relayEnabled = true;
    private volatile String relaySlackWebhookUrl = "";
    private volatile String relayTeamsWebhookUrl = "";
    private final AtomicReference<List<String>> relayEmailRecipients = new AtomicReference<>(List.of());
    private volatile String relayConsoleUrl = "";
    private volatile boolean relayEmailEnabled = true;
    private volatile boolean relaySlackEnabled = true;
    private volatile boolean relayTeamsEnabled = true;
    private volatile boolean relayNotifyFailures = true;
    private volatile boolean relayNotifyOperations = true;
    private volatile boolean relayNotifySuccesses;
    private volatile String relaySuccessCron = "";
    private volatile boolean relaySuccessCronValid = true;
    private volatile boolean relayEmailAttachLogs = true;
    private volatile int relayChatInlineLogLines = 10;
    private volatile int relayTimeoutMs = 3000;
    private volatile int relayMaxPerInterval = 30;
    private volatile int relayIntervalSeconds = 3600;
    private volatile int relayQueueSize = 100;
    private final java.util.concurrent.atomic.AtomicLong revision = new java.util.concurrent.atomic.AtomicLong();

    @Activate
    @Modified
    void activate(JobManagerConfig config, Map<String, Object> properties) {
        topicMappings.set(config.topicMappings() == null ? new String[0] : config.topicMappings().clone());
        topicPrefixes.set(set(config.topicPrefixes()));
        dynamicDiscovery = config.enableDynamicDiscovery();
        hiddenTopics.set(set(config.hiddenTopics()));
        viewerGroups.set(set(config.viewerGroups()));
        operatorGroups.set(set(config.operatorGroups()));
        adminGroups.set(set(config.adminGroups()));
        topicOperatorGroups.set(parseTopicRules(config.topicOperatorGroups()));
        redactPropertyPatterns.set(parseRedactPatterns(config.redactPropertyPatterns()));
        // H3: absent key != annotation default that changes behaviour. Record which of the two
        // upgrade-sensitive keys the PID did not set so the doctor can name them instead of
        // silently changing which jobs are in scope or operable.
        topicPrefixesAbsent = properties != null && !properties.containsKey("topicPrefixes");
        ootbOperationsAbsent = properties != null && !properties.containsKey("allowOotbOperations");
        warnOnMissingUpgradeKeys();
        environmentId = trim(config.environmentId());
        regionId = trim(config.regionId());
        environmentLabel = trim(config.environmentLabel());
        readOnlyMode = config.readOnlyMode();
        allowRerun = config.allowRerun();
        quarantineRetentionDays = Math.max(1, config.quarantineRetentionDays());
        quarantinePath = trim(config.quarantinePath());
        idempotencyPath = trim(config.idempotencyPath());
        allowOotbOperations = config.allowOotbOperations();
        auditRetentionDays = Math.max(MIN_AUDIT_RETENTION_DAYS, config.auditRetentionDays());
        auditReadOperations = config.auditReadOperations();
        allowElevation = config.allowElevation();
        elevationTicketPatternRaw = trim(config.elevationTicketPattern());
        elevationTicketPattern.set(ticketPattern(elevationTicketPatternRaw));
        auditSinks.set(set(config.auditSinks()));
        allowedImsOrg = trim(config.allowedImsOrg());
        allowedEmailDomains.set(set(config.allowedEmailDomains()));
        blockWritesWhileImpersonating = config.blockWritesWhileImpersonating();
        relayEnabled = config.relayEnabled();
        relaySlackWebhookUrl = trim(config.relaySlackWebhookUrl());
        relayTeamsWebhookUrl = trim(config.relayTeamsWebhookUrl());
        relayEmailRecipients.set(List.copyOf(set(config.relayEmailRecipients())));
        relayConsoleUrl = trim(config.relayConsoleUrl());
        relayEmailEnabled = config.relayEmailEnabled();
        relaySlackEnabled = config.relaySlackEnabled();
        relayTeamsEnabled = config.relayTeamsEnabled();
        relayNotifyFailures = config.relayNotifyFailures();
        relayNotifyOperations = config.relayNotifyOperations();
        relayNotifySuccesses = config.relayNotifySuccesses();
        relaySuccessCron = trim(config.relaySuccessCron());
        relaySuccessCronValid = validCron(relaySuccessCron);
        if (!relaySuccessCron.isBlank() && !relaySuccessCronValid) {
            LOG.warn("AEM Job Manager: relaySuccessCron ('{}') is not a valid 6 or 7 field cron "
                    + "expression; the success digest is not scheduled until it is fixed.", relaySuccessCron);
        }
        relayEmailAttachLogs = config.relayEmailAttachLogs();
        relayChatInlineLogLines = Math.max(0, config.relayChatInlineLogLines());
        warnOnPlaceholders();
        revision.incrementAndGet();
    }

    /**
     * F5.3: a literal {@code $[env:...]} at runtime means the deployment variable was never
     * substituted. Say so once, at activation, instead of printing the placeholder as a label.
     */
    private void warnOnPlaceholders() {
        StringBuilder unresolved = new StringBuilder();
        for (String value : new String[] { environmentId, regionId, environmentLabel }) {
            if (io.github.rohithv16.aem.jobmanager.service.EnvironmentIdentity.isPlaceholder(value)) {
                if (!unresolved.isEmpty()) {
                    unresolved.append(", ");
                }
                unresolved.append(value);
            }
        }
        if (!unresolved.isEmpty()) {
            LOG.warn("AEM Job Manager: environment identity placeholders were not substituted: {}. "
                    + "Set the deployment variable or the configuration value; the console reports "
                    + "environment.unresolved=true until this is fixed.", unresolved);
        }
    }

    /**
     * H3: an upgrade must not change behaviour silently. When the PID is missing one of the two
     * keys whose carried-over default changes what the console lists or can operate, say so once
     * at activation (the readiness doctor carries the same WARN row with the key name).
     */
    private void warnOnMissingUpgradeKeys() {
        if (topicPrefixesAbsent) {
            LOG.warn("AEM Job Manager: 'topicPrefixes' is not set in the configuration. An absent key "
                    + "means no topic is treated as custom by prefix, so platform jobs stay out of "
                    + "scope=custom. Set it explicitly (an empty list means the application-jobs "
                    + "scope is empty; scope=all still lists everything).");
        }
        if (ootbOperationsAbsent) {
            LOG.info("AEM Job Manager: 'allowOotbOperations' is not set; operations on platform topics "
                    + "remain disabled (the historical default).");
        }
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }

    /**
     * Structural cron validation: Quartz/Sling cron takes 6 or 7 whitespace-separated fields.
     * Invalid expressions fail closed in the scheduler (no digest) and readiness reports FAIL.
     */
    public static boolean validCron(String value) {
        if (value == null) {
            return false;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return false;
        }
        String[] fields = trimmed.split("\\s+");
        if (fields.length != 6 && fields.length != 7) {
            return false;
        }
        // Quartz rejects an expression that specifies both day-of-month and day-of-week, and
        // rejects '?' in both; exactly one of the two fields must be '?'.
        boolean dayOfMonthQuestion = "?".equals(fields[3]);
        boolean dayOfWeekQuestion = "?".equals(fields[5]);
        if (dayOfMonthQuestion == dayOfWeekQuestion) {
            return false;
        }
        if (!validCronField(fields[0], 0, 59, null, false)
                || !validCronField(fields[1], 0, 59, null, false)
                || !validCronField(fields[2], 0, 23, null, false)
                || (!dayOfMonthQuestion && !validCronDayOfMonth(fields[3]))
                || !validCronField(fields[4], 1, 12, CRON_MONTHS, false)
                || (!dayOfWeekQuestion && !validCronDayOfWeek(fields[5]))) {
            return false;
        }
        return fields.length != 7 || validCronField(fields[6], 1970, 9999, null, false);
    }

    private static final Map<String, Integer> CRON_MONTHS = Map.ofEntries(
            Map.entry("JAN", 1), Map.entry("FEB", 2), Map.entry("MAR", 3), Map.entry("APR", 4),
            Map.entry("MAY", 5), Map.entry("JUN", 6), Map.entry("JUL", 7), Map.entry("AUG", 8),
            Map.entry("SEP", 9), Map.entry("OCT", 10), Map.entry("NOV", 11), Map.entry("DEC", 12));

    private static final Map<String, Integer> CRON_DAYS = Map.ofEntries(
            Map.entry("SUN", 1), Map.entry("MON", 2), Map.entry("TUE", 3), Map.entry("WED", 4),
            Map.entry("THU", 5), Map.entry("FRI", 6), Map.entry("SAT", 7));

    private static boolean validCronField(String field, int min, int max,
                                          Map<String, Integer> names, boolean allowQuestion) {
        if (field == null || field.isEmpty()) {
            return false;
        }
        if ("?".equals(field)) {
            return allowQuestion;
        }
        if (field.indexOf('?') >= 0) {
            return false;
        }
        for (String part : field.split(",", -1)) {
            if (part.isEmpty()) {
                return false;
            }
            String range = part;
            int slash = part.indexOf('/');
            if (slash >= 0) {
                if (part.indexOf('/', slash + 1) >= 0) {
                    return false;
                }
                String step = part.substring(slash + 1);
                if (!step.matches("\\d+") || parseCronInt(step) <= 0 || parseCronInt(step) > max) {
                    return false;
                }
                range = part.substring(0, slash);
                if ("*".equals(range)) {
                    continue;
                }
            }
            if ("*".equals(range)) {
                continue;
            }
            if (range.indexOf('-') >= 0) {
                String[] bounds = range.split("-", -1);
                if (bounds.length != 2) {
                    return false;
                }
                Integer start = cronValue(bounds[0], names);
                Integer end = cronValue(bounds[1], names);
                if (start == null || end == null || start < min || end > max || start > end) {
                    return false;
                }
            } else {
                Integer item = cronValue(range, names);
                if (item == null || item < min || item > max) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean validCronDayOfMonth(String field) {
        if (field == null || field.isEmpty()) {
            return false;
        }
        String upper = field.toUpperCase(java.util.Locale.ROOT);
        if ("L".equals(upper) || "LW".equals(upper)) {
            return true;
        }
        if (upper.startsWith("L-") && upper.endsWith("W")) {
            Integer offset = cronValue(field.substring(2, field.length() - 1), null);
            return offset != null && offset >= 0 && offset <= 31;
        }
        if (upper.endsWith("W")) {
            Integer day = cronValue(field.substring(0, field.length() - 1), null);
            return day != null && day >= 1 && day <= 31;
        }
        if (upper.startsWith("L-")) {
            Integer offset = cronValue(field.substring(2), null);
            return offset != null && offset >= 0 && offset <= 31;
        }
        return validCronField(field, 1, 31, null, true);
    }

    private static boolean validCronDayOfWeek(String field) {
        if (field == null || field.isEmpty()) {
            return false;
        }
        if ("L".equalsIgnoreCase(field)) {
            return true;
        }
        String upper = field.toUpperCase(java.util.Locale.ROOT);
        if (upper.endsWith("L")) {
            Integer day = cronValue(field.substring(0, field.length() - 1), CRON_DAYS);
            return day != null && day >= 1 && day <= 7;
        }
        if (upper.indexOf('#') >= 0) {
            String[] parts = field.split("#", -1);
            if (parts.length != 2) {
                return false;
            }
            Integer day = cronValue(parts[0], CRON_DAYS);
            Integer occurrence = cronValue(parts[1], null);
            return day != null && day >= 1 && day <= 7
                    && occurrence != null && occurrence >= 1 && occurrence <= 5;
        }
        return validCronField(field, 1, 7, CRON_DAYS, true);
    }

    private static Integer cronValue(String token, Map<String, Integer> names) {
        if (token == null || token.isEmpty()) {
            return null;
        }
        String trimmed = token.trim();
        if (names != null) {
            Integer named = names.get(trimmed.toUpperCase(java.util.Locale.ROOT));
            if (named != null) {
                return named;
            }
        }
        if (!trimmed.matches("\\d+")) {
            return null;
        }
        return parseCronInt(trimmed);
    }

    private static int parseCronInt(String digits) {
        try {
            return Integer.parseInt(digits);
        } catch (NumberFormatException exception) {
            return -1;
        }
    }

    /**
     * Compiles the optional ticket pattern, or returns null when the check is off.
     *
     * <p>A pattern that does not compile fails closed: it is replaced by a pattern that matches no
     * input, so the ticket check stays on and every grant is refused until the configuration is
     * fixed. The readiness probe reports the invalid pattern as a FAIL, rather than silently
     * disabling ticket enforcement.</p>
     */
    static java.util.regex.Pattern ticketPattern(String value) {
        String pattern = trim(value);
        if (pattern.isEmpty()) {
            return null;
        }
        try {
            return java.util.regex.Pattern.compile(pattern);
        } catch (java.util.regex.PatternSyntaxException exception) {
            LOG.error("AEM Job Manager: the elevation ticket pattern '{}' is not a valid regular "
                    + "expression; ticket validation fails closed until it is fixed.", pattern);
            return NEVER_MATCHES;
        }
    }

    private static Set<String> set(String[] values) {
        if (values == null) {
            return Set.of();
        }
        return Arrays.stream(values)
                .filter(value -> value != null && !value.isBlank())
                .map(String::trim)
                .collect(Collectors.toUnmodifiableSet());
    }

    /**
     * Parses {@code prefix|group1,group2} entries into a prefix → groups map.
     *
     * <p>An entry without a separator, a prefix or at least one group is not a rule and is dropped:
     * a malformed line must never turn into a rule that matches every topic. The map is empty when
     * nothing usable was configured, which is the "no scope, global behaviour" case.</p>
     */
    static Map<String, Set<String>> parseTopicRules(String[] entries) {
        Map<String, Set<String>> rules = new LinkedHashMap<>();
        if (entries == null) {
            return rules;
        }
        for (String entry : entries) {
            String prefix = topicPrefix(entry);
            if (prefix != null) {
                Set<String> groups = topicGroups(entry);
                if (!groups.isEmpty()) {
                    rules.put(prefix, groups);
                }
            }
        }
        return Map.copyOf(rules);
    }

    private static String topicPrefix(String entry) {
        if (entry == null || entry.isBlank()) {
            return null;
        }
        int bar = entry.indexOf('|');
        if (bar <= 0 || bar == entry.length() - 1) {
            return null;
        }
        String prefix = entry.substring(0, bar).trim();
        return prefix.isEmpty() ? null : prefix;
    }

    private static Set<String> topicGroups(String entry) {
        int bar = entry.indexOf('|');
        Set<String> groups = new LinkedHashSet<>();
        for (String group : entry.substring(bar + 1).split(",")) {
            if (!group.isBlank()) {
                groups.add(group.trim());
            }
        }
        return groups;
    }

    /**
     * Compiles glob patterns ({@code *} only, matched case-insensitively against the whole name).
     *
     * <p>A pattern that does not compile is skipped with one warning rather than being turned into
     * a wildcard: a typo in the redaction list must not quietly stop redacting.</p>
     */
    static List<java.util.regex.Pattern> parseRedactPatterns(String[] globs) {
        if (globs == null || globs.length == 0) {
            return List.of();
        }
        List<java.util.regex.Pattern> patterns = new java.util.ArrayList<>();
        for (String glob : globs) {
            if (glob == null || glob.isBlank()) {
                continue;
            }
            String regex = java.util.Arrays.stream(glob.trim().split("\\*", -1))
                    .map(java.util.regex.Pattern::quote)
                    .collect(java.util.stream.Collectors.joining(".*"));
            try {
                patterns.add(java.util.regex.Pattern.compile(regex,
                        java.util.regex.Pattern.CASE_INSENSITIVE));
            } catch (java.util.regex.PatternSyntaxException exception) {
                LOG.warn("AEM Job Manager: the redaction pattern '{}' is not valid and was ignored.",
                        glob);
            }
        }
        return List.copyOf(patterns);
    }

    public String consoleTitle() { return consoleTitle; }
    public String[] topicMappings() { return topicMappings.get().clone(); }
    public Set<String> topicPrefixes() { return topicPrefixes.get(); }
    public boolean dynamicDiscovery() { return dynamicDiscovery; }
    public Set<String> hiddenTopics() { return hiddenTopics.get(); }
    public String defaultScope() { return defaultScope; }
    public int defaultLimit() { return defaultLimit; }
    public int maxLimit() { return maxLimit; }
    public int maxQueryLimit() { return maxQueryLimit; }
    public int queryCacheSeconds() { return queryCacheSeconds; }
    public Set<String> viewerGroups() { return viewerGroups.get(); }
    public Set<String> operatorGroups() { return operatorGroups.get(); }
    public Set<String> adminGroups() { return adminGroups.get(); }
    /** Phase 7: prefix → the groups allowed to operate on it. Empty means no topic scope. */
    public Map<String, Set<String>> topicOperatorGroups() { return topicOperatorGroups.get(); }
    /** Phase 9: compiled, case-insensitive glob patterns for sensitive property names. */
    public List<java.util.regex.Pattern> redactPropertyPatterns() { return redactPropertyPatterns.get(); }
    public boolean managedGroups() { return managedGroups; }
    /** H3: true when the PID did not set {@code topicPrefixes}; empty then means "no custom topics". */
    public boolean topicPrefixesAbsent() { return topicPrefixesAbsent; }
    /** H3: true when the PID did not set {@code allowOotbOperations}; the historical default stays. */
    public boolean ootbOperationsAbsent() { return ootbOperationsAbsent; }
    public String environmentId() { return environmentId; }
    public String regionId() { return regionId; }
    public String environmentLabel() { return environmentLabel; }
    public String topologyOverride() { return topologyOverride; }
    public boolean readOnlyMode() { return readOnlyMode; }
    public boolean allowStop() { return allowStop; }
    public boolean allowRetry() { return allowRetry; }
    public boolean allowRemove() { return allowRemove; }
    public boolean allowRequeue() { return allowRequeue; }
    public boolean allowRerun() { return allowRerun; }
    public boolean allowSchedule() { return allowSchedule; }
    public int scheduleHorizonDays() { return scheduleHorizonDays; }
    public int quarantineRetentionDays() { return quarantineRetentionDays; }
    public int quarantineMaxMegabytes() { return quarantineMaxMegabytes; }
    public int requestRetentionHours() { return requestRetentionHours; }
    public String quarantinePath() { return quarantinePath; }
    public String idempotencyPath() { return idempotencyPath; }
    public boolean allowOotbOperations() { return allowOotbOperations; }
    public boolean requireReason() { return requireReason; }
    public int minReasonLength() { return minReasonLength; }
    public int auditRetentionDays() { return auditRetentionDays; }
    public boolean auditReadOperations() { return auditReadOperations; }
    public boolean auditExports() { return auditExports; }
    public boolean metricsEnabled() { return metricsEnabled; }
    public int metricsIntervalSeconds() { return metricsIntervalSeconds; }
    public int metricsRetentionHours() { return metricsRetentionHours; }
    public boolean allowElevation() { return allowElevation; }
    public int maxElevationMinutes() { return maxElevationMinutes; }
    /** The optional ticket pattern a grant must match, or null when the check is off. */
    public java.util.regex.Pattern elevationTicketPattern() { return elevationTicketPattern.get(); }
    /** The raw configured pattern, so readiness can report a pattern that does not compile. */
    public String elevationTicketPatternRaw() { return elevationTicketPatternRaw; }
    public boolean vendorEnabled() { return vendorEnabled; }
    public String vendorId() { return vendorId; }
    public String vendorName() { return vendorName; }
    public String[] vendorTopicPatterns() { return vendorTopicPatterns.get().clone(); }
    public String vendorOwner() { return vendorOwner; }
    public String vendorContact() { return vendorContact; }
    public int vendorSlaMinutes() { return vendorSlaMinutes; }
    public int maxExportRows() { return maxExportRows; }
    public long queueWaitSloMs() { return queueWaitSloMs; }
    public int queueBoardStaleAfterSeconds() { return queueBoardStaleAfterSeconds; }
    public Set<String> auditSinks() { return auditSinks.get(); }
    public int auditSinkTimeoutMs() { return auditSinkTimeoutMs; }
    public String readSubservice() { return readSubservice; }
    public String writeSubservice() { return writeSubservice; }
    public String auditSubservice() { return auditSubservice; }
    public String retentionSubservice() { return retentionSubservice; }
    public String allowedImsOrg() { return allowedImsOrg; }
    public Set<String> allowedEmailDomains() { return allowedEmailDomains.get(); }
    public boolean allowImsBypass() { return allowImsBypass; }
    public String imsOrgHeader() { return imsOrgHeader; }
    public String imsEmailHeader() { return imsEmailHeader; }
    public String impersonatorHeader() { return impersonatorHeader; }
    public boolean blockWritesWhileImpersonating() { return blockWritesWhileImpersonating; }
    public boolean relayEnabled() { return relayEnabled; }
    public String relaySlackWebhookUrl() { return relaySlackWebhookUrl; }
    public String relayTeamsWebhookUrl() { return relayTeamsWebhookUrl; }
    public List<String> relayEmailRecipients() { return relayEmailRecipients.get(); }
    public String relayConsoleUrl() { return relayConsoleUrl; }
    public boolean relayEmailEnabled() { return relayEmailEnabled; }
    public boolean relaySlackEnabled() { return relaySlackEnabled; }
    public boolean relayTeamsEnabled() { return relayTeamsEnabled; }
    public boolean relayNotifyFailures() { return relayNotifyFailures; }
    public boolean relayNotifyOperations() { return relayNotifyOperations; }
    public boolean relayNotifySuccesses() { return relayNotifySuccesses; }
    public String relaySuccessCron() { return relaySuccessCron; }
    public boolean relaySuccessCronValid() { return relaySuccessCronValid; }
    public boolean relayEmailAttachLogs() { return relayEmailAttachLogs; }
    public int relayChatInlineLogLines() { return relayChatInlineLogLines; }
    public int relayTimeoutMs() { return relayTimeoutMs; }
    public int relayMaxPerInterval() { return relayMaxPerInterval; }
    public int relayIntervalSeconds() { return relayIntervalSeconds; }
    public int relayQueueSize() { return relayQueueSize; }
    public long revision() { return revision.get(); }
}

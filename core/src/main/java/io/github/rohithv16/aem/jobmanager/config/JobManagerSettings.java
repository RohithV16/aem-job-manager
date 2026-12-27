package io.github.rohithv16.aem.jobmanager.config;

import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Modified;
import org.osgi.service.metatype.annotations.Designate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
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

    /** One definition for the annotation default, the settings fallback and the scheduler. */
    public static final String DEFAULT_AUDIT_RETENTION_CRON = "0 30 3 * * ?";

    /**
     * A pattern that matches no input. Returned for an invalid configured ticket pattern so the
     * ticket check fails closed instead of silently switching off.
     */
    private static final java.util.regex.Pattern NEVER_MATCHES =
            java.util.regex.Pattern.compile("[^\\s\\S]");

    private volatile String consoleTitle = "Jobs";
    private final AtomicReference<ParsedTopicMappings> topicMappings =
            new AtomicReference<>(new ParsedTopicMappings(List.of(), List.of()));
    private final AtomicReference<Set<String>> topicPrefixes = new AtomicReference<>(Set.of());
    private volatile boolean dynamicDiscovery = true;
    private final AtomicReference<Set<String>> hiddenTopics = new AtomicReference<>(Set.of());
    private volatile String defaultScope = "custom";
    private volatile int defaultLimit = 100;
    private volatile int maxLimit = 500;
    private volatile int maxQueryLimit = 1000;
    private volatile int queryCacheSeconds = 3;
    // BYO principals: the add-on ships none. With every list empty, only `admin` and members of a
    // configured operator or admin group can read data; everyone else gets the 403 that names these keys.
    private final AtomicReference<Set<String>> viewerGroups = new AtomicReference<>(Set.of());
    private final AtomicReference<Set<String>> operatorGroups = new AtomicReference<>(Set.of());
    private final AtomicReference<Set<String>> adminGroups = new AtomicReference<>(Set.of());
    // Prefix -> the groups allowed to read and operate on it. Empty keeps global behaviour only when
    // topicOperatorGroupsConfigured is false; all-malformed non-blank input fails closed.
    private final AtomicReference<Map<String, Set<String>>> topicOperatorGroups = new AtomicReference<>(Map.of());
    /** Raw non-blank topicOperatorGroups entries that did not parse; readiness reports them as FAIL. */
    private final AtomicReference<List<String>> invalidTopicOperatorGroups = new AtomicReference<>(List.of());
    /** True when at least one non-blank topicOperatorGroups entry was configured (valid or not). */
    private volatile boolean topicOperatorGroupsConfigured;
    // Compiled glob patterns for sensitive property names, applied before the DTO exists.
    private final AtomicReference<List<java.util.regex.Pattern>> redactPropertyPatterns = new AtomicReference<>(List.of());
    private volatile boolean topicPrefixesAbsent;
    private volatile boolean ootbOperationsAbsent;
    private volatile String environmentLabel = "";
    private volatile String topologyOverride = "";
    private volatile boolean readOnlyMode = true;
    private volatile boolean allowStop = true;
    private volatile boolean allowRetry = true;
    private volatile boolean allowRemove = true;
    private volatile boolean allowRequeue = true;
    private volatile boolean allowRerun;
    private volatile int quarantineRetentionDays = 14;
    private volatile int quarantineMaxMegabytes = 64;
    private volatile int requestRetentionHours = 24;
    private volatile boolean allowOotbOperations;
    private volatile boolean requireReason = true;
    private volatile int minReasonLength = 3;
    private volatile int auditRetentionDays = 90;
    private volatile CronSetting auditRetentionCron =
            new CronSetting(DEFAULT_AUDIT_RETENTION_CRON, true);

    /** One immutable snapshot so cron and validity can never be read half-updated. */
    private record CronSetting(String value, boolean valid) {
    }
    // Writes only by default: a page view is not a security event, and one JCR write per view does
    // not scale past a handful of operators.
    private volatile boolean auditReadOperations;
    private volatile boolean auditExports = true;
    private volatile int maxElevationMinutes = 120;

    /**
     * Null when no pattern is configured. A configured pattern that does not compile is replaced by
     * a never-matching pattern so ticket validation fails closed.
     */
    private final AtomicReference<java.util.regex.Pattern> elevationTicketPattern = new AtomicReference<>();
    /** The raw configured ticket pattern, kept so readiness can report FAIL on an invalid regex. */
    private volatile String elevationTicketPatternRaw = "";
    private volatile int maxExportRows = 5000;
    private volatile long queueWaitSloMs = 300000;
    private volatile int queueBoardStaleAfterSeconds = 180;
    private final AtomicReference<Set<String>> auditSinks = new AtomicReference<>(Set.of("jcr"));
    private volatile int auditSinkTimeoutMs = 2000;
    private volatile String readSubservice = "aem-job-manager-read";
    private volatile String writeSubservice = "aem-job-manager-write";
    private volatile String auditSubservice = "aem-job-manager-audit";
    private volatile String retentionSubservice = "aem-job-manager-retention";
    private volatile String impersonatorHeader = "x-ims-impersonator";
    // Outbound notifications. On by default; email is the default channel, and the Slack
    // and Teams URLs are opt-in OSGi properties. Recipients and URLs are never echoed by status().
    private volatile boolean relayEnabled = true;
    private volatile String relaySlackWebhookUrl = "";
    private volatile String relayTeamsWebhookUrl = "";
    private final AtomicReference<List<String>> relayEmailRecipients = new AtomicReference<>(List.of());
    private volatile String environmentAuthorDomain = "";
    private volatile boolean relayNotifyFailures = true;
    private volatile boolean relayNotifyOperations = true;
    private volatile boolean relayNotifySuccesses;
    private volatile String relaySuccessCron = "";
    private volatile boolean relaySuccessCronValid = true;
    private volatile int relayTimeoutMs = 3000;
    private volatile int relayMaxPerInterval = 30;
    private volatile int relayIntervalSeconds = 3600;
    private volatile int relayQueueSize = 100;
    private final java.util.concurrent.atomic.AtomicLong revision = new java.util.concurrent.atomic.AtomicLong();

    @Activate
    @Modified
    void activate(JobManagerConfig config, Map<String, Object> properties) {
        ParsedTopicMappings parsedTopicMappings = parseTopicMappings(config.topicMappings());
        // One atomic publish, so readiness never sees a mixed valid/invalid snapshot.
        topicMappings.set(parsedTopicMappings);
        for (String invalid : parsedTopicMappings.invalid()) {
            LOG.warn("AEM Job Manager: ignoring malformed topicMappings entry '{}'; expected "
                    + "topic or topic|Label.", invalid);
        }
        topicPrefixes.set(set(config.topicPrefixes()));
        dynamicDiscovery = config.enableDynamicDiscovery();
        hiddenTopics.set(set(config.hiddenTopics()));
        viewerGroups.set(set(config.viewerGroups()));
        operatorGroups.set(set(config.operatorGroups()));
        adminGroups.set(set(config.adminGroups()));
        ParsedTopicRules parsedTopicRules = parseTopicRulesDetailed(config.topicOperatorGroups());
        // Publish the configured flag before the rule map so a concurrent read can never observe
        // an all-malformed configuration as "empty => unrestricted".
        topicOperatorGroupsConfigured = parsedTopicRules.configured();
        invalidTopicOperatorGroups.set(parsedTopicRules.invalid());
        topicOperatorGroups.set(parsedTopicRules.rules());
        for (String invalid : parsedTopicRules.invalid()) {
            LOG.warn("AEM Job Manager: ignoring malformed topicOperatorGroups entry '{}'; expected prefix|group1,group2.",
                    invalid);
        }
        redactPropertyPatterns.set(parseRedactPatterns(config.redactPropertyPatterns()));
        // Absent key != annotation default that changes behaviour. Record which of the two
        // upgrade-sensitive keys the PID did not set so the doctor can name them instead of
        // silently changing which jobs are in scope or operable.
        topicPrefixesAbsent = properties != null && !properties.containsKey("topicPrefixes");
        ootbOperationsAbsent = properties != null && !properties.containsKey("allowOotbOperations");
        warnOnMissingUpgradeKeys();
        environmentLabel = trim(config.environmentLabel());
        readOnlyMode = config.readOnlyMode();
        allowRerun = config.allowRerun();
        quarantineRetentionDays = Math.clamp(config.quarantineRetentionDays(), 1, 3650);
        quarantineMaxMegabytes = Math.clamp(config.quarantineMaxMegabytes(), 1, 1024);
        maxQueryLimit = Math.clamp(config.maxQueryLimit(), 1, 10_000);
        maxExportRows = Math.clamp(config.maxExportRows(), 1, 100_000);
        // QueueHealthServiceImpl keeps the same floors; clamping here too keeps /diagnostics
        // honest about the value actually in effect.
        queueWaitSloMs = Math.clamp(config.queueWaitSloMs(), 1_000L, 86_400_000L);
        queueBoardStaleAfterSeconds = Math.clamp(config.queueBoardStaleAfterSeconds(), 30, 86_400);
        allowOotbOperations = config.allowOotbOperations();
        auditRetentionDays = Math.clamp(config.auditRetentionDays(),
                MIN_AUDIT_RETENTION_DAYS, 3650);
        String cron = trim(config.auditRetentionCron());
        boolean cronValid = validCron(cron);
        auditRetentionCron = new CronSetting(cron, cronValid);
        if (!cronValid) {
            LOG.warn("AEM Job Manager: auditRetentionCron ('{}') is not a valid 6 or 7 field cron "
                    + "expression; the nightly retention job is not scheduled until it is fixed.",
                    cron);
        }
        auditReadOperations = config.auditReadOperations();
        elevationTicketPatternRaw = trim(config.elevationTicketPattern());
        elevationTicketPattern.set(ticketPattern(elevationTicketPatternRaw));
        auditSinks.set(set(config.auditSinks()));
        relayEnabled = config.relayEnabled();
        relaySlackWebhookUrl = trim(config.relaySlackWebhookUrl());
        relayTeamsWebhookUrl = trim(config.relayTeamsWebhookUrl());
        relayEmailRecipients.set(List.copyOf(set(config.relayEmailRecipients())));
        environmentAuthorDomain = trim(config.environmentAuthorDomain());
        relayNotifyFailures = config.relayNotifyFailures();
        relayNotifyOperations = config.relayNotifyOperations();
        relayNotifySuccesses = config.relayNotifySuccesses();
        relaySuccessCron = trim(config.relaySuccessCron());
        relaySuccessCronValid = validCron(relaySuccessCron);
        if (!relaySuccessCron.isBlank() && !relaySuccessCronValid) {
            LOG.warn("AEM Job Manager: relaySuccessCron ('{}') is not a valid 6 or 7 field cron "
                    + "expression; the success digest is not scheduled until it is fixed.", relaySuccessCron);
        }
        warnOnPlaceholders();
        revision.incrementAndGet();
    }

    /**
     * A literal {@code $[env:...]} at runtime means the deployment variable was never substituted.
     * Say so once, at activation, instead of printing the placeholder as a label.
     */
    private void warnOnPlaceholders() {
        if (io.github.rohithv16.aem.jobmanager.service.EnvironmentIdentity.isPlaceholder(environmentLabel)) {
            LOG.warn("AEM Job Manager: environment identity placeholder was not substituted: {}. "
                    + "Set the deployment variable or the configuration value; the console reports "
                    + "environment.unresolved=true until this is fixed.", environmentLabel);
        }
    }

    /**
     * An upgrade must not change behaviour silently. When the PID is missing one of the two
     * upgrade-sensitive keys, say so once at activation: an absent {@code topicPrefixes} changes
     * what {@code scope=custom} lists, while an absent {@code allowOotbOperations} leaves platform
     * operations disabled by the annotation default (the readiness doctor carries the same WARN row
     * with the key name).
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
                    + "stay disabled unless explicitly enabled (default false).");
        }
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }

    /**
     * Structural cron validation: Quartz/Sling cron takes 6 or 7 whitespace-separated fields.
     * Null/blank and invalid expressions fail closed in the scheduler (nothing is scheduled) and
     * readiness reports FAIL.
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
            if (!validCronPart(part, min, max, names)) {
                return false;
            }
        }
        return true;
    }

    private static boolean validCronPart(String part, int min, int max,
                                         Map<String, Integer> names) {
        if (part.isEmpty()) {
            return false;
        }
        String range = part;
        int slash = part.indexOf('/');
        if (slash >= 0) {
            if (!validCronStep(part, slash, max)) {
                return false;
            }
            range = part.substring(0, slash);
            if ("*".equals(range)) {
                return true;
            }
        }
        if ("*".equals(range)) {
            return true;
        }
        return validCronRange(range, min, max, names);
    }

    private static boolean validCronStep(String part, int slash, int max) {
        if (part.indexOf('/', slash + 1) >= 0) {
            return false;
        }
        String step = part.substring(slash + 1);
        return step.matches("\\d+") && parseCronInt(step) > 0 && parseCronInt(step) <= max;
    }

    private static boolean validCronRange(String range, int min, int max,
                                          Map<String, Integer> names) {
        if (range.indexOf('-') >= 0) {
            String[] bounds = range.split("-", -1);
            if (bounds.length != 2) {
                return false;
            }
            Integer start = cronValue(bounds[0], names);
            Integer end = cronValue(bounds[1], names);
            return start != null && end != null && start >= min && end <= max && start <= end;
        }
        Integer item = cronValue(range, names);
        return item != null && item >= min && item <= max;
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
     * Keeps every valid {@code topic} / {@code topic|Label} entry verbatim and records malformed
     * entries (more than one pipe or a blank topic) so readiness can name them instead of letting
     * them disappear silently. Blank entries are ignored, not reported.
     */
    private record ParsedTopicMappings(List<String> valid, List<String> invalid) {
    }

    private static ParsedTopicMappings parseTopicMappings(String[] entries) {
        List<String> valid = new ArrayList<>();
        List<String> invalid = new ArrayList<>();
        if (entries != null) {
            for (String entry : entries) {
                if (entry == null || entry.isBlank()) {
                    continue;
                }
                String[] parts = entry.split("\\|", -1);
                if (parts.length > 2 || parts[0].trim().isEmpty()) {
                    invalid.add(entry.trim());
                    continue;
                }
                valid.add(entry);
            }
        }
        return new ParsedTopicMappings(List.copyOf(valid), List.copyOf(invalid));
    }

    /**
     * Parses {@code prefix|group1,group2} entries into a prefix → groups map.
     *
     * <p>An entry without a separator, a prefix or at least one group is not a rule and is dropped:
     * a malformed line must never turn into a rule that matches every topic. The map is empty when
     * nothing usable was configured, which is the "no scope, global behaviour" case.</p>
     */
    static Map<String, Set<String>> parseTopicRules(String[] entries) {
        return parseTopicRulesDetailed(entries).rules();
    }

    private record ParsedTopicRules(Map<String, Set<String>> rules, List<String> invalid,
                                    boolean configured) {
    }

    private static ParsedTopicRules parseTopicRulesDetailed(String[] entries) {
        Map<String, Set<String>> rules = new LinkedHashMap<>();
        List<String> invalid = new ArrayList<>();
        boolean configured = false;
        if (entries != null) {
            for (String entry : entries) {
                if (entry == null || entry.isBlank()) {
                    continue;
                }
                configured = true;
                String prefix = topicPrefix(entry);
                if (prefix == null) {
                    invalid.add(entry.trim());
                    continue;
                }
                Set<String> groups = topicGroups(entry);
                if (groups.isEmpty()) {
                    invalid.add(entry.trim());
                    continue;
                }
                // Duplicate prefixes merge rather than overwrite: one prefix can be split across
                // entries, and an earlier group list must not disappear silently.
                rules.computeIfAbsent(prefix, ignored -> new LinkedHashSet<>()).addAll(groups);
            }
        }
        Map<String, Set<String>> frozen = new LinkedHashMap<>();
        rules.forEach((prefix, groups) -> frozen.put(prefix,
                java.util.Collections.unmodifiableSet(new LinkedHashSet<>(groups))));
        return new ParsedTopicRules(java.util.Collections.unmodifiableMap(frozen),
                List.copyOf(invalid), configured);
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
    public String[] topicMappings() { return topicMappings.get().valid().toArray(new String[0]); }
    /** Malformed non-blank topicMappings entries, for readiness reporting. */
    public List<String> invalidTopicMappings() { return topicMappings.get().invalid(); }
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
    /** Prefix → the groups allowed to operate on it. Empty means no topic scope. */
    public Map<String, Set<String>> topicOperatorGroups() { return topicOperatorGroups.get(); }
    /** Malformed non-blank topicOperatorGroups entries, for readiness reporting. */
    public List<String> invalidTopicOperatorGroups() { return invalidTopicOperatorGroups.get(); }

    /**
     * True when at least one non-blank topicOperatorGroups entry was configured. If the parsed map
     * is empty while this is true, every entry was malformed and topic scope must fail closed.
     */
    public boolean topicOperatorGroupsConfigured() { return topicOperatorGroupsConfigured; }
    /** Compiled, case-insensitive glob patterns for sensitive property names. */
    public List<java.util.regex.Pattern> redactPropertyPatterns() { return redactPropertyPatterns.get(); }
    /** True when the PID did not set {@code topicPrefixes}; empty then means "no custom topics". */
    public boolean topicPrefixesAbsent() { return topicPrefixesAbsent; }
    /** True when the PID did not set {@code allowOotbOperations}; the annotation default false applies. */
    public boolean ootbOperationsAbsent() { return ootbOperationsAbsent; }
    public String environmentLabel() { return environmentLabel; }
    public String topologyOverride() { return topologyOverride; }
    public boolean readOnlyMode() { return readOnlyMode; }
    public boolean allowStop() { return allowStop; }
    public boolean allowRetry() { return allowRetry; }
    public boolean allowRemove() { return allowRemove; }
    public boolean allowRequeue() { return allowRequeue; }
    public boolean allowRerun() { return allowRerun; }
    public int quarantineRetentionDays() { return quarantineRetentionDays; }
    public int quarantineMaxMegabytes() { return quarantineMaxMegabytes; }
    public int requestRetentionHours() { return requestRetentionHours; }
    public boolean allowOotbOperations() { return allowOotbOperations; }
    public boolean requireReason() { return requireReason; }
    public int minReasonLength() { return minReasonLength; }
    public int auditRetentionDays() { return auditRetentionDays; }
    public String auditRetentionCron() { return auditRetentionCron.value(); }
    /** Read from the same immutable snapshot as {@link #auditRetentionCron()}. */
    public boolean auditRetentionCronValid() { return auditRetentionCron.valid(); }
    public boolean auditReadOperations() { return auditReadOperations; }
    public boolean auditExports() { return auditExports; }
    public int maxElevationMinutes() { return maxElevationMinutes; }
    /** The optional ticket pattern a grant must match, or null when the check is off. */
    public java.util.regex.Pattern elevationTicketPattern() { return elevationTicketPattern.get(); }
    /** The raw configured pattern, so readiness can report a pattern that does not compile. */
    public String elevationTicketPatternRaw() { return elevationTicketPatternRaw; }
    public int maxExportRows() { return maxExportRows; }
    public long queueWaitSloMs() { return queueWaitSloMs; }
    public int queueBoardStaleAfterSeconds() { return queueBoardStaleAfterSeconds; }
    public Set<String> auditSinks() { return auditSinks.get(); }
    public int auditSinkTimeoutMs() { return auditSinkTimeoutMs; }
    public String readSubservice() { return readSubservice; }
    public String writeSubservice() { return writeSubservice; }
    public String auditSubservice() { return auditSubservice; }
    public String retentionSubservice() { return retentionSubservice; }
    public String impersonatorHeader() { return impersonatorHeader; }
    public boolean relayEnabled() { return relayEnabled; }
    public String relaySlackWebhookUrl() { return relaySlackWebhookUrl; }
    public String relayTeamsWebhookUrl() { return relayTeamsWebhookUrl; }
    public List<String> relayEmailRecipients() { return relayEmailRecipients.get(); }
    public String environmentAuthorDomain() { return environmentAuthorDomain; }
    public boolean relayNotifyFailures() { return relayNotifyFailures; }
    public boolean relayNotifyOperations() { return relayNotifyOperations; }
    public boolean relayNotifySuccesses() { return relayNotifySuccesses; }
    public String relaySuccessCron() { return relaySuccessCron; }
    public boolean relaySuccessCronValid() { return relaySuccessCronValid; }
    public int relayTimeoutMs() { return relayTimeoutMs; }
    public int relayMaxPerInterval() { return relayMaxPerInterval; }
    public int relayIntervalSeconds() { return relayIntervalSeconds; }
    public int relayQueueSize() { return relayQueueSize; }
    public long revision() { return revision.get(); }
}

package io.github.rohithv16.aem.jobmanager.config;

import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Modified;
import org.osgi.service.metatype.annotations.Designate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Immutable snapshot of the main configuration, shared by all services.
 */
@Component(service = JobManagerSettings.class, immediate = true,
        configurationPid = "io.github.rohithv16.aem.jobmanager.config.JobManagerConfig")
@Designate(ocd = JobManagerConfig.class)
public class JobManagerSettings {

    private static final Logger LOG = LoggerFactory.getLogger(JobManagerSettings.class);

    private volatile String consoleTitle = "Jobs";
    private volatile String[] topicMappings = new String[0];
    private volatile Set<String> topicPrefixes = Set.of();
    private volatile boolean dynamicDiscovery = true;
    private volatile Set<String> hiddenTopics = Set.of();
    private volatile String defaultScope = "custom";
    private volatile int defaultLimit = 100;
    private volatile int maxLimit = 500;
    private volatile int maxQueryLimit = 1000;
    private volatile int queryCacheSeconds = 3;
    // BYO principals: the add-on ships none. With every list empty, only `admin` and members of a
    // configured admin group can read data; everyone else gets the 403 that names these keys.
    private volatile Set<String> viewerGroups = Set.of();
    private volatile Set<String> operatorGroups = Set.of();
    private volatile Set<String> adminGroups = Set.of();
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
    private volatile boolean allowOotbOperations;
    private volatile int maxBulkActions = 25;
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
    private volatile String edgeProbeUrl = "";
    private volatile boolean vendorEnabled;
    private volatile String vendorId = "";
    private volatile String vendorName = "";
    private volatile String[] vendorTopicPatterns = new String[0];
    private volatile String vendorOwner = "";
    private volatile String vendorContact = "";
    private volatile int vendorSlaMinutes;
    private volatile int maxExportRows = 5000;
    private volatile long queueWaitSloMs = 300000;
    private volatile int queueBoardStaleAfterSeconds = 180;
    private volatile Set<String> auditSinks = Set.of("jcr");
    private volatile int auditSinkTimeoutMs = 2000;
    private volatile String webhookUrl = "";
    private volatile int webhookTimeoutMs = 3000;
    private volatile int webhookQueueSize = 500;
    private volatile int webhookRetries = 2;
    private volatile String serviceSubservice = "aem-job-manager-service";
    private volatile String readSubservice = "aem-job-manager-read";
    private volatile String writeSubservice = "aem-job-manager-write";
    private volatile String auditSubservice = "aem-job-manager-audit";
    private volatile String retentionSubservice = "aem-job-manager-retention";
    private volatile String auditKeySecret = "$[secret:JM_AUDIT_KEY]";
    private volatile boolean auditSeal = true;
    private volatile String allowedImsOrg = "";
    private volatile Set<String> allowedEmailDomains = Set.of();
    private volatile boolean allowImsBypass;
    private volatile String imsOrgHeader = "x-ims-org";
    private volatile String imsEmailHeader = "x-ims-email";
    private volatile String impersonatorHeader = "x-ims-impersonator";
    private volatile boolean blockWritesWhileImpersonating;
    // F8.11: outbound notifications. Off by default; the Slack and Teams URLs are resolved from
    // deployment variables whose NAMES are configured here. Email recipients are not secrets.
    private volatile boolean relayEnabled;
    private volatile String relaySlackWebhookEnv = "AJM_RELAY_SLACK_WEBHOOK";
    private volatile String relayTeamsWebhookEnv = "AJM_RELAY_TEAMS_WEBHOOK";
    private volatile List<String> relayEmailRecipients = List.of();
    private volatile String relayConsoleUrl = "";
    private volatile int relayTimeoutMs = 3000;
    private volatile int relayMaxPerInterval = 30;
    private volatile int relayIntervalSeconds = 3600;
    private volatile int relayQueueSize = 100;
    private final java.util.concurrent.atomic.AtomicLong revision = new java.util.concurrent.atomic.AtomicLong();

    @Activate
    @Modified
    void activate(JobManagerConfig config, Map<String, Object> properties) {
        consoleTitle = config.consoleTitle();
        topicMappings = config.topicMappings() == null ? new String[0] : config.topicMappings().clone();
        topicPrefixes = set(config.topicPrefixes());
        dynamicDiscovery = config.enableDynamicDiscovery();
        hiddenTopics = set(config.hiddenTopics());
        defaultScope = config.defaultScope();
        defaultLimit = Math.max(1, config.defaultLimit());
        maxLimit = Math.max(defaultLimit, config.maxLimit());
        maxQueryLimit = Math.max(maxLimit, config.maxQueryLimit());
        queryCacheSeconds = Math.max(0, config.queryCacheSeconds());
        viewerGroups = set(config.viewerGroups());
        operatorGroups = set(config.operatorGroups());
        adminGroups = set(config.adminGroups());
        managedGroups = config.managedGroups();
        // H3: absent key != annotation default that changes behaviour. Record which of the two
        // upgrade-sensitive keys the PID did not set so the doctor can name them instead of
        // silently changing which jobs are in scope or operable.
        topicPrefixesAbsent = properties != null && !properties.containsKey("topicPrefixes");
        ootbOperationsAbsent = properties != null && !properties.containsKey("allowOotbOperations");
        warnOnMissingUpgradeKeys();
        environmentId = trim(config.environmentId());
        regionId = trim(config.regionId());
        environmentLabel = trim(config.environmentLabel());
        topologyOverride = trim(config.topologyOverride());
        readOnlyMode = config.readOnlyMode();
        allowStop = config.allowStop();
        allowRetry = config.allowRetry();
        allowRemove = config.allowRemove();
        allowRequeue = config.allowRequeue();
        allowRerun = config.allowRerun();
        allowSchedule = config.allowSchedule();
        scheduleHorizonDays = Math.max(1, config.scheduleHorizonDays());
        quarantineRetentionDays = Math.max(1, config.quarantineRetentionDays());
        quarantineMaxMegabytes = Math.max(1, config.quarantineMaxMegabytes());
        allowOotbOperations = config.allowOotbOperations();
        maxBulkActions = Math.max(1, config.maxBulkActions());
        requireReason = config.requireReason();
        minReasonLength = Math.max(1, config.minReasonLength());
        auditRetentionDays = Math.max(1, config.auditRetentionDays());
        auditReadOperations = config.auditReadOperations();
        auditExports = config.auditExports();
        metricsEnabled = config.metricsEnabled();
        metricsIntervalSeconds = Math.max(15, config.metricsIntervalSeconds());
        metricsRetentionHours = Math.max(1, config.metricsRetentionHours());
        allowElevation = config.allowElevation();
        maxElevationMinutes = Math.max(5, Math.min(240, config.maxElevationMinutes()));
        edgeProbeUrl = config.edgeProbeUrl() == null ? "" : config.edgeProbeUrl().trim();
        vendorEnabled = config.vendorEnabled();
        vendorId = config.vendorId() == null ? "" : config.vendorId().trim();
        vendorName = config.vendorName() == null ? "" : config.vendorName().trim();
        vendorTopicPatterns = config.vendorTopicPatterns() == null ? new String[0] : config.vendorTopicPatterns().clone();
        vendorOwner = config.vendorOwner() == null ? "" : config.vendorOwner().trim();
        vendorContact = config.vendorContact() == null ? "" : config.vendorContact().trim();
        vendorSlaMinutes = Math.max(0, config.vendorSlaMinutes());
        maxExportRows = Math.max(1, config.maxExportRows());
        queueWaitSloMs = Math.max(60_000L, config.queueWaitSloMs());
        queueBoardStaleAfterSeconds = Math.max(30, config.queueBoardStaleAfterSeconds());
        auditSinks = set(config.auditSinks());
        auditSinkTimeoutMs = Math.max(100, Math.min(30_000, config.auditSinkTimeoutMs()));
        webhookUrl = config.webhookUrl() == null ? "" : config.webhookUrl().trim();
        webhookTimeoutMs = Math.max(250, Math.min(30_000, config.webhookTimeoutMs()));
        webhookQueueSize = Math.max(10, Math.min(10_000, config.webhookQueueSize()));
        webhookRetries = Math.max(0, Math.min(5, config.webhookRetries()));
        serviceSubservice = config.serviceSubservice();
        readSubservice = name(config.readSubservice(), "aem-job-manager-read");
        writeSubservice = name(config.writeSubservice(), "aem-job-manager-write");
        auditSubservice = name(config.auditSubservice(), "aem-job-manager-audit");
        retentionSubservice = name(config.retentionSubservice(), "aem-job-manager-retention");
        auditKeySecret = trim(config.auditKeySecret());
        auditSeal = config.auditSeal();
        allowedImsOrg = trim(config.allowedImsOrg());
        allowedEmailDomains = set(config.allowedEmailDomains());
        allowImsBypass = config.allowImsBypass();
        imsOrgHeader = name(config.imsOrgHeader(), "x-ims-org");
        imsEmailHeader = name(config.imsEmailHeader(), "x-ims-email");
        impersonatorHeader = name(config.impersonatorHeader(), "x-ims-impersonator");
        blockWritesWhileImpersonating = config.blockWritesWhileImpersonating();
        relayEnabled = config.relayEnabled();
        relaySlackWebhookEnv = name(config.relaySlackWebhookEnv(), "AJM_RELAY_SLACK_WEBHOOK");
        relayTeamsWebhookEnv = name(config.relayTeamsWebhookEnv(), "AJM_RELAY_TEAMS_WEBHOOK");
        relayEmailRecipients = List.copyOf(set(config.relayEmailRecipients()));
        relayConsoleUrl = trim(config.relayConsoleUrl());
        relayTimeoutMs = Math.max(250, Math.min(30_000, config.relayTimeoutMs()));
        relayMaxPerInterval = Math.max(1, Math.min(1000, config.relayMaxPerInterval()));
        relayIntervalSeconds = Math.max(5, Math.min(86_400, config.relayIntervalSeconds()));
        relayQueueSize = Math.max(1, Math.min(10_000, config.relayQueueSize()));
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
                if (unresolved.length() > 0) {
                    unresolved.append(", ");
                }
                unresolved.append(value);
            }
        }
        if (unresolved.length() > 0) {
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

    private static String name(String value, String fallback) {
        String trimmed = trim(value);
        return trimmed.isEmpty() ? fallback : trimmed;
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

    public String consoleTitle() { return consoleTitle; }
    public String[] topicMappings() { return topicMappings.clone(); }
    public Set<String> topicPrefixes() { return topicPrefixes; }
    public boolean dynamicDiscovery() { return dynamicDiscovery; }
    public Set<String> hiddenTopics() { return hiddenTopics; }
    public String defaultScope() { return defaultScope; }
    public int defaultLimit() { return defaultLimit; }
    public int maxLimit() { return maxLimit; }
    public int maxQueryLimit() { return maxQueryLimit; }
    public int queryCacheSeconds() { return queryCacheSeconds; }
    public Set<String> viewerGroups() { return viewerGroups; }
    public Set<String> operatorGroups() { return operatorGroups; }
    public Set<String> adminGroups() { return adminGroups; }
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
    public boolean allowOotbOperations() { return allowOotbOperations; }
    public int maxBulkActions() { return maxBulkActions; }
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
    public String edgeProbeUrl() { return edgeProbeUrl; }
    public boolean vendorEnabled() { return vendorEnabled; }
    public String vendorId() { return vendorId; }
    public String vendorName() { return vendorName; }
    public String[] vendorTopicPatterns() { return vendorTopicPatterns.clone(); }
    public String vendorOwner() { return vendorOwner; }
    public String vendorContact() { return vendorContact; }
    public int vendorSlaMinutes() { return vendorSlaMinutes; }
    public int maxExportRows() { return maxExportRows; }
    public long queueWaitSloMs() { return queueWaitSloMs; }
    public int queueBoardStaleAfterSeconds() { return queueBoardStaleAfterSeconds; }
    public Set<String> auditSinks() { return auditSinks; }
    public int auditSinkTimeoutMs() { return auditSinkTimeoutMs; }
    public String webhookUrl() { return webhookUrl; }
    public int webhookTimeoutMs() { return webhookTimeoutMs; }
    public int webhookQueueSize() { return webhookQueueSize; }
    public int webhookRetries() { return webhookRetries; }
    public String serviceSubservice() { return serviceSubservice; }
    public String readSubservice() { return readSubservice; }
    public String writeSubservice() { return writeSubservice; }
    public String auditSubservice() { return auditSubservice; }
    public String retentionSubservice() { return retentionSubservice; }
    public String auditKeySecret() { return auditKeySecret; }
    public boolean auditSeal() { return auditSeal; }
    public String allowedImsOrg() { return allowedImsOrg; }
    public Set<String> allowedEmailDomains() { return allowedEmailDomains; }
    public boolean allowImsBypass() { return allowImsBypass; }
    public String imsOrgHeader() { return imsOrgHeader; }
    public String imsEmailHeader() { return imsEmailHeader; }
    public String impersonatorHeader() { return impersonatorHeader; }
    public boolean blockWritesWhileImpersonating() { return blockWritesWhileImpersonating; }
    public boolean relayEnabled() { return relayEnabled; }
    public String relaySlackWebhookEnv() { return relaySlackWebhookEnv; }
    public String relayTeamsWebhookEnv() { return relayTeamsWebhookEnv; }
    public List<String> relayEmailRecipients() { return relayEmailRecipients; }
    public String relayConsoleUrl() { return relayConsoleUrl; }
    public int relayTimeoutMs() { return relayTimeoutMs; }
    public int relayMaxPerInterval() { return relayMaxPerInterval; }
    public int relayIntervalSeconds() { return relayIntervalSeconds; }
    public int relayQueueSize() { return relayQueueSize; }
    public long revision() { return revision.get(); }
}

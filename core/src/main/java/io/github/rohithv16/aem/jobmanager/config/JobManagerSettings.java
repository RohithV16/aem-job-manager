package io.github.rohithv16.aem.jobmanager.config;

import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Modified;
import org.osgi.service.metatype.annotations.Designate;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Immutable snapshot of the main configuration, shared by all services.
 */
@Component(service = JobManagerSettings.class, immediate = true,
        configurationPid = "io.github.rohithv16.aem.jobmanager.config.JobManagerConfig")
@Designate(ocd = JobManagerConfig.class)
public class JobManagerSettings {

    private volatile String consoleTitle = "Jobs";
    private volatile String[] topicMappings = new String[0];
    private volatile Set<String> topicPrefixes = Set.of("com/mandg/", "com/prudential/");
    private volatile boolean dynamicDiscovery = true;
    private volatile Set<String> hiddenTopics = Set.of();
    private volatile String defaultScope = "custom";
    private volatile int defaultLimit = 100;
    private volatile int maxLimit = 500;
    private volatile int maxQueryLimit = 1000;
    private volatile int queryCacheSeconds = 3;
    private volatile int statsCacheSeconds = 5;
    private volatile Set<String> viewerGroups = Set.of("aem-job-manager-viewers");
    private volatile Set<String> operatorGroups = Set.of("aem-job-manager-operators");
    private volatile Set<String> adminGroups = Set.of("aem-job-manager-admins");
    private volatile boolean readOnlyMode;
    private volatile boolean allowStop = true;
    private volatile boolean allowRetry = true;
    private volatile boolean allowRemove = true;
    private volatile boolean allowRequeue = true;
    private volatile boolean allowOotbOperations;
    private volatile int maxBulkActions = 25;
    private volatile boolean requireReason = true;
    private volatile int minReasonLength = 3;
    private volatile int auditRetentionDays = 90;
    private volatile boolean auditListReads;
    private volatile boolean auditDetailReads = true;
    private volatile boolean auditExports = true;
    private volatile boolean metricsEnabled = true;
    private volatile int metricsIntervalSeconds = 60;
    private volatile int metricsRetentionHours = 168;
    private volatile boolean vendorHealthEnabled = true;
    private volatile int vendorHealthCacheSeconds = 60;
    private volatile int vendorHealthTimeoutMs = 2000;
    private volatile int maxExportRows = 5000;
    private volatile String serviceSubservice = "aem-job-manager-service";
    private final java.util.concurrent.atomic.AtomicLong revision = new java.util.concurrent.atomic.AtomicLong();

    @Activate
    @Modified
    void activate(JobManagerConfig config) {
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
        statsCacheSeconds = Math.max(0, config.statsCacheSeconds());
        viewerGroups = set(config.viewerGroups());
        operatorGroups = set(config.operatorGroups());
        adminGroups = set(config.adminGroups());
        readOnlyMode = config.readOnlyMode();
        allowStop = config.allowStop();
        allowRetry = config.allowRetry();
        allowRemove = config.allowRemove();
        allowRequeue = config.allowRequeue();
        allowOotbOperations = config.allowOotbOperations();
        maxBulkActions = Math.max(1, config.maxBulkActions());
        requireReason = config.requireReason();
        minReasonLength = Math.max(1, config.minReasonLength());
        auditRetentionDays = Math.max(1, config.auditRetentionDays());
        auditListReads = config.auditListReads();
        auditDetailReads = config.auditDetailReads();
        auditExports = config.auditExports();
        metricsEnabled = config.metricsEnabled();
        metricsIntervalSeconds = Math.max(15, config.metricsIntervalSeconds());
        metricsRetentionHours = Math.max(1, config.metricsRetentionHours());
        vendorHealthEnabled = config.vendorHealthEnabled();
        vendorHealthCacheSeconds = Math.max(1, config.vendorHealthCacheSeconds());
        vendorHealthTimeoutMs = Math.max(250, config.vendorHealthTimeoutMs());
        maxExportRows = Math.max(1, config.maxExportRows());
        serviceSubservice = config.serviceSubservice();
        revision.incrementAndGet();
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
    public int statsCacheSeconds() { return statsCacheSeconds; }
    public Set<String> viewerGroups() { return viewerGroups; }
    public Set<String> operatorGroups() { return operatorGroups; }
    public Set<String> adminGroups() { return adminGroups; }
    public boolean readOnlyMode() { return readOnlyMode; }
    public boolean allowStop() { return allowStop; }
    public boolean allowRetry() { return allowRetry; }
    public boolean allowRemove() { return allowRemove; }
    public boolean allowRequeue() { return allowRequeue; }
    public boolean allowOotbOperations() { return allowOotbOperations; }
    public int maxBulkActions() { return maxBulkActions; }
    public boolean requireReason() { return requireReason; }
    public int minReasonLength() { return minReasonLength; }
    public int auditRetentionDays() { return auditRetentionDays; }
    public boolean auditListReads() { return auditListReads; }
    public boolean auditDetailReads() { return auditDetailReads; }
    public boolean auditExports() { return auditExports; }
    public boolean metricsEnabled() { return metricsEnabled; }
    public int metricsIntervalSeconds() { return metricsIntervalSeconds; }
    public int metricsRetentionHours() { return metricsRetentionHours; }
    public boolean vendorHealthEnabled() { return vendorHealthEnabled; }
    public int vendorHealthCacheSeconds() { return vendorHealthCacheSeconds; }
    public int vendorHealthTimeoutMs() { return vendorHealthTimeoutMs; }
    public int maxExportRows() { return maxExportRows; }
    public String serviceSubservice() { return serviceSubservice; }
    public long revision() { return revision.get(); }
}

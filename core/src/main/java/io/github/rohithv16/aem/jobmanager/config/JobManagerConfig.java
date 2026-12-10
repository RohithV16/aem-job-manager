package io.github.rohithv16.aem.jobmanager.config;

import org.osgi.service.metatype.annotations.AttributeDefinition;
import org.osgi.service.metatype.annotations.AttributeType;
import org.osgi.service.metatype.annotations.ObjectClassDefinition;

/**
 * Main OSGi configuration for the AEM Job Manager console.
 *
 * <p>Every property is read at runtime by {@code JobManagerSettings}, so changes in the
 * OSGi web console (or a Cloud Manager config pipeline) apply without a bundle rebuild.</p>
 */
@ObjectClassDefinition(
        name = "AEM Job Manager",
        description = "Permissions, query limits, write operations, audit and metrics for the Jobs console."
)
public @interface JobManagerConfig {

    @AttributeDefinition(
            name = "Console title",
            description = "Title shown in the Jobs console header."
    )
    String consoleTitle() default "Jobs";

    @AttributeDefinition(
            name = "Custom topic mappings",
            description = "One entry per topic: topic|Label|vendorId. vendorId is optional. "
                    + "Use exact Sling job topics (for example com/acme/import)."
    )
    String[] topicMappings() default {};

    @AttributeDefinition(
            name = "Custom topic prefixes",
            description = "Topics starting with one of these prefixes are treated as application jobs. "
                    + "Empty means every discovered topic is treated as custom."
    )
    String[] topicPrefixes() default { "com/mandg/", "com/prudential/" };

    @AttributeDefinition(
            name = "Dynamic handler discovery",
            description = "Discover JobConsumer/JobExecutor service registrations at runtime and add their topics.",
            type = AttributeType.BOOLEAN
    )
    boolean enableDynamicDiscovery() default true;

    @AttributeDefinition(
            name = "Hidden topics",
            description = "Topics that must never be listed or operated on, even when discovered.",
            type = AttributeType.STRING
    )
    String[] hiddenTopics() default {};

    @AttributeDefinition(
            name = "Default scope",
            description = "Initial scope: custom, ootb, all or vendor:<id>."
    )
    String defaultScope() default "custom";

    @AttributeDefinition(name = "Default page size", type = AttributeType.INTEGER)
    int defaultLimit() default 100;

    @AttributeDefinition(name = "Maximum page size", type = AttributeType.INTEGER)
    int maxLimit() default 500;

    @AttributeDefinition(
            name = "Maximum jobs fetched per topic query",
            description = "Upper bound passed to JobManager.findJobs for each topic/query type. "
                    + "Higher values cost more heap and time on busy instances.",
            type = AttributeType.INTEGER
    )
    int maxQueryLimit() default 1000;

    @AttributeDefinition(
            name = "List response cache (seconds)",
            description = "Short-lived cache and ETag window for identical list queries. 0 disables caching.",
            type = AttributeType.INTEGER
    )
    int queryCacheSeconds() default 3;

    @AttributeDefinition(
            name = "Statistics cache (seconds)",
            type = AttributeType.INTEGER
    )
    int statsCacheSeconds() default 5;

    @AttributeDefinition(
            name = "Viewer groups",
            description = "Groups allowed to open the console, list jobs and read details."
    )
    String[] viewerGroups() default { "aem-job-manager-viewers" };

    @AttributeDefinition(
            name = "Operator groups",
            description = "Groups allowed to stop, retry and requeue jobs (plus everything viewers can do)."
    )
    String[] operatorGroups() default { "aem-job-manager-operators" };

    @AttributeDefinition(
            name = "Administrator groups",
            description = "Groups allowed to remove history entries, purge audit and view vendor secrets metadata "
                    + "(plus everything operators can do). The built-in administrators group is always an administrator."
    )
    String[] adminGroups() default { "aem-job-manager-admins" };

    @AttributeDefinition(
            name = "Read-only mode",
            description = "Disable every write action regardless of role. Useful for production freezes.",
            type = AttributeType.BOOLEAN
    )
    boolean readOnlyMode() default false;

    @AttributeDefinition(name = "Allow stop", type = AttributeType.BOOLEAN)
    boolean allowStop() default true;

    @AttributeDefinition(name = "Allow retry", type = AttributeType.BOOLEAN)
    boolean allowRetry() default true;

    @AttributeDefinition(name = "Allow remove from history", type = AttributeType.BOOLEAN)
    boolean allowRemove() default true;

    @AttributeDefinition(name = "Allow requeue (clone)", type = AttributeType.BOOLEAN)
    boolean allowRequeue() default true;

    @AttributeDefinition(
            name = "Allow operations on out-of-the-box topics",
            description = "When false, stop/retry/remove/requeue are restricted to custom topics. "
                    + "Keep this false unless platform jobs are explicitly in scope.",
            type = AttributeType.BOOLEAN
    )
    boolean allowOotbOperations() default false;

    @AttributeDefinition(name = "Maximum jobs per bulk action", type = AttributeType.INTEGER)
    int maxBulkActions() default 25;

    @AttributeDefinition(
            name = "Require a reason",
            description = "Require an operator-supplied reason for destructive actions.",
            type = AttributeType.BOOLEAN
    )
    boolean requireReason() default true;

    @AttributeDefinition(name = "Minimum reason length", type = AttributeType.INTEGER)
    int minReasonLength() default 3;

    @AttributeDefinition(
            name = "Audit retention (days)",
            description = "Audit records older than this are deleted by the nightly retention task.",
            type = AttributeType.INTEGER
    )
    int auditRetentionDays() default 90;

    @AttributeDefinition(
            name = "Audit list reads",
            description = "Record a LIST event for every list request. Noisy on auto-refresh; off by default.",
            type = AttributeType.BOOLEAN
    )
    boolean auditListReads() default false;

    @AttributeDefinition(
            name = "Audit detail reads",
            description = "Record a VIEW event when a job detail is opened.",
            type = AttributeType.BOOLEAN
    )
    boolean auditDetailReads() default true;

    @AttributeDefinition(
            name = "Audit exports",
            description = "Record an EXPORT event for audit/log/property exports.",
            type = AttributeType.BOOLEAN
    )
    boolean auditExports() default true;

    @AttributeDefinition(
            name = "Metrics snapshots",
            description = "Persist a lightweight statistics snapshot at most once per interval while the console is used.",
            type = AttributeType.BOOLEAN
    )
    boolean metricsEnabled() default true;

    @AttributeDefinition(name = "Metrics interval (seconds)", type = AttributeType.INTEGER)
    int metricsIntervalSeconds() default 60;

    @AttributeDefinition(name = "Metrics retention (hours)", type = AttributeType.INTEGER)
    int metricsRetentionHours() default 168;

    @AttributeDefinition(
            name = "Vendor health checks",
            description = "Allow the vendors card to call the configured OAG health endpoint.",
            type = AttributeType.BOOLEAN
    )
    boolean vendorHealthEnabled() default true;

    @AttributeDefinition(name = "Vendor health cache (seconds)", type = AttributeType.INTEGER)
    int vendorHealthCacheSeconds() default 60;

    @AttributeDefinition(name = "Vendor health timeout (ms)", type = AttributeType.INTEGER)
    int vendorHealthTimeoutMs() default 2000;

    @AttributeDefinition(
            name = "Maximum export rows",
            description = "Upper bound for CSV/JSON exports.",
            type = AttributeType.INTEGER
    )
    int maxExportRows() default 5000;

    @AttributeDefinition(
            name = "Service user subservice",
            description = "Subservice name used to obtain the audit/metrics writer resolver. "
                    + "Must match the ServiceUserMapper amendment shipped with this package."
    )
    String serviceSubservice() default "aem-job-manager-service";
}

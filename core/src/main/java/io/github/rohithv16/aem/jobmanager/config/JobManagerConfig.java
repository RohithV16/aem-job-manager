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
        description = "Permissions, query limits, write operations, audit, metrics and the vendor mapping "
                + "for the Jobs console."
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
                    + "Empty (the shipped default) means the application-jobs scope is empty: it returns no "
                    + "rows and says why, instead of listing every topic on the instance. scope=all is the "
                    + "explicit way to see everything."
    )
    String[] topicPrefixes() default {};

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
            name = "Server-side list cache (seconds)",
            description = "In-memory cache for identical list queries inside the bundle. 0 disables it. "
                    + "Responses are never cached by the browser: every endpoint sends Cache-Control: no-store.",
            type = AttributeType.INTEGER
    )
    int queryCacheSeconds() default 3;

    @AttributeDefinition(
            name = "Manage the console groups",
            description = "Deprecated and always false in practice: the add-on ships NO principals. The "
                    + "package's repoinit used to create aem-job-manager-viewers/operators/admins; that is "
                    + "removed. Permissions come only from viewerGroups/operatorGroups/adminGroups, whatever "
                    + "your organization calls them. The flag is kept so an existing PID still deserializes."
    )
    boolean managedGroups() default false;

    @AttributeDefinition(
            name = "Environment id",
            description = "Stable id of this environment, used in /meta, audit rows and the CSV header so two "
                    + "deployments are distinguishable. Supports the AEM $[env:NAME] placeholder; a "
                    + "placeholder that is still literal at runtime is reported as unresolved, never as a label."
    )
    String environmentId() default "";

    @AttributeDefinition(name = "Region id",
            description = "Region or data-center id, shown next to the environment id.")
    String regionId() default "";

    @AttributeDefinition(name = "Environment label",
            description = "Human-readable label (for example Production EU). Falls back to the environment id.")
    String environmentLabel() default "";

    @AttributeDefinition(
            name = "Topology override (diagnostics)",
            description = "Leave empty to detect the platform. aemaacs/sdk/ams/unknown forces the profile; "
                    + "publish forces the publish tier (read-only) without a publish instance. Used to verify "
                    + "the console's link and write gating; it never upgrades the detected tier silently."
    )
    String topologyOverride() default "";

    @AttributeDefinition(
            name = "Viewer groups",
            description = "Groups allowed to open the console, list jobs and read details. Empty (the shipped "
                    + "default) means only the admin user and the configured administrator groups can read data: "
                    + "the add-on creates no groups of its own. Names are yours."
    )
    String[] viewerGroups() default {};

    @AttributeDefinition(
            name = "Operator groups",
            description = "Groups allowed to stop, retry and requeue jobs (plus everything viewers can do). "
                    + "Empty means no role can operate jobs."
    )
    String[] operatorGroups() default {};

    @AttributeDefinition(
            name = "Administrator groups",
            description = "Groups allowed to remove history entries, purge audit and view vendor secrets metadata "
                    + "(plus everything operators can do). The built-in admin user is always an administrator. "
                    + "Names are yours; the add-on creates no groups."
    )
    String[] adminGroups() default {};

    @AttributeDefinition(
            name = "Read-only mode",
            description = "Disable every write action regardless of role. Defaults to on, so a freshly "
                    + "installed console cannot stop, retry, remove or requeue jobs until an operator "
                    + "explicitly enables writes.",
            type = AttributeType.BOOLEAN
    )
    boolean readOnlyMode() default true;

    @AttributeDefinition(name = "Allow stop", type = AttributeType.BOOLEAN)
    boolean allowStop() default true;

    @AttributeDefinition(name = "Allow retry", type = AttributeType.BOOLEAN)
    boolean allowRetry() default true;

    @AttributeDefinition(name = "Allow remove from history", type = AttributeType.BOOLEAN)
    boolean allowRemove() default true;

    @AttributeDefinition(name = "Allow requeue (clone)", type = AttributeType.BOOLEAN)
    boolean allowRequeue() default true;

    /**
     * Re-running a job that already SUCCEEDED is not a retry: it repeats whatever side effects the
     * first run had. Off by default, and separate from {@code allowRequeue}, so cloning a finished
     * job cannot quietly re-execute production work.
     */
    @AttributeDefinition(
            name = "Allow re-running succeeded jobs",
            description = "When false, requeueing a SUCCEEDED job is refused with RERUN_NOT_ALLOWED. Keep it off ",
            type = AttributeType.BOOLEAN
    )
    boolean allowRerun() default false;

    @AttributeDefinition(name = "Allow scheduled retries", type = AttributeType.BOOLEAN)
    boolean allowSchedule() default true;

    @AttributeDefinition(
            name = "Scheduling horizon (days)",
            description = "A SCHEDULE request further in the future than this is refused.",
            type = AttributeType.INTEGER
    )
    int scheduleHorizonDays() default 30;

    @AttributeDefinition(
            name = "Quarantine retention (days)",
            description = "A captured failure older than this is evicted, oldest first.",
            type = AttributeType.INTEGER
    )
    int quarantineRetentionDays() default 14;

    @AttributeDefinition(
            name = "Quarantine size ceiling (MB)",
            description = "Total size of the quarantine tree. Oldest records are evicted first so the ",
            type = AttributeType.INTEGER
    )
    int quarantineMaxMegabytes() default 64;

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
            name = "Audit successful reads",
            description = "Record a LIST/VIEW event for every successful list and detail read. Off by default: at "
                    + "10-1000 operators a read-heavy console buries the writes and costs one JCR write per page "
                    + "view. When off, read successes are still counted in metrics.prom; only the audit row is "
                    + "skipped. Writes, refusals, elevation, purge, holds, redrive, schedule/cancel, audit "
                    + "verification and quarantine reads are always recorded. Turn this on to get the old "
                    + "behaviour back.",
            type = AttributeType.BOOLEAN
    )
    boolean auditReadOperations() default false;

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

    /**
     * Whether a time-boxed break-glass elevation can turn writes on while {@code readOnlyMode} is
     * on. Turn this off to make the read-only switch a hard lock that no in-console action can lift.
     */
    boolean allowElevation() default true;

    /** Upper bound, in minutes, of a single elevation. */
    int maxElevationMinutes() default 120;

    /**
     * Public URL of the console's API, used to check that the dispatcher is not serving it
     * anonymously. Empty disables the check (reported as SKIPPED, never as OK).
     */
    String edgeProbeUrl() default "";

    @AttributeDefinition(
            name = "Vendor enabled",
            description = "Attribute topics to the configured vendor: vendor:<id> scope, SLA highlighting "
                    + "and topic ownership. One vendor per deployment.",
            type = AttributeType.BOOLEAN
    )
    boolean vendorEnabled() default false;

    @AttributeDefinition(
            name = "Vendor id",
            description = "Stable lowercase id used in the vendor:<id> scope, topic mappings and audit records "
                    + "(for example oag). Leave empty to run without a vendor."
    )
    String vendorId() default "";

    @AttributeDefinition(name = "Vendor name")
    String vendorName() default "";

    @AttributeDefinition(
            name = "Vendor topic patterns",
            description = "Exact topics or prefixes ending in * that belong to this vendor "
                    + "(for example com/example/oag/*)."
    )
    String[] vendorTopicPatterns() default {};

    @AttributeDefinition(name = "Vendor business owner")
    String vendorOwner() default "";

    @AttributeDefinition(name = "Vendor support contact")
    String vendorContact() default "";

    @AttributeDefinition(
            name = "Vendor SLA (minutes)",
            description = "Expected maximum end-to-end runtime for this vendor's jobs. 0 disables SLA highlighting.",
            type = AttributeType.INTEGER
    )
    int vendorSlaMinutes() default 0;

    @AttributeDefinition(
            name = "Maximum export rows",
            description = "Upper bound for CSV/JSON exports.",
            type = AttributeType.INTEGER
    )
    int maxExportRows() default 5000;

    @AttributeDefinition(
            name = "Queue wait SLO (milliseconds)",
            description = "F6.4: target wait time from job creation to processing start, per queue. "
                    + "The queue board reports a queue as BREACH when the oldest waiting job is past "
                    + "this value, and NO_DATA - never PASS - when nothing is waiting. 0 is clamped "
                    + "to the 60 s floor.",
            type = AttributeType.INTEGER
    )
    int queueWaitSloMs() default 300000;

    @AttributeDefinition(
            name = "Queue board staleness bound (seconds)",
            description = "F6.4/P6-03: the queue board is sampled only by the metrics tick. A snapshot older "
                    + "than this is reported with stale=true and its age instead of being re-sampled on the "
                    + "request or health-check thread. Keep it at least the metrics interval.",
            type = AttributeType.INTEGER
    )
    int queueBoardStaleAfterSeconds() default 180;

    @AttributeDefinition(
            name = "Audit sink timeout (milliseconds)",
            description = "F6.6/P6-11: the dispatcher waits at most this long for one side sink's accept(). "
                    + "A sink that takes longer is counted as failed and interrupted; the action is not held "
                    + "and the durable JCR gate is unaffected.",
            type = AttributeType.INTEGER
    )
    int auditSinkTimeoutMs() default 2000;

    @AttributeDefinition(
            name = "Audit sinks",
            description = "F6.6: which audit sinks receive each record. jcr is the durable default and the only "
                    + "sink whose commit gates a write (fail-closed); logger writes one NDJSON line per record "
                    + "to the AEM log; webhook posts an HMAC-signed JSON body. Removing jcr is an explicit "
                    + "sink-only deployment: the surviving sinks become the only acknowledgement.",
            type = AttributeType.STRING
    )
    String[] auditSinks() default { "jcr" };

    @AttributeDefinition(
            name = "Webhook URL",
            description = "F6.6: HTTP(S) endpoint for the webhook sink. The HMAC secret is never read "
                    + "from this configuration: set the AJM_WEBHOOK_SECRET deployment variable (or the "
                    + "ajm.webhook.secret system property). Without a secret the sink refuses to send "
                    + "and reports WARN, so records are never posted unsigned."
    )
    String webhookUrl() default "";

    @AttributeDefinition(name = "Webhook timeout (milliseconds)", type = AttributeType.INTEGER)
    int webhookTimeoutMs() default 3000;

    @AttributeDefinition(name = "Webhook queue size", type = AttributeType.INTEGER)
    int webhookQueueSize() default 500;

    @AttributeDefinition(name = "Webhook retries", type = AttributeType.INTEGER)
    int webhookRetries() default 2;

    @AttributeDefinition(
            name = "Service user subservice",
            description = "Legacy subservice name for the single console service user. Kept so an "
                    + "existing ServiceUserMapper amendment keeps resolving; the split resolvers "
                    + "below are what the code paths actually use."
    )
    String serviceSubservice() default "aem-job-manager-service";

    @AttributeDefinition(
            name = "Read service subservice (F7.1)",
            description = "Subservice used by read-only service side lookups (ownership and "
                    + "profiles). Mapped to a service user with no /var access and no write "
                    + "permission on the console tree."
    )
    String readSubservice() default "aem-job-manager-read";

    @AttributeDefinition(
            name = "Write service subservice (F7.1)",
            description = "Subservice used by the write-path stores (quarantine, requests, "
                    + "elevation, metrics, instance registry). Mapped to a service user that cannot "
                    + "read or write the audit tree."
    )
    String writeSubservice() default "aem-job-manager-write";

    @AttributeDefinition(
            name = "Audit service subservice (F7.1)",
            description = "Subservice used by the audit store when it appends a record. Mapped "
                    + "append-only: it can create and read records, and it cannot delete or modify "
                    + "one. It is unreachable from every console endpoint."
    )
    String auditSubservice() default "aem-job-manager-audit";

    @AttributeDefinition(
            name = "Retention service subservice (F7.1)",
            description = "Subservice used only by the retention/seal paths that delete an expired "
                    + "day bucket and write legal holds and purge receipts. Separated from the "
                    + "append-only audit user so no record-writing code path can delete a record."
    )
    String retentionSubservice() default "aem-job-manager-retention";

    @AttributeDefinition(
            name = "Audit chain key (F7.2)",
            description = "Secret used to HMAC-seal a closed day bucket. Supports the "
                    + "$[secret:JM_AUDIT_KEY] placeholder. When the secret is not available the "
                    + "console generates a development key, marks it non-production and logs that "
                    + "once; chain verification then reports the seal as non-production, never as OK."
    )
    String auditKeySecret() default "$[secret:JM_AUDIT_KEY]";

    @AttributeDefinition(
            name = "Seal closed audit day buckets (F7.2)",
            description = "When true, the nightly task writes a seal node (head hash, count, "
                    + "HMAC-SHA256) for the day that just ended. Verification recomputes the seal; "
                    + "a missing key reports UNVERIFIABLE rather than OK.",
            type = AttributeType.BOOLEAN
    )
    boolean auditSeal() default true;

    @AttributeDefinition(
            name = "Allowed IMS org (F7.5)",
            description = "When set, a request whose IMS organisation claim does not match is "
                    + "refused (403 IMS_ORG_DENIED). Empty disables the binding and the console "
                    + "behaves exactly as before."
    )
    String allowedImsOrg() default "";

    @AttributeDefinition(
            name = "Allowed email domains (F7.5)",
            description = "Optional allowlist of IMS email domains (for example adobe.com). "
                    + "Empty means every domain the org allows."
    )
    String[] allowedEmailDomains() default {};

    @AttributeDefinition(
            name = "IMS dev bypass (F7.5)",
            description = "When an org binding is configured but the request carries no IMS claim, "
                    + "refuse it. This flag bypasses that refusal for local development only and "
                    + "logs a loud WARN on every such request.",
            type = AttributeType.BOOLEAN
    )
    boolean allowImsBypass() default false;

    @AttributeDefinition(
            name = "IMS org header (F7.5)",
            description = "Header carrying the IMS organisation claim. The edge/dispatcher must "
                    + "strip client-supplied values; the console only reads it."
    )
    String imsOrgHeader() default "x-ims-org";

    @AttributeDefinition(
            name = "IMS email header (F7.5)",
            description = "Header carrying the authenticated IMS email."
    )
    String imsEmailHeader() default "x-ims-email";

    @AttributeDefinition(
            name = "Impersonator header (F7.5)",
            description = "Header naming the principal that is impersonating the effective user. "
                    + "When present, every audit row records both identities."
    )
    String impersonatorHeader() default "x-ims-impersonator";

    @AttributeDefinition(
            name = "Block writes while impersonating (F7.5)",
            description = "When true, an impersonated session may read but may not run any write "
                    + "action. Off by default: the impersonated write is allowed but always "
                    + "attributed to both principals.",
            type = AttributeType.BOOLEAN
    )
    boolean blockWritesWhileImpersonating() default false;

    @AttributeDefinition(
            name = "Outbound notifications enabled (F8.11)",
            description = "Notify Slack, Microsoft Teams and email after a successful write. Off by "
                    + "default. Delivery is asynchronous and outbound only: no inbound endpoint is "
                    + "registered and no chat command can reach this instance.",
            type = AttributeType.BOOLEAN
    )
    boolean relayEnabled() default false;

    @AttributeDefinition(
            name = "Slack webhook URL variable (F8.11)",
            description = "NAME of the deployment variable that holds a Slack incoming-webhook URL. "
                    + "The URL is a secret (the token is in the path) and is never stored in this "
                    + "configuration. Leave empty to disable the Slack transport.",
            type = AttributeType.STRING
    )
    String relaySlackWebhookEnv() default "AJM_RELAY_SLACK_WEBHOOK";

    @AttributeDefinition(
            name = "Teams Workflows webhook URL variable (F8.11)",
            description = "NAME of the deployment variable that holds a Microsoft Teams Workflows "
                    + "incoming-webhook URL. Office 365 connectors are retired; use the URL the "
                    + "'Post card in a chat or channel' Workflow gives you. Leave empty to disable "
                    + "the Teams transport.",
            type = AttributeType.STRING
    )
    String relayTeamsWebhookEnv() default "AJM_RELAY_TEAMS_WEBHOOK";

    @AttributeDefinition(
            name = "Email recipients (F8.11)",
            description = "Addresses that receive the same write summary. The From address and SMTP "
                    + "connection come from the Day CQ Mail Service configuration; this list only "
                    + "names recipients. Empty disables the email transport.",
            type = AttributeType.STRING
    )
    String[] relayEmailRecipients() default {};

    @AttributeDefinition(
            name = "Console URL for notification links",
            description = "Absolute URL of the console, used in the link line of every notification. "
                    + "When empty, each write derives it from the request (scheme, host and the "
                    + "dashboard path).",
            type = AttributeType.STRING
    )
    String relayConsoleUrl() default "";

    @AttributeDefinition(
            name = "Notification connect/read timeout (milliseconds)",
            description = "Bound for one transport call. Delivery runs on its own thread, so a slow "
                    + "chat or SMTP endpoint never delays the write response.",
            type = AttributeType.INTEGER
    )
    int relayTimeoutMs() default 3000;

    @AttributeDefinition(
            name = "Notification hard cap per interval (F8.11)",
            description = "Maximum write summaries in one interval across all transports. The cap "
                    + "is a hard refusal, not a queue: an over-cap summary is audited as "
                    + "RELAY_CAP_REACHED and dropped.",
            type = AttributeType.INTEGER
    )
    int relayMaxPerInterval() default 30;

    @AttributeDefinition(
            name = "Notification interval (seconds)", type = AttributeType.INTEGER)
    int relayIntervalSeconds() default 3600;

    @AttributeDefinition(
            name = "Notification queue size (F8.11)",
            description = "Bounded queue between the write thread and the delivery thread. A full "
                    + "queue refuses the summary (and audits RELAY_QUEUE_FULL); it never blocks the "
                    + "write.",
            type = AttributeType.INTEGER
    )
    int relayQueueSize() default 100;
}

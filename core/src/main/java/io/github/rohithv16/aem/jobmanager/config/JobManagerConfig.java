package io.github.rohithv16.aem.jobmanager.config;

import org.osgi.service.metatype.annotations.AttributeDefinition;
import org.osgi.service.metatype.annotations.AttributeType;
import org.osgi.service.metatype.annotations.ObjectClassDefinition;

/**
 * Main OSGi configuration for the AEM Job Manager console.
 *
 * <p>Enterprise-specific settings (RBAC groups, topic scope, environment identity,
 * compliance retention, outbound integrations and a small set of local tuning bounds)
 * are exposed here; internal plumbing, buffer sizes, impersonation header name, and the remaining
 * query guardrails use fixed defaults in {@link JobManagerSettings}.</p>
 */
@ObjectClassDefinition(
        name = "AEM Job Manager",
        description = "Permissions, topic scope, safety policy, audit retention and "
                + "outbound integrations for the Jobs console."
)
public @interface JobManagerConfig {

    // --- Scope & Topics -------------------------------------------------------------------------

    @AttributeDefinition(
            name = "Custom topic prefixes",
            description = "Topics starting with one of these prefixes are treated as application jobs. "
                    + "Empty (the shipped default) means the application-jobs scope is empty: it returns no "
                    + "rows and says why, instead of listing every topic on the instance."
    )
    String[] topicPrefixes() default {};

    @AttributeDefinition(
            name = "Custom topic mappings",
            description = "One entry per topic: topic|Label. "
                    + "Use exact Sling job topics (for example com/acme/import)."
    )
    String[] topicMappings() default {};

    @AttributeDefinition(
            name = "Redacted property patterns",
            description = "Case-insensitive glob patterns. A property whose name matches has its value "
                    + "replaced with [REDACTED] in the detail view, JSON exports, trigger templates "
                    + "and quarantine captures (CSV exports do not carry a properties map). The "
                    + "property name is kept, so an operator can still see which payload keys a job "
                    + "carried. The built-in credential rule applies on top of this list."
    )
    String[] redactPropertyPatterns() default {
            "*token*", "*secret*", "*password*", "*passwd*", "*auth*token*", "*authorization*",
            "*credential*", "*apikey*", "*api_key*", "*private*"
    };

    @AttributeDefinition(
            name = "Hidden topics",
            description = "Topics that must never be listed or operated on, even when discovered.",
            type = AttributeType.STRING
    )
    String[] hiddenTopics() default {};

    @AttributeDefinition(
            name = "Dynamic handler discovery",
            description = "Discover JobConsumer/JobExecutor service registrations at runtime and add their topics.",
            type = AttributeType.BOOLEAN
    )
    boolean enableDynamicDiscovery() default true;

    // --- RBAC Groups ----------------------------------------------------------------------------

    @AttributeDefinition(
            name = "Viewer groups",
            description = "Groups allowed to open the console, list jobs and read details. Empty (the shipped "
                    + "default) means only the admin user and members of configured operator or "
                    + "administrator groups can read data."
    )
    String[] viewerGroups() default {};

    @AttributeDefinition(
            name = "Operator groups",
            description = "Groups allowed to stop, retry and requeue jobs (plus everything viewers can do)."
    )
    String[] operatorGroups() default {};

    @AttributeDefinition(
            name = "Topic operator groups",
            description = "One entry per topic prefix: prefix|group1,group2. When at least one non-blank "
                    + "entry is configured, non-admin callers (operators and viewers) are scoped to matching "
                    + "topics for both reads and writes; malformed entries fail closed when no valid rule "
                    + "remains. Administrators are unrestricted. Empty keeps the global behaviour."
    )
    String[] topicOperatorGroups() default {};

    @AttributeDefinition(
            name = "Administrator groups",
            description = "Groups allowed to remove history entries, read and export audit, and "
                    + "manage shared views (plus everything operators can do)."
    )
    String[] adminGroups() default {};

    // --- Environment Identity -------------------------------------------------------------------

    @AttributeDefinition(
            name = "Environment label",
            description = "Human-readable label (for example Production EU), used in /meta, audit rows "
                    + "and the CSV header. Supports the AEM $[env:NAME] placeholder."
    )
    String environmentLabel() default "";

    // --- Safety & Write Policy ------------------------------------------------------------------

    @AttributeDefinition(
            name = "Read-only mode",
            description = "Disable every write action regardless of role. Defaults to on.",
            type = AttributeType.BOOLEAN
    )
    boolean readOnlyMode() default true;

    @AttributeDefinition(
            name = "Elevation ticket pattern",
            description = "Optional regular expression the grant ticket must match (for example "
                    + "^(INC|CHG)-[0-9]+$). Empty disables the check."
    )
    String elevationTicketPattern() default "";

    @AttributeDefinition(
            name = "Allow operations on out-of-the-box topics",
            description = "When false, stop/retry/remove/requeue are restricted to custom topics.",
            type = AttributeType.BOOLEAN
    )
    boolean allowOotbOperations() default false;

    @AttributeDefinition(
            name = "Allow re-running succeeded jobs",
            description = "When false, requeueing a SUCCEEDED job is refused with RERUN_NOT_ALLOWED.",
            type = AttributeType.BOOLEAN
    )
    boolean allowRerun() default false;

    // --- Audit & Retention ----------------------------------------------------------------------

    @AttributeDefinition(
            name = "Audit retention (days)",
            description = "Audit records older than this are deleted by the nightly retention task. "
                    + "Minimum 7 days (values below the floor are clamped to 7).",
            type = AttributeType.INTEGER
    )
    int auditRetentionDays() default 90;

    @AttributeDefinition(
            name = "Audit retention cron expression",
            description = "Quartz/Sling cron for the nightly retention job (audit purge, request "
                    + "cleanup, elevation expiry, quarantine eviction). Default 0 30 3 * * ? (03:30 "
                    + "daily in the instance timezone). An invalid expression fails closed: nothing "
                    + "is scheduled and readiness reports FAIL.",
            type = AttributeType.STRING
    )
    String auditRetentionCron() default JobManagerSettings.DEFAULT_AUDIT_RETENTION_CRON;

    @AttributeDefinition(
            name = "Quarantine retention (days)",
            description = "A captured failure older than this is evicted, oldest first.",
            type = AttributeType.INTEGER
    )
    int quarantineRetentionDays() default 14;

    @AttributeDefinition(
            name = "Audit successful reads",
            description = "Record a LIST/VIEW event for every successful list and detail read. Off by default.",
            type = AttributeType.BOOLEAN
    )
    boolean auditReadOperations() default false;

    // --- External Sinks & Outbound Notifications ------------------------------------------------

    @AttributeDefinition(
            name = "Audit sinks",
            description = "Audit sinks receiving each record: jcr (durable default), logger (NDJSON for "
                    + "log forwarding).",
            type = AttributeType.STRING
    )
    String[] auditSinks() default { "jcr" };

    @AttributeDefinition(
            name = "Outbound notifications enabled",
            description = "Master switch for outbound notifications. On by default: failures and "
                    + "write operations are immediate, successful jobs are a cron-batched digest. "
                    + "Email is the default channel (set recipients below); Slack and Teams are used "
                    + "only when their webhook URL is set.",
            type = AttributeType.BOOLEAN
    )
    boolean relayEnabled() default true;

    @AttributeDefinition(
            name = "Slack webhook URL",
            description = "Slack incoming-webhook URL. Supports the $[secret:NAME] placeholder. "
                    + "Empty disables the Slack transport."
    )
    String relaySlackWebhookUrl() default "";

    @AttributeDefinition(
            name = "Teams webhook URL",
            description = "Microsoft Teams Workflows (Power Automate) URL. Supports the "
                    + "$[secret:NAME] placeholder. Empty disables the Teams transport."
    )
    String relayTeamsWebhookUrl() default "";

    @AttributeDefinition(
            name = "Email recipients",
            description = "Addresses that receive write summaries through the Day CQ Mail Service. "
                    + "This is the default notification channel.",
            type = AttributeType.STRING
    )
    String[] relayEmailRecipients() default {};

    @AttributeDefinition(
            name = "Environment author domain",
            description = "Author domain/origin for this environment (for example "
                    + "https://author-p12345.adobeaemcloud.com) used to build notification links. "
                    + "The fixed dashboard path (/apps/aem-job-manager/content/dashboard.html) is appended "
                    + "automatically when only an origin is given; full URLs with a path are kept as-is. "
                    + "When empty, notification links are omitted and readiness reports WARN; the request "
                    + "Host header is never used as a fallback.",
            type = AttributeType.STRING
    )
    String environmentAuthorDomain() default "";

    @AttributeDefinition(
            name = "Notify about failures",
            description = "Send immediate notifications for job failures and failed action batches, "
                    + "including a redacted .txt log attachment for failure emails. Defaults to on.",
            type = AttributeType.BOOLEAN
    )
    boolean relayNotifyFailures() default true;

    @AttributeDefinition(
            name = "Notify about write operations",
            description = "Send immediate notifications for applied/skipped operator writes "
                    + "(actions, elevation, redrive). Defaults to on.",
            type = AttributeType.BOOLEAN
    )
    boolean relayNotifyOperations() default true;

    @AttributeDefinition(
            name = "Batch successful jobs on a schedule",
            description = "Enable the scheduled digest of newly succeeded jobs. Off by default; "
                    + "the schedule is only created when this is on and relaySuccessCron is a valid "
                    + "non-empty cron expression. The digest counts as one notification.",
            type = AttributeType.BOOLEAN
    )
    boolean relayNotifySuccesses() default false;

    @AttributeDefinition(
            name = "Success digest cron expression",
            description = "Quartz/Sling cron expression for the success digest (6 fields, for example "
                    + "0 0 8 * * ? for 08:00 daily in the instance timezone). Empty (the default) "
                    + "means the digest is not scheduled; a cron expression and the enable switch are "
                    + "both required. An invalid expression fails closed and readiness reports FAIL.",
            type = AttributeType.STRING
    )
    String relaySuccessCron() default "";

    // --- Local tuning bounds --------------------------------------------------------------------

    @AttributeDefinition(
            name = "Max jobs per query type",
            description = "Upper bound for one Sling findJobs scan per topic and failure state. "
                    + "Defaults to 1000.",
            type = AttributeType.INTEGER
    )
    int maxQueryLimit() default 1000;

    @AttributeDefinition(
            name = "Max export rows",
            description = "Upper bound for CSV exports (job-list list.csv and audit audit.csv). Defaults to 5000; JSON list reads use the fixed maxLimit page cap instead.",
            type = AttributeType.INTEGER
    )
    int maxExportRows() default 5000;

    @AttributeDefinition(
            name = "Quarantine max megabytes",
            description = "Total-size ceiling for the quarantine store; oldest records are evicted "
                    + "once it is exceeded. Defaults to 64 MB.",
            type = AttributeType.INTEGER
    )
    int quarantineMaxMegabytes() default 64;

    @AttributeDefinition(
            name = "Queue wait SLO (ms)",
            description = "created-to-started wait target per queue used by the queue board, About "
                    + "panel, queue CSV and console health. Defaults to 300000 (5 minutes); values "
                    + "below 1000 are clamped to 1000 and above 86400000 to one day.",
            type = AttributeType.LONG
    )
    long queueWaitSloMs() default 300000L;

    @AttributeDefinition(
            name = "Queue board staleness (seconds)",
            description = "How long a sampled queue board is reused before a fresh sample is taken. "
                    + "Defaults to 180; values below 30 are clamped to 30 and above 86400 to one day.",
            type = AttributeType.INTEGER
    )
    int queueBoardStaleAfterSeconds() default 180;
}

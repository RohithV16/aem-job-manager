package io.github.rohithv16.aem.jobmanager.config;

import org.osgi.service.metatype.annotations.AttributeDefinition;
import org.osgi.service.metatype.annotations.AttributeType;
import org.osgi.service.metatype.annotations.ObjectClassDefinition;

/**
 * Main OSGi configuration for the AEM Job Manager console.
 *
 * <p>Only enterprise-specific settings (RBAC groups, topic scope, environment identity,
 * compliance retention, IMS binding, and outbound integrations) are exposed here; internal
 * plumbing, buffer sizes, and query guardrails use fixed defaults in {@link JobManagerSettings}.</p>
 */
@ObjectClassDefinition(
        name = "AEM Job Manager",
        description = "Permissions, topic scope, safety policy, audit retention, IMS binding and "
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
            description = "One entry per topic: topic|Label|vendorId. vendorId is optional. "
                    + "Use exact Sling job topics (for example com/acme/import)."
    )
    String[] topicMappings() default {};

    @AttributeDefinition(
            name = "Redacted property patterns",
            description = "Case-insensitive glob patterns. A property whose name matches has its value "
                    + "replaced with [REDACTED] in the detail view, JSON and CSV exports. The property "
                    + "name is kept, so an operator can still see which payload keys a job carried. "
                    + "The built-in credential rule applies on top of this list."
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
                    + "default) means only the admin user and the configured administrator groups can read data."
    )
    String[] viewerGroups() default {};

    @AttributeDefinition(
            name = "Operator groups",
            description = "Groups allowed to stop, retry and requeue jobs (plus everything viewers can do)."
    )
    String[] operatorGroups() default {};

    @AttributeDefinition(
            name = "Topic operator groups",
            description = "One entry per topic prefix: prefix|group1,group2. When at least one entry is "
                    + "configured, an operator may only act on topics that match one of their entries. "
                    + "Administrators are unrestricted. Empty keeps the current global behaviour."
    )
    String[] topicOperatorGroups() default {};

    @AttributeDefinition(
            name = "Administrator groups",
            description = "Groups allowed to remove history entries, purge audit and manage holds "
                    + "(plus everything operators can do)."
    )
    String[] adminGroups() default {};

    // --- Environment Identity -------------------------------------------------------------------

    @AttributeDefinition(
            name = "Environment id",
            description = "Stable id of this environment, used in /meta, audit rows and the CSV header. "
                    + "Supports the AEM $[env:NAME] placeholder."
    )
    String environmentId() default "";

    @AttributeDefinition(
            name = "Region id",
            description = "Region or data-center id, shown next to the environment id."
    )
    String regionId() default "";

    @AttributeDefinition(
            name = "Environment label",
            description = "Human-readable label (for example Production EU). Falls back to the environment id."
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
            name = "Allow break-glass elevation",
            description = "Whether a time-boxed break-glass elevation can turn writes on while readOnlyMode is on.",
            type = AttributeType.BOOLEAN
    )
    boolean allowElevation() default true;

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

    // --- Audit, Retention & Probes --------------------------------------------------------------

    @AttributeDefinition(
            name = "Audit retention (days)",
            description = "Audit records older than this are deleted by the nightly retention task. "
                    + "Minimum 7 days (values below the floor are clamped to 7).",
            type = AttributeType.INTEGER
    )
    int auditRetentionDays() default 90;

    @AttributeDefinition(
            name = "Quarantine retention (days)",
            description = "A captured failure older than this is evicted, oldest first.",
            type = AttributeType.INTEGER
    )
    int quarantineRetentionDays() default 14;

    @AttributeDefinition(
            name = "Quarantine store path",
            description = "Absolute JCR path under which quarantined failures are stored. The "
                    + "service user must have read and write permission on this path."
    )
    String quarantinePath() default "/var/aem-job-manager/quarantine";

    @AttributeDefinition(
            name = "Idempotency store path",
            description = "Absolute JCR path for redrive idempotency records. The service user "
                    + "must have read and write permission on this path."
    )
    String idempotencyPath() default "/var/aem-job-manager/requests";

    @AttributeDefinition(
            name = "Audit successful reads",
            description = "Record a LIST/VIEW event for every successful list and detail read. Off by default.",
            type = AttributeType.BOOLEAN
    )
    boolean auditReadOperations() default false;

    // --- IMS & Identity Binding -----------------------------------------------------------------

    @AttributeDefinition(
            name = "Allowed IMS org",
            description = "When set, a request whose IMS organisation claim does not match is refused (403)."
    )
    String allowedImsOrg() default "";

    @AttributeDefinition(
            name = "Allowed email domains",
            description = "Optional allowlist of IMS email domains (for example acme.com)."
    )
    String[] allowedEmailDomains() default {};

    @AttributeDefinition(
            name = "Block writes while impersonating",
            description = "When true, an impersonated session may read but may not run any write action.",
            type = AttributeType.BOOLEAN
    )
    boolean blockWritesWhileImpersonating() default false;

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
                    + "only when their webhook URL is set and their checkbox is on.",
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
            name = "Console URL for notification links",
            description = "Absolute URL of the console used in notification links. Derived from request when empty.",
            type = AttributeType.STRING
    )
    String relayConsoleUrl() default "";

    @AttributeDefinition(
            name = "Send email notifications",
            description = "Checkbox: send email through the Day CQ Mail Service. Requires configured "
                    + "recipients and an available mail service. Defaults to on.",
            type = AttributeType.BOOLEAN
    )
    boolean relayEmailEnabled() default true;

    @AttributeDefinition(
            name = "Send Slack notifications",
            description = "Checkbox: send Slack messages when relaySlackWebhookUrl is configured. "
                    + "Defaults to on; an empty or invalid URL disables the transport regardless.",
            type = AttributeType.BOOLEAN
    )
    boolean relaySlackEnabled() default true;

    @AttributeDefinition(
            name = "Send Teams notifications",
            description = "Checkbox: send Teams messages when relayTeamsWebhookUrl is configured. "
                    + "Defaults to on; an empty or invalid URL disables the transport regardless.",
            type = AttributeType.BOOLEAN
    )
    boolean relayTeamsEnabled() default true;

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
                    + "(actions, schedule cancel, elevation, redrive, purge). Defaults to on.",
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

    @AttributeDefinition(
            name = "Attach .txt logs to failure emails",
            description = "Attach a redacted .txt file containing stack trace, log tail and properties "
                    + "to every recipient of a failure email. Defaults to on.",
            type = AttributeType.BOOLEAN
    )
    boolean relayEmailAttachLogs() default true;

    @AttributeDefinition(
            name = "Inline log lines in chat notifications",
            description = "Maximum redacted log excerpt lines included inline in Slack/Teams failure "
                    + "messages (webhooks cannot upload files). 0 disables the inline excerpt.",
            type = AttributeType.INTEGER
    )
    int relayChatInlineLogLines() default 10;
}

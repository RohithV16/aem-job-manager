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
            "*token*", "*secret*", "*password*", "*passwd*", "*auth*", "*credential*", "*apikey*",
            "*api_key*", "*private*"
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
            description = "Audit records older than this are deleted by the nightly retention task.",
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
            name = "Audit successful reads",
            description = "Record a LIST/VIEW event for every successful list and detail read. Off by default.",
            type = AttributeType.BOOLEAN
    )
    boolean auditReadOperations() default false;

    @AttributeDefinition(
            name = "Audit chain key",
            description = "Secret used to HMAC-seal a closed day bucket. Supports $[secret:JM_AUDIT_KEY]. "
                    + "When unavailable, a non-production development key is used."
    )
    String auditKeySecret() default "$[secret:JM_AUDIT_KEY]";

    @AttributeDefinition(
            name = "Edge probe URL",
            description = "Public URL of the console's API, used to check that the dispatcher is not serving "
                    + "it anonymously. Empty disables the check."
    )
    String edgeProbeUrl() default "";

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
            description = "Audit sinks receiving each record: jcr (durable default), logger, webhook.",
            type = AttributeType.STRING
    )
    String[] auditSinks() default { "jcr" };

    @AttributeDefinition(
            name = "Webhook URL",
            description = "HTTP(S) endpoint for the webhook audit sink (signed with AJM_WEBHOOK_SECRET)."
    )
    String webhookUrl() default "";

    @AttributeDefinition(
            name = "Outbound notifications enabled",
            description = "Notify Slack (AJM_RELAY_SLACK_WEBHOOK), Teams (AJM_RELAY_TEAMS_WEBHOOK), and "
                    + "email after a successful write. Off by default.",
            type = AttributeType.BOOLEAN
    )
    boolean relayEnabled() default false;

    @AttributeDefinition(
            name = "Email recipients",
            description = "Addresses that receive write summaries via Day CQ Mail Service.",
            type = AttributeType.STRING
    )
    String[] relayEmailRecipients() default {};

    @AttributeDefinition(
            name = "Console URL for notification links",
            description = "Absolute URL of the console used in notification links. Derived from request when empty.",
            type = AttributeType.STRING
    )
    String relayConsoleUrl() default "";
}

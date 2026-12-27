package io.github.rohithv16.aem.jobmanager.service.impl;

import io.github.rohithv16.aem.jobmanager.service.DeploymentProfileService;
import io.github.rohithv16.aem.jobmanager.service.EnvironmentIdentity;
import io.github.rohithv16.aem.jobmanager.service.OwnershipRegistry;
import io.github.rohithv16.aem.jobmanager.service.ReadinessService;
import io.github.rohithv16.aem.jobmanager.service.TopicCatalog;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.audit.AuditRetentionJobExecutor;
import io.github.rohithv16.aem.jobmanager.audit.AuditSinkService;
import io.github.rohithv16.aem.jobmanager.audit.RetentionSchedule;
import io.github.rohithv16.aem.jobmanager.audit.RetentionStatus;
import org.apache.jackrabbit.api.security.user.Authorizable;
import org.apache.jackrabbit.api.security.user.Group;
import org.apache.jackrabbit.api.security.user.UserManager;
import org.apache.sling.api.resource.Resource;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.apache.sling.event.jobs.JobManager;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;
import org.osgi.service.component.annotations.ReferencePolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.jcr.Session;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Map;
import java.util.Set;

/**
 * OSGi implementation of {@link ReadinessService}: runs every readiness check on the service
 * resolver and reports one named row per check.
 */
@Component(service = ReadinessService.class, immediate = true)
public class ReadinessServiceImpl implements ReadinessService {

    private static final Logger LOG = LoggerFactory.getLogger(ReadinessServiceImpl.class);
    private static final String UNKNOWN = "unknown";
    private static final String GROUP_ID = "groups";
    private static final String GROUP_LABEL = "Console groups";
    private static final String AUDIT_ID = "audit";
    private static final String AUDIT_LABEL = "Audit write path";
    private static final String PREFIXES_ID = "prefixes";
    private static final String PREFIXES_LABEL = "Topic prefixes";
    private static final String TOPIC_MAPPINGS_ID = "topicMappings";
    private static final String TOPIC_MAPPINGS_LABEL = "Topic mappings";
    private static final String OWNERSHIP_ID = "ownership";
    private static final String OWNERSHIP_LABEL = "Topic ownership";
    private static final String ENVIRONMENT_ID = "environment";
    private static final String ENVIRONMENT_LABEL = "Environment identity";
    private static final String TICKET_ID = "ticketPattern";
    private static final String TICKET_LABEL = "Elevation ticket pattern";
    private static final String RELAY_ID = "relayLinks";
    private static final String RELAY_LABEL = "Notification console URL";
    private static final String RELAY_CRON_ID = "relaySuccessCron";
    private static final String RELAY_CRON_LABEL = "Success digest schedule";
    private static final String SINKS_ID = "auditSinks";
    private static final String SINKS_LABEL = "Audit sinks";
    private static final String RETENTION_ID = "retention";
    private static final String RETENTION_LABEL = "Nightly retention";

    @Reference
    private JobManagerSettings settings;

    @Reference
    private EnvironmentIdentity environment;

    @Reference
    private DeploymentProfileService deployment;

    @Reference
    private TopicCatalog catalog;

    @Reference
    private OwnershipRegistry ownership;

    @Reference
    private ResourceResolverFactory resolverFactory;

    /**
     * Optional on purpose: a missing sink dispatcher or JobManager is a named SKIP/FAIL row, not a
     * reason to fail activation of the readiness service (and with it console health).
     */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    private volatile AuditSinkService auditSinks;

    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    private volatile JobManager jobManager;

    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    private volatile RetentionStatus retentionStatus;

    /**
     * The parameter is ignored: the doctor always opens its own read-only service resolver so a
     * caller's request resolver (with the caller's permissions) can never widen the probe.
     */
    @Override
    public Report report(ResourceResolver ignored) {
        List<Check> checks = new ArrayList<>();
        try (ResourceResolver service = ServiceResolvers.open(resolverFactory,
                settings.readSubservice())) {
            checks.add(groups(service));
            checks.add(serviceUser(service));
            checks.add(audit());
            checks.add(auditSinks());
            checks.add(prefixes());
            checks.add(topicMappings());
            checks.add(ownership());
            checks.add(environmentCheck());
            checks.add(ticketPattern());
            checks.add(relayLinks());
            checks.add(relaySuccessCron());
            checks.add(retention());
            checks.add(topology(service));
        } catch (RuntimeException exception) {
            LOG.debug("Readiness report degraded", exception);
            checks.add(Check.fail("readiness", "Readiness probe",
                    "The readiness probe could not complete: " + exception.getMessage(),
                    "Inspect the AEM error log for the stack trace."));
        }
        int fail = count(checks, "FAIL");
        int warn = count(checks, "WARN");
        int skip = count(checks, "SKIP");
        String status;
        if (fail > 0) {
            status = "FAIL";
        } else if (warn > 0) {
            status = "WARN";
        } else {
            status = "PASS";
        }
        return new Report(status, fail, warn, skip, Instant.now().toString(), List.copyOf(checks));
    }

    /**
     * readiness {@code detail}/{@code fix} strings name configured admin/operator groups,
     * all topic prefixes, ownership patterns and the notification console URL. Viewers receive
     * only status counts and detail-free check rows; administrators keep the full doctor report.
     *
     */
    public static Report forCapabilities(Report report, boolean admin) {
        return admin ? report : viewerSafe(report);
    }

    public static Report viewerSafe(Report report) {
        if (report == null) {
            return null;
        }
        List<Check> publicChecks = new ArrayList<>(report.checks().size());
        for (Check check : report.checks()) {
            publicChecks.add(new Check(check.id(), check.label(), check.status(), null, null));
        }
        return new Report(report.status(), report.fail(), report.warn(), report.skip(),
                report.generatedAt(), List.copyOf(publicChecks));
    }

    /**
     * Tier-aware group check.
     *
     * <p>The add-on ships no principals: permissions come only from the three configured lists.
     * On the read-only publish tier an empty role set is the documented value, so it is SKIPped.
     * On author, when all three lists are empty the check is a FAIL: nobody but the {@code admin}
     * user can read any data, and the row names all three keys so the fix is unambiguous. An empty
     * list for one role while others are configured is a WARN (a read-only console or a partly
     * populated setup is a valid choice). A group is only a FAIL when it is configured non-empty and
     * absent.
     * </p>
     */
    private Check groups(ResourceResolver service) {
        String tier = deployment == null ? UNKNOWN : deployment.tierName();
        boolean readOnlyTier = "publish".equals(tier);
        Map<String, Set<String>> roles = roles();
        List<String> invalidTopicRules = settings.invalidTopicOperatorGroups();
        if (invalidTopicRules != null && !invalidTopicRules.isEmpty()) {
            return Check.fail(GROUP_ID, GROUP_LABEL,
                    "topicOperatorGroups contains " + invalidTopicRules.size()
                            + " malformed entry/entries; malformed entries are ignored at runtime and "
                            + "every non-admin topic is denied when no valid rule remains.",
                    "Use prefix|group1,group2 for every topicOperatorGroups entry; malformed entries are reported here.");
        }
        if (!readOnlyTier && settings.viewerGroups().isEmpty()
                && settings.operatorGroups().isEmpty() && settings.adminGroups().isEmpty()) {
            return noViewerGroups();
        }
        UserManager userManager = service == null ? null : service.adaptTo(UserManager.class);
        if (userManager == null) {
            // Counting the configured names without resolving them would be a PASS for a check
            // That never ran. Name the missing input and skip.
            return Check.skip(GROUP_ID, GROUP_LABEL,
                    "The service user's UserManager is unavailable, so no configured group name could be verified.");
        }
        GroupScan scan = scanGroups(userManager, roles, readOnlyTier);
        Set<String> topicGroups = new LinkedHashSet<>();
        Map<String, Set<String>> topicRules = settings.topicOperatorGroups();
        if (topicRules != null) {
            for (Set<String> groups : topicRules.values()) {
                if (groups != null) {
                    topicGroups.addAll(groups);
                }
            }
        }
        for (String groupId : topicGroups) {
            scan.verifyGroup(userManager, "topicOperatorGroups", groupId);
        }
        if (!scan.missing.isEmpty()) {
            return Check.fail(GROUP_ID, GROUP_LABEL,
                    String.join("; ", scan.missing),
                    missingGroupsFix());
        }
        if (!scan.warnings.isEmpty()) {
            return Check.warn(GROUP_ID, GROUP_LABEL,
                    String.join("; ", scan.warnings),
                    "Set the missing group list(s) if you rely on that role; an empty list is a configuration choice, not an error.");
        }
        if (scan.verified == 0) {
            return Check.skip(GROUP_ID, GROUP_LABEL,
                    "No console group is configured for the " + tier + " tier"
                            + (scan.skippedRoles.isEmpty() ? "" : " (" + String.join(", ", scan.skippedRoles) + ")")
                            + "; there is nothing to resolve.");
        }
        return Check.pass(GROUP_ID, GROUP_LABEL,
                scan.verified + " configured group(s) resolve on this instance"
                        + (readOnlyTier ? " (read-only tier: admin/operator not required)" : "")
                        + " (bring your own groups: the add-on creates none)");
    }

    private Map<String, Set<String>> roles() {
        Map<String, Set<String>> roles = new LinkedHashMap<>();
        roles.put("admin", settings.adminGroups());
        roles.put("operator", settings.operatorGroups());
        roles.put("viewer", settings.viewerGroups());
        return roles;
    }

    private static GroupScan scanGroups(UserManager userManager, Map<String, Set<String>> roles,
            boolean readOnlyTier) {
        GroupScan scan = new GroupScan();
        for (Map.Entry<String, Set<String>> entry : roles.entrySet()) {
            if (entry.getValue().isEmpty()) {
                scan.addEmpty(entry.getKey(), readOnlyTier);
            } else {
                scan.verify(userManager, entry.getKey(), entry.getValue());
            }
        }
        return scan;
    }

    private static final class GroupScan {
        private final List<String> missing = new ArrayList<>();
        private final List<String> warnings = new ArrayList<>();
        private final List<String> skippedRoles = new ArrayList<>();
        private int verified;

        private void addEmpty(String role, boolean readOnlyTier) {
            if (readOnlyTier) {
                skippedRoles.add(role);
            } else {
                warnings.add("no " + role + " group is configured (viewerGroups/"
                        + "operatorGroups/adminGroups): " + consequence(role));
            }
        }

        private static String consequence(String role) {
            return switch (role) {
                case "viewer" -> "there is no read-only viewer role; operators and administrators can still read.";
                case "operator" -> "no role can stop, retry or requeue jobs.";
                case "admin" -> "audit export and history removal are unreachable.";
                default -> "that role is unavailable.";
            };
        }

        private void verify(UserManager userManager, String role, Set<String> groupIds) {
            for (String groupId : groupIds) {
                verifyGroup(userManager, role, groupId);
            }
        }

        private void verifyGroup(UserManager userManager, String role, String groupId) {
            try {
                Authorizable authorizable = userManager.getAuthorizable(groupId);
                if (authorizable instanceof Group) {
                    verified++;
                } else {
                    missing.add("group '" + groupId + "' (" + role
                            + ") does not exist in the repository");
                }
            } catch (Exception exception) {
                missing.add("group '" + groupId + "' (" + role
                        + ") could not be resolved: " + exception.getClass().getSimpleName());
            }
        }
    }

    /**
     * The author-tier FAIL when no viewer group is configured. Exposed so the exact wording (which
     * must name all three keys) is a unit test rather than a promise.
     */
    public static Check noViewerGroups() {
        return Check.fail(GROUP_ID, GROUP_LABEL,
                "No viewer group is configured: viewerGroups, operatorGroups and adminGroups are "
                        + "all empty, so only the AEM 'admin' user can read console data. Every "
                        + "other principal gets 403.",
                "Set viewerGroups (and operatorGroups/adminGroups as needed) to groups your "
                        + "organization already manages. The add-on creates no groups of its own.");
    }

    /** One message for a configured-but-missing group: create it, or point the key at one that exists. */
    public static String missingGroupsFix() {
        return "Create the named group(s), or set viewerGroups/operatorGroups/adminGroups/"
                + "topicOperatorGroups to groups that already exist. The add-on creates no principals, so the names must match "
                + "groups your organization manages (see docs/security/access-control.md).";
    }

    private Check serviceUser(ResourceResolver service) {
        if (service == null) {
            return Check.fail("serviceUser", "Service user",
                    "No service resolver could be created for subservice '" + settings.readSubservice() + "'.",
                    "Check the org.apache.sling.serviceusermapping.impl.ServiceUserMapperImpl.amended~aem-job-manager "
                            + "mapping and the service users under /home/users/system/aem-job-manager.");
        }
        return Check.pass("serviceUser", "Service user",
                "Read resolver for '" + settings.readSubservice() + "' opened as "
                        + service.getUserID() + "; the append-only audit resolver is probed separately.");
    }

    /** The audit write path is probed as the audit user, not the read user. */
    private Check audit() {
        // The optional form, not a null check: this caller must report a failed login, and
        // `open()`'s nullable return is what made the branch read as unreachable (java:S2583).
        Optional<ResourceResolver> opened =
                ServiceResolvers.tryOpen(resolverFactory, settings.auditSubservice());
        if (opened.isEmpty()) {
            return Check.fail(AUDIT_ID, AUDIT_LABEL,
                    "No service resolver could be created for subservice '"
                            + settings.auditSubservice() + "'.",
                    "Check the ServiceUserMapper amendment and the aem-job-manager-audit service user.");
        }
        try (ResourceResolver service = opened.get()) {
            Session session = service.adaptTo(Session.class);
            boolean canAdd;
            try {
                // Oak evaluates add_node against the parent: probe a child of the audit root.
                canAdd = session != null
                        && session.hasPermission(AUDIT_PATH + "/probe", Session.ACTION_ADD_NODE)
                        && session.hasPermission(AUDIT_PATH, Session.ACTION_SET_PROPERTY);
            } catch (javax.jcr.RepositoryException exception) {
                canAdd = false;
            }
            if (!canAdd) {
                return Check.fail(AUDIT_ID, AUDIT_LABEL,
                        "The audit service user cannot write to " + AUDIT_PATH + ".",
                        "Grant jcr:addChildNodes,jcr:nodeTypeManagement,jcr:modifyProperties on "
                                + "/var/aem-job-manager/audit to the audit service user in the repoinit config.");
            }
            return Check.pass(AUDIT_ID, AUDIT_LABEL,
                    AUDIT_PATH + " is writable by the audit service user ("
                            + service.getUserID() + ").");
        }
    }

    private Check prefixes() {
        Set<String> known = new LinkedHashSet<>(catalog.allCustomTopics());
        if (catalog.handlersKnown()) {
            known.addAll(catalog.handlerTopics());
        }
        boolean mappedTopics = !catalog.allCustomTopics().isEmpty();
        return prefixes(settings.topicPrefixesAbsent(), settings.topicPrefixes(), known,
                mappedTopics);
    }

    /** Pure, so the "absent key is a WARN naming the key" rule is a unit test. */
    public static Check prefixes(boolean absent, Set<String> configured, Set<String> known) {
        return prefixes(absent, configured, known, false);
    }

    /** Pure overload that accounts for scope=custom topics populated by topicMappings. */
    public static Check prefixes(boolean absent, Set<String> configured, Set<String> known,
                                 boolean mappedTopics) {
        if (absent) {
            // An absent key is not "everything is custom". Say which key is missing and what
            // the console does without it, instead of silently changing which jobs are in scope.
            return Check.warn(PREFIXES_ID, PREFIXES_LABEL,
                    "topicPrefixes is not set in this instance's configuration. An absent key means no topic is "
                            + "treated as custom by prefix, so platform jobs stay out of scope=custom.",
                    "Set topicPrefixes explicitly (an explicit empty list means the application-jobs scope is "
                            + "empty; scope=all still lists every topic).");
        }
        if (configured.isEmpty()) {
            if (mappedTopics) {
                return Check.pass(PREFIXES_ID, PREFIXES_LABEL,
                        "No topic prefixes are configured; scope=custom is populated by topicMappings "
                                + "(" + known.size() + " known topic(s)).");
            }
            return Check.warn(PREFIXES_ID, PREFIXES_LABEL,
                    "No topic prefixes are configured, so the application-jobs scope (scope=custom) is "
                            + "empty and says so. Only scope=all lists jobs on this instance.",
                    "Set topicPrefixes to your application's topic prefixes (or topicMappings) so "
                            + "\"Application jobs\" shows your work.");
        }
        List<String> unmatched = new ArrayList<>();
        for (String prefix : configured) {
            boolean matched = known.stream().anyMatch(topic -> topic.startsWith(prefix));
            if (!matched) {
                unmatched.add(prefix);
            }
        }
        if (!unmatched.isEmpty()) {
            return Check.warn(PREFIXES_ID, PREFIXES_LABEL,
                    "These prefixes match no known topic: " + String.join(", ", unmatched)
                            + " (known topics: " + known.size() + ").",
                    "Remove the prefix or fix its spelling; a stale prefix is how a whole application's jobs go missing from scope=custom.");
        }
        return Check.pass(PREFIXES_ID, PREFIXES_LABEL,
                String.join(", ", configured) + " each match at least one known topic.");
    }

    private Check topicMappings() {
        List<String> invalid = settings.invalidTopicMappings();
        if (invalid != null && !invalid.isEmpty()) {
            return Check.warn(TOPIC_MAPPINGS_ID, TOPIC_MAPPINGS_LABEL,
                    "topicMappings contains " + invalid.size() + " malformed entry/entries: "
                            + String.join(", ", invalid)
                            + "; malformed entries are ignored at runtime and their topics are "
                            + "missing from the catalog.",
                    "Use topic or topic|Label for every topicMappings entry (for example "
                            + "com/acme/import|Import).");
        }
        String[] valid = settings.topicMappings();
        int count = valid == null ? 0 : valid.length;
        if (count == 0) {
            return Check.skip(TOPIC_MAPPINGS_ID, TOPIC_MAPPINGS_LABEL,
                    "No topicMappings are configured.");
        }
        return Check.pass(TOPIC_MAPPINGS_ID, TOPIC_MAPPINGS_LABEL,
                count + " topicMappings entry/entries are valid.");
    }

    private Check ownership() {
        List<String> conflicts = ownership.conflicts();
        if (!conflicts.isEmpty()) {
            return Check.fail(OWNERSHIP_ID, OWNERSHIP_LABEL,
                    "More than one owner claims these topics at the same specificity: "
                            + String.join("; ", conflicts),
                    "Narrow the topicPatterns under /conf/aem-job-manager/ownership so each topic has one owner at the same specificity. Nested prefixes are fine: the longest prefix wins.");
        }
        List<String> unsupported = ownership.unsupportedPatterns();
        if (!unsupported.isEmpty()) {
            return Check.warn(OWNERSHIP_ID, OWNERSHIP_LABEL,
                    "These ownership patterns contain a '*' that is not the last character, so they cannot match: "
                            + String.join(", ", unsupported),
                    "Use a trailing '*' (com/acme/*) or an exact topic; an interior wildcard is not supported.");
        }
        return Check.pass(OWNERSHIP_ID, OWNERSHIP_LABEL,
                ownership.rules().size() + " ownership rule(s) resolved without conflict.");
    }

    private Check environmentCheck() {
        EnvironmentIdentity.Identity identity = environment.current();
        if (identity.unresolved()) {
            return Check.fail(ENVIRONMENT_ID, ENVIRONMENT_LABEL,
                    identity.detail(),
                    "Set environmentLabel to a real value, or define the referenced deployment variable.");
        }
        if (!identity.configured()) {
            // An unconfigured environment label is the honest default, not a defect: a single-instance
            // trial should report a clean doctor. Only a configured-but-unresolved value is a FAIL.
            return Check.skip(ENVIRONMENT_ID, ENVIRONMENT_LABEL,
                    identity.detail() + " Set environmentLabel to attribute audit rows and exports to one environment.");
        }
        return Check.pass(ENVIRONMENT_ID, ENVIRONMENT_LABEL, identity.detail());
    }

    /** A configured ticket regex that does not compile fails closed and is reported as FAIL. */
    private Check ticketPattern() {
        String raw = settings.elevationTicketPatternRaw();
        if (raw == null || raw.isBlank()) {
            return Check.skip(TICKET_ID, TICKET_LABEL,
                    "No elevation ticket pattern is configured; the ticket check is off.");
        }
        try {
            java.util.regex.Pattern.compile(raw.trim());
            return Check.pass(TICKET_ID, TICKET_LABEL,
                    "The configured elevation ticket pattern compiles.");
        } catch (java.util.regex.PatternSyntaxException exception) {
            return Check.fail(TICKET_ID, TICKET_LABEL,
                    "The configured elevation ticket pattern (" + raw.length()
                            + " characters) does not compile as a regular expression; ticket "
                            + "validation fails closed and refuses every elevation until it is fixed.",
                    "Fix or clear elevationTicketPattern in the AEM Job Manager configuration.");
        }
    }

    /** Notification links need a configured absolute console URL (no Host fallback). */
    private Check relayLinks() {
        if (!settings.relayEnabled()) {
            return Check.skip(RELAY_ID, RELAY_LABEL,
                    "Outbound notifications are disabled; no console link is needed.");
        }
        String url = settings.environmentAuthorDomain();
        if (url == null || url.isBlank()) {
            return Check.warn(RELAY_ID, RELAY_LABEL,
                    "relayEnabled is true but environmentAuthorDomain is blank, so notifications omit the console link.",
                    "Set environmentAuthorDomain to the author origin for this environment (for example https://author-p12345.adobeaemcloud.com).");
        }
        return Check.pass(RELAY_ID, RELAY_LABEL, "Notifications link to " + url.trim() + ".");
    }

    /** The success digest cron must parse; an invalid expression fails closed (no schedule). */
    private Check relaySuccessCron() {
        if (!settings.relayEnabled()) {
            return Check.skip(RELAY_CRON_ID, RELAY_CRON_LABEL,
                    "Outbound notifications are disabled; relayEnabled is false.");
        }
        if (!settings.relayNotifySuccesses()) {
            return Check.skip(RELAY_CRON_ID, RELAY_CRON_LABEL,
                    "The scheduled success digest is off; relayNotifySuccesses is false.");
        }
        String cron = settings.relaySuccessCron();
        if (cron == null || cron.isBlank()) {
            return Check.fail(RELAY_CRON_ID, RELAY_CRON_LABEL,
                    "relayNotifySuccesses is true but relaySuccessCron is blank, so the success digest "
                            + "is not scheduled.",
                    "Set relaySuccessCron to a valid Quartz/Sling cron expression such as 0 0 8 * * ?.");
        }
        if (!settings.relaySuccessCronValid()) {
            return Check.fail(RELAY_CRON_ID, RELAY_CRON_LABEL,
                    "relaySuccessCron ('" + cron + "') is not a valid 6 or 7 field "
                            + "cron expression; the success digest is not scheduled.",
                    "Set relaySuccessCron to a valid Quartz/Sling cron expression such as 0 0 8 * * ?.");
        }
        return Check.pass(RELAY_CRON_ID, RELAY_CRON_LABEL,
                "Success digest is scheduled with cron '" + cron + "'.");
    }

    private Check retention() {
        String cron = settings.auditRetentionCron();
        if (!settings.auditRetentionCronValid()) {
            return Check.fail(RETENTION_ID, RETENTION_LABEL,
                    "auditRetentionCron ('" + cron + "') is not a valid 6 or 7 field cron expression, "
                            + "so the nightly retention job is not scheduled.",
                    "Set auditRetentionCron to a valid Quartz/Sling cron expression such as 0 30 3 * * ?.");
        }
        JobManager manager = jobManager;
        RetentionSchedule.State schedule =
                RetentionSchedule.inspect(manager, AuditRetentionJobExecutor.JOB_TOPIC);
        if (manager == null) {
            return Check.skip(RETENTION_ID, RETENTION_LABEL,
                    "The JobManager is unavailable, so the retention schedule cannot be verified.");
        }
        if (schedule.present() == null) {
            return Check.warn(RETENTION_ID, RETENTION_LABEL,
                    "The retention schedule could not be read: " + schedule.error() + ".",
                    "Check the Sling Jobs bundle and the AEM error log.");
        }
        if (!Boolean.TRUE.equals(schedule.present())) {
            return Check.fail(RETENTION_ID, RETENTION_LABEL,
                    "No scheduled job exists for topic " + AuditRetentionJobExecutor.JOB_TOPIC
                            + ", so audit purge, request cleanup, elevation expiry and quarantine "
                            + "eviction never run.",
                    "Check that the Sling Jobs bundle is active and auditRetentionCron is valid; "
                            + "the scheduler re-adds the job on activation.");
        }
        if (Boolean.TRUE.equals(schedule.suspended())) {
            return Check.fail(RETENTION_ID, RETENTION_LABEL,
                    "The scheduled retention job for " + AuditRetentionJobExecutor.JOB_TOPIC
                            + " is suspended, so it never runs.",
                    "Resume it in the Sling JobManager console or re-save the configuration to "
                            + "replace the schedule.");
        }
        if (schedule.cron() != null && !schedule.cron().equals(cron)) {
            return Check.warn(RETENTION_ID, RETENTION_LABEL,
                    "The scheduled retention job runs '" + schedule.cron() + "' but "
                            + "auditRetentionCron is '" + cron + "'; the old schedule still fires "
                            + "until it is replaced.",
                    "Re-save the configuration or restart the bundle to reschedule with the "
                            + "configured cron.");
        }
        String next = schedule.nextExecution() == null
                ? ""
                : " Next run: " + schedule.nextExecution() + ".";
        RetentionStatus.Run last = retentionStatus == null ? null : retentionStatus.lastRun();
        if (last == null) {
            return Check.pass(RETENTION_ID, RETENTION_LABEL,
                    "Scheduled with cron '" + cron + "'." + next
                            + " No run has been recorded since this instance started.");
        }
        if ("OK".equals(last.outcome())) {
            return Check.pass(RETENTION_ID, RETENTION_LABEL,
                    "Scheduled with cron '" + cron + "'." + next + " The last run finished at "
                            + last.finishedAt() + ".");
        }
        if ("RUNNING".equals(last.outcome())) {
            if (olderThanHours(last.startedAt(), 24)) {
                return Check.warn(RETENTION_ID, RETENTION_LABEL,
                        "A retention run started at " + last.startedAt() + " is still marked "
                                + "running; it may have been interrupted.",
                        "Check the AEM error log and the Sling JobManager queue; the next run retries.");
            }
            return Check.pass(RETENTION_ID, RETENTION_LABEL,
                    "Scheduled with cron '" + cron + "'; a run is in progress since "
                            + last.startedAt() + ".");
        }
        return Check.warn(RETENTION_ID, RETENTION_LABEL,
                "Scheduled with cron '" + cron + "' but the last run finished with "
                        + last.outcome() + ": " + last.message(),
                "Check the AEM error log and the RETENTION audit rows; the next nightly run retries.");
    }

    private static boolean olderThanHours(String iso, long hours) {
        if (iso == null) {
            return false;
        }
        try {
            return Instant.parse(iso).isBefore(Instant.now().minusSeconds(hours * 3_600L));
        } catch (RuntimeException exception) {
            return false;
        }
    }

    private Check auditSinks() {
        AuditSinkService sinks = auditSinks;
        if (sinks == null) {
            return Check.skip(SINKS_ID, SINKS_LABEL,
                    "The audit sink dispatcher is unavailable, so the configured sinks cannot be judged.");
        }
        Set<String> configured = sinks.configuredSinkIds();
        Set<String> unknown = sinks.unregisteredSinkIds();
        boolean jcr = sinks.jcrEnabled();
        boolean sideSink = sinks.anyEnabledSideSink();
        String list = configured.isEmpty() ? "[]" : String.join(", ", configured);
        if (configured.isEmpty() || (!jcr && !sideSink)) {
            return Check.fail(SINKS_ID, SINKS_LABEL,
                    "auditSinks=[" + list + "] enables no sink that could accept a record, so every "
                            + "audited write is refused.",
                    "Set auditSinks to at least ['jcr'] or name a registered, enabled sink id.");
        }
        if (!unknown.isEmpty()) {
            return Check.warn(SINKS_ID, SINKS_LABEL,
                    "auditSinks names unregistered id(s): " + String.join(", ", unknown)
                            + " (ids are case-sensitive: jcr, logger).",
                    "Correct or remove the unknown id(s); they receive no record.");
        }
        if (!jcr) {
            return Check.warn(SINKS_ID, SINKS_LABEL,
                    "Sink-only deployment: jcr is not configured, so there is no durable audit "
                            + "record; writes are accepted only while a side sink acknowledges each record.",
                    "Add 'jcr' unless sink-only auditing is intentional.");
        }
        return Check.pass(SINKS_ID, SINKS_LABEL,
                "auditSinks=[" + list + "] includes the durable JCR store.");
    }

    private Check topology(ResourceResolver service) {
        DeploymentProfileService.Topology topology = deployment.topology(service);
        String detail = topology.profile() + " · tier " + topology.tier() + " · " + topology.detail();
        if (UNKNOWN.equals(topology.profile())) {
            return Check.warn("topology", "Deployment topology", detail,
                    "The probe could not prove the platform. The console hides instance-admin links until it can.");
        }
        return Check.pass("topology", "Deployment topology", detail);
    }

    private static int count(List<Check> checks, String status) {
        return (int) checks.stream().filter(check -> status.equals(check.status())).count();
    }
}

package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.apache.jackrabbit.api.security.user.Authorizable;
import org.apache.jackrabbit.api.security.user.Group;
import org.apache.jackrabbit.api.security.user.UserManager;
import org.apache.sling.api.resource.Resource;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.apache.sling.api.resource.ValueMap;
import org.osgi.framework.FrameworkUtil;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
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

    /** Heartbeat registry cache: active instances change on a minutes scale. */
    private static final long ACTIVE_INSTANCES_CACHE_MS = 30_000L;

    private volatile Set<String> activeInstancesCache;
    private volatile long activeInstancesCacheAt;
    private volatile long activeInstancesCacheWindow = Long.MIN_VALUE;

    private static final Logger LOG = LoggerFactory.getLogger(ReadinessServiceImpl.class);
    private static final String UNKNOWN = "unknown";
    private static final String GROUP_ID = "groups";
    private static final String GROUP_LABEL = "Console groups";
    private static final String AUDIT_ID = "audit";
    private static final String AUDIT_LABEL = "Audit write path";
    private static final String PREFIXES_ID = "prefixes";
    private static final String PREFIXES_LABEL = "Topic prefixes";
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
    private static final String VERSIONS_ID = "versions";
    private static final String VERSIONS_LABEL = "Instance versions";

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

    @Override
    public Report report(ResourceResolver ignored) {
        List<Check> checks = new ArrayList<>();
        try (ResourceResolver service = ServiceResolvers.open(resolverFactory,
                settings.readSubservice())) {
            checks.add(groups(service));
            checks.add(serviceUser(service));
            checks.add(audit());
            checks.add(prefixes());
            checks.add(ownership());
            checks.add(environmentCheck());
            checks.add(ticketPattern());
            checks.add(relayLinks());
            checks.add(relaySuccessCron());
            checks.add(topology(service));
            checks.add(versions(service));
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
            // that never ran (H2). Name the missing input and skip.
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
                case "admin" -> "audit export, purge and history removal are unreachable.";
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

    /** F7.1: the audit write path is probed as the audit user, not the read user. */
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
                        "Grant jcr:addChildNodes,jcr:nodeTypeManagement,jcr:setProperties on "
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
        return prefixes(settings.topicPrefixesAbsent(), settings.topicPrefixes(), known);
    }

    /** Pure, so the "absent key is a WARN naming the key" rule is a unit test. */
    public static Check prefixes(boolean absent, Set<String> configured, Set<String> known) {
        if (absent) {
            // H3: an absent key is not "everything is custom". Say which key is missing and what
            // the console does without it, instead of silently changing which jobs are in scope.
            return Check.warn(PREFIXES_ID, PREFIXES_LABEL,
                    "topicPrefixes is not set in this instance's configuration. An absent key means no topic is "
                            + "treated as custom by prefix, so platform jobs stay out of scope=custom.",
                    "Set topicPrefixes explicitly (an explicit empty list means the application-jobs scope is "
                            + "empty; scope=all still lists every topic).");
        }
        if (configured.isEmpty()) {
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

    /** SEC-04: a configured ticket regex that does not compile fails closed and is reported as FAIL. */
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

    /** SEC-16: notification links need a configured absolute console URL (no Host fallback). */
    private Check relayLinks() {
        if (!settings.relayEnabled()) {
            return Check.skip(RELAY_ID, RELAY_LABEL,
                    "Outbound notifications are disabled; no console link is needed.");
        }
        String url = settings.relayConsoleUrl();
        if (url == null || url.isBlank()) {
            return Check.warn(RELAY_ID, RELAY_LABEL,
                    "relayEnabled is true but relayConsoleUrl is blank, so notifications omit the console link.",
                    "Set relayConsoleUrl to the absolute console URL for this environment.");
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

    private Check topology(ResourceResolver service) {
        DeploymentProfileService.Topology topology = deployment.topology(service);
        String detail = topology.profile() + " · tier " + topology.tier() + " · " + topology.detail();
        if (UNKNOWN.equals(topology.profile())) {
            return Check.warn("topology", "Deployment topology", detail,
                    "The probe could not prove the platform. The console hides instance-admin links until it can.");
        }
        return Check.pass("topology", "Deployment topology", detail);
    }

    private Check versions(ResourceResolver service) {
        if (service == null) {
            return Check.skip(VERSIONS_ID, VERSIONS_LABEL, "No service resolver; instances cannot be listed.");
        }
        Map<String, String> versions = collectVersions(service.getResource(INSTANCES_PATH));
        if (versions.size() > 1) {
            return Check.warn(VERSIONS_ID, VERSIONS_LABEL,
                    "Instances report different bundle versions: " + versions,
                    "Deploy the same release to every instance in this environment.");
        }
        if (versions.isEmpty()) {
            return Check.skip(VERSIONS_ID, VERSIONS_LABEL, "No instance has registered a version yet.");
        }
        Map.Entry<String, String> only = versions.entrySet().iterator().next();
        return Check.pass(VERSIONS_ID, VERSIONS_LABEL,
                "Every registered instance reports " + only.getKey() + ".");
    }

    private static Map<String, String> collectVersions(Resource root) {
        Map<String, String> versions = new LinkedHashMap<>();
        if (root == null) {
            return versions;
        }
        long now = System.currentTimeMillis();
        long window = ReadinessService.ORPHAN_WINDOW_MS;
        for (Resource child : root.getChildren()) {
            collectVersion(child, now, window, versions);
        }
        return versions;
    }

    private static void collectVersion(Resource child, long now, long window,
            Map<String, String> versions) {
        ValueMap values = child.getValueMap();
        if (!seenWithin(values.get("lastSeen"), now, window)) {
            return;
        }
        String version = values.get("version", String.class);
        String tier = values.get("tier", String.class);
        if (version != null) {
            versions.merge(version, tier == null ? UNKNOWN : tier, (a, b) -> a + "," + b);
        }
    }

    private static int count(List<Check> checks, String status) {
        return (int) checks.stream().filter(check -> status.equals(check.status())).count();
    }

    @Override
    public String version() {
        try {
            return FrameworkUtil.getBundle(ReadinessServiceImpl.class).getVersion().toString();
        } catch (RuntimeException exception) {
            return UNKNOWN;
        }
    }

    /**
     * T8.1: the heartbeat registry as a set of live instance ids.
     *
     * <p>Every failure mode returns {@code null} rather than an empty set. A caller flags a job as
     * orphaned when its instance is <em>absent</em> from this set, so "empty" is a statement
     * ("nothing is alive") and {@code null} is the absence of a statement. Reporting an unreadable
     * registry as empty would paint every active job as orphaned on the first bad read after a
     * deployment.</p>
     */
    @SuppressWarnings("java:S1168")
    @Override
    public Set<String> activeInstances(long withinMillis) {
        long requestNow = System.currentTimeMillis();
        long window = Math.max(0L, withinMillis);
        Set<String> cached = activeInstancesCache;
        if (cached != null && activeInstancesCacheWindow == window
                && requestNow >= activeInstancesCacheAt
                && requestNow - activeInstancesCacheAt < ACTIVE_INSTANCES_CACHE_MS) {
            return cached;
        }
        Optional<ResourceResolver> opened =
                ServiceResolvers.tryOpen(resolverFactory, settings.readSubservice());
        if (opened.isEmpty()) {
            return null;
        }
        try (ResourceResolver service = opened.get()) {
            Resource root = service.getResource(INSTANCES_PATH);
            if (root == null) {
                // The registry path does not exist: nothing was ever written, so nothing is known.
                return null;
            }
            long now = System.currentTimeMillis();
            Set<String> active = new LinkedHashSet<>();
            for (Resource child : root.getChildren()) {
                if (seenWithin(child.getValueMap().get("lastSeen"), now, window)) {
                    active.add(child.getName());
                }
            }
            Set<String> result = Set.copyOf(active);
            activeInstancesCache = result;
            activeInstancesCacheAt = now;
            activeInstancesCacheWindow = window;
            return result;
        } catch (RuntimeException exception) {
            LOG.debug("Unable to read the instance registry", exception);
            return null;
        }
    }

    /**
     * One {@code lastSeen} value, judged against the window.
     *
     * <p>The registration writes a {@code Long}, but an older build may have written a date, and a
     * value that cannot be read is <em>not</em> a live heartbeat: a node with no usable stamp is
     * left out of the active set instead of being treated as fresh.</p>
     */
    static boolean seenWithin(Object lastSeen, long now, long window) {
        if (lastSeen instanceof java.util.Date date) {
            return now - date.getTime() <= window;
        }
        if (lastSeen instanceof java.util.Calendar calendar) {
            return now - calendar.getTimeInMillis() <= window;
        }
        if (lastSeen instanceof Number number) {
            return now - number.longValue() <= window;
        }
        return false;
    }
}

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
import java.util.Map;
import java.util.Set;

/**
 * F5.1: the readiness doctor behind the About panel and the Sling health check.
 *
 * <p>Every check answers "can this console do its job with this configuration?" with a row an
 * operator can act on. A broken group name, a service user that cannot log in, an unwritable
 * audit path, a topic prefix that matches nothing, a topic owned twice and an author/publish
 * version skew each get their own row. The point is that a misconfiguration reads as a named
 * FAIL with a fix, never as a 403 from a page that will not load.</p>
 *
 * <p>Two invariants keep the doctor honest:</p>
 * <ul>
 *   <li>Every check runs on the <em>service</em> resolver. The caller's resolver buys nothing
 *       (the doctor reads configuration and the console's own ACLs, not user data) and using it
 *       made a viewer and an administrator see different doctors for the same instance.</li>
 *   <li>A check that cannot run is {@code SKIP}, never {@code PASS}; a check whose inputs are
 *       missing names the missing input in its detail instead of inventing a count.</li>
 * </ul>
 */
@Component(service = ReadinessService.class, immediate = true)
public class ReadinessService {

    private static final Logger LOG = LoggerFactory.getLogger(ReadinessService.class);

    public static final String AUDIT_PATH = "/var/aem-job-manager/audit";
    public static final String INSTANCES_PATH = "/var/aem-job-manager/instances";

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

    public record Check(String id, String label, String status, String detail, String fix) {

        public static Check pass(String id, String label, String detail) {
            return new Check(id, label, "PASS", detail, null);
        }

        public static Check warn(String id, String label, String detail, String fix) {
            return new Check(id, label, "WARN", detail, fix);
        }

        public static Check fail(String id, String label, String detail, String fix) {
            return new Check(id, label, "FAIL", detail, fix);
        }

        public static Check skip(String id, String label, String detail) {
            return new Check(id, label, "SKIP", detail, null);
        }
    }

    /**
     * @param fail number of FAIL rows, so a caller does not have to count to decide whether to
     *             turn red; {@code status} is the worst row.
     * @param skip number of rows the probe could not judge; reported so "all checks passed" is
     *             never said over a report that verified nothing.
     */
    public record Report(String status, int fail, int warn, int skip, String generatedAt,
                         List<Check> checks) {

        public boolean healthy() {
            return fail == 0;
        }
    }

    /**
     * @param ignored deliberately unused: every check runs on the service resolver so two callers
     *                cannot get two different answers for the same instance.
     */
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
        String status = fail > 0 ? "FAIL" : (warn > 0 ? "WARN" : "PASS");
        return new Report(status, fail, warn, skip, Instant.now().toString(), List.copyOf(checks));
    }

    /**
     * Tier-aware group check.
     *
     * <p>The add-on ships no principals: permissions come only from the three configured lists.
     * On the read-only publish tier an empty role set is the documented value, so it is SKIPped.
     * On author, an empty {@code viewerGroups} is a FAIL, not a WARN: nobody but the {@code admin}
     * user can read any data, and the row names all three keys so the fix is unambiguous. An empty
     * operator/admin list while viewers are configured is a WARN (a read-only console is a valid
     * choice). A group is only a FAIL when it is configured non-empty and absent.
     * </p>
     */
    private Check groups(ResourceResolver service) {
        String tier = deployment == null ? "unknown" : deployment.tierName();
        boolean readOnlyTier = "publish".equals(tier);
        Map<String, Set<String>> roles = new LinkedHashMap<>();
        roles.put("admin", settings.adminGroups());
        roles.put("operator", settings.operatorGroups());
        roles.put("viewer", settings.viewerGroups());
        if (!readOnlyTier && settings.viewerGroups().isEmpty()) {
            return noViewerGroups();
        }
        UserManager userManager = service == null ? null : service.adaptTo(UserManager.class);
        if (userManager == null) {
            // Counting the configured names without resolving them would be a PASS for a check
            // that never ran (H2). Name the missing input and skip.
            return Check.skip("groups", "Console groups",
                    "The service user's UserManager is unavailable, so no configured group name could be verified.");
        }
        List<String> missing = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        List<String> skippedRoles = new ArrayList<>();
        int verified = 0;
        for (Map.Entry<String, Set<String>> entry : roles.entrySet()) {
            if (entry.getValue().isEmpty()) {
                if (readOnlyTier) {
                    skippedRoles.add(entry.getKey());
                } else {
                    warnings.add("no " + entry.getKey() + " group is configured (viewerGroups/"
                            + "operatorGroups/adminGroups): " + consequence(entry.getKey()));
                }
                continue;
            }
            for (String groupId : entry.getValue()) {
                try {
                    Authorizable authorizable = userManager.getAuthorizable(groupId);
                    if (authorizable instanceof Group) {
                        verified++;
                    } else {
                        missing.add("group '" + groupId + "' (" + entry.getKey()
                                + ") does not exist in the repository");
                    }
                } catch (Exception exception) {
                    missing.add("group '" + groupId + "' (" + entry.getKey()
                            + ") could not be resolved: " + exception.getClass().getSimpleName());
                }
            }
        }
        if (!missing.isEmpty()) {
            return Check.fail("groups", "Console groups",
                    String.join("; ", missing),
                    missingGroupsFix());
        }
        if (!warnings.isEmpty()) {
            return Check.warn("groups", "Console groups",
                    String.join("; ", warnings),
                    "Set the missing group list(s) if you rely on that role; an empty list is a configuration choice, not an error.");
        }
        if (verified == 0) {
            return Check.skip("groups", "Console groups",
                    "No console group is configured for the " + tier + " tier"
                            + (skippedRoles.isEmpty() ? "" : " (" + String.join(", ", skippedRoles) + ")")
                            + "; there is nothing to resolve.");
        }
        return Check.pass("groups", "Console groups",
                verified + " configured group(s) resolve on this instance"
                        + (readOnlyTier ? " (read-only tier: admin/operator not required)" : "")
                        + " (bring your own groups: the add-on creates none)");
    }

    /**
     * The author-tier FAIL when no viewer group is configured. Exposed so the exact wording (which
     * must name all three keys) is a unit test rather than a promise.
     */
    static Check noViewerGroups() {
        return Check.fail("groups", "Console groups",
                "No viewer group is configured: viewerGroups, operatorGroups and adminGroups are "
                        + "all empty, so only the AEM 'admin' user can read console data. Every "
                        + "other principal gets 403.",
                "Set viewerGroups (and operatorGroups/adminGroups as needed) to groups your "
                        + "organization already manages. The add-on creates no groups of its own.");
    }

    /** One message for a configured-but-missing group: create it, or point the key at one that exists. */
    static String missingGroupsFix() {
        return "Create the named group(s), or set viewerGroups/operatorGroups/adminGroups to groups "
                + "that already exist. The add-on creates no principals, so the names must match "
                + "groups your organization manages (see docs/permissions.md).";
    }

    private static String consequence(String role) {
        return switch (role) {
            case "viewer" -> "nobody can open the console.";
            case "operator" -> "no role can stop, retry or requeue jobs.";
            case "admin" -> "audit export, purge and history removal are unreachable.";
            default -> "that role is unavailable.";
        };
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
        ResourceResolver service = ServiceResolvers.open(resolverFactory, settings.auditSubservice());
        if (service == null) {
            return Check.fail("audit", "Audit write path",
                    "No service resolver could be created for subservice '"
                            + settings.auditSubservice() + "'.",
                    "Check the ServiceUserMapper amendment and the aem-job-manager-audit service user.");
        }
        try {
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
                return Check.fail("audit", "Audit write path",
                        "The audit service user cannot write to " + AUDIT_PATH + ".",
                        "Grant jcr:addChildNodes,jcr:nodeTypeManagement,jcr:setProperties on "
                                + "/var/aem-job-manager/audit to the audit service user in the repoinit config.");
            }
            return Check.pass("audit", "Audit write path",
                    AUDIT_PATH + " is writable by the audit service user ("
                            + service.getUserID() + ").");
        } finally {
            service.close();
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
    static Check prefixes(boolean absent, Set<String> configured, Set<String> known) {
        if (absent) {
            // H3: an absent key is not "everything is custom". Say which key is missing and what
            // the console does without it, instead of silently changing which jobs are in scope.
            return Check.warn("prefixes", "Topic prefixes",
                    "topicPrefixes is not set in this instance's configuration. An absent key means no topic is "
                            + "treated as custom by prefix, so platform jobs stay out of scope=custom.",
                    "Set topicPrefixes explicitly (an explicit empty list means the application-jobs scope is "
                            + "empty; scope=all still lists every topic).");
        }
        if (configured.isEmpty()) {
            return Check.warn("prefixes", "Topic prefixes",
                    "No topic prefixes are configured, so the application-jobs scope (scope=custom) is "
                            + "empty and says so. Only scope=all lists jobs on this instance.",
                    "Set topicPrefixes to your application's topic prefixes (or topicMappings/vendor "
                            + "patterns) so \"Application jobs\" shows your work.");
        }
        List<String> unmatched = new ArrayList<>();
        for (String prefix : configured) {
            boolean matched = known.stream().anyMatch(topic -> topic.startsWith(prefix));
            if (!matched) {
                unmatched.add(prefix);
            }
        }
        if (!unmatched.isEmpty()) {
            return Check.warn("prefixes", "Topic prefixes",
                    "These prefixes match no known topic: " + String.join(", ", unmatched)
                            + " (known topics: " + known.size() + ").",
                    "Remove the prefix or fix its spelling; a stale prefix is how a whole application's jobs go missing from scope=custom.");
        }
        return Check.pass("prefixes", "Topic prefixes",
                String.join(", ", configured) + " each match at least one known topic.");
    }

    private Check ownership() {
        List<String> conflicts = ownership.conflicts();
        if (!conflicts.isEmpty()) {
            return Check.fail("ownership", "Topic ownership",
                    "More than one owner claims these topics at the same specificity: "
                            + String.join("; ", conflicts),
                    "Narrow the topicPatterns under /conf/aem-job-manager/ownership so each topic has one owner at the same specificity. Nested prefixes are fine: the longest prefix wins.");
        }
        List<String> unsupported = ownership.unsupportedPatterns();
        if (!unsupported.isEmpty()) {
            return Check.warn("ownership", "Topic ownership",
                    "These ownership patterns contain a '*' that is not the last character, so they cannot match: "
                            + String.join(", ", unsupported),
                    "Use a trailing '*' (com/acme/*) or an exact topic; an interior wildcard is not supported.");
        }
        return Check.pass("ownership", "Topic ownership",
                ownership.rules().size() + " ownership rule(s) resolved without conflict.");
    }

    private Check environmentCheck() {
        EnvironmentIdentity.Identity identity = environment.current();
        if (identity.unresolved()) {
            return Check.fail("environment", "Environment identity",
                    identity.detail(),
                    "Set environmentId/regionId/environmentLabel to a real value, or define the referenced deployment variable.");
        }
        if (!identity.configured()) {
            // An unconfigured environment id is the honest default, not a defect: a single-instance
            // trial should report a clean doctor. Only a configured-but-unresolved value is a FAIL.
            return Check.skip("environment", "Environment identity",
                    identity.detail() + " Set environmentId to attribute audit rows and exports to one environment.");
        }
        return Check.pass("environment", "Environment identity", identity.detail());
    }

    private Check topology(ResourceResolver service) {
        DeploymentProfileService.Topology topology = deployment.topology(service);
        String detail = topology.profile() + " · tier " + topology.tier() + " · " + topology.detail();
        if ("unknown".equals(topology.profile())) {
            return Check.warn("topology", "Deployment topology", detail,
                    "The probe could not prove the platform. The console hides instance-admin links until it can.");
        }
        return Check.pass("topology", "Deployment topology", detail);
    }

    private Check versions(ResourceResolver service) {
        if (service == null) {
            return Check.skip("versions", "Instance versions", "No service resolver; instances cannot be listed.");
        }
        Resource root = service.getResource(INSTANCES_PATH);
        Map<String, String> versions = new LinkedHashMap<>();
        if (root != null) {
            for (Resource child : root.getChildren()) {
                ValueMap values = child.getValueMap();
                String version = values.get("version", String.class);
                String tier = values.get("tier", String.class);
                if (version != null) {
                    versions.merge(version, tier == null ? "unknown" : tier, (a, b) -> a + "," + b);
                }
            }
        }
        if (versions.size() > 1) {
            return Check.warn("versions", "Instance versions",
                    "Instances report different bundle versions: " + versions,
                    "Deploy the same release to every instance in this environment.");
        }
        if (versions.isEmpty()) {
            return Check.skip("versions", "Instance versions", "No instance has registered a version yet.");
        }
        Map.Entry<String, String> only = versions.entrySet().iterator().next();
        return Check.pass("versions", "Instance versions",
                "Every registered instance reports " + only.getKey() + ".");
    }

    private static int count(List<Check> checks, String status) {
        return (int) checks.stream().filter(check -> status.equals(check.status())).count();
    }

    /** The bundle version of this instance, for the registration and the skew check. */
    public String version() {
        try {
            return FrameworkUtil.getBundle(ReadinessService.class).getVersion().toString();
        } catch (RuntimeException exception) {
            return "unknown";
        }
    }
}

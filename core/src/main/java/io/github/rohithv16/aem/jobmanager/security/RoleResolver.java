package io.github.rohithv16.aem.jobmanager.security;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import org.apache.jackrabbit.api.security.user.Authorizable;
import org.apache.jackrabbit.api.security.user.Group;
import org.apache.jackrabbit.api.security.user.UserManager;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.jcr.RepositoryException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Resolves the console role from AEM group membership.
 *
 * <p>Role checks run on the request resolver, never on the service resolver, so an operator
 * cannot inherit the bundle's service-user privileges.</p>
 *
 * <p>F7.4 adds two read-only forms: {@link #capabilitiesFor} (what a <em>named</em> user would get,
 * used by the explainer and the attestation export) and {@link #groupPaths} (the membership path that
 * grants a role, so the explainer can name it instead of guessing).</p>
 */
@Component(service = RoleResolver.class, immediate = true)
public class RoleResolver {

    private static final Logger LOG = LoggerFactory.getLogger(RoleResolver.class);
    private static final String ANONYMOUS = "anonymous";

    @Reference
    private JobManagerSettings settings;

    @Reference
    private ElevationService elevation;

    /** Phase 7 (Gap #3): turns the configured prefix → groups rules into this caller's scope. */
    @Reference
    private TopicPolicy topicPolicy;

    /**
     * Optional so a harness (and an instance whose service mapping is broken) still resolves the
     * roles a user's own session can see. Only used for membership lookups.
     */
    @Reference
    private ResourceResolverFactory resolverFactory;

    public Role resolveRole(ResourceResolver resolver) {
        if (resolver == null || resolver.getUserID() == null || ANONYMOUS.equals(resolver.getUserID())) {
            return Role.NONE;
        }
        return roleOf(resolver, resolver.getUserID());
    }

    /** F7.4: the role a specific user would resolve to, read through {@code resolver}. */
    public Role roleOf(ResourceResolver resolver, String userId) {
        if (resolver == null || userId == null || userId.isBlank() || ANONYMOUS.equals(userId)) {
            return Role.NONE;
        }
        UserManager userManager = resolver.adaptTo(UserManager.class);
        if (userManager == null) {
            if (LOG.isWarnEnabled()) {
                LOG.warn("UserManager is unavailable for {}", loggable(userId));
            }
            return Role.NONE;
        }
        // The built-in `admin` is the one principal that is always ADMIN. It is not a bypass of the
        // configured groups: the id comes from the request's own resolver (never from a header or a
        // parameter), `admin` is a superuser of the repository anyway, and refusing it would leave a
        // freshly installed instance with no one able to grant the first role. A customer that wants
        // BYO-group governance only has to stop using `admin` for the console.
        if ("admin".equals(userId)) {
            return Role.ADMIN;
        }
        Role direct = roleWith(userManager, userId);
        if (direct != Role.NONE) {
            return direct;
        }
        // BYO groups: a member's own session is not necessarily allowed to read the group node it
        // belongs to (AEM's default /home/groups ACLs are per group, and this add-on grants none),
        // so a configured group can be invisible through the request resolver even for its members.
        // Role resolution only *names* the caller's role - it grants no content permission, and the
        // userId always comes from the request resolver - so membership may be read as the
        // read-only service user. Without this, every customer-named group would need a repoinit
        // ACE on /home/groups, which is exactly the coupling this console refuses.
        return roleViaServiceUser(userId);
    }

    /** The role a membership lookup run as the read service user reports, or NONE. */
    private Role roleViaServiceUser(String userId) {
        ResourceResolver service = openReadResolver();
        if (service == null) {
            return Role.NONE;
        }
        try {
            return roleWith(service.adaptTo(UserManager.class), userId);
        } finally {
            service.close();
        }
    }

    /**
     * The read-only service resolver used for membership lookups, or null when it cannot be opened.
     *
     * <p>Same contract as {@code ServiceResolvers}: a blank subservice is a configuration fault and
     * yields no resolver rather than a broad fallback.</p>
     */
    private ResourceResolver openReadResolver() {
        ResourceResolverFactory factory = resolverFactory;
        if (factory == null) {
            return null;
        }
        String subservice = settings.readSubservice();
        if (subservice == null || subservice.isBlank()) {
            return null;
        }
        try {
            return factory.getServiceResourceResolver(
                    java.util.Map.of(ResourceResolverFactory.SUBSERVICE, subservice));
        } catch (Exception exception) {
            LOG.debug("Membership lookup via '{}' failed", subservice, exception);
            return null;
        }
    }

    /** The role from one UserManager, without any fallback. */
    private Role roleWith(UserManager userManager, String userId) {
        if (userManager == null) {
            return Role.NONE;
        }
        // Only the configured administrator groups grant ADMIN. Membership of the platform
        // 'administrators' group is not enough: that group is handed out for unrelated platform
        // reasons, and console ADMIN includes removing history and purging the audit trail.
        if (isMember(userManager, userId, settings.adminGroups())) {
            return Role.ADMIN;
        }
        if (isMember(userManager, userId, settings.operatorGroups())) {
            return Role.OPERATOR;
        }
        if (isMember(userManager, userId, settings.viewerGroups())) {
            return Role.VIEWER;
        }
        return Role.NONE;
    }

    public JobDtos.Capabilities capabilities(ResourceResolver resolver) {
        return capabilitiesFor(resolver, resolver == null ? null : resolver.getUserID());
    }

    /** F7.4: the capability matrix for a named user. Same derivation as the live request path. */
    public JobDtos.Capabilities capabilitiesFor(ResourceResolver resolver, String userId) {
        Role role = roleOf(resolver, userId);
        if (role == Role.NONE) {
            return JobDtos.Capabilities.none();
        }
        // A live break-glass elevation is the only thing that can lift the read-only switch from
        // inside the console; a config-level lock (allowElevation=false) makes it impossible.
        // The grant is read for *this* user: a colleague's elevation must not make this session
        // writable.
        boolean elevated = settings.allowElevation() && userId != null
                && elevation.active(userId) != null;
        boolean writable = !settings.readOnlyMode() || elevated;
        return new JobDtos.Capabilities(
                role.id(),
                true,
                role.atLeast(Role.OPERATOR) && writable && settings.allowStop(),
                role.atLeast(Role.OPERATOR) && writable && settings.allowRetry(),
                role.atLeast(Role.ADMIN) && writable && settings.allowRemove(),
                role.atLeast(Role.OPERATOR) && writable && settings.allowRequeue(),
                role.atLeast(Role.ADMIN),
                role.atLeast(Role.ADMIN) && writable,
                settings.readOnlyMode(),
                writable,
                topicPrefixesFor(role, resolver, userId));
    }

    /**
     * Phase 7 (Gap #3): the topic scope this caller carries, or null when unrestricted.
     *
     * <p>The group lookup is skipped entirely when no rules are configured or the caller is an
     * administrator - the two cases that keep the global behaviour. When rules <em>are</em>
     * configured, an unresolvable group set yields the empty list: a broken membership read must
     * tighten the scope, never widen it back to "every topic".</p>
     */
    @SuppressWarnings("java:S1168")
    private List<String> topicPrefixesFor(Role role, ResourceResolver resolver, String userId) {
        Map<String, Set<String>> rules = settings.topicOperatorGroups();
        if (rules == null || rules.isEmpty() || role.atLeast(Role.ADMIN)) {
            return null;
        }
        if (topicPolicy == null) {
            // The policy component is absent (a harness, or a broken wiring): with rules configured
            // and no way to evaluate them, deny rather than fall back to the global permission.
            return List.of();
        }
        return topicPolicy.prefixesFor(role, groupsOf(resolver, userId));
    }

    /**
     * Every group id {@code userId} belongs to, direct and inherited.
     *
     * <p>Same two-step read as {@link #roleOf}: the request resolver first, then the read-only
     * service user, because AEM's per-group {@code /home/groups} ACLs can hide a membership from the
     * member's own session. Naming memberships grants nothing - the user id always comes from the
     * request resolver.</p>
     *
     * <p>An empty set means "could not read any membership", which the caller must treat as a
     * denial when topic rules are configured.</p>
     */
    public Set<String> groupsOf(ResourceResolver resolver, String userId) {
        if (resolver == null || userId == null || userId.isBlank() || ANONYMOUS.equals(userId)) {
            return Set.of();
        }
        Set<String> direct = groupsWith(resolver.adaptTo(UserManager.class), userId);
        if (!direct.isEmpty()) {
            return direct;
        }
        ResourceResolver service = openReadResolver();
        if (service == null) {
            return Set.of();
        }
        try {
            return groupsWith(service.adaptTo(UserManager.class), userId);
        } finally {
            service.close();
        }
    }

    /** Direct groups plus their ancestors, breadth-first, with a visited set against cycles. */
    private Set<String> groupsWith(UserManager userManager, String userId) {
        Set<String> groups = new LinkedHashSet<>();
        if (userManager == null) {
            return groups;
        }
        try {
            Authorizable authorizable = userManager.getAuthorizable(userId);
            if (authorizable == null) {
                return groups;
            }
            java.util.ArrayDeque<Group> queue = new java.util.ArrayDeque<>();
            Iterator<Group> parents = authorizable.memberOf();
            while (parents.hasNext()) {
                Group parent = parents.next();
                if (groups.add(parent.getID())) {
                    queue.add(parent);
                }
            }
            while (!queue.isEmpty()) {
                Group current = queue.removeFirst();
                Iterator<Group> ancestors = current.memberOf();
                while (ancestors.hasNext()) {
                    Group ancestor = ancestors.next();
                    if (groups.add(ancestor.getID())) {
                        queue.add(ancestor);
                    }
                }
            }
        } catch (RepositoryException exception) {
            if (LOG.isWarnEnabled()) {
                LOG.warn("Unable to read group membership for {}", loggable(userId), exception);
            }
        }
        return groups;
    }

    /**
     * F7.4: the membership paths that lead from {@code userId} to each configured group.
     *
     * <p>Breadth-first from the user's direct groups, so the reported path is the shortest one and
     * every intermediate group is named. An empty map means no configured group is reachable - the
     * explainer then says {@code none} rather than inventing a reason.</p>
     */
    public List<MembershipPath> groupPaths(ResourceResolver resolver, String userId) {
        List<MembershipPath> paths = membershipPaths(resolver, userId);
        if (!paths.isEmpty()) {
            return paths;
        }
        if (resolver == null || userId == null || userId.isBlank()) {
            // A missing input is not a visibility problem; there is nothing to look up again.
            return paths;
        }
        // Mirrors roleOf: a customer-named group can be unreadable through the request session while
        // still granting the role (AEM's /home/groups ACLs are per group). Reading membership as the
        // read-only service user only names the path; it grants nothing.
        ResourceResolver service = openReadResolver();
        if (service == null) {
            return paths;
        }
        try {
            return membershipPaths(service, userId);
        } finally {
            service.close();
        }
    }

    private List<MembershipPath> membershipPaths(ResourceResolver resolver, String userId) {
        List<MembershipPath> paths = new ArrayList<>();
        if (resolver == null || userId == null || userId.isBlank()) {
            return paths;
        }
        UserManager userManager = resolver.adaptTo(UserManager.class);
        if (userManager == null) {
            return paths;
        }
        try {
            Authorizable user = userManager.getAuthorizable(userId);
            if (user == null) {
                return paths;
            }
            List<String> direct = new ArrayList<>();
            Iterator<Group> parents = user.memberOf();
            while (parents != null && parents.hasNext()) {
                Group parent = parents.next();
                if (parent != null && parent.getID() != null) {
                    direct.add(parent.getID());
                }
            }
            for (String groupId : configuredGroups()) {
                List<String> path = pathTo(userManager, direct, groupId);
                if (!path.isEmpty()) {
                    paths.add(new MembershipPath(groupId, roleForGroup(groupId), path));
                }
            }
        } catch (RepositoryException exception) {
            if (LOG.isWarnEnabled()) {
                LOG.warn("Unable to walk group membership for {}", loggable(userId), exception);
            }
        }
        return paths;
    }

    /** @param path {@code [user, group, parent, ..., configuredGroup]} */
    public record MembershipPath(String group, String role, List<String> path) {
        public String describe() {
            return String.join(" -> ", path);
        }
    }

    private List<String> pathTo(UserManager userManager, List<String> direct, String target) {
        for (String groupId : direct) {
            if (groupId != null && groupId.equalsIgnoreCase(target)) {
                return List.of(groupId);
            }
        }
        // BFS over parent groups, keeping the visited set so a cycle cannot hang the walk.
        java.util.ArrayDeque<List<String>> queue = new java.util.ArrayDeque<>();
        Set<String> seen = new HashSet<>();
        for (String groupId : direct) {
            if (groupId != null && seen.add(lower(groupId))) {
                queue.add(List.of(groupId));
            }
        }
        return searchParents(userManager, queue, seen, target);
    }

    private static List<String> searchParents(UserManager userManager,
            java.util.ArrayDeque<List<String>> queue, Set<String> seen, String target) {
        while (!queue.isEmpty()) {
            List<String> path = queue.removeFirst();
            String current = path.get(path.size() - 1);
            List<String> found = expandParents(userManager, path, current, target, queue, seen);
            if (!found.isEmpty()) {
                return found;
            }
        }
        return List.of();
    }

    private static List<String> expandParents(UserManager userManager, List<String> path,
            String current, String target, java.util.ArrayDeque<List<String>> queue,
            Set<String> seen) {
        try {
            Authorizable authorizable = userManager.getAuthorizable(current);
            if (!(authorizable instanceof Group group)) {
                return List.of();
            }
            Iterator<Group> parents = group.memberOf();
            while (parents.hasNext()) {
                Group parentGroup = parents.next();
                String parent = parentGroup == null ? null : parentGroup.getID();
                if (parent == null) {
                    continue;
                }
                List<String> next = new ArrayList<>(path);
                next.add(parent);
                if (parent.equalsIgnoreCase(target)) {
                    return List.copyOf(next);
                }
                if (seen.add(lower(parent))) {
                    queue.add(next);
                }
            }
        } catch (RepositoryException exception) {
            LOG.debug("Unable to read parents of {}", current, exception);
        }
        return List.of();
    }

    private static String lower(String value) {
        return value.toLowerCase(java.util.Locale.ROOT);
    }

    private Set<String> configuredGroups() {
        Set<String> groups = new LinkedHashSet<>();
        Set<String> seen = new HashSet<>();
        for (Set<String> configured : List.of(settings.adminGroups(), settings.operatorGroups(),
                settings.viewerGroups())) {
            if (configured == null) {
                continue;
            }
            for (String groupId : configured) {
                if (groupId != null && seen.add(groupId.toLowerCase(java.util.Locale.ROOT))) {
                    groups.add(groupId);
                }
            }
        }
        return groups;
    }

    private String roleForGroup(String groupId) {
        if (containsIgnoreCase(settings.adminGroups(), groupId)) {
            return "admin";
        }
        if (containsIgnoreCase(settings.operatorGroups(), groupId)) {
            return "operator";
        }
        if (containsIgnoreCase(settings.viewerGroups(), groupId)) {
            return "viewer";
        }
        return "none";
    }

    private static boolean containsIgnoreCase(Set<String> groups, String groupId) {
        if (groups == null || groupId == null) {
            return false;
        }
        for (String group : groups) {
            if (group != null && group.equalsIgnoreCase(groupId)) {
                return true;
            }
        }
        return false;
    }

    private boolean isMember(Authorizable authorizable, Group group, Set<String> visited)
            throws RepositoryException {
        if (group.isMember(authorizable)) {
            return true;
        }
        Iterator<Group> parents = authorizable.memberOf();
        while (parents.hasNext()) {
            Group parent = parents.next();
            if (group.isMember(parent) || (visited.add(parent.getID()) && isMember(parent, group, visited))) {
                return true;
            }
        }
        return false;
    }

    private boolean isMember(UserManager userManager, String userId, Set<String> groups) {
        if (groups == null || groups.isEmpty()) {
            return false;
        }
        Set<String> normalized = normalize(groups);
        if (normalized.isEmpty()) {
            return false;
        }
        try {
            Authorizable authorizable = userManager.getAuthorizable(userId);
            if (authorizable == null) {
                return false;
            }
            if (matchesExact(userManager, authorizable, groups)) {
                return true;
            }
            // AEM principal ids are compared case-insensitively for configuration convenience:
            // inspect the user's actual groups (direct and inherited) when the exact path lookup
            // above could not resolve the configured spelling.
            return memberOfAny(authorizable, normalized, new HashSet<>());
        } catch (RepositoryException exception) {
            if (LOG.isWarnEnabled()) {
                LOG.warn("Unable to resolve group membership for {}", loggable(userId), exception);
            }
        }
        return false;
    }

    private static Set<String> normalize(Set<String> groups) {
        Set<String> normalized = new HashSet<>();
        for (String groupId : groups) {
            if (groupId != null) {
                normalized.add(lower(groupId));
            }
        }
        return normalized;
    }

    private boolean matchesExact(UserManager userManager, Authorizable authorizable,
            Set<String> groups) throws RepositoryException {
        for (String groupId : groups) {
            if (groupId == null) {
                continue;
            }
            Authorizable group = userManager.getAuthorizable(groupId);
            if (group instanceof Group jcrGroup && isMember(authorizable, jcrGroup, new HashSet<>())) {
                return true;
            }
        }
        return false;
    }

    /** Whether the authorizable is a direct or inherited member of a group whose id matches
     *  one of the normalised configured ids, ignoring case. */
    private boolean memberOfAny(Authorizable authorizable, Set<String> normalized, Set<String> visited)
            throws RepositoryException {
        Iterator<Group> parents = authorizable.memberOf();
        while (parents != null && parents.hasNext()) {
            Group parent = parents.next();
            if (parent == null) {
                continue;
            }
            String id = parent.getID();
            String key = id == null ? null : id.toLowerCase(java.util.Locale.ROOT);
            if (key != null && normalized.contains(key)) {
                return true;
            }
            if (key != null && visited.add(key) && memberOfAny(parent, normalized, visited)) {
                return true;
            }
        }
        return false;
    }
    /**
     * A user id safe to put in a log line.
     *
     * <p>The id can come from a request (impersonation headers, a {@code su} parameter), so a newline
     * in it would let a caller forge extra log entries. Control characters are dropped and the value
     * is capped: this is for the log, not for authorisation, which uses the raw id.</p>
     */
    private static String loggable(String userId) {
        if (userId == null) {
            return "unknown";
        }
        String cleaned = userId.replaceAll("[\\p{Cntrl}]", "");
        return cleaned.length() <= 120 ? cleaned : cleaned.substring(0, 120) + "…";
    }
}

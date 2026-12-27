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
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Resolves the console role from AEM group membership.
 *
 * <p>Role checks evaluate the request resolver's user ID and merge membership lookups from the
 * read-only service resolver ({@code aem-job-manager-read}) so hidden {@code /home/groups} ACLs do
 * not break role resolution; content reads and writes still run on the request resolver.</p>
 *
 * <p>Two read-only forms support the explainer and attestation export: {@link #capabilitiesFor}
 * (what a <em>named</em> user would get) and {@link #groupPaths} (the membership path that grants a
 * role, so the explainer can name it instead of guessing).</p>
 */
@Component(service = RoleResolver.class, immediate = true)
public class RoleResolver {

    private static final Logger LOG = LoggerFactory.getLogger(RoleResolver.class);
    private static final String ANONYMOUS = "anonymous";

    @Reference
    private JobManagerSettings settings;

    @Reference
    private ElevationService elevation;

    /** Turns the configured prefix → groups rules into this caller's scope. */
    @Reference
    private TopicPolicy topicPolicy;

    /**
     * Used only for membership lookups; a harness may leave it unset. The caller's own session
     * remains the primary resolver.
     */
    @Reference
    private ResourceResolverFactory resolverFactory;

    public Role resolveRole(ResourceResolver resolver) {
        if (resolver == null || resolver.getUserID() == null || ANONYMOUS.equals(resolver.getUserID())) {
            return Role.NONE;
        }
        return roleOf(resolver, resolver.getUserID());
    }

    /**
     * Attestation overload: uses one already-open read resolver instead of opening a service
     * resolver per principal. {@code serviceFallback} is the shared read resolver (may be null).
     */
    public Role roleOf(ResourceResolver resolver, ResourceResolver serviceFallback, String userId) {
        return roleOf(resolver, serviceFallback, userId, null);
    }

    /**
     * Shared-resolver role lookup with an optional per-export ancestor cache. Unlike the
     * single-request path, an attestation walks up to 10,000 principals and must not repeat group
     * ancestor reads per user; using the same BFS as {@link #groupPaths} lets both share one cache.
     */
    public Role roleOf(ResourceResolver resolver, ResourceResolver serviceFallback, String userId,
            Map<String, List<String>> ancestorCache) {
        if (serviceFallback == null) {
            return roleOf(resolver, userId);
        }
        if (resolver == null || userId == null || userId.isBlank() || ANONYMOUS.equals(userId)) {
            return Role.NONE;
        }
        if ("admin".equals(userId)) {
            return Role.ADMIN;
        }
        // Never let a restricted caller resolver poison the serviceFallback ancestor cache.
        Map<String, List<String>> serviceCache = ancestorCache == null ? new HashMap<>() : ancestorCache;
        Map<String, List<String>> callerCache = serviceFallback == resolver ? serviceCache : new HashMap<>();
        Role direct = highestRole(membershipPaths(resolver, userId, callerCache));
        if (serviceFallback == resolver || direct == Role.ADMIN) {
            return direct;
        }
        Role viaService = highestRole(membershipPaths(serviceFallback, userId, serviceCache));
        return viaService.atLeast(direct) ? viaService : direct;
    }

    /**
     * Single membership traversal per principal for bulk exports: computes both the role
     * and the grant paths from one shared resolver and one ancestor cache.
     */
    public record PrincipalView(Role role, List<MembershipPath> paths) {
    }

    public PrincipalView describePrincipal(ResourceResolver resolver, ResourceResolver serviceFallback,
            String userId, Map<String, List<String>> ancestorCache) {
        if (serviceFallback == null) {
            return new PrincipalView(roleOf(resolver, userId), groupPaths(resolver, userId));
        }
        if (resolver == null || userId == null || userId.isBlank() || ANONYMOUS.equals(userId)) {
            return new PrincipalView(Role.NONE, List.of());
        }
        Map<String, List<String>> serviceCache = ancestorCache == null ? new HashMap<>() : ancestorCache;
        List<MembershipPath> paths;
        if (serviceFallback == resolver) {
            paths = membershipPaths(serviceFallback, userId, serviceCache);
        } else {
            paths = mergePaths(
                    membershipPaths(resolver, userId, new HashMap<>()),
                    membershipPaths(serviceFallback, userId, serviceCache));
        }
        if ("admin".equals(userId)) {
            return new PrincipalView(Role.ADMIN, paths);
        }
        return new PrincipalView(highestRole(paths), paths);
    }

    private static Role highestRole(List<MembershipPath> paths) {
        Role highest = Role.NONE;
        for (MembershipPath path : paths) {
            if ("admin".equals(path.role())) {
                return Role.ADMIN;
            }
            Role candidate = "operator".equals(path.role()) ? Role.OPERATOR
                    : "viewer".equals(path.role()) ? Role.VIEWER : Role.NONE;
            if (candidate.atLeast(highest)) {
                highest = candidate;
            }
        }
        return highest;
    }

    /** The role a specific user would resolve to, read through {@code resolver}. */
    public Role roleOf(ResourceResolver resolver, String userId) {
        if (resolver == null || userId == null || userId.isBlank() || ANONYMOUS.equals(userId)) {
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
        UserManager userManager = resolver.adaptTo(UserManager.class);
        if (userManager == null) {
            if (LOG.isWarnEnabled()) {
                LOG.warn("UserManager is unavailable for {}", loggable(userId));
            }
            // The request session cannot adapt, but the read-only service user may still name
            // membership; never skip that fallback.
            return roleViaServiceUser(userId);
        }
        Role direct = roleWith(userManager, userId);
        if (direct == Role.ADMIN) {
            return direct;
        }
        // BYO groups: a member's own session is not necessarily allowed to read the group node it
        // belongs to (AEM's default /home/groups ACLs are per group, and this add-on grants none),
        // so a configured group can be invisible through the request resolver even for its members.
        // Role resolution only *names* the caller's role - it grants no content permission, and the
        // userId always comes from the request resolver - so membership may be read as the
        // read-only service user. A visible lower role must not hide a higher role granted through
        // an unreadable group, so both answers are compared and the highest role wins.
        Role viaService = roleViaServiceUser(userId);
        return viaService.atLeast(direct) ? viaService : direct;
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
            LOG.warn("Membership lookup via '{}' failed", subservice, exception);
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

    /** The capability matrix for a named user. Same derivation as the live request path. */
    public JobDtos.Capabilities capabilitiesFor(ResourceResolver resolver, String userId) {
        Role role = roleOf(resolver, userId);
        if (role == Role.NONE) {
            return JobDtos.Capabilities.none();
        }
        // A live break-glass elevation is the only thing that can lift the read-only switch from
        // inside the console. The grant is read for *this* user: a colleague's elevation must not
        // make this session writable. Elevation is an administrator action, so a grant left behind
        // after the holder is demoted must not keep lifting read-only mode for a lower role.
        boolean elevated = role.atLeast(Role.ADMIN) && elevation.active(userId) != null;
        boolean writable = !settings.readOnlyMode() || elevated;
        return new JobDtos.Capabilities(
                role.id(),
                true,
                role.atLeast(Role.OPERATOR) && writable && settings.allowStop(),
                role.atLeast(Role.OPERATOR) && writable && settings.allowRetry(),
                role.atLeast(Role.ADMIN) && writable && settings.allowRemove(),
                role.atLeast(Role.OPERATOR) && writable && settings.allowRequeue(),
                role.atLeast(Role.ADMIN),
                settings.readOnlyMode(),
                writable,
                topicPrefixesFor(role, resolver, userId));
    }

    /**
     * The topic scope this caller carries, or null when unrestricted.
     *
     * <p>The group lookup is skipped entirely when no rules are configured or the caller is an
     * administrator - the two cases that keep the global behaviour. When rules <em>are</em>
     * configured, an unresolvable group set yields the empty list: a broken membership read must
     * tighten the scope, never widen it back to "every topic".</p>
     */
    @SuppressWarnings("java:S1168")
    private List<String> topicPrefixesFor(Role role, ResourceResolver resolver, String userId) {
        Map<String, Set<String>> rules = settings.topicOperatorGroups();
        if (role.atLeast(Role.ADMIN)) {
            return null;
        }
        if (rules == null || rules.isEmpty()) {
            // Non-blank rules were configured but none parsed: fail closed rather than widening
            // every operator to all topics.
            return settings.topicOperatorGroupsConfigured() ? List.of() : null;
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
        Set<String> groups = new LinkedHashSet<>(
                groupsWith(resolver.adaptTo(UserManager.class), userId));
        // Always merge the service-user view: the request session can see some groups (for
        // example built-in ones) while ACL-hidden customer groups are missing from its answer.
        ResourceResolver service = openReadResolver();
        if (service == null) {
            return groups;
        }
        try {
            groups.addAll(groupsWith(service.adaptTo(UserManager.class), userId));
        } finally {
            service.close();
        }
        return groups;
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
     * The membership paths that lead from {@code userId} to each configured group.
     *
     * <p>Breadth-first from the user's direct groups, so the reported path is the shortest one and
     * every intermediate group is named. An empty map means no configured group is reachable - the
     * explainer then says {@code none} rather than inventing a reason.</p>
     */

    /**
     * Attestation overload: resolves paths from a shared resolver with a per-export cache of group
     * ancestor paths, so 10k principals do not repeat group traversals or service logins.
     */
    public List<MembershipPath> groupPaths(ResourceResolver resolver, ResourceResolver serviceFallback,
            String userId, Map<String, List<String>> ancestorCache) {
        if (serviceFallback == null) {
            return groupPaths(resolver, userId);
        }
        Map<String, List<String>> serviceCache = ancestorCache == null ? new HashMap<>() : ancestorCache;
        Map<String, List<String>> callerCache = serviceFallback == resolver ? serviceCache : new HashMap<>();
        return mergePaths(membershipPaths(resolver, userId, callerCache),
                membershipPaths(serviceFallback, userId, serviceCache));
    }

    public List<MembershipPath> groupPaths(ResourceResolver resolver, String userId) {
        List<MembershipPath> paths = membershipPaths(resolver, userId);
        if (resolver == null || userId == null || userId.isBlank()) {
            // A missing input is not a visibility problem; there is nothing to look up again.
            return paths;
        }
        // Mirrors roleOf: a customer-named group can be unreadable through the request session while
        // still granting the role (AEM's /home/groups ACLs are per group). Reading membership as the
        // read-only service user only names the path; it grants nothing. Merge rather than
        // short-circuit so a visible lower-role grant cannot hide a higher-role group.
        ResourceResolver service = openReadResolver();
        if (service == null) {
            return paths;
        }
        try {
            return mergePaths(paths, membershipPaths(service, userId));
        } finally {
            service.close();
        }
    }

    private static List<MembershipPath> mergePaths(List<MembershipPath> primary,
                                                   List<MembershipPath> fallback) {
        java.util.LinkedHashMap<String, MembershipPath> byGroup = new java.util.LinkedHashMap<>();
        for (MembershipPath path : primary) {
            if (path != null && path.group() != null) {
                byGroup.putIfAbsent(path.group(), path);
            }
        }
        for (MembershipPath path : fallback) {
            if (path != null && path.group() != null) {
                byGroup.putIfAbsent(path.group(), path);
            }
        }
        // Highest role first so callers that pick the first path (explainer, attestation) name the
        // group that actually grants the resolved role, even when the request resolver could only
        // see a lower-role group and the read service supplied the higher one.
        List<MembershipPath> ordered = new ArrayList<>(byGroup.values());
        ordered.sort(java.util.Comparator
                .comparingInt((MembershipPath path) -> roleRank(path.role())).reversed()
                .thenComparing(path -> path.group() == null ? "" : path.group()));
        return ordered;
    }

    private static int roleRank(String role) {
        if (role == null) {
            return 0;
        }
        return switch (role) {
            case "viewer" -> 1;
            case "operator" -> 2;
            case "admin" -> 3;
            default -> 0;
        };
    }

    private List<MembershipPath> membershipPaths(ResourceResolver resolver, String userId) {
        return membershipPaths(resolver, userId, new HashMap<>());
    }

    private List<MembershipPath> membershipPaths(ResourceResolver resolver, String userId,
            Map<String, List<String>> ancestorCache) {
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
            Set<String> targets = configuredGroups();
            Map<String, List<String>> foundPaths = pathsTo(userManager, direct, targets, ancestorCache);
            for (String groupId : targets) {
                List<String> path = foundPaths.get(groupId);
                if (path != null && !path.isEmpty()) {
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

    /** Single multi-target BFS finding the shortest path to each configured group. */
    private Map<String, List<String>> pathsTo(UserManager userManager, List<String> direct,
            Set<String> targets, Map<String, List<String>> ancestorCache) {
        Map<String, List<String>> found = new HashMap<>();
        if (targets.isEmpty() || direct.isEmpty()) {
            return found;
        }
        java.util.ArrayDeque<List<String>> queue = new java.util.ArrayDeque<>();
        Set<String> seen = new HashSet<>();
        for (String groupId : direct) {
            if (groupId == null) {
                continue;
            }
            if (targets.contains(groupId)) {
                found.putIfAbsent(groupId, List.of(groupId));
            }
            if (seen.add(groupId)) {
                queue.add(List.of(groupId));
            }
        }
        while (!queue.isEmpty() && found.size() < targets.size()) {
            List<String> path = queue.removeFirst();
            String current = path.get(path.size() - 1);
            for (String parent : directParents(userManager, current, ancestorCache)) {
                if (targets.contains(parent) && !found.containsKey(parent)) {
                    List<String> next = new ArrayList<>(path);
                    next.add(parent);
                    found.put(parent, List.copyOf(next));
                }
                if (seen.add(parent)) {
                    List<String> next = new ArrayList<>(path);
                    next.add(parent);
                    queue.add(next);
                }
            }
        }
        return found;
    }

            /** Direct parent group ids for one group, cached per export to avoid repeated UserManager reads. */
    private static List<String> directParents(UserManager userManager, String groupId,
            Map<String, List<String>> cache) {
        List<String> cached = cache.get(groupId);
        if (cached != null) {
            return cached;
        }
        List<String> parents = new ArrayList<>();
        try {
            Authorizable authorizable = userManager.getAuthorizable(groupId);
            if (authorizable instanceof Group group) {
                Iterator<Group> iterator = group.memberOf();
                while (iterator.hasNext()) {
                    Group parent = iterator.next();
                    if (parent != null && parent.getID() != null) {
                        parents.add(parent.getID());
            }
                }
            }
        } catch (RepositoryException exception) {
            LOG.debug("Unable to read parents of {}", groupId, exception);
        }
        List<String> immutable = List.copyOf(parents);
        cache.put(groupId, immutable);
        return immutable;
    }

    private Set<String> configuredGroups() {
        Set<String> groups = new LinkedHashSet<>();
        for (Set<String> configured : List.of(settings.adminGroups(), settings.operatorGroups(),
                settings.viewerGroups())) {
            if (configured == null) {
                continue;
            }
            for (String groupId : configured) {
                if (groupId != null) {
                    groups.add(groupId);
                }
            }
        }
        return groups;
    }

    private String roleForGroup(String groupId) {
        if (containsExact(settings.adminGroups(), groupId)) {
            return "admin";
        }
        if (containsExact(settings.operatorGroups(), groupId)) {
            return "operator";
        }
        if (containsExact(settings.viewerGroups(), groupId)) {
            return "viewer";
        }
        return "none";
    }

    private static boolean containsExact(Set<String> groups, String groupId) {
        return groups != null && groupId != null && groups.contains(groupId);
    }

    private static final int MAX_GROUP_DEPTH = 64;

    private boolean isMember(Authorizable authorizable, Group group, Set<String> visited)
            throws RepositoryException {
        if (authorizable == null || group == null) {
            return false;
        }
        String start = authorizable.getID();
        if (start != null) {
            visited.add(start);
        }
        return isMember(authorizable, group, visited, 0);
    }

    private boolean isMember(Authorizable authorizable, Group group, Set<String> visited, int depth)
            throws RepositoryException {
        if (authorizable == null || depth > MAX_GROUP_DEPTH || visited.size() > 1000) {
            return false;
        }
        if (group.isMember(authorizable)) {
            return true;
        }
        String groupId = group.getID();
        Iterator<Group> parents = authorizable.memberOf();
        while (parents.hasNext()) {
            Group parent = parents.next();
            if (parent == null) {
                continue;
            }
            String parentId = parent.getID();
            if (group.isMember(parent) || (groupId != null && groupId.equals(parentId))) {
                return true;
            }
            if (parentId != null && visited.add(parentId)
                    && isMember(parent, group, visited, depth + 1)) {
                return true;
            }
        }
        return false;
    }

    private boolean isMember(UserManager userManager, String userId, Set<String> groups) {
        if (groups == null || groups.isEmpty()) {
            return false;
        }
        try {
            Authorizable authorizable = userManager.getAuthorizable(userId);
            if (authorizable == null) {
                return false;
            }
            return matchesExact(userManager, authorizable, groups);
        } catch (RepositoryException exception) {
            if (LOG.isWarnEnabled()) {
                LOG.warn("Unable to resolve group membership for {}", loggable(userId), exception);
            }
        }
        return false;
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

    private static final java.util.regex.Pattern CONTROL_CHARS =
            java.util.regex.Pattern.compile("[\\p{Cntrl}]");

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
        String cleaned = CONTROL_CHARS.matcher(userId).replaceAll("");
        return cleaned.length() <= 120 ? cleaned : cleaned.substring(0, 120) + "…";
    }
}

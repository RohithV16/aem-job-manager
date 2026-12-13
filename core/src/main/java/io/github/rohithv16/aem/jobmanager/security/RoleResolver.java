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

    @Reference
    private JobManagerSettings settings;

    @Reference
    private ElevationService elevation;

    /**
     * Optional so a harness (and an instance whose service mapping is broken) still resolves the
     * roles a user's own session can see. Only used for membership lookups.
     */
    @Reference
    private ResourceResolverFactory resolverFactory;

    public Role resolveRole(ResourceResolver resolver) {
        if (resolver == null || resolver.getUserID() == null || "anonymous".equals(resolver.getUserID())) {
            return Role.NONE;
        }
        return roleOf(resolver, resolver.getUserID());
    }

    /** F7.4: the role a specific user would resolve to, read through {@code resolver}. */
    public Role roleOf(ResourceResolver resolver, String userId) {
        if (resolver == null || userId == null || userId.isBlank() || "anonymous".equals(userId)) {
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
                writable);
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
            while (parents.hasNext()) {
                direct.add(parents.next().getID());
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
        if (direct.contains(target)) {
            return List.of(target);
        }
        // BFS over parent groups, keeping the visited set so a cycle cannot hang the walk.
        java.util.ArrayDeque<List<String>> queue = new java.util.ArrayDeque<>();
        Set<String> seen = new HashSet<>(direct);
        for (String groupId : direct) {
            queue.add(List.of(groupId));
        }
        while (!queue.isEmpty()) {
            List<String> path = queue.removeFirst();
            String current = path.get(path.size() - 1);
            try {
                Authorizable authorizable = userManager.getAuthorizable(current);
                if (!(authorizable instanceof Group group)) {
                    continue;
                }
                Iterator<Group> parents = group.memberOf();
                while (parents.hasNext()) {
                    String parent = parents.next().getID();
                    List<String> next = new ArrayList<>(path);
                    next.add(parent);
                    if (parent.equals(target)) {
                        return List.copyOf(next);
                    }
                    if (seen.add(parent)) {
                        queue.add(next);
                    }
                }
            } catch (RepositoryException exception) {
                LOG.debug("Unable to read parents of {}", current, exception);
            }
        }
        return List.of();
    }

    private Set<String> configuredGroups() {
        Set<String> groups = new LinkedHashSet<>();
        groups.addAll(settings.adminGroups());
        groups.addAll(settings.operatorGroups());
        groups.addAll(settings.viewerGroups());
        return groups;
    }

    private String roleForGroup(String groupId) {
        if (settings.adminGroups().contains(groupId)) {
            return "admin";
        }
        if (settings.operatorGroups().contains(groupId)) {
            return "operator";
        }
        if (settings.viewerGroups().contains(groupId)) {
            return "viewer";
        }
        return "none";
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
        try {
            Authorizable authorizable = userManager.getAuthorizable(userId);
            if (authorizable == null) {
                return false;
            }
            for (String groupId : groups) {
                Authorizable group = userManager.getAuthorizable(groupId);
                if (group instanceof Group jcrGroup && isMember(authorizable, jcrGroup, new HashSet<>())) {
                    return true;
                }
            }
        } catch (RepositoryException exception) {
            if (LOG.isWarnEnabled()) {
                LOG.warn("Unable to resolve group membership for {}", loggable(userId), exception);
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

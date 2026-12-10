package io.github.rohithv16.aem.jobmanager.security;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import org.apache.jackrabbit.api.security.user.Authorizable;
import org.apache.jackrabbit.api.security.user.UserManager;
import org.apache.sling.api.resource.ResourceResolver;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.jcr.RepositoryException;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;

/**
 * Resolves the console role from AEM group membership.
 *
 * <p>Role checks run on the request resolver, never on the service resolver, so an operator
 * cannot inherit the bundle's service-user privileges.</p>
 */
@Component(service = RoleResolver.class, immediate = true)
public class RoleResolver {

    private static final Logger LOG = LoggerFactory.getLogger(RoleResolver.class);

    @Reference
    private JobManagerSettings settings;

    public Role resolveRole(ResourceResolver resolver) {
        if (resolver == null || resolver.getUserID() == null || "anonymous".equals(resolver.getUserID())) {
            return Role.NONE;
        }
        UserManager userManager = resolver.adaptTo(UserManager.class);
        if (userManager == null) {
            LOG.warn("UserManager is unavailable for {}", resolver.getUserID());
            return Role.NONE;
        }
        String userId = resolver.getUserID();
        if ("admin".equals(userId)) {
            return Role.ADMIN;
        }
        if (isMember(userManager, userId, "administrators")
                || isMember(userManager, userId, settings.adminGroups())) {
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
        Role role = resolveRole(resolver);
        if (role == Role.NONE) {
            return JobDtos.Capabilities.none();
        }
        boolean writable = !settings.readOnlyMode();
        return new JobDtos.Capabilities(
                role.id(),
                true,
                role.atLeast(Role.OPERATOR) && writable && settings.allowStop(),
                role.atLeast(Role.OPERATOR) && writable && settings.allowRetry(),
                role.atLeast(Role.ADMIN) && writable && settings.allowRemove(),
                role.atLeast(Role.OPERATOR) && writable && settings.allowRequeue(),
                role.atLeast(Role.ADMIN),
                role.atLeast(Role.ADMIN) && writable,
                true,
                role.atLeast(Role.ADMIN),
                settings.readOnlyMode());
    }

    private boolean isMember(Authorizable authorizable, org.apache.jackrabbit.api.security.user.Group group,
                             Set<String> visited) throws RepositoryException {
        if (group.isMember(authorizable)) {
            return true;
        }
        Iterator<org.apache.jackrabbit.api.security.user.Group> parents = authorizable.memberOf();
        while (parents.hasNext()) {
            org.apache.jackrabbit.api.security.user.Group parent = parents.next();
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
                if (group instanceof org.apache.jackrabbit.api.security.user.Group jcrGroup
                        && isMember(authorizable, jcrGroup, new HashSet<>())) {
                    return true;
                }
            }
        } catch (RepositoryException exception) {
            LOG.warn("Unable to resolve group membership for {}", userId, exception);
        }
        return false;
    }

    private boolean isMember(UserManager userManager, String userId, String group) {
        return isMember(userManager, userId, Set.of(group));
    }
}

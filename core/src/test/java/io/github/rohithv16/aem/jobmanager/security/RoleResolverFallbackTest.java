package io.github.rohithv16.aem.jobmanager.security;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.apache.jackrabbit.api.security.user.Authorizable;
import org.apache.jackrabbit.api.security.user.Group;
import org.apache.jackrabbit.api.security.user.UserManager;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * BYO groups: a configured group name must work without any repoinit ACE, and a member's own
 * session often cannot read the group node it belongs to (AEM's default /home/groups ACLs are per
 * group). Role resolution only names the caller's role, so membership falls back to the read-only
 * service user - the caller gains no content permission, and the userId always comes from the
 * request resolver.
 */
class RoleResolverFallbackTest {

    @Test
    void aMemberOfAConfiguredGroupIsResolvedEvenWhenTheRequestSessionCannotSeeTheGroup() throws Exception {
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.viewerGroups()).thenReturn(Set.of("acme-jobs-viewers"));
        when(settings.operatorGroups()).thenReturn(Set.of());
        when(settings.adminGroups()).thenReturn(Set.of());
        when(settings.readSubservice()).thenReturn("aem-job-manager-read");

        Authorizable user = mock(Authorizable.class);
        when(user.getID()).thenReturn("ajm-nonadmin");

        // The caller's own session cannot resolve the group (ACL), so it reports nothing.
        UserManager requestUserManager = mock(UserManager.class);
        when(requestUserManager.getAuthorizable(anyString())).thenReturn(null);
        ResourceResolver requestResolver = mock(ResourceResolver.class);
        when(requestResolver.getUserID()).thenReturn("ajm-nonadmin");
        when(requestResolver.adaptTo(UserManager.class)).thenReturn(requestUserManager);

        // The read service user can: it is granted jcr:read on /home/groups by the repoinit.
        Group group = mock(Group.class);
        when(group.isMember(any(Authorizable.class))).thenReturn(true);
        UserManager serviceUserManager = mock(UserManager.class);
        when(serviceUserManager.getAuthorizable("acme-jobs-viewers")).thenReturn(group);
        when(serviceUserManager.getAuthorizable("ajm-nonadmin")).thenReturn(user);
        ResourceResolver serviceResolver = mock(ResourceResolver.class);
        when(serviceResolver.getUserID()).thenReturn("aem-job-manager-read");
        when(serviceResolver.adaptTo(UserManager.class)).thenReturn(serviceUserManager);

        ResourceResolverFactory factory = mock(ResourceResolverFactory.class);
        when(factory.getServiceResourceResolver(
                Map.of(ResourceResolverFactory.SUBSERVICE, "aem-job-manager-read")))
                .thenReturn(serviceResolver);

        RoleResolver resolver = new RoleResolver();
        inject(resolver, "settings", settings);
        inject(resolver, "elevation", mock(ElevationService.class));
        inject(resolver, "resolverFactory", factory);

        assertEquals(Role.VIEWER, resolver.resolveRole(requestResolver));
    }

    @Test
    void aPrincipalInNoConfiguredGroupStaysNone() throws Exception {
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.viewerGroups()).thenReturn(Set.of("acme-jobs-viewers"));
        when(settings.operatorGroups()).thenReturn(Set.of());
        when(settings.adminGroups()).thenReturn(Set.of());
        when(settings.readSubservice()).thenReturn("aem-job-manager-read");

        UserManager requestUserManager = mock(UserManager.class);
        when(requestUserManager.getAuthorizable(anyString())).thenReturn(null);
        ResourceResolver requestResolver = mock(ResourceResolver.class);
        when(requestResolver.getUserID()).thenReturn("somebody");
        when(requestResolver.adaptTo(UserManager.class)).thenReturn(requestUserManager);

        UserManager serviceUserManager = mock(UserManager.class);
        when(serviceUserManager.getAuthorizable(anyString())).thenReturn(null);
        ResourceResolver serviceResolver = mock(ResourceResolver.class);
        when(serviceResolver.adaptTo(UserManager.class)).thenReturn(serviceUserManager);
        ResourceResolverFactory factory = mock(ResourceResolverFactory.class);
        when(factory.getServiceResourceResolver(
                Map.of(ResourceResolverFactory.SUBSERVICE, "aem-job-manager-read")))
                .thenReturn(serviceResolver);

        RoleResolver resolver = new RoleResolver();
        inject(resolver, "settings", settings);
        inject(resolver, "elevation", mock(ElevationService.class));
        inject(resolver, "resolverFactory", factory);

        assertEquals(Role.NONE, resolver.resolveRole(requestResolver));
    }

    @Test
    void theAdminUserNeedsNoGroupAndNoFallback() throws Exception {
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.viewerGroups()).thenReturn(Set.of());
        when(settings.operatorGroups()).thenReturn(Set.of());
        when(settings.adminGroups()).thenReturn(Set.of());
        ResourceResolver requestResolver = mock(ResourceResolver.class);
        when(requestResolver.getUserID()).thenReturn("admin");
        UserManager userManager = mock(UserManager.class);
        when(requestResolver.adaptTo(UserManager.class)).thenReturn(userManager);

        RoleResolver resolver = new RoleResolver();
        inject(resolver, "settings", settings);
        inject(resolver, "elevation", mock(ElevationService.class));

        assertEquals(Role.ADMIN, resolver.resolveRole(requestResolver));
    }

    private static void inject(Object target, String field, Object value) throws Exception {
        Field declared = target.getClass().getDeclaredField(field);
        declared.setAccessible(true);
        declared.set(target, value);
    }
}

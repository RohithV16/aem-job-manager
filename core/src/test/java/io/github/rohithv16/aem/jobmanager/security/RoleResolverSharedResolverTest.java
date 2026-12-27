package io.github.rohithv16.aem.jobmanager.security;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.apache.jackrabbit.api.security.user.Authorizable;
import org.apache.jackrabbit.api.security.user.Group;
import org.apache.jackrabbit.api.security.user.UserManager;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

    /** shared read resolver + cached group ancestor paths for attestation. */
class RoleResolverSharedResolverTest {

    @Test
    void sharedResolverOverloadsDoNotOpenServiceResolversAndCacheGroupAncestors() throws Exception {
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.adminGroups()).thenReturn(Set.of("jm-admins"));
        when(settings.operatorGroups()).thenReturn(Set.of());
        when(settings.viewerGroups()).thenReturn(Set.of());
        ResourceResolverFactory factory = mock(ResourceResolverFactory.class);
        ElevationService elevation = mock(ElevationService.class);

        ResourceResolver shared = mock(ResourceResolver.class);
        UserManager userManager = mock(UserManager.class);
        when(shared.adaptTo(UserManager.class)).thenReturn(userManager);

        AtomicInteger groupAuthorizableReads = new AtomicInteger();
        Group admins = mock(Group.class);
        when(admins.getID()).thenReturn("jm-admins");
        when(admins.memberOf()).thenReturn(Collections.emptyIterator());
        when(userManager.getAuthorizable("jm-admins")).thenAnswer(invocation -> {
            groupAuthorizableReads.incrementAndGet();
            return admins;
        });
        Group nested = mock(Group.class);
        when(nested.getID()).thenReturn("jm-nested");
        when(nested.memberOf()).thenAnswer(invocation -> List.<Group>of(admins).iterator());
        when(userManager.getAuthorizable("jm-nested")).thenAnswer(invocation -> {
            groupAuthorizableReads.incrementAndGet();
            return nested;
        });
        for (int i = 0; i < 5; i++) {
            Authorizable user = mock(Authorizable.class);
            when(user.memberOf()).thenAnswer(invocation -> List.<Group>of(nested).iterator());
            when(userManager.getAuthorizable("user-" + i)).thenReturn(user);
        }

        RoleResolver roleResolver = new RoleResolver();
        field(roleResolver, "settings", settings);
        field(roleResolver, "resolverFactory", factory);
        field(roleResolver, "elevation", elevation);

        Map<String, List<String>> ancestorCache = new HashMap<>();
        for (int i = 0; i < 5; i++) {
            String user = "user-" + i;
            RoleResolver.PrincipalView principal = roleResolver.describePrincipal(
                    shared, shared, user, ancestorCache);
            assertEquals(Role.ADMIN, principal.role());
            List<RoleResolver.MembershipPath> paths = principal.paths();
            assertEquals(1, paths.size());
            assertEquals("jm-admins", paths.get(0).group());
            assertEquals(List.of("jm-nested", "jm-admins"), paths.get(0).path());
        }

        verify(factory, never()).getServiceResourceResolver(any());
                // Each group's parent list is read at most once across all five principals.
        assertTrue(groupAuthorizableReads.get() <= 2,
                "group ancestors are cached per export: " + groupAuthorizableReads.get());
        assertFalse(ancestorCache.isEmpty());
        // Single-pass traversal when serviceFallback == resolver: 2 reads (configuredGroups + roleForGroup) x 5 principals.
        verify(settings, times(10)).adminGroups();
    }

    private static void field(Object target, String name, Object value) throws Exception {
        Field handle = RoleResolver.class.getDeclaredField(name);
        handle.setAccessible(true);
        handle.set(target, value);
    }
}

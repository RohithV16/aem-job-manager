package io.github.rohithv16.aem.jobmanager.security;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import org.apache.jackrabbit.api.security.user.Authorizable;
import org.apache.jackrabbit.api.security.user.Group;
import org.apache.jackrabbit.api.security.user.UserManager;
import org.apache.sling.api.resource.LoginException;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.jcr.RepositoryException;
import java.lang.reflect.Field;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

import static org.mockito.Mockito.doReturn;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Role resolution is the only thing that decides who may see or change jobs, so both halves are
 * asserted: the group that grants a role, and the answer when nothing can be resolved at all.
 */
class RoleResolverTest {

    private RoleResolver resolver;
    private JobManagerSettings settings;
    private ElevationService elevation;
    private ResourceResolverFactory factory;

    @BeforeEach
    void setUp() throws Exception {
        settings = mock(JobManagerSettings.class);
        when(settings.adminGroups()).thenReturn(Set.of("jm-admins"));
        when(settings.operatorGroups()).thenReturn(Set.of("jm-operators"));
        when(settings.viewerGroups()).thenReturn(Set.of("jm-viewers"));
        when(settings.readSubservice()).thenReturn("read");
        when(settings.allowStop()).thenReturn(true);
        when(settings.allowRetry()).thenReturn(true);
        when(settings.allowRemove()).thenReturn(true);
        when(settings.allowRequeue()).thenReturn(true);
        when(settings.readOnlyMode()).thenReturn(false);
        when(settings.allowElevation()).thenReturn(true);

        elevation = mock(ElevationService.class);
        factory = mock(ResourceResolverFactory.class);

        resolver = new RoleResolver();
        set("settings", settings);
        set("elevation", elevation);
        set("resolverFactory", factory);
    }

    @Test
    void anAnonymousOrMissingSessionIsNobody() {
        assertEquals(Role.NONE, resolver.resolveRole(null));
        assertEquals(Role.NONE, resolver.roleOf(null, "someone"));
        assertEquals(Role.NONE, resolver.roleOf(mock(ResourceResolver.class), " "));

        ResourceResolver anonymous = mock(ResourceResolver.class);
        when(anonymous.getUserID()).thenReturn("anonymous");
        assertEquals(Role.NONE, resolver.resolveRole(anonymous),
                "an anonymous session must never resolve to a console role");
    }

    @Test
    void aSessionWithoutAUserManagerIsNobody() {
        ResourceResolver session = mock(ResourceResolver.class);
        when(session.getUserID()).thenReturn("bob");
        when(session.adaptTo(UserManager.class)).thenReturn(null);
        when(settings.readSubservice()).thenReturn("");

        assertEquals(Role.NONE, resolver.resolveRole(session));
    }

    @Test
    void eachConfiguredGroupGrantsItsRole() {
        assertEquals(Role.ADMIN, resolver.roleOf(sessionFor("alice", UserManager("jm-admins")), "alice"));
        assertEquals(Role.OPERATOR,
                resolver.roleOf(sessionFor("alice", UserManager("jm-operators")), "alice"));
        assertEquals(Role.VIEWER, resolver.roleOf(sessionFor("alice", UserManager("jm-viewers")), "alice"));
        assertEquals(Role.NONE, resolver.roleOf(sessionFor("alice", UserManager()), "alice"));
    }

    @Test
    void membershipThroughAParentGroupStillCounts() throws Exception {
        Group target = mock(Group.class);
        Authorizable user = mock(Authorizable.class);
        Group parent = mock(Group.class);
        when(user.memberOf()).thenReturn(iterator(List.of(parent)));
        when(parent.getID()).thenReturn("jm-parent");
        when(parent.memberOf()).thenReturn(iterator(List.of()));
        when(target.isMember(parent)).thenReturn(true);

        UserManager userManager = mock(UserManager.class);
        when(userManager.getAuthorizable("alice")).thenReturn(user);
        when(userManager.getAuthorizable("jm-admins")).thenReturn(target);

        assertEquals(Role.ADMIN, resolver.roleOf(sessionFor("alice", userManager), "alice"),
                "a nested group membership is the documented BYO-groups case");
    }

    @Test
    void aRepositoryFailureDuringResolutionFallsBackToTheServiceUser() throws Exception {
        UserManager broken = mock(UserManager.class);
        when(broken.getAuthorizable(anyString())).thenThrow(new RepositoryException("denied"));
        ResourceResolver session = sessionFor("alice", broken);
        when(settings.readSubservice()).thenReturn("");

        assertEquals(Role.NONE, resolver.roleOf(session, "alice"),
                "an unreadable membership cannot grant a role");
    }

    @Test
    void aBlankReadSubserviceIsNotReplacedByTheLegacyOne() throws Exception {
        // The legacy fallback resolved membership as a user that can read every store. A blank
        // read subservice is a configuration fault: no role, and no resolver opened.
        UserManager broken = mock(UserManager.class);
        when(broken.getAuthorizable(anyString())).thenThrow(new RepositoryException("denied"));
        ResourceResolver session = sessionFor("alice", broken);
        when(settings.readSubservice()).thenReturn(" ");

        assertEquals(Role.NONE, resolver.roleOf(session, "alice"));
        verifyNoInteractions(factory);
    }

    @Test
    void noUsableSubserviceMeansNoFallbackAndNoRole() throws Exception {
        UserManager broken = mock(UserManager.class);
        when(broken.getAuthorizable(anyString())).thenThrow(new RepositoryException("denied"));
        ResourceResolver session = sessionFor("alice", broken);
        when(settings.readSubservice()).thenReturn("");

        assertEquals(Role.NONE, resolver.roleOf(session, "alice"));
    }

    @Test
    void aFallbackThatCannotOpenOrResolvesNoUserIsNobody() throws Exception {
        UserManager broken = mock(UserManager.class);
        when(broken.getAuthorizable(anyString())).thenThrow(new RepositoryException("denied"));
        ResourceResolver session = sessionFor("alice", broken);

        when(factory.getServiceResourceResolver(any())).thenThrow(new LoginException("no mapping"));
        assertEquals(Role.NONE, resolver.roleOf(session, "alice"));

        ResourceResolver service = mock(ResourceResolver.class);
        when(service.adaptTo(UserManager.class)).thenReturn(null);
        doReturn(service).when(factory).getServiceResourceResolver(any());
        assertEquals(Role.NONE, resolver.roleOf(session, "alice"));

        doReturn(null).when(factory).getServiceResourceResolver(any());
        assertEquals(Role.NONE, resolver.roleOf(session, "alice"));
    }

    @Test
    void withoutAResolverFactoryThereIsNoFallback() throws Exception {
        set("resolverFactory", null);
        UserManager broken = mock(UserManager.class);
        when(broken.getAuthorizable(anyString())).thenThrow(new RepositoryException("denied"));
        ResourceResolver session = sessionFor("alice", broken);

        assertEquals(Role.NONE, resolver.roleOf(session, "alice"));
    }

    // --- capabilities ---------------------------------------------------------------------------

    @Test
    void aUserInNoGroupGetsTheEmptyCapabilityMatrix() {
        JobDtos.Capabilities capabilities =
                resolver.capabilitiesFor(sessionFor("nobody", UserManager()), "nobody");

        assertEquals(JobDtos.Capabilities.none(), capabilities);
    }

    @Test
    void aReadOnlyConsoleTurnsEveryWriteCapabilityOffButKeepsTheAuditReads() {
        when(settings.readOnlyMode()).thenReturn(true);
        when(elevation.active(any())).thenReturn(null);

        JobDtos.Capabilities capabilities =
                resolver.capabilitiesFor(sessionFor("alice", UserManager("jm-admins")), "alice");

        assertEquals("admin", capabilities.role());
        assertTrue(capabilities.canView());
        assertFalse(capabilities.writable(), "read-only mode with no grant allows no writes");
        assertFalse(capabilities.canStop());
        assertFalse(capabilities.canRetry());
        assertFalse(capabilities.canRemove());
        assertFalse(capabilities.canRequeue());
        assertTrue(capabilities.canViewAudit(), "reading the audit trail is not a write");
        assertFalse(capabilities.canPurgeAudit());
    }

    @Test
    void aLiveElevationLiftsTheReadOnlySwitchForAnAdministrator() {
        when(settings.readOnlyMode()).thenReturn(true);
        when(elevation.active(any())).thenReturn(new ElevationService.State("grant-1", "admin", "incident",
                null, Instant.now(), Instant.now().plusSeconds(600)));

        JobDtos.Capabilities capabilities =
                resolver.capabilitiesFor(sessionFor("alice", UserManager("jm-admins")), "alice");

        assertTrue(capabilities.writable());
        assertTrue(capabilities.canStop());
        assertTrue(capabilities.canRemove());
        assertTrue(capabilities.readOnlyMode(), "the configured switch is still reported as it is");
    }

    @Test
    void aDemotedAdministratorsStaleGrantDoesNotLiftTheReadOnlySwitch() {
        when(settings.readOnlyMode()).thenReturn(true);
        when(elevation.active(any())).thenReturn(new ElevationService.State("grant-1", "admin", "incident",
                null, Instant.now(), Instant.now().plusSeconds(600)));

        JobDtos.Capabilities capabilities =
                resolver.capabilitiesFor(sessionFor("alice", UserManager("jm-operators")), "alice");

        assertFalse(capabilities.writable());
        assertFalse(capabilities.canStop());
    }

    @Test
    void aGrantMakesOnlyItsHolderWritable() {
        when(settings.readOnlyMode()).thenReturn(true);
        when(elevation.active("alice")).thenReturn(new ElevationService.State("grant-1", "alice",
                "incident", null, Instant.now(), Instant.now().plusSeconds(600)));
        when(elevation.active("bob")).thenReturn(null);

        JobDtos.Capabilities alice = resolver.capabilitiesFor(
                sessionFor("alice", UserManager("jm-admins", "alice")), "alice");
        JobDtos.Capabilities bob = resolver.capabilitiesFor(
                sessionFor("bob", UserManager("jm-admins", "bob")), "bob");

        assertTrue(alice.writable(), "the grant holder is writable");
        assertTrue(alice.canStop());
        assertFalse(bob.writable(), "a colleague's grant must never make this session writable");
        assertFalse(bob.canStop());
        verify(elevation).active("alice");
        verify(elevation).active("bob");
    }

    @Test
    void aPerActionSwitchThatIsOffRemovesThatCapability() {
        when(settings.allowStop()).thenReturn(false);
        when(settings.allowRetry()).thenReturn(false);
        when(settings.allowRequeue()).thenReturn(false);

        JobDtos.Capabilities capabilities =
                resolver.capabilitiesFor(sessionFor("alice", UserManager("jm-operators")), "alice");

        assertFalse(capabilities.canStop());
        assertFalse(capabilities.canRetry());
        assertFalse(capabilities.canRequeue());
        assertTrue(capabilities.writable());
    }

    @Test
    void aViewerCannotStopOrRemoveWhateverTheConfigurationSays() {
        when(settings.readOnlyMode()).thenReturn(false);

        JobDtos.Capabilities capabilities =
                resolver.capabilitiesFor(sessionFor("alice", UserManager("jm-viewers")), "alice");

        assertEquals("viewer", capabilities.role());
        assertFalse(capabilities.canStop(), "a viewer may read, never act");
        assertFalse(capabilities.canRemove());
        assertFalse(capabilities.canPurgeAudit());
    }

    @Test
    void capabilitiesWithoutAResolverIsNobodyRatherThanAnException() {
        assertEquals(JobDtos.Capabilities.none(), resolver.capabilities(null));
    }

    // --- group paths ----------------------------------------------------------------------------

    @Test
    void aDirectMembershipReportsTheShortestPath() throws Exception {
        Group direct = mock(Group.class);
        when(direct.getID()).thenReturn("jm-viewers");
        Authorizable user = mock(Authorizable.class);
        when(user.memberOf()).thenReturn(iterator(List.of(direct)));

        UserManager userManager = mock(UserManager.class);
        when(userManager.getAuthorizable("alice")).thenReturn(user);

        List<RoleResolver.MembershipPath> paths =
                resolver.groupPaths(sessionFor("alice", userManager), "alice");

        assertEquals(1, paths.size());
        assertEquals("jm-viewers", paths.get(0).group());
        assertEquals("viewer", paths.get(0).role());
        assertEquals(List.of("jm-viewers"), paths.get(0).path());
        assertEquals("jm-viewers", paths.get(0).describe());
    }

    @Test
    void aGroupTheRequestSessionCannotReadIsStillNamedThroughTheReadUser() throws Exception {
        // The same BYO-group asymmetry roleOf handles: /home/groups is not readable for a customer
        // group through the request session, so the explainer must read it the way the role does.
        UserManager broken = mock(UserManager.class);
        when(broken.getAuthorizable(anyString())).thenThrow(new RepositoryException("denied"));
        ResourceResolver session = sessionFor("alice", broken);

        Group operator = mock(Group.class);
        when(operator.getID()).thenReturn("jm-operators");
        Authorizable user = mock(Authorizable.class);
        when(user.memberOf()).thenReturn(iterator(List.of(operator)));
        UserManager serviceManager = mock(UserManager.class);
        when(serviceManager.getAuthorizable("alice")).thenReturn(user);

        ResourceResolver service = mock(ResourceResolver.class);
        when(service.adaptTo(UserManager.class)).thenReturn(serviceManager);
        when(factory.getServiceResourceResolver(
                java.util.Map.of(ResourceResolverFactory.SUBSERVICE, "read"))).thenReturn(service);

        List<RoleResolver.MembershipPath> paths = resolver.groupPaths(session, "alice");

        assertEquals(1, paths.size());
        assertEquals("jm-operators", paths.get(0).group());
        assertEquals("operator", paths.get(0).role());
        verify(service).close();
    }

    @Test
    void aNestedMembershipReportsEveryIntermediateGroup() throws Exception {
        Group direct = mock(Group.class);
        when(direct.getID()).thenReturn("jm-team");
        Group parent = mock(Group.class);
        when(parent.getID()).thenReturn("jm-admins");
        when(parent.memberOf()).thenReturn(iterator(List.of()));

        Authorizable user = mock(Authorizable.class);
        when(user.memberOf()).thenReturn(iterator(List.of(direct)));
        when(direct.memberOf()).thenReturn(iterator(List.of(parent)));

        UserManager userManager = mock(UserManager.class);
        when(userManager.getAuthorizable("alice")).thenReturn(user);
        when(userManager.getAuthorizable("jm-team")).thenReturn(direct);
        when(userManager.getAuthorizable("jm-admins")).thenReturn(parent);

        List<RoleResolver.MembershipPath> paths =
                resolver.groupPaths(sessionFor("alice", userManager), "alice");

        assertEquals(1, paths.size());
        assertEquals("jm-admins", paths.get(0).group());
        assertEquals("admin", paths.get(0).role());
        assertEquals("jm-team -> jm-admins", paths.get(0).describe());
    }

    @Test
    void aCycleInTheGroupGraphDoesNotHangTheWalk() throws Exception {
        Group left = mock(Group.class);
        Group right = mock(Group.class);
        when(left.getID()).thenReturn("jm-team");
        when(right.getID()).thenReturn("jm-other");
        when(left.memberOf()).thenReturn(iterator(List.of(right)));
        when(right.memberOf()).thenReturn(iterator(List.of(left)));

        Authorizable user = mock(Authorizable.class);
        when(user.memberOf()).thenReturn(iterator(List.of(left)));

        UserManager userManager = mock(UserManager.class);
        when(userManager.getAuthorizable("alice")).thenReturn(user);
        when(userManager.getAuthorizable("jm-team")).thenReturn(left);
        when(userManager.getAuthorizable("jm-other")).thenReturn(right);

        List<RoleResolver.MembershipPath> paths =
                resolver.groupPaths(sessionFor("alice", userManager), "alice");

        assertTrue(paths.isEmpty(), "no configured group is reachable, so the answer is nothing");
    }

    @Test
    void groupPathsAnswersEmptyForAMissingInputUsuarioOrManager() throws Exception {
        assertTrue(resolver.groupPaths(null, "alice").isEmpty());
        assertTrue(resolver.groupPaths(mock(ResourceResolver.class), " ").isEmpty());

        ResourceResolver noManager = mock(ResourceResolver.class);
        when(noManager.adaptTo(UserManager.class)).thenReturn(null);
        assertTrue(resolver.groupPaths(noManager, "alice").isEmpty());

        UserManager userManager = mock(UserManager.class);
        when(userManager.getAuthorizable("ghost")).thenReturn(null);
        assertTrue(resolver.groupPaths(sessionFor("alice", userManager), "ghost").isEmpty());
    }

    @Test
    void aBrokenMembershipWalkIsAnEmptyAnswerNotAnError() throws Exception {
        UserManager userManager = mock(UserManager.class);
        when(userManager.getAuthorizable("alice")).thenThrow(new RepositoryException("denied"));

        assertTrue(resolver.groupPaths(sessionFor("alice", userManager), "alice").isEmpty());
    }

    @Test
    void aPathThatCannotReadParentsIsSkippedRatherThanAbortingTheWalk() throws Exception {
        Group direct = mock(Group.class);
        when(direct.getID()).thenReturn("jm-team");
        when(direct.memberOf()).thenThrow(new RepositoryException("denied"));

        Authorizable user = mock(Authorizable.class);
        when(user.memberOf()).thenReturn(iterator(List.of(direct)));

        UserManager userManager = mock(UserManager.class);
        when(userManager.getAuthorizable("alice")).thenReturn(user);
        when(userManager.getAuthorizable("jm-team")).thenReturn(direct);

        assertTrue(resolver.groupPaths(sessionFor("alice", userManager), "alice").isEmpty());
    }

    @Test
    void anAuthorizableThatIsNotAGroupEndsThatBranch() throws Exception {
        Group direct = mock(Group.class);
        when(direct.getID()).thenReturn("jm-team");

        Authorizable user = mock(Authorizable.class);
        when(user.memberOf()).thenReturn(iterator(List.of(direct)));

        // The node a direct group id resolves to is a user, not a group: the walk must stop there.
        Authorizable notAGroup = mock(Authorizable.class);
        UserManager userManager = mock(UserManager.class);
        when(userManager.getAuthorizable("alice")).thenReturn(user);
        when(userManager.getAuthorizable("jm-team")).thenReturn(notAGroup);

        assertTrue(resolver.groupPaths(sessionFor("alice", userManager), "alice").isEmpty());
    }

    @Test
    void theConfiguredGroupSetIsTheUnionOfAllThreeListsWithoutDuplicates() throws Exception {
        when(settings.adminGroups()).thenReturn(Set.of("shared"));
        when(settings.operatorGroups()).thenReturn(Set.of("shared"));
        when(settings.viewerGroups()).thenReturn(Set.of("shared"));

        Group shared = mock(Group.class);
        when(shared.getID()).thenReturn("shared");
        Authorizable user = mock(Authorizable.class);
        when(user.memberOf()).thenReturn(iterator(List.of(shared)));
        UserManager userManager = mock(UserManager.class);
        when(userManager.getAuthorizable("alice")).thenReturn(user);

        List<RoleResolver.MembershipPath> paths =
                resolver.groupPaths(sessionFor("alice", userManager), "alice");

        assertEquals(1, paths.size(), "one group is one path, not one per list it appears in");
        assertEquals("admin", paths.get(0).role(), "admin wins when a group is in several lists");
    }

    @Test
    void roleOfFallsBackWhenTheRequestSessionHasNoUserManager() throws Exception {
        UserManager serviceManager = UserManager("jm-admins");
        ResourceResolver service = mock(ResourceResolver.class);
        when(service.adaptTo(UserManager.class)).thenReturn(serviceManager);
        when(factory.getServiceResourceResolver(
                java.util.Map.of(ResourceResolverFactory.SUBSERVICE, "read"))).thenReturn(service);
        ResourceResolver session = mock(ResourceResolver.class);
        when(session.getUserID()).thenReturn("alice");
        when(session.adaptTo(UserManager.class)).thenReturn(null);

        assertEquals(Role.ADMIN, resolver.resolveRole(session));
        verify(service).close();
    }

    @Test
    void groupIdsAreMatchedExactlyWithoutCaseNormalisation() {
        when(settings.adminGroups()).thenReturn(Set.of("JM-ADMINS"));

        assertEquals(Role.NONE, resolver.roleOf(
                sessionFor("alice", UserManager("jm-admins")), "alice"));
    }

    @Test
    void groupsOfMergesRequestAndServiceUserVisibility() throws Exception {
        Group visible = mock(Group.class);
        when(visible.getID()).thenReturn("visible");
        when(visible.memberOf()).thenReturn(iterator(List.of()));
        Authorizable user = mock(Authorizable.class);
        when(user.memberOf()).thenReturn(iterator(List.of(visible)));
        UserManager requestManager = mock(UserManager.class);
        when(requestManager.getAuthorizable("alice")).thenReturn(user);

        Group hidden = mock(Group.class);
        when(hidden.getID()).thenReturn("hidden");
        when(hidden.memberOf()).thenReturn(iterator(List.of()));
        Authorizable serviceUser = mock(Authorizable.class);
        when(serviceUser.memberOf()).thenReturn(iterator(List.of(hidden)));
        UserManager serviceManager = mock(UserManager.class);
        when(serviceManager.getAuthorizable("alice")).thenReturn(serviceUser);
        ResourceResolver service = mock(ResourceResolver.class);
        when(service.adaptTo(UserManager.class)).thenReturn(serviceManager);
        when(factory.getServiceResourceResolver(
                java.util.Map.of(ResourceResolverFactory.SUBSERVICE, "read"))).thenReturn(service);

        Set<String> groups = resolver.groupsOf(
                sessionFor("alice", requestManager), "alice");

        assertTrue(groups.contains("visible"));
        assertTrue(groups.contains("hidden"));
        verify(service).close();
    }

    @Test
    void groupPathsReportHigherRoleFirstAcrossResolvers() throws Exception {
        Group viewer = mock(Group.class);
        when(viewer.getID()).thenReturn("jm-viewers");
        when(viewer.memberOf()).thenReturn(iterator(List.of()));
        Authorizable user = mock(Authorizable.class);
        when(user.memberOf()).thenReturn(iterator(List.of(viewer)));
        UserManager requestManager = mock(UserManager.class);
        when(requestManager.getAuthorizable("alice")).thenReturn(user);

        Group admin = mock(Group.class);
        when(admin.getID()).thenReturn("jm-admins");
        when(admin.memberOf()).thenReturn(iterator(List.of()));
        Authorizable serviceUser = mock(Authorizable.class);
        when(serviceUser.memberOf()).thenReturn(iterator(List.of(admin)));
        UserManager serviceManager = mock(UserManager.class);
        when(serviceManager.getAuthorizable("alice")).thenReturn(serviceUser);
        ResourceResolver service = mock(ResourceResolver.class);
        when(service.adaptTo(UserManager.class)).thenReturn(serviceManager);
        when(factory.getServiceResourceResolver(
                java.util.Map.of(ResourceResolverFactory.SUBSERVICE, "read"))).thenReturn(service);

        List<RoleResolver.MembershipPath> paths =
                resolver.groupPaths(sessionFor("alice", requestManager), "alice");

        assertEquals(2, paths.size());
        assertEquals("jm-admins", paths.get(0).group());
        assertEquals("admin", paths.get(0).role());
        assertEquals("jm-viewers", paths.get(1).group());
    }

    @Test
    void malformedTopicRulesDenyAllTopicsInsteadOfWideningToUnrestricted() {
        when(settings.topicOperatorGroups()).thenReturn(java.util.Map.of());
        when(settings.topicOperatorGroupsConfigured()).thenReturn(true);

        JobDtos.Capabilities capabilities = resolver.capabilitiesFor(
                sessionFor("alice", UserManager("jm-operators")), "alice");

        assertEquals(List.of(), capabilities.topicPrefixes(),
                "configured-but-unparseable rules must fail closed");
    }

    // --- fixtures -------------------------------------------------------------------------------

    private static ResourceResolver sessionFor(String userId, UserManager userManager) {
        ResourceResolver session = mock(ResourceResolver.class);
        when(session.getUserID()).thenReturn(userId);
        when(session.adaptTo(UserManager.class)).thenReturn(userManager);
        return session;
    }

    /** A UserManager where {@code groupId} is a group the caller belongs to directly. */
    private UserManager UserManager() {
        UserManager userManager = mock(UserManager.class);
        try {
            when(userManager.getAuthorizable(anyString())).thenReturn(null);
        } catch (RepositoryException exception) {
            throw new AssertionError(exception);
        }
        return userManager;
    }

    private UserManager UserManager(String groupId) {
        return UserManager(groupId, "alice");
    }

    /** A UserManager where {@code userId} is a direct member of {@code groupId}. */
    private UserManager UserManager(String groupId, String userId) {
        UserManager userManager = mock(UserManager.class);
        try {
            Authorizable user = mock(Authorizable.class);
            when(user.memberOf()).thenReturn(iterator(List.of()));
            Group group = mock(Group.class);
            when(group.isMember(user)).thenReturn(true);
            when(userManager.getAuthorizable(userId)).thenReturn(user);
            when(userManager.getAuthorizable(groupId)).thenReturn(group);
        } catch (RepositoryException exception) {
            throw new AssertionError(exception);
        }
        return userManager;
    }

    private static <T> Iterator<T> iterator(List<T> values) {
        return new ArrayList<>(values).iterator();
    }

    private void set(String field, Object value) throws Exception {
        Field declared = RoleResolver.class.getDeclaredField(field);
        declared.setAccessible(true);
        declared.set(resolver, value);
    }
}

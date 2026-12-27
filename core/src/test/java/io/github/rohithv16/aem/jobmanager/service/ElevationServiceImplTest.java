package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.service.impl.ElevationServiceImpl;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.security.ElevationService;
import org.apache.sling.api.resource.LoginException;
import org.apache.sling.api.resource.ModifiableValueMap;
import org.apache.sling.api.resource.PersistenceException;
import org.apache.sling.api.resource.Resource;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.lang.reflect.Field;
import java.time.Instant;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Break-glass elevation: the grant, the lapse and the revocation, per user.
 *
 * <p>The record is the only thing that makes writes possible, so every path that cannot read it must
 * answer "no grant" rather than throwing - except a grant that cannot be written, which must be
 * loud. The one rule this class exists to pin is that a grant belongs to exactly one user: a grant
 * held by alice must never make bob writable.</p>
 *
 * <p>The resolver is a small in-memory fake rather than a set of per-call stubs, so a test can
 * grant, revoke and expire the same records the implementation actually reads back.</p>
 */
@SuppressWarnings("unchecked")
class ElevationServiceImplTest {

    private static final String STORE = ElevationService.BASE_PATH;

    private ElevationServiceImpl service;
    private ResourceResolverFactory factory;
    private ResourceResolver resolver;
    private JobManagerSettings settings;

    /** Path to node, and path to the mutable properties behind that node. */
    private final Map<String, Resource> nodes = new LinkedHashMap<>();
    private final Map<String, Map<String, Object>> data = new LinkedHashMap<>();

    @BeforeEach
    void setUp() throws Exception {
        nodes.clear();
        data.clear();
        resolver = mock(ResourceResolver.class);
        factory = mock(ResourceResolverFactory.class);
        when(factory.getServiceResourceResolver(any())).thenReturn(resolver);
        when(resolver.getResource(anyString()))
                .thenAnswer(invocation -> nodes.get((String) invocation.getArgument(0)));
        when(resolver.create(any(Resource.class), anyString(), any()))
                .thenAnswer(invocation -> {
                    Resource parent = invocation.getArgument(0);
                    String name = invocation.getArgument(1);
                    Map<String, Object> properties = invocation.getArgument(2);
                    return node(parent.getPath() + "/" + name, properties);
                });
        settings = mock(JobManagerSettings.class);
        when(settings.writeSubservice()).thenReturn("write");
        when(settings.maxElevationMinutes()).thenReturn(120);

        service = new ElevationServiceImpl();
        set("resolverFactory", factory);
        set("settings", settings);
    }

    // --- no record at all -----------------------------------------------------------------------

    @Test
    void noRecordMeansNoGrant() {
        assertNull(service.active("alice"));
        assertEquals(List.of(), service.lapsed());
        assertEquals(0, service.clearRevoked());
        assertFalse(service.revoke("alice"));
    }

    @Test
    void anUnreadableStoreMeansNoGrantAndNoRevocation() throws Exception {
        when(factory.getServiceResourceResolver(any())).thenThrow(new LoginException("no mapping"));

        assertNull(service.active("alice"));
        assertEquals(List.of(), service.lapsed());
        assertFalse(service.clearLapsed(new ElevationService.State("grant-1", "alice", "r", null,
                Instant.now().minusSeconds(60), Instant.now().minusSeconds(10))));
        assertEquals(0, service.clearRevoked());
        assertThrows(IllegalStateException.class, () -> service.revoke("alice"),
                "a store outage is an error, not 'nothing to revoke'");
    }

    @Test
    void aBlankUserIsNeverAGrant() {
        assertNull(service.active(null));
        assertNull(service.active("  "));
        assertFalse(service.revoke(null));
    }

    // --- the whole point: one grant, one user ---------------------------------------------------

    @Test
    void aGrantForOneUserDoesNotElevateAnother() {
        store();
        service.grant("alice", "incident", "INC-1", 30);

        assertNotNull(service.active("alice"), "the grant holder is elevated");
        assertNull(service.active("bob"), "a grant never applies to anyone else");
    }

    @Test
    void aUserIdWithIllegalNodeCharactersIsStoredSafely() throws Exception {
        Resource store = store();
        String userId = "corp\\bob@example.com / weird";

        service.grant(userId, "incident", "INC-1", 30);

        ArgumentCaptor<String> name = ArgumentCaptor.captor();
        verify(resolver).create(eq(store), name.capture(), any());
        assertTrue(name.getValue().matches("[0-9a-f]{40}"),
                "the node name is a hash, because the id is not a legal node name: " + name.getValue());
        assertNotNull(service.active(userId));
        assertNull(service.active("corp\\bob@example.com"), "a different id is a different record");
    }

    @Test
    void aRecordWhoseStoredOwnerDiffersIsNotAGrant() {
        store();
        // The node sits where bob's record would be, but it belongs to alice.
        storedRecord(ElevationServiceImpl.nodeName("bob"), "alice", Date.from(Instant.now().plusSeconds(600)), null);

        assertNull(service.active("bob"), "the stored id, not the node name, decides whose grant it is");
        assertNull(service.active("alice"), "and a record is only looked for at its holder's own slot");
    }

    @Test
    void aRecordWithoutAStoredOwnerIsNotAGrant() {
        store();
        storedRecord(ElevationServiceImpl.nodeName("alice"), null, Date.from(Instant.now().plusSeconds(600)), null);

        assertNull(service.active("alice"), "an unowned record cannot be attributed, so it is no grant");
    }

    @Test
    void aLegacySingleRecordAtTheStorePathIsNotAGrant() {
        // Before this phase the grant was the store node itself. It carries no userId, so it must
        // not elevate anyone after the upgrade: the failure direction is closed.
        node(STORE, Map.of("user", "admin", "expiresAt", Date.from(Instant.now().plusSeconds(600))));

        assertNull(service.active("admin"));
    }

    // --- the ticket pattern ---------------------------------------------------------------------

    @Test
    void aTicketThatDoesNotMatchThePatternIsRefused() throws Exception {
        when(settings.elevationTicketPattern()).thenReturn(Pattern.compile("^(INC|CHG)-[0-9]+$"));
        store();

        assertThrows(IllegalArgumentException.class,
                () -> service.grant("alice", "incident", "oops", 30));
        verify(resolver, never()).create(any(), anyString(), any());
    }

    @Test
    void aMissingTicketIsRefusedWhenThePatternIsSet() {
        when(settings.elevationTicketPattern()).thenReturn(Pattern.compile("^(INC|CHG)-[0-9]+$"));
        store();

        assertThrows(IllegalArgumentException.class, () -> service.grant("alice", "incident", null, 30));
    }

    @Test
    void aMatchingTicketIsAcceptedAndAnyTicketWhenNoPatternIsSet() {
        store();
        when(settings.elevationTicketPattern()).thenReturn(Pattern.compile("^(INC|CHG)-[0-9]+$"));
        assertEquals("CHG-42", service.grant("alice", "incident", " CHG-42 ", 30).ticket(),
                "the ticket is stored trimmed");

        service = new ElevationServiceImpl();
        try {
            set("resolverFactory", factory);
            set("settings", settings);
        } catch (Exception exception) {
            throw new AssertionError(exception);
        }
        when(settings.elevationTicketPattern()).thenReturn(null);
        assertEquals("whatever", service.grant("bob", "incident", "whatever", 30).ticket(),
                "an empty pattern is no check at all");
    }

    // --- grant ----------------------------------------------------------------------------------

    @Test
    void aGrantRejectsABlankUser() {
        assertThrows(IllegalArgumentException.class, () -> service.grant("", "r", null, 5));
    }

    @Test
    void aLiveRecordIsTheActiveGrantAndIsRevalidatedForImmediateRevocation() {
        store();
        storedRecord(ElevationServiceImpl.nodeName("alice"), "alice",
                Date.from(Instant.now().plusSeconds(600)), null);

        ElevationService.State state = service.active("alice");

        assertNotNull(state);
        assertEquals("alice", state.userId());
        assertTrue(state.active());
        service.active("alice");
        try {
            // active grants are validated against the shared store on every write gate so
        // a cross-pod revocation takes effect immediately rather than after a 2 s cache TTL.
            verify(factory, times(2)).getServiceResourceResolver(any());
        } catch (LoginException exception) {
            throw new AssertionError(exception);
        }
    }

    @Test
    void aLapsedOrRevokedRecordIsNotAGrantEvenWhenCached() {
        store();
        storedRecord(ElevationServiceImpl.nodeName("alice"), "alice",
                Date.from(Instant.now().minusSeconds(60)), null);
        assertNull(service.active("alice"), "an expired record must not permit writes");
        assertNull(service.active("alice"), "and the cached copy must not either");
    }

    @Test
    void aRevokedRecordIsNotAGrant() {
        store();
        storedRecord(ElevationServiceImpl.nodeName("alice"), "alice",
                Date.from(Instant.now().plusSeconds(600)), Date.from(Instant.now()));

        assertNull(service.active("alice"));
    }

    @Test
    void aRecordWithoutAnExpiryIsNotAGrant() {
        store();
        storedRecord(ElevationServiceImpl.nodeName("alice"), "alice", null, null);

        assertNull(service.active("alice"), "a record with no expiry cannot be time-boxed, so it is not a grant");
    }

    @Test
    void grantBoundsTheMinutesToTheInterfaceAndTheConfiguration() {
        store();
        when(settings.maxElevationMinutes()).thenReturn(30);

        assertEquals(5, grantedMinutes("alice", 1), "below the floor clamps up");
        assertEquals(30, grantedMinutes("alice", 10_000), "above the configuration clamps down");
    }

    @Test
    void grantWritesEveryFieldAndClearsAPreviousRevocation() throws Exception {
        Resource store = store();
        storedRecord(ElevationServiceImpl.nodeName("alice"), "alice",
                Date.from(Instant.now().plusSeconds(60)), Date.from(Instant.now()));

        ElevationService.State state = service.grant("alice", "incident", "TICKET-1", 15);

        Map<String, Object> written = data.get(store.getPath() + "/" + ElevationServiceImpl.nodeName("alice"));
        assertEquals("alice", written.get("userId"));
        assertEquals("incident", written.get("reason"));
        assertEquals("TICKET-1", written.get("ticket"));
        assertEquals(15L, written.get("minutes"));
        assertTrue(written.containsKey("id"));
        assertFalse(written.containsKey("revokedAt"), "a fresh grant is not revoked");
        verify(resolver).commit();
        assertNotNull(state.id());
        assertTrue(state.active());
        assertNotNull(service.active("alice"), "a fresh grant is immediately live, without a re-read");
    }

    @Test
    void grantDefaultsMissingFieldsToEmptyStrings() {
        store();

        ElevationService.State state = service.grant("alice", null, null, 10);

        Resource node = nodes.get(STORE + "/" + ElevationServiceImpl.nodeName("alice"));
        Map<String, Object> written = data.get(node.getPath());
        assertEquals("", written.get("reason"));
        assertEquals("", written.get("ticket"));
        assertTrue(state.active());
    }

    @Test
    void grantCreatesTheRecordUnderTheStore() throws Exception {
        Resource store = store();

        service.grant("alice", "incident", null, 5);

        verify(resolver).create(eq(store), eq(ElevationServiceImpl.nodeName("alice")), any());
        verify(resolver).commit();
    }

    @Test
    void grantRefusesARecordOwnedBySomeoneElse() {
        store();
        // A hash collision is not expected; overwriting would still be the wrong answer.
        storedRecord(ElevationServiceImpl.nodeName("alice"), "mallory",
                Date.from(Instant.now().plusSeconds(600)), null);

        assertThrows(IllegalStateException.class, () -> service.grant("alice", "r", null, 5));
    }

    @Test
    void grantFailsLoudlyWhenThereIsNoStoreOrNoResolver() throws Exception {
        // No store node: repoinit has not run, and the service user cannot create it (no
        // addChildNodes on the parent).
        assertThrows(IllegalStateException.class, () -> service.grant("alice", "r", null, 5));

        store();
        when(factory.getServiceResourceResolver(any())).thenThrow(new LoginException("no mapping"));
        assertThrows(IllegalStateException.class, () -> service.grant("alice", "r", null, 5),
                "a grant that cannot be recorded must not look granted");
    }

    @Test
    void aCommitFailureRevertsAndRefusesTheGrant() throws Exception {
        store();
        doThrow(new PersistenceException("commit failed")).when(resolver).commit();

        assertThrows(IllegalStateException.class, () -> service.grant("alice", "r", null, 5));
        verify(resolver).revert();
    }

    // --- revoke ---------------------------------------------------------------------------------

    @Test
    void revokeMarksTheRecordAndDropsTheCachedGrant() throws Exception {
        store();
        storedRecord(ElevationServiceImpl.nodeName("alice"), "alice",
                Date.from(Instant.now().plusSeconds(600)), null);
        assertNotNull(service.active("alice"));

        assertTrue(service.revoke("alice"));

        assertNull(service.active("alice"), "a revoked grant is not cached as live");
        verify(resolver).commit();
        assertNotNull(data.get(STORE + "/" + ElevationServiceImpl.nodeName("alice")).get("revokedAt"));
        assertNull(service.active("bob"), "revoking one user never touches another");
    }

    @Test
    void revokeOfAnotherUsersRecordIsRefused() {
        store();
        storedRecord(ElevationServiceImpl.nodeName("bob"), "alice",
                Date.from(Instant.now().plusSeconds(600)), null);

        assertFalse(service.revoke("bob"), "the record belongs to alice, so bob has nothing to revoke");
        assertFalse(data.get(STORE + "/" + ElevationServiceImpl.nodeName("bob")).containsKey("revokedAt"),
                "alice's record is untouched");
    }

    @Test
    void revokeOfAnAbsentRecordIsFalse() {
        store();
        assertFalse(service.revoke("nobody"));
    }

    @Test
    void aRevocationThatCannotBeCommittedFailsLoudly() throws Exception {
        store();
        storedRecord(ElevationServiceImpl.nodeName("alice"), "alice",
                Date.from(Instant.now().plusSeconds(600)), null);
        doThrow(new PersistenceException("locked")).when(resolver).commit();

        assertThrows(IllegalStateException.class, () -> service.revoke("alice"),
                "a failed revoke must not look like nothing was revoked");
        verify(resolver).revert();
    }

    // --- expiry ---------------------------------------------------------------------------------

    @Test
    void aLapsedRecordIsReportedWithoutClearingUntilCleared() throws Exception {
        store();
        storedRecord(ElevationServiceImpl.nodeName("alice"), "alice",
                Date.from(Instant.now().minusSeconds(60)), null);

        List<ElevationService.State> lapsed = service.lapsed();

        assertEquals(1, lapsed.size());
        assertEquals("alice", lapsed.get(0).userId());
        assertFalse(lapsed.get(0).active());
        assertTrue(data.get(STORE + "/" + ElevationServiceImpl.nodeName("alice"))
                        .containsKey("expiresAt"),
                "reading the lapse must not remove the evidence before it is audited");
        verify(resolver, never()).commit();

        assertTrue(service.clearLapsed(lapsed.get(0)));
        verify(resolver).commit();
        Map<String, Object> cleared = data.get(STORE + "/" + ElevationServiceImpl.nodeName("alice"));
        assertFalse(cleared.containsKey("expiresAt"), "the properties are cleared: no expiry remains");
        assertFalse(cleared.containsKey("userId"), "and no owner, so the slot can be reused");
        assertEquals(Map.of("jcr:primaryType", "nt:unstructured"), cleared,
                "only the protected node type is left");
        assertTrue(nodes.containsKey(STORE + "/" + ElevationServiceImpl.nodeName("alice")),
                "the node is kept: the service user has no jcr:removeChildNodes");
        verify(resolver, never()).delete(any());
    }

    @Test
    void everyLapsedRecordIsReportedWhileALiveOneIsLeftAlone() {
        store();
        storedRecord(ElevationServiceImpl.nodeName("alice"), "alice",
                Date.from(Instant.now().minusSeconds(60)), null);
        storedRecord(ElevationServiceImpl.nodeName("bob"), "bob",
                Date.from(Instant.now().plusSeconds(600)), null);

        List<ElevationService.State> lapsed = service.lapsed();

        assertEquals(1, lapsed.size());
        assertEquals("alice", lapsed.get(0).userId());
        assertNull(service.active("alice"));
        assertNotNull(service.active("bob"), "a live grant is untouched by the sweep");
        assertFalse(service.clearLapsed(new ElevationService.State("grant-1", "bob", "r", null,
                Instant.now().minusSeconds(30), Instant.now().plusSeconds(600))),
                "a live grant is never cleared");
    }

    @Test
    void clearRevokedRefreshesBeforeReReadSoANewerGrantIsKept() throws Exception {
        store();
        String path = STORE + "/" + ElevationServiceImpl.nodeName("alice");
        storedRecord(ElevationServiceImpl.nodeName("alice"), "alice",
                Date.from(Instant.now().plusSeconds(600)), Date.from(Instant.now()));
        doAnswer(invocation -> {
            Map<String, Object> backing = data.get(path);
            backing.remove("revokedAt");
            backing.put("expiresAt", Date.from(Instant.now().plusSeconds(600)));
            backing.put("id", "grant-2");
            return null;
        }).when(resolver).refresh();

        assertEquals(0, service.clearRevoked());
        verify(resolver, org.mockito.Mockito.atLeastOnce()).refresh();
        assertTrue(data.get(path).containsKey("expiresAt"), "a live replacement grant is kept");
        assertEquals("grant-2", data.get(path).get("id"));
    }

    @Test
    void clearLapsedRefreshesBeforeReReadSoANewerGrantIsKept() {
        store();
        String path = STORE + "/" + ElevationServiceImpl.nodeName("alice");
        storedRecord(ElevationServiceImpl.nodeName("alice"), "alice",
                Date.from(Instant.now().minusSeconds(60)), null);
        ElevationService.State lapsed = service.lapsed().get(0);
        org.mockito.Mockito.doAnswer(invocation -> {
            Map<String, Object> backing = data.get(path);
            backing.put("expiresAt", Date.from(Instant.now().plusSeconds(600)));
            backing.put("id", "grant-2");
            return null;
        }).when(resolver).refresh();

        assertFalse(service.clearLapsed(lapsed));
        verify(resolver).refresh();
        assertTrue(data.get(path).containsKey("expiresAt"), "a live replacement grant is kept");
        assertEquals("grant-2", data.get(path).get("id"));
    }

    @Test
    void aRevokedRecordIsClearedByTheRevokedSweepAndNeverReportedAsLapsed() throws Exception {
        store();
        storedRecord(ElevationServiceImpl.nodeName("alice"), "alice",
                Date.from(Instant.now().plusSeconds(600)), Date.from(Instant.now()));

        assertEquals(List.of(), service.lapsed(), "a revocation is not a lapse");
        assertEquals(1, service.clearRevoked());
        Map<String, Object> cleared = data.get(STORE + "/" + ElevationServiceImpl.nodeName("alice"));
        assertFalse(cleared.containsKey("revokedAt"), "the revoked record is emptied");
        verify(resolver, never()).delete(any());
    }

    @Test
    void aRecordThatHasNotLapsedIsLeftAlone() throws Exception {
        store();
        storedRecord(ElevationServiceImpl.nodeName("alice"), "alice",
                Date.from(Instant.now().plusSeconds(600)), null);

        assertEquals(List.of(), service.lapsed());
        verify(resolver, never()).commit();
        assertEquals(0, service.clearRevoked());
    }

    @Test
    void aFailedClearRevertsAndReportsTheRecordAsNotCleared() throws Exception {
        store();
        storedRecord(ElevationServiceImpl.nodeName("alice"), "alice",
                Date.from(Instant.now().minusSeconds(60)), null);
        ElevationService.State lapsed = service.lapsed().get(0);
        doThrow(new PersistenceException("locked")).when(resolver).commit();

        assertFalse(service.clearLapsed(lapsed));
        verify(resolver).revert();
    }

    @Test
    void clearLapsedRefusesMissingMismatchedRevokedAndBlankRecords() throws Exception {
        store();
        storedRecord(ElevationServiceImpl.nodeName("alice"), "alice",
                Date.from(Instant.now().minusSeconds(60)), null);
        storedRecord(ElevationServiceImpl.nodeName("bob"), "carol",
                Date.from(Instant.now().minusSeconds(60)), null);
        storedRecord(ElevationServiceImpl.nodeName("dave"), "dave",
                Date.from(Instant.now().plusSeconds(600)), Date.from(Instant.now()));

        assertFalse(service.clearLapsed(null));
        assertFalse(service.clearLapsed(new ElevationService.State("grant-1", " ", "r", null,
                Instant.now().minusSeconds(60), Instant.now().minusSeconds(10))));
        assertFalse(service.clearLapsed(new ElevationService.State("grant-1", "nobody", "r", null,
                Instant.now().minusSeconds(60), Instant.now().minusSeconds(10))));
        assertFalse(service.clearLapsed(new ElevationService.State("grant-1", "carol", "r", null,
                Instant.now().minusSeconds(60), Instant.now().minusSeconds(10))),
                "the node at carol's hash belongs to bob");
        assertFalse(service.clearLapsed(new ElevationService.State("other-grant", "alice", "r", null,
                Instant.now().minusSeconds(60), Instant.now().minusSeconds(10))),
                "a newer grant id must not be cleared");
        assertFalse(service.clearLapsed(new ElevationService.State("grant-1", "dave", "r", null,
                Instant.now().minusSeconds(60), Instant.now().minusSeconds(10))),
                "a revoked record is not cleared as a lapse");
        assertFalse(service.clearLapsed(new ElevationService.State(null, "alice", "r", null,
                Instant.now().minusSeconds(60), Instant.now().minusSeconds(10))));
        verify(resolver, never()).commit();
    }

    @Test
    void aPartialRevokedClearReportsTheRecordsAlreadyCleared() throws Exception {
        store();
        storedRecord(ElevationServiceImpl.nodeName("alice"), "alice",
                Date.from(Instant.now().plusSeconds(600)), Date.from(Instant.now()));
        storedRecord(ElevationServiceImpl.nodeName("bob"), "bob",
                Date.from(Instant.now().plusSeconds(600)), Date.from(Instant.now()));
        doNothing().doThrow(new PersistenceException("locked")).when(resolver).commit();

        int cleared = service.clearRevoked();

        assertEquals(1, cleared, "the owner committed before the failure is still reported");
        verify(resolver).revert();
    }

    @Test
    void aFailedRevokedClearRevertsAndReportsNothingCleared() throws Exception {
        store();
        storedRecord(ElevationServiceImpl.nodeName("alice"), "alice",
                Date.from(Instant.now().plusSeconds(600)), Date.from(Instant.now()));
        doThrow(new PersistenceException("locked")).when(resolver).commit();

        assertEquals(0, service.clearRevoked());
        verify(resolver).revert();
    }

    @Test
    void lapsedReportsNothingWhenTheStoreCannotBeRead() {
        store();
        when(resolver.getResource(anyString())).thenThrow(new IllegalStateException("repo down"));

        assertEquals(List.of(), service.lapsed());
    }

    @Test
    void anUnreadableRecordIsTreatedAsNoGrantRatherThanAnError() {
        when(resolver.getResource(anyString())).thenThrow(new IllegalStateException("repo down"));

        assertNull(service.active("alice"));
    }

    @Test
    void aRecordWithoutAStoredIdDoesNotInventOne() {
        store();
        storedRecord(ElevationServiceImpl.nodeName("alice"), "alice",
                Date.from(Instant.now().plusSeconds(600)), null);
        data.get(STORE + "/" + ElevationServiceImpl.nodeName("alice")).remove("id");

        ElevationService.State state = service.active("alice");

        assertNotNull(state);
        assertNull(state.id(), "there is no pre-upgrade fallback that derives an id from grantedAt");
    }

    @Test
    void lapsedForReturnsOnlyTheRequestedUsersLapsedGrant() {
        store();
        Instant now = Instant.now();
        storedRecord(ElevationServiceImpl.nodeName("alice"), "alice",
                Date.from(now.minusSeconds(60)), null);
        storedRecord(ElevationServiceImpl.nodeName("bob"), "bob",
                Date.from(now.plusSeconds(600)), null);
        storedRecord(ElevationServiceImpl.nodeName("carol"), "carol",
                Date.from(now.plusSeconds(600)), Date.from(now.minusSeconds(30)));

        ElevationService.State alice = service.lapsedFor("alice");

        assertNotNull(alice);
        assertEquals("alice", alice.userId());
        assertEquals("grant-1", alice.id());
        assertNull(service.lapsedFor("bob"), "a live grant is not lapsed");
        assertNull(service.lapsedFor("carol"), "a revoked grant is not a lapse");
        assertNull(service.lapsedFor("nobody"));
        assertNull(service.lapsedFor(null));
        assertNull(service.lapsedFor(" "));
    }

    @Test
    void lapsedForTreatsAnUnreadableRecordAsNoLapse() {
        store();
        when(resolver.getResource(anyString())).thenThrow(new IllegalStateException("repo down"));

        assertNull(service.lapsedFor("alice"));
    }

    // --- fixtures -------------------------------------------------------------------------------

    /** Creates the container node the records live under, as repoinit does. */
    private Resource store() {
        Resource store = node(STORE, Map.of("jcr:primaryType", "sling:Folder"));
        when(store.getChildren()).thenAnswer(invocation -> childrenOf());
        return store;
    }

    /** Writes one record where the implementation would find it. */
    private Resource storedRecord(String name, String userId, Date expiresAt, Date revokedAt) {
        String path = STORE + "/" + name;
        if (!nodes.containsKey(STORE)) {
            store();
        }
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("jcr:primaryType", "nt:unstructured");
        if (userId != null) {
            properties.put("userId", userId);
        }
        if (expiresAt != null) {
            properties.put("expiresAt", expiresAt);
        }
        if (revokedAt != null) {
            properties.put("revokedAt", revokedAt);
        }
        properties.put("grantedAt", Date.from(Instant.now().minusSeconds(30)));
        properties.put("id", "grant-1");
        return node(path, properties);
    }

    private List<Resource> childrenOf() {
        String prefix = STORE + "/";
        return nodes.entrySet().stream()
                .filter(entry -> entry.getKey().startsWith(prefix))
                .map(Map.Entry::getValue)
                .toList();
    }

    private int grantedMinutes(String userId, int requested) {
        service.grant(userId, "r", null, requested);
        Map<String, Object> written = data.get(STORE + "/" + ElevationServiceImpl.nodeName(userId));
        return ((Long) written.get("minutes")).intValue();
    }

    /**
     * A resource backed by a real property map, so a read sees what a write just wrote.
     */
    private Resource node(String path, Map<String, Object> properties) {
        Map<String, Object> backing = new LinkedHashMap<>(properties);
        data.put(path, backing);
        ModifiableValueMap values = mock(ModifiableValueMap.class);
        when(values.get(anyString(), any(Class.class))).thenAnswer(invocation -> {
            Object value = backing.get((String) invocation.getArgument(0));
            Class<?> type = invocation.getArgument(1);
            return type.isInstance(value) ? value : null;
        });
        when(values.keySet()).thenAnswer(invocation -> new LinkedHashSet<>(backing.keySet()));
        when(values.put(anyString(), any()))
                .thenAnswer(invocation -> backing.put(invocation.getArgument(0), invocation.getArgument(1)));
        doAnswer(invocation -> {
            Map<String, Object> written = invocation.getArgument(0);
            backing.putAll(written);
            return null;
        }).when(values).putAll(any());
        when(values.remove(anyString()))
                .thenAnswer(invocation -> backing.remove((String) invocation.getArgument(0)));
        Resource node = mock(Resource.class);
        when(node.getPath()).thenReturn(path);
        when(node.getValueMap()).thenReturn(values);
        when(node.adaptTo(ModifiableValueMap.class)).thenReturn(values);
        nodes.put(path, node);
        return node;
    }

    private void set(String field, Object value) throws Exception {
        Field declared = ElevationServiceImpl.class.getDeclaredField(field);
        declared.setAccessible(true);
        declared.set(service, value);
    }
}

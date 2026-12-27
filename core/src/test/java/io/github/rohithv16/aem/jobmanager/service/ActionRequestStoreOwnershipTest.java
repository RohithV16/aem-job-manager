package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.service.impl.ActionRequestStoreImpl;
import io.github.rohithv16.aem.jobmanager.service.impl.ClaimService;
import io.wcm.testing.mock.aem.junit5.AemContext;
import io.wcm.testing.mock.aem.junit5.AemContextExtension;
import org.apache.sling.api.resource.ModifiableValueMap;
import org.apache.sling.api.resource.Resource;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.lang.reflect.Field;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;


/**
 * claim ownership, stale reclaim CAS and the single-commit applied marker +
 * response write.
 */
@ExtendWith(AemContextExtension.class)
@SuppressWarnings("unchecked")
class ActionRequestStoreOwnershipTest {

    private static final String ID = "6f1e0c64-2f3e-4c62-9d6a-8a1f0f0e1234";
    private static final String PATH = ActionRequestStore.BASE_PATH + "/" + ID;

    private final AemContext context = new AemContext();
    private ActionRequestStoreImpl store;
    private ResourceResolver resolver;

    @BeforeEach
    void setUp() throws Exception {
        context.create().resource("/var", "jcr:primaryType", "sling:Folder");
        context.create().resource("/var/aem-job-manager", "jcr:primaryType", "sling:Folder");
        context.create().resource(ActionRequestStore.BASE_PATH, "jcr:primaryType", "sling:Folder");
        resolver = context.resourceResolver();

        ResourceResolverFactory factory = mock(ResourceResolverFactory.class);
        when(factory.getServiceResourceResolver(any())).thenReturn(resolver);
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.writeSubservice()).thenReturn("write");

        store = new ActionRequestStoreImpl();
        set("resolverFactory", factory);
        set("settings", settings);
    }

    @Test
    void freshClaimStampsOwnerAndCombinedReadWriteCommitsMarkerAndResultTogether() {
        ActionRequestStoreImpl.ClaimAttempt first = store.claimAndReadApplied(
                ID, "fp", "REQUEUE", "admin", 1);
        assertTrue(first.claimed());
        assertNotNull(first.owner());
        assertTrue(first.applied().isEmpty());
        assertEquals(first.owner(), resolver.getResource(PATH)
                .getValueMap().get(ClaimService.KEY_CLAIM_OWNER, String.class));

        // A second concurrent claim of the live lease loses.
        assertFalse(store.claim(ID, "fp", "REQUEUE", "admin", 1));

        assertTrue(store.completeWithMarker(ID, first.owner(), "job-1", response()));
        Resource node = resolver.getResource(PATH);
        assertEquals(ActionRequestStore.STATUS_COMPLETED,
                node.getValueMap().get("status", String.class));
        assertEquals(Set.of("job-1"), Set.of(node.getValueMap().get(
                ActionRequestStoreImpl.APPLIED_PROPERTY, String[].class)));
        assertFalse(store.completeWithMarker(ID, first.owner(), "job-2", response()),
                "a completed claim cannot be reopened");
    }

    @Test
    void aLostOwnershipCannotBeCompletedByThePreviousClaimant() throws Exception {
        ActionRequestStoreImpl.ClaimAttempt first = store.claimAndReadApplied(
                ID, "fp", "STOP", "admin", 1);
        assertTrue(first.claimed());

        // Simulate another pod stealing the claim through a stale reclaim.
        Resource node = resolver.getResource(PATH);
        node.adaptTo(ModifiableValueMap.class).put(ClaimService.KEY_CLAIM_OWNER, "other-pod");
        resolver.commit();

        assertFalse(store.completeWithMarker(ID, first.owner(), "job-1", response()),
                "the loser of a CAS must not complete the winner's claim");
        assertTrue(store.renewLease(ID, "other-pod"));
        assertFalse(store.renewLease(ID, first.owner()));
    }

    @Test
    void staleReclaimKeepsAppliedMarkersAndTransfersOwnership() throws Exception {
        assertTrue(store.claim(ID, "fp", "REQUEUE", "admin", 1));
        Resource node = resolver.getResource(PATH);
        node.adaptTo(ModifiableValueMap.class).put("applied", new String[] {"job-1"});
        node.adaptTo(ModifiableValueMap.class).put(ClaimService.KEY_CLAIM_LEASE,
                System.currentTimeMillis() - ActionRequestStoreImpl.STALE_CLAIM_MS - 1_000L);
        resolver.commit();
        String previousOwner = node.getValueMap().get(ClaimService.KEY_CLAIM_OWNER, String.class);

        ActionRequestStoreImpl.ClaimAttempt reclaimed = store.claimAndReadApplied(
                ID, "fp", "REQUEUE", "admin", 1);

        assertTrue(reclaimed.claimed());
        assertNotNull(reclaimed.owner());
        assertTrue(reclaimed.hadPrior());
        assertEquals(Set.of("job-1"), reclaimed.applied());
        assertFalse(previousOwner.equals(reclaimed.owner()));
    }

    @Test
    void anIncompleteClaimWithoutMarkersIsNeverReclaimed() throws Exception {
        assertTrue(store.claim(ID, "fp", "REMOVE", "admin", 1));
        Resource node = resolver.getResource(PATH);
        node.adaptTo(ModifiableValueMap.class).put("status", ActionRequestStore.STATUS_INCOMPLETE);
        node.adaptTo(ModifiableValueMap.class).put("created",
                new Date(System.currentTimeMillis() - ActionRequestStoreImpl.STALE_CLAIM_MS - 1_000L));
        resolver.commit();

        assertFalse(store.claim(ID, "fp", "REMOVE", "admin", 1));
    }

    @Test
    void aStaleReclaimWhoseOwnerWasOverwrittenByAConcurrentWinnerReturnsFalse() throws Exception {
        assertTrue(store.claim(ID, "fp", "STOP", "admin", 1));
        Resource node = resolver.getResource(PATH);
        node.adaptTo(ModifiableValueMap.class).put(ClaimService.KEY_CLAIM_LEASE,
                System.currentTimeMillis() - ActionRequestStoreImpl.STALE_CLAIM_MS - 1_000L);
        resolver.commit();

        // The losing session sees its own local commit succeed, but on refresh another pod's
        // owner is visible. That loser must not execute the action.
        ResourceResolver raced = mock(ResourceResolver.class);
        Resource refreshed = mock(Resource.class);
        org.apache.sling.api.resource.ValueMap values =
                mock(org.apache.sling.api.resource.ValueMap.class);
        when(raced.getResource(PATH)).thenReturn(refreshed);
        when(refreshed.getValueMap()).thenReturn(values);
        when(values.get("status", ActionRequestStore.STATUS_IN_PROGRESS))
                .thenReturn(ActionRequestStore.STATUS_IN_PROGRESS);
        when(values.get(ClaimService.KEY_CLAIM_LEASE))
                .thenReturn(System.currentTimeMillis() - ActionRequestStoreImpl.STALE_CLAIM_MS - 1_000L);
        when(values.get(ClaimService.KEY_CLAIM_OWNER, String.class)).thenReturn("other-pod");
        when(refreshed.adaptTo(ModifiableValueMap.class))
                .thenReturn(mock(ModifiableValueMap.class));
        ResourceResolverFactory racingFactory = mock(ResourceResolverFactory.class);
        when(racingFactory.getServiceResourceResolver(any())).thenReturn(raced);
        set("resolverFactory", racingFactory);

        assertFalse(store.claim(ID, "fp", "STOP", "admin", 1),
                "the loser of a stale-owner CAS must not get a second execution");
    }

    @Test
    void ownerCheckedFailureUpdatesDoNotTouchAnotherClaimant() {
        ActionRequestStoreImpl.ClaimAttempt claim = store.claimAndReadApplied(
                ID, "fp", "STOP", "admin", 1);
        assertTrue(claim.claimed());

        assertFalse(store.markIncompleteOwned(ID, "other-pod"));
        assertEquals(ActionRequestStore.STATUS_IN_PROGRESS,
                resolver.getResource(PATH).getValueMap().get("status", String.class));
        store.abandonOwned(ID, "other-pod");
        assertNotNull(resolver.getResource(PATH), "another owner's claim must not be deleted");

        assertTrue(store.markIncompleteOwned(ID, claim.owner()));
        assertEquals(ActionRequestStore.STATUS_INCOMPLETE,
                resolver.getResource(PATH).getValueMap().get("status", String.class));
        store.abandonOwned(ID, claim.owner());
        assertNull(resolver.getResource(PATH));
    }

    @Test
    void markAppliedOwnedRefusesAStolenClaimAndWritesForTheOwner() {
        ActionRequestStoreImpl.ClaimAttempt claim = store.claimAndReadApplied(
                ID, "fp", "STOP", "admin", 1);
        assertTrue(claim.claimed());

        assertFalse(store.markAppliedOwned(ID, "job-1", "other-pod"));
        assertTrue(store.markAppliedOwned(ID, "job-1", claim.owner()));
        assertEquals(Set.of("job-1"), Set.of(resolver.getResource(PATH).getValueMap()
                .get(ActionRequestStoreImpl.APPLIED_PROPERTY, String[].class)));
    }

    private static JobDtos.ActionResponse response() {
        return new JobDtos.ActionResponse(
                List.of(new JobDtos.ActionOutcome("job-1", "STOP", "STOPPED", "stopped",
                        null, true, true, "OK", null, null, false)),
                true, "1 job updated.", new JobDtos.ActionSummary(1, 0, 0), false);
    }

    private void set(String field, Object value) throws Exception {
        Field declared = ActionRequestStoreImpl.class.getDeclaredField(field);
        declared.setAccessible(true);
        declared.set(store, value);
    }
}

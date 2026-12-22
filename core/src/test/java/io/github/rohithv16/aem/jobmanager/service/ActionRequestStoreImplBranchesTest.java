package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.service.impl.ActionRequestStoreImpl;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import org.apache.sling.api.resource.LoginException;
import org.apache.sling.api.resource.ModifiableValueMap;
import org.apache.sling.api.resource.PersistenceException;
import org.apache.sling.api.resource.Resource;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.apache.sling.api.resource.ValueMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.lang.reflect.Field;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The idempotency store's failure modes. Each one is load-bearing: a claim that silently succeeds
 * without a record, or a marker that is written twice, is how a batch gets executed twice.
 */
@SuppressWarnings("unchecked")
class ActionRequestStoreImplBranchesTest {

    private static final String ID = "6f1e0c64-2f3e-4c62-9d6a-8a1f0f0e1234";
    private static final String PATH = ActionRequestStore.BASE_PATH + "/" + ID;

    private ActionRequestStoreImpl store;
    private ResourceResolverFactory factory;
    private ResourceResolver resolver;

    @BeforeEach
    void setUp() throws Exception {
        resolver = mock(ResourceResolver.class);
        factory = mock(ResourceResolverFactory.class);
        when(factory.getServiceResourceResolver(any())).thenReturn(resolver);
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.writeSubservice()).thenReturn("write");

        store = new ActionRequestStoreImpl();
        set("resolverFactory", factory);
        set("settings", settings);
    }

    @Test
    void findReadsTheStoredStatusFingerprintAndResponse() {
        Resource node = mock(Resource.class);
        ValueMap values = mock(ValueMap.class);
        when(resolver.getResource(PATH)).thenReturn(node);
        when(node.getValueMap()).thenReturn(values);
        when(values.get("status", ActionRequestStore.STATUS_IN_PROGRESS))
                .thenReturn(ActionRequestStore.STATUS_COMPLETED);
        when(values.get("created", Date.class)).thenReturn(new Date(1234L));
        when(values.get("fingerprint", String.class)).thenReturn("fp");
        when(values.get("result", String.class)).thenReturn(
                "{\"results\":[],\"success\":true,\"message\":\"1 job updated.\",\"replayed\":false}");

        ActionRequestStore.Entry entry = store.find(ID);

        assertEquals(ActionRequestStore.STATUS_COMPLETED, entry.status());
        assertEquals("fp", entry.fingerprint());
        assertEquals(1234L, entry.created());
        assertEquals("1 job updated.", entry.response().message());
    }

    @Test
    void findDefaultsAMissingStatusAndTreatsAMissingCreatedAsTheEpoch() {
        Resource node = mock(Resource.class);
        ValueMap values = mock(ValueMap.class);
        when(resolver.getResource(PATH)).thenReturn(node);
        when(node.getValueMap()).thenReturn(values);
        when(values.get("status", ActionRequestStore.STATUS_IN_PROGRESS))
                .thenReturn(ActionRequestStore.STATUS_IN_PROGRESS);

        ActionRequestStore.Entry entry = store.find(ID);

        assertEquals(ActionRequestStore.STATUS_IN_PROGRESS, entry.status(),
                "a claim with no status is still an in-progress claim");
        assertEquals(0L, entry.created());
        assertNull(entry.response());
    }

    @Test
    void findNeverReplaysAnUnreadableResultAsIfItWereASuccess() {
        Resource node = mock(Resource.class);
        ValueMap values = mock(ValueMap.class);
        when(resolver.getResource(PATH)).thenReturn(node);
        when(node.getValueMap()).thenReturn(values);
        when(values.get("result", String.class)).thenReturn("{not json");

        ActionRequestStore.Entry entry = store.find(ID);

        assertNull(entry.response(), "an unreadable result is not a replayable success");
    }

    @Test
    void findReturnsNullWhenThereIsNoRecordOrNoResolver() throws Exception {
        assertNull(store.find(ID), "no node, no entry");

        when(factory.getServiceResourceResolver(any())).thenThrow(new LoginException("no mapping"));
        assertNull(store.find(ID), "no store, no entry");
    }

    @Test
    void findReturnsNullWhenTheReadThrows() {
        when(resolver.getResource(anyString())).thenThrow(new IllegalStateException("repo down"));

        assertNull(store.find(ID));
    }

    @Test
    void claimThrowsWhenThereIsNoServiceResolver() throws Exception {
        when(factory.getServiceResourceResolver(any())).thenThrow(new LoginException("no mapping"));

        assertThrows(IllegalStateException.class,
                () -> store.claim(ID, "fp", "STOP", "admin", 1),
                "without a store the batch would run unguarded, so the caller must be told");
    }

    @Test
    void aCompletedClaimIsNotClaimedAgain() throws Exception {
        existing(ActionRequestStore.STATUS_COMPLETED, new Date(), "fp");

        assertFalse(store.claim(ID, "fp", "STOP", "admin", 1));
        verify(resolver, never()).delete(any());
    }

    @Test
    void aLiveInProgressClaimIsNotStolen() throws Exception {
        existing(ActionRequestStore.STATUS_IN_PROGRESS, new Date(), "fp");

        assertFalse(store.claim(ID, "fp", "STOP", "admin", 1));
        verify(resolver, never()).delete(any());
    }

    @Test
    void aStaleClaimIsReclaimedInPlaceSoItsMarkersSurvive() throws Exception {
        Resource node = existing(ActionRequestStore.STATUS_IN_PROGRESS,
                new Date(System.currentTimeMillis() - ActionRequestStoreImpl.STALE_CLAIM_MS - 1_000L), "fp");
        ModifiableValueMap values = mock(ModifiableValueMap.class);
        when(node.adaptTo(ModifiableValueMap.class)).thenReturn(values);

        assertTrue(store.claim(ID, "fp", "STOP", "admin", 2));

        ArgumentCaptor<Map<String, Object>> written = ArgumentCaptor.forClass(Map.class);
        verify(values).putAll(written.capture());
        assertEquals(ActionRequestStore.STATUS_IN_PROGRESS, written.getValue().get("status"));
        assertEquals(2L, written.getValue().get("jobCount"));
        verify(resolver, never()).delete(any());
        verify(resolver).commit();
    }

    @Test
    void aClaimWithNoCreatedTimestampIsTreatedAsStale() {
        Resource node = existing(ActionRequestStore.STATUS_IN_PROGRESS, null, "fp");
        ModifiableValueMap adaptedMap = mock(ModifiableValueMap.class);
        when(node.adaptTo(ModifiableValueMap.class)).thenReturn(adaptedMap);

        assertTrue(store.claim(ID, "fp", "STOP", "admin", 1));
    }

    @Test
    void anIncompleteClaimIsReclaimableAtOnce() {
        Resource node = existing(ActionRequestStore.STATUS_INCOMPLETE, new Date(), "fp");
        when(node.getValueMap().get(ActionRequestStoreImpl.APPLIED_PROPERTY))
                .thenReturn(new String[] {"job-1"});
        ModifiableValueMap adaptedMap = mock(ModifiableValueMap.class);
        when(node.adaptTo(ModifiableValueMap.class)).thenReturn(adaptedMap);

        assertTrue(store.claim(ID, "fp", "STOP", "admin", 1),
                "INCOMPLETE with a marker means the retry must run now, not after a stale window");
    }

    @Test
    void anIncompleteClaimWithoutAppliedMarkersIsRefusedEvenWhenStale() {
        existing(ActionRequestStore.STATUS_INCOMPLETE,
                new Date(System.currentTimeMillis() - ActionRequestStoreImpl.STALE_CLAIM_MS - 1_000L),
                "fp");

        assertFalse(store.claim(ID, "fp", "STOP", "admin", 1),
                "a marker write that failed must never be reclaimed and re-executed");
    }

    @Test
    void aReusedIdWithADifferentFingerprintIsRefusedInsteadOfDroppingTheOldMarkers() throws Exception {
        existing(ActionRequestStore.STATUS_IN_PROGRESS,
                new Date(System.currentTimeMillis() - ActionRequestStoreImpl.STALE_CLAIM_MS - 1_000L),
                "other-fingerprint");

        assertFalse(store.claim(ID, "fp", "STOP", "admin", 1));
        verify(resolver, never()).delete(any());
        verify(resolver, never()).create(any(), any(), any());
    }

    @Test
    void aReclaimWhoseNodeIsNotModifiableIsRefusedRatherThanCrashing() {
        Resource node = existing(ActionRequestStore.STATUS_IN_PROGRESS,
                new Date(System.currentTimeMillis() - ActionRequestStoreImpl.STALE_CLAIM_MS - 1_000L), "fp");
        when(node.adaptTo(ModifiableValueMap.class)).thenReturn(null);

        assertFalse(store.claim(ID, "fp", "STOP", "admin", 1),
                "a claim that cannot be rewritten is not a claim this caller owns");
        verify(resolver).revert();
    }

    @Test
    void aBranchThatCannotBeCreatedAsksTheCallerToRefuseTheBatch() throws Exception {
        Resource varResource = mock(Resource.class);
        when(resolver.getResource("/var")).thenReturn(varResource);
        Resource root = mock(Resource.class);
        when(resolver.getResource("/var/aem-job-manager")).thenReturn(root);
        when(resolver.create(eq(root), eq("requests"), any()))
                .thenThrow(new PersistenceException("denied"));

        assertThrows(IllegalStateException.class,
                () -> store.claim(ID, "fp", "STOP", "admin", 1));
        verify(resolver).revert();
    }

    @Test
    void aMissingVarFolderIsAnOutageNotAFallback() {
        assertThrows(IllegalStateException.class,
                () -> store.claim(ID, "fp", "STOP", "admin", 1),
                "/var does not exist, so there is nowhere to write the claim");
    }

    @Test
    void aCreateRaceIsAConflictTheCallerReadsRatherThanACrash() throws Exception {
        Resource requests = mock(Resource.class);
        when(resolver.getResource(ActionRequestStore.BASE_PATH)).thenReturn(requests);
        when(resolver.create(eq(requests), eq(ID), any()))
                .thenThrow(new PersistenceException("already exists"));

        assertFalse(store.claim(ID, "fp", "STOP", "admin", 1));
        verify(resolver).revert();
    }

    @Test
    void aFreshClaimWritesStatusFingerprintActorAndCount() throws Exception {
        Resource requests = mock(Resource.class);
        when(resolver.getResource(ActionRequestStore.BASE_PATH)).thenReturn(requests);

        assertTrue(store.claim(ID, "fp", "STOP", "admin", 3));

        ArgumentCaptor<Map<String, Object>> written = ArgumentCaptor.forClass(Map.class);
        verify(resolver).create(eq(requests), eq(ID), written.capture());
        assertEquals(ActionRequestStore.STATUS_IN_PROGRESS, written.getValue().get("status"));
        assertEquals("fp", written.getValue().get("fingerprint"));
        assertEquals("STOP", written.getValue().get("action"));
        assertEquals("admin", written.getValue().get("actor"));
        assertEquals(3L, written.getValue().get("jobCount"));
    }

    @Test
    void aRuntimeFailurePropagatesAfterTheSessionIsReverted() {
        when(resolver.getResource(anyString())).thenThrow(new IllegalStateException("repo down"));

        assertThrows(IllegalStateException.class, () -> store.claim(ID, "fp", "STOP", "admin", 1));
        verify(resolver).revert();
    }

    @Test
    void appliedReadsArraysCollectionsAndScalars() {
        Resource node = mock(Resource.class);
        ValueMap values = mock(ValueMap.class);
        when(resolver.getResource(PATH)).thenReturn(node);
        when(node.getValueMap()).thenReturn(values);

        when(values.get(ActionRequestStoreImpl.APPLIED_PROPERTY)).thenReturn(new String[] {"a", "b"});
        assertEquals(Set.of("a", "b"), store.applied(ID));

        when(values.get(ActionRequestStoreImpl.APPLIED_PROPERTY)).thenReturn(List.of("c", "c", "d"));
        assertEquals(Set.of("c", "d"), store.applied(ID), "the markers are a set");

        when(values.get(ActionRequestStoreImpl.APPLIED_PROPERTY)).thenReturn("e");
        assertEquals(Set.of("e"), store.applied(ID));

        when(values.get(ActionRequestStoreImpl.APPLIED_PROPERTY)).thenReturn("  ");
        assertEquals(Set.of(), store.applied(ID), "a blank scalar is not a job id");

        when(values.get(ActionRequestStoreImpl.APPLIED_PROPERTY)).thenReturn(42);
        assertEquals(Set.of(), store.applied(ID), "an unexpected shape yields nothing, not a crash");
    }

    @Test
    void appliedIsEmptyWithoutANodeButFailsClosedOnAReadErrorOrMissingResolver() throws Exception {
        assertEquals(Set.of(), store.applied(ID));

        when(resolver.getResource(anyString())).thenThrow(new IllegalStateException("repo down"));
        assertThrows(IllegalStateException.class, () -> store.applied(ID),
                "an unreadable marker set must not be mistaken for an empty one");

        when(factory.getServiceResourceResolver(any())).thenThrow(new LoginException("no mapping"));
        assertThrows(IllegalStateException.class, () -> store.applied(ID),
                "a missing store must not let a retry re-execute the whole batch");
    }

    @Test
    void markAppliedAppendsOnlyNewIdsAndSkipsBlankOnes() throws Exception {
        Resource node = mock(Resource.class);
        ValueMap values = mock(ValueMap.class);
        ModifiableValueMap writable = mock(ModifiableValueMap.class);
        when(resolver.getResource(PATH)).thenReturn(node);
        when(node.getValueMap()).thenReturn(values);
        when(node.adaptTo(ModifiableValueMap.class)).thenReturn(writable);
        when(values.get(ActionRequestStoreImpl.APPLIED_PROPERTY)).thenReturn(new String[] {"done"});

        assertTrue(store.markApplied(ID, " "));
        verify(writable, never()).putAll(any());

        assertTrue(store.markApplied(ID, "done"));
        verify(writable, never()).putAll(any());

        assertTrue(store.markApplied(ID, "new"));
        ArgumentCaptor<Map<String, Object>> written = ArgumentCaptor.forClass(Map.class);
        verify(writable).putAll(written.capture());
        assertEquals(Set.of("done", "new"),
                Set.of((String[]) written.getValue().get(ActionRequestStoreImpl.APPLIED_PROPERTY)));
        verify(resolver).commit();
    }

    @Test
    void markAppliedReportsFalseWhenThereIsNoNodeOrResolver() throws Exception {
        assertFalse(store.markApplied(ID, "job-1"));
        verify(resolver, never()).commit();

        when(factory.getServiceResourceResolver(any())).thenThrow(new LoginException("no mapping"));
        assertFalse(store.markApplied(ID, "job-1"));
    }

    @Test
    void aMarkerThatCannotBeWrittenIsRevertedLoggedAndReportsFalse() {
        Resource node = mock(Resource.class);
        when(resolver.getResource(PATH)).thenReturn(node);
        ValueMap valueMap = mock(ValueMap.class);
        when(node.getValueMap()).thenReturn(valueMap);
        when(node.adaptTo(ModifiableValueMap.class)).thenThrow(new IllegalStateException("read only"));

        assertFalse(store.markApplied(ID, "job-1"));

        verify(resolver).revert();
    }

    @Test
    void completeWritesStatusResultAndTimestamp() throws Exception {
        Resource node = mock(Resource.class);
        ModifiableValueMap writable = mock(ModifiableValueMap.class);
        when(resolver.getResource(PATH)).thenReturn(node);
        when(node.adaptTo(ModifiableValueMap.class)).thenReturn(writable);

        assertTrue(store.complete(ID, response()));

        ArgumentCaptor<Map<String, Object>> written = ArgumentCaptor.forClass(Map.class);
        verify(writable).putAll(written.capture());
        assertEquals(ActionRequestStore.STATUS_COMPLETED, written.getValue().get("status"));
        assertTrue(written.getValue().get("result").toString().contains("1 job updated."));
        verify(resolver).commit();
    }

    @Test
    void completeReturnsFalseWithoutANodeOrAResolver() throws Exception {
        assertFalse(store.complete(ID, response()));

        when(factory.getServiceResourceResolver(any())).thenThrow(new LoginException("no mapping"));
        assertFalse(store.complete(ID, response()));
    }

    @Test
    void markIncompleteKeepsTheClaimAndItsMarkers() throws Exception {
        Resource node = mock(Resource.class);
        ModifiableValueMap writable = mock(ModifiableValueMap.class);
        when(resolver.getResource(PATH)).thenReturn(node);
        when(node.adaptTo(ModifiableValueMap.class)).thenReturn(writable);

        assertTrue(store.markIncomplete(ID));

        ArgumentCaptor<Map<String, Object>> written = ArgumentCaptor.forClass(Map.class);
        verify(writable).putAll(written.capture());
        assertEquals(ActionRequestStore.STATUS_INCOMPLETE, written.getValue().get("status"));
        assertTrue(written.getValue().containsKey("incompleteAt"));
        verify(resolver, never()).delete(any());
    }

    @Test
    void markIncompleteReturnsFalseWhenTheNodeIsGoneOrTheWriteFails() throws Exception {
        assertFalse(store.markIncomplete(ID));

        Resource node = mock(Resource.class);
        when(resolver.getResource(PATH)).thenReturn(node);
        when(node.adaptTo(ModifiableValueMap.class)).thenReturn(null);
        assertFalse(store.markIncomplete(ID));
        verify(resolver).revert();

        when(factory.getServiceResourceResolver(any())).thenThrow(new LoginException("no mapping"));
        assertFalse(store.markIncomplete(ID));
    }

    @Test
    void abandonDeletesTheClaimAndToleratesAMissingNode() throws Exception {
        Resource node = mock(Resource.class);
        when(resolver.getResource(PATH)).thenReturn(node);
        store.abandon(ID);
        verify(resolver).delete(node);
        verify(resolver).commit();

        ResourceResolver empty = mock(ResourceResolver.class);
        when(factory.getServiceResourceResolver(any())).thenReturn(empty);
        store.abandon(ID);
        verify(empty, never()).delete(any());
    }

    @Test
    void abandonSwallowsAFailedDeleteButReverts() throws Exception {
        Resource node = mock(Resource.class);
        when(resolver.getResource(PATH)).thenReturn(node);
        doThrow(new PersistenceException("locked")).when(resolver).delete(node);

        store.abandon(ID);

        verify(resolver).revert();
    }

    @Test
    void abandonDoesNothingWithoutAResolver() throws Exception {
        when(factory.getServiceResourceResolver(any())).thenThrow(new LoginException("no mapping"));

        store.abandon(ID);
        verify(resolver, never()).commit();
    }

    // --- fixtures -------------------------------------------------------------------------------

    private Resource existing(String status, Date created, String fingerprint) {
        Resource node = mock(Resource.class);
        ValueMap values = mock(ValueMap.class);
        when(resolver.getResource(PATH)).thenReturn(node);
        when(node.getValueMap()).thenReturn(values);
        when(values.get("status", ActionRequestStore.STATUS_IN_PROGRESS)).thenReturn(status);
        when(values.get("created", Date.class)).thenReturn(created);
        when(values.get("fingerprint", String.class)).thenReturn(fingerprint);
        return node;
    }

    private static JobDtos.ActionResponse response() {
        return new JobDtos.ActionResponse(List.of(), true, "1 job updated.",
                new JobDtos.ActionSummary(1, 0, 0), false);
    }

    private void set(String field, Object value) throws Exception {
        Field declared = ActionRequestStoreImpl.class.getDeclaredField(field);
        declared.setAccessible(true);
        declared.set(store, value);
    }
}

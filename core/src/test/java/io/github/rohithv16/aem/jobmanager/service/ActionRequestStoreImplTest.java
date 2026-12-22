package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.service.impl.ActionRequestStoreImpl;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import org.apache.sling.api.resource.ModifiableValueMap;
import org.apache.sling.api.resource.PersistenceException;
import org.apache.sling.api.resource.Resource;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * C1 + H1: the request store must fail loudly rather than pretend a result was stored, and it must
 * write the claim under {@code /var/aem-job-manager/requests} even when that folder is missing.
 */
@SuppressWarnings("unchecked")
class ActionRequestStoreImplTest {

    private ActionRequestStoreImpl store;
    private ResourceResolver resolver;

    @BeforeEach
    void setUp() throws Exception {
        resolver = mock(ResourceResolver.class);
        ResourceResolverFactory factory = mock(ResourceResolverFactory.class);
        when(factory.getServiceResourceResolver(any())).thenReturn(resolver);
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.writeSubservice()).thenReturn("test-service");

        store = new ActionRequestStoreImpl();
        set(store, "resolverFactory", factory);
        set(store, "settings", settings);
    }

    @Test
    void completeReturnsFalseWhenTheCommitFails() throws Exception {
        Resource node = mock(Resource.class);
        when(resolver.getResource(ActionRequestStore.BASE_PATH + "/abc")).thenReturn(node);
        ModifiableValueMap adaptedMap = mock(ModifiableValueMap.class);
        when(node.adaptTo(ModifiableValueMap.class)).thenReturn(adaptedMap);
        doThrow(new PersistenceException("commit failed")).when(resolver).commit();

        boolean stored = store.complete("abc", response());

        assertFalse(stored, "complete() must report the failure the caller has to act on");
        verify(resolver).revert();
    }

    @Test
    void completeReturnsTrueWhenTheResultIsPersisted() {
        Resource node = mock(Resource.class);
        when(resolver.getResource(ActionRequestStore.BASE_PATH + "/abc")).thenReturn(node);
        ModifiableValueMap adaptedMap = mock(ModifiableValueMap.class);
        when(node.adaptTo(ModifiableValueMap.class)).thenReturn(adaptedMap);

        assertTrue(store.complete("abc", response()));
    }

    @Test
    void completeReturnsFalseWhenTheClaimNodeIsGone() {
        assertFalse(store.complete("abc", response()),
                "a vanished claim is not a stored result");
    }

    @Test
    void claimCreatesTheWholePathDownToTheRequestsFolder() throws Exception {
        Resource varResource = mock(Resource.class);
        Resource root = mock(Resource.class);
        Resource requests = mock(Resource.class);
        Resource created = mock(Resource.class);
        when(resolver.getResource("/var")).thenReturn(varResource);
        when(resolver.create(eq(varResource), eq("aem-job-manager"), any())).thenReturn(root);
        when(resolver.create(eq(root), eq("requests"), any())).thenReturn(requests);
        when(resolver.create(eq(requests), eq("6f1e0c64-2f3e-4c62-9d6a-8a1f0f0e1234"), any()))
                .thenReturn(created);

        boolean claimed = store.claim("6f1e0c64-2f3e-4c62-9d6a-8a1f0f0e1234", "fp", "STOP", "admin", 1);

        assertTrue(claimed);
        ArgumentCaptor<Map<String, Object>> properties = ArgumentCaptor.forClass(Map.class);
        verify(resolver).create(eq(varResource), eq("aem-job-manager"), properties.capture());
        verify(resolver).create(eq(root), eq("requests"), any());
        verify(resolver).create(eq(requests), eq("6f1e0c64-2f3e-4c62-9d6a-8a1f0f0e1234"),
                any());
        assertTrue(properties.getValue().containsKey("jcr:primaryType"));
    }

    @Test
    void claimThrowsWhenTheRequestsFolderCannotBeCreated() throws Exception {
        Resource varResource = mock(Resource.class);
        when(resolver.getResource("/var")).thenReturn(varResource);
        when(resolver.create(eq(varResource), eq("aem-job-manager"), any()))
                .thenThrow(new PersistenceException("denied"));

        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> store.claim("6f1e0c64-2f3e-4c62-9d6a-8a1f0f0e1234", "fp", "STOP", "admin", 1),
                "a store that cannot be created is an outage, not a conflict");
        verify(resolver).revert();
    }

    // --- retention ------------------------------------------------------------------------------

    @Test
    void purgeOlderThanDeletesOnlyStampedRecordsPastTheWindow() throws Exception {
        Resource base = mock(Resource.class);
        when(resolver.getResource(ActionRequestStore.BASE_PATH)).thenReturn(base);

        long now = System.currentTimeMillis();
        String expiredPath = ActionRequestStore.BASE_PATH + "/expired";
        Resource expired = recorded(expiredPath, "COMPLETED",
                new java.util.Date(now - 2 * 3_600_000L));
        Resource fresh = recorded(ActionRequestStore.BASE_PATH + "/fresh", "COMPLETED",
                new java.util.Date(now - 60_000L));
        Resource noStamp = recorded(ActionRequestStore.BASE_PATH + "/nostamp", "COMPLETED", null);
        Resource foreign = mock(Resource.class);
        org.apache.sling.api.resource.ValueMap valueMap = mock(org.apache.sling.api.resource.ValueMap.class);
        when(foreign.getValueMap()).thenReturn(valueMap);
        when(base.getChildren()).thenReturn(List.of(expired, fresh, noStamp, foreign));
        when(resolver.getResource(expiredPath)).thenReturn(expired);

        assertEquals(1, store.purgeOlderThan(3_600_000L), "only the stamped, expired record goes");
        verify(resolver).delete(expired);
        verify(resolver, never()).delete(fresh);
        verify(resolver, never()).delete(noStamp);
        verify(resolver, never()).delete(foreign);
        verify(resolver).commit();
    }

    @Test
    void purgeOlderThanOnAMissingStoreRemovesNothingAndWritesNothing() throws Exception {
        assertEquals(0, store.purgeOlderThan(3_600_000L));
        verify(resolver, never()).commit();
    }

    @Test
    void purgeOlderThanRevertsAndFailsLoudlyWhenADeleteFails() throws Exception {
        Resource base = mock(Resource.class);
        when(resolver.getResource(ActionRequestStore.BASE_PATH)).thenReturn(base);
        String expiredPath = ActionRequestStore.BASE_PATH + "/expired";
        Resource expired = recorded(expiredPath, "COMPLETED",
                new java.util.Date(System.currentTimeMillis() - 2 * 3_600_000L));
        when(base.getChildren()).thenReturn(List.of(expired));
        when(resolver.getResource(expiredPath)).thenReturn(expired);
        doThrow(new PersistenceException("denied")).when(resolver).delete(expired);

        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> store.purgeOlderThan(3_600_000L),
                "a failed retention sweep must reach the caller as an error");
        verify(resolver).revert();
        verify(resolver, never()).commit();
    }

    @Test
    void purgeOlderThanFailsLoudlyWhenTheResolverIsUnavailable() throws Exception {
        ResourceResolverFactory factory = mock(ResourceResolverFactory.class);
        when(factory.getServiceResourceResolver(any()))
                .thenThrow(new org.apache.sling.api.resource.LoginException("no mapping"));
        set(store, "resolverFactory", factory);

        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> store.purgeOlderThan(3_600_000L));
    }

    @Test
    void purgeOlderThanSweepsRedriveRequestRecordsToo() throws Exception {
        Resource redriveBase = mock(Resource.class);
        String redrivePath = io.github.rohithv16.aem.jobmanager.config.AemRepositoryPaths.REDRIVE_REQUESTS_PATH;
        when(resolver.getResource(redrivePath)).thenReturn(redriveBase);
        String expiredPath = redrivePath + "/expired-redrive";
        Resource expired = recorded(expiredPath, "COMPLETED",
                new java.util.Date(System.currentTimeMillis() - 2 * 3_600_000L));
        when(redriveBase.getChildren()).thenReturn(List.of(expired));
        when(resolver.getResource(expiredPath)).thenReturn(expired);

        assertEquals(1, store.purgeOlderThan(3_600_000L));
        verify(resolver).delete(expired);
        verify(resolver).commit();
    }

    private static Resource recorded(String path, String status, java.util.Date created) {
        Resource node = mock(Resource.class);
        when(node.getPath()).thenReturn(path);
        org.apache.sling.api.resource.ValueMap values =
                mock(org.apache.sling.api.resource.ValueMap.class);
        when(node.getValueMap()).thenReturn(values);
        when(values.containsKey("status")).thenReturn(true);
        when(values.get("status", String.class)).thenReturn(status);
        if (created != null) {
            when(values.get("created", java.util.Date.class)).thenReturn(created);
        }
        return node;
    }

    private static JobDtos.ActionResponse response() {
        return new JobDtos.ActionResponse(List.of(), true, "1 job updated.",
                new JobDtos.ActionSummary(1, 0, 0), false);
    }

    private static void set(Object target, String field, Object value) throws Exception {
        Field declared = target.getClass().getDeclaredField(field);
        declared.setAccessible(true);
        declared.set(target, value);
    }
}

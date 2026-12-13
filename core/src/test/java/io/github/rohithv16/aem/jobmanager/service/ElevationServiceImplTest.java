package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.security.ElevationService;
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
import java.time.Instant;
import java.util.Date;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Break-glass elevation: the grant, the lapse and the revocation. The record is the only thing that
 * makes writes possible, so every path that cannot read it must answer "no grant" rather than
 * throwing - except a grant that cannot be written, which must be loud.
 */
class ElevationServiceImplTest {

    private ElevationServiceImpl service;
    private ResourceResolverFactory factory;
    private ResourceResolver resolver;
    private JobManagerSettings settings;

    @BeforeEach
    void setUp() throws Exception {
        resolver = mock(ResourceResolver.class);
        factory = mock(ResourceResolverFactory.class);
        when(factory.getServiceResourceResolver(any())).thenReturn(resolver);
        settings = mock(JobManagerSettings.class);
        when(settings.writeSubservice()).thenReturn("write");
        when(settings.maxElevationMinutes()).thenReturn(120);

        service = new ElevationServiceImpl();
        set("resolverFactory", factory);
        set("settings", settings);
    }

    @Test
    void noRecordMeansNoGrant() {
        assertNull(service.active());
        assertNull(service.expireIfDue());
        assertFalse(service.revoke("admin"));
    }

    @Test
    void anUnreadableStoreMeansNoGrantAndNoRevocation() throws Exception {
        when(factory.getServiceResourceResolver(any())).thenThrow(new LoginException("no mapping"));

        assertNull(service.active());
        assertNull(service.expireIfDue());
        assertFalse(service.revoke("admin"));
    }

    @Test
    void aLiveRecordIsTheActiveGrantAndIsCachedForTheNextRead() {
        Date expires = Date.from(Instant.now().plusSeconds(600));
        recordNode(expires, null);

        ElevationService.State state = service.active();

        assertNotNull(state);
        assertEquals("admin", state.actor());
        assertTrue(state.active());
        service.active();
        try {
            verify(factory, times(1)).getServiceResourceResolver(any());
        } catch (LoginException exception) {
            throw new AssertionError(exception);
        }
    }

    @Test
    void aLapsedOrRevokedRecordIsNotAGrantEvenWhenCached() {
        recordNode(Date.from(Instant.now().minusSeconds(60)), null);
        assertNull(service.active(), "an expired record must not permit writes");
        assertNull(service.active(), "and the cached copy must not either");
    }

    @Test
    void aRevokedRecordIsNotAGrant() {
        recordNode(Date.from(Instant.now().plusSeconds(600)), Date.from(Instant.now()));

        assertNull(service.active());
    }

    @Test
    void aRecordWithoutAnExpiryIsNotAGrant() {
        ValueMap values = mock(ValueMap.class);
        Resource node = mock(Resource.class);
        when(node.getValueMap()).thenReturn(values);
        when(resolver.getResource(ElevationService.BASE_PATH)).thenReturn(node);

        assertNull(service.active(), "a record with no expiry cannot be time-boxed, so it is not a grant");
    }

    @Test
    void grantBoundsTheMinutesToTheInterfaceAndTheConfiguration() {
        when(settings.maxElevationMinutes()).thenReturn(30);
        Resource node = mock(Resource.class);
        ModifiableValueMap values = mock(ModifiableValueMap.class);
        when(resolver.getResource(ElevationService.BASE_PATH)).thenReturn(node);
        when(node.adaptTo(ModifiableValueMap.class)).thenReturn(values);

        assertEquals(5, grantedMinutes(1), "below the floor clamps up");
        assertEquals(30, grantedMinutes(10_000), "above the configuration clamps down");
    }

    @Test
    void grantWritesEveryFieldAndClearsAPreviousRevocation() throws Exception {
        Resource node = mock(Resource.class);
        ModifiableValueMap values = mock(ModifiableValueMap.class);
        when(resolver.getResource(ElevationService.BASE_PATH)).thenReturn(node);
        when(node.adaptTo(ModifiableValueMap.class)).thenReturn(values);

        ElevationService.State state = service.grant("admin", "incident", "TICKET-1", 15);

        ArgumentCaptor<Map<String, Object>> written = ArgumentCaptor.captor();
        verify(values).putAll(written.capture());
        assertEquals("admin", written.getValue().get("actor"));
        assertEquals("incident", written.getValue().get("reason"));
        assertEquals("TICKET-1", written.getValue().get("ticket"));
        assertEquals(15L, written.getValue().get("minutes"));
        assertTrue(written.getValue().containsKey("id"));
        verify(values).remove("revokedAt");
        verify(resolver).commit();
        assertNotNull(state.id());
        assertTrue(state.active());
        assertNotNull(service.active(), "a fresh grant is immediately live, without a re-read");
    }

    @Test
    void grantDefaultsMissingFieldsToEmptyStrings() {
        Resource node = mock(Resource.class);
        ModifiableValueMap values = mock(ModifiableValueMap.class);
        when(resolver.getResource(ElevationService.BASE_PATH)).thenReturn(node);
        when(node.adaptTo(ModifiableValueMap.class)).thenReturn(values);

        ElevationService.State state = service.grant(null, null, null, 10);

        ArgumentCaptor<Map<String, Object>> written = ArgumentCaptor.captor();
        verify(values).putAll(written.capture());
        assertEquals("", written.getValue().get("actor"), "a missing actor is recorded as empty");
        assertEquals("", written.getValue().get("reason"));
        assertEquals("", written.getValue().get("ticket"));
        assertTrue(state.active());
    }

    @Test
    void grantCreatesTheRecordWhenItDoesNotExistYet() throws Exception {
        Resource parent = mock(Resource.class);
        when(resolver.getResource(ElevationService.BASE_PATH)).thenReturn(null);
        when(resolver.getResource("/var/aem-job-manager")).thenReturn(parent);

        service.grant("admin", "incident", null, 5);

        verify(resolver).create(eq(parent), eq("elevation"), any());
        verify(resolver).commit();
    }

    @Test
    void grantFailsLoudlyWhenThereIsNoParentOrNoStore() throws Exception {
        when(resolver.getResource(ElevationService.BASE_PATH)).thenReturn(null);
        when(resolver.getResource("/var/aem-job-manager")).thenReturn(null);

        assertThrows(IllegalStateException.class, () -> service.grant("admin", "r", null, 5));

        when(factory.getServiceResourceResolver(any())).thenThrow(new LoginException("no mapping"));
        assertThrows(IllegalStateException.class, () -> service.grant("admin", "r", null, 5),
                "a grant that cannot be recorded must not look granted");
    }

    @Test
    void grantFailsWhenTheExistingRecordIsNotModifiable() {
        Resource node = mock(Resource.class);
        when(resolver.getResource(ElevationService.BASE_PATH)).thenReturn(node);
        when(node.adaptTo(ModifiableValueMap.class)).thenReturn(null);

        assertThrows(IllegalStateException.class, () -> service.grant("admin", "r", null, 5));
    }

    @Test
    void aCommitFailureRevertsAndRefusesTheGrant() throws Exception {
        Resource node = mock(Resource.class);
        when(resolver.getResource(ElevationService.BASE_PATH)).thenReturn(node);
        ModifiableValueMap values = mock(ModifiableValueMap.class);
        when(node.adaptTo(ModifiableValueMap.class)).thenReturn(values);
        doThrow(new PersistenceException("commit failed"))
                .when(resolver).commit();

        assertThrows(IllegalStateException.class, () -> service.grant("admin", "r", null, 5));
        verify(resolver).revert();
    }

    @Test
    void revokeMarksTheRecordAndDropsTheCachedGrant() throws Exception {
        Resource node = mock(Resource.class);
        ModifiableValueMap values = mock(ModifiableValueMap.class);
        when(resolver.getResource(ElevationService.BASE_PATH)).thenReturn(node);
        when(node.adaptTo(ModifiableValueMap.class)).thenReturn(values);

        assertTrue(service.revoke("operator"));

        verify(values).put("revokedBy", "operator");
        verify(values).put(eq("revokedAt"), any(Date.class));
        verify(resolver).commit();
    }

    @Test
    void revokeDefaultsTheActorAndRefusesAnUnmodifiableRecord() {
        Resource node = mock(Resource.class);
        ModifiableValueMap values = mock(ModifiableValueMap.class);
        when(resolver.getResource(ElevationService.BASE_PATH)).thenReturn(node);
        when(node.adaptTo(ModifiableValueMap.class)).thenReturn(values);

        assertTrue(service.revoke(null));
        verify(values).put("revokedBy", "");

        when(node.adaptTo(ModifiableValueMap.class)).thenReturn(null);
        assertFalse(service.revoke("admin"), "an unmodifiable record is not revoked");
    }

    @Test
    void aRevocationThatCannotBeCommittedIsReportedAsNotRevoked() throws Exception {
        Resource node = mock(Resource.class);
        when(resolver.getResource(ElevationService.BASE_PATH)).thenReturn(node);
        ModifiableValueMap values = mock(ModifiableValueMap.class);
        when(node.adaptTo(ModifiableValueMap.class)).thenReturn(values);
        doThrow(new PersistenceException("locked")).when(resolver).commit();

        assertFalse(service.revoke("admin"));
        verify(resolver).revert();
    }

    @Test
    void aRevokedRecordIsClearedSoTheNextGrantStartsClean() throws Exception {
        ModifiableValueMap values = mock(ModifiableValueMap.class);
        when(values.get("revokedAt", Date.class)).thenReturn(new Date());
        when(values.keySet()).thenReturn(new java.util.LinkedHashSet<>(
                java.util.List.of("jcr:primaryType", "id", "actor", "revokedAt", "expiresAt")));
        Resource node = mock(Resource.class);
        when(resolver.getResource(ElevationService.BASE_PATH)).thenReturn(node);
        when(node.getValueMap()).thenReturn(values);
        when(node.adaptTo(ModifiableValueMap.class)).thenReturn(values);

        assertNull(service.expireIfDue());

        verify(values).remove("id");
        verify(values).remove("revokedAt");
        verify(values).remove("expiresAt");
        verify(values, never()).remove("jcr:primaryType");
        verify(resolver).commit();
        // A delete needs jcr:removeChildNodes on /var/aem-job-manager, which the service users do
        // not have - that is why the expiry used to fail with OakAccess0000 on every tick.
        verify(resolver, never()).delete(any());
    }

    @Test
    void aRecordThatHasNotLapsedIsLeftAlone() throws Exception {
        ValueMap values = mock(ValueMap.class);
        Resource node = mock(Resource.class);
        when(resolver.getResource(ElevationService.BASE_PATH)).thenReturn(node);
        when(node.getValueMap()).thenReturn(values);
        when(values.get("expiresAt", Date.class)).thenReturn(Date.from(Instant.now().plusSeconds(600)));

        assertNull(service.expireIfDue());
        verify(resolver, never()).delete(any());
    }

    @Test
    void aLapsedRecordIsReturnedAndCleared() throws Exception {
        ModifiableValueMap values = mock(ModifiableValueMap.class);
        Resource node = mock(Resource.class);
        when(resolver.getResource(ElevationService.BASE_PATH)).thenReturn(node);
        when(node.getValueMap()).thenReturn(values);
        when(node.adaptTo(ModifiableValueMap.class)).thenReturn(values);
        when(values.keySet()).thenReturn(new java.util.LinkedHashSet<>(
                java.util.List.of("jcr:primaryType", "id", "actor", "expiresAt")));
        Date granted = Date.from(Instant.now().minusSeconds(3_600));
        when(values.get("expiresAt", Date.class)).thenReturn(Date.from(Instant.now().minusSeconds(60)));
        when(values.get("grantedAt", Date.class)).thenReturn(granted);
        when(values.get("id", String.class)).thenReturn("grant-1");
        when(values.get("actor", String.class)).thenReturn("admin");

        ElevationService.State lapsed = service.expireIfDue();

        assertNotNull(lapsed);
        assertEquals("grant-1", lapsed.id());
        assertEquals("admin", lapsed.actor());
        assertFalse(lapsed.active());
        verify(resolver).commit();
        verify(resolver, never()).delete(any());
    }

    @Test
    void aLapsedRecordWithoutAnIdFallsBackToTheGrantInstant() {
        ModifiableValueMap values = mock(ModifiableValueMap.class);
        Resource node = mock(Resource.class);
        when(resolver.getResource(ElevationService.BASE_PATH)).thenReturn(node);
        when(node.getValueMap()).thenReturn(values);
        when(node.adaptTo(ModifiableValueMap.class)).thenReturn(values);
        when(values.keySet()).thenReturn(new java.util.LinkedHashSet<>(java.util.List.of("expiresAt")));
        Date granted = Date.from(Instant.parse("2026-12-11T10:00:00Z"));
        when(values.get("expiresAt", Date.class)).thenReturn(Date.from(Instant.now().minusSeconds(60)));
        when(values.get("grantedAt", Date.class)).thenReturn(granted);

        ElevationService.State lapsed = service.expireIfDue();

        assertEquals(Long.toString(granted.getTime()), lapsed.id(),
                "an older record resolves to a stable id instead of an empty string");
    }

    @Test
    void aFailedExpiryRevertsAndReturnsNothing() throws Exception {
        ValueMap values = mock(ValueMap.class);
        Resource node = mock(Resource.class);
        when(resolver.getResource(ElevationService.BASE_PATH)).thenReturn(node);
        when(node.getValueMap()).thenReturn(values);
        when(values.get("expiresAt", Date.class)).thenReturn(Date.from(Instant.now().minusSeconds(60)));
        when(values.get("grantedAt", Date.class)).thenReturn(new Date());
        doThrow(new PersistenceException("locked")).when(resolver).commit();

        assertNull(service.expireIfDue());
        verify(resolver).revert();
    }

    @Test
    void anUnreadableRecordIsTreatedAsNoGrantRatherThanAnError() {
        when(resolver.getResource(anyString())).thenThrow(new IllegalStateException("repo down"));

        assertNull(service.active());
    }

    // --- fixtures -------------------------------------------------------------------------------

    private void recordNode(Date expiresAt, Date revokedAt) {
        ValueMap values = mock(ValueMap.class);
        Resource node = mock(Resource.class);
        when(resolver.getResource(ElevationService.BASE_PATH)).thenReturn(node);
        when(node.getValueMap()).thenReturn(values);
        when(values.get("expiresAt", Date.class)).thenReturn(expiresAt);
        when(values.get("revokedAt", Date.class)).thenReturn(revokedAt);
        when(values.get("grantedAt", Date.class)).thenReturn(Date.from(Instant.now().minusSeconds(30)));
        when(values.get("id", String.class)).thenReturn("grant-1");
        when(values.get("actor", String.class)).thenReturn("admin");
    }

    private int grantedMinutes(int requested) {
        Resource node = mock(Resource.class);
        ModifiableValueMap values = mock(ModifiableValueMap.class);
        when(resolver.getResource(ElevationService.BASE_PATH)).thenReturn(node);
        when(node.adaptTo(ModifiableValueMap.class)).thenReturn(values);
        service.grant("admin", "r", null, requested);
        ArgumentCaptor<Map<String, Object>> written = ArgumentCaptor.captor();
        verify(values, org.mockito.Mockito.atLeastOnce()).putAll(written.capture());
        return ((Long) written.getValue().get("minutes")).intValue();
    }

    private void set(String field, Object value) throws Exception {
        Field declared = ElevationServiceImpl.class.getDeclaredField(field);
        declared.setAccessible(true);
        declared.set(service, value);
    }
}

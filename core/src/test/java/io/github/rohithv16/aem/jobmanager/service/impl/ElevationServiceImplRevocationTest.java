package io.github.rohithv16.aem.jobmanager.service.impl;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.security.ElevationService;
import io.wcm.testing.mock.aem.junit5.AemContext;
import io.wcm.testing.mock.aem.junit5.AemContextExtension;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.lang.reflect.Field;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** cross-pod revocation is visible immediately and expiry boundaries are exact. */
@ExtendWith(AemContextExtension.class)
class ElevationServiceImplRevocationTest {

    private final AemContext context = new AemContext();
    private final AtomicReference<Instant> now = new AtomicReference<>(
            Instant.parse("2026-06-01T10:00:00Z"));

    private ElevationServiceImpl service;

    @BeforeEach
    void setUp() throws Exception {
        context.create().resource(ElevationService.BASE_PATH);
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.writeSubservice()).thenReturn("write");
        when(settings.maxElevationMinutes()).thenReturn(120);

        ResourceResolverFactory factory = mock(ResourceResolverFactory.class);
        when(factory.getServiceResourceResolver(any(Map.class)))
                .thenAnswer(invocation -> context.resourceResolver());

        service = new ElevationServiceImpl();
        field("resolverFactory", factory);
        field("settings", settings);
        service.clock(Clock.fixed(now.get(), ZoneOffset.UTC));
    }

    @Test
    void aRevocationCommittedByAnotherPodIsSeenOnTheNextActiveCall() throws Exception {
        ElevationService.State grant = service.grant("alice", "incident", null, 30);
        assertEquals(grant.id(), service.active("alice").id());

                // Simulate another pod revoking the same JCR record without touching this JVM's cache.
        context.resourceResolver().getResource(
                ElevationService.BASE_PATH + "/" + ElevationServiceImpl.nodeName("alice"));
        org.apache.sling.api.resource.ModifiableValueMap values = context.resourceResolver()
                .getResource(ElevationService.BASE_PATH + "/" + ElevationServiceImpl.nodeName("alice"))
                .adaptTo(org.apache.sling.api.resource.ModifiableValueMap.class);
        values.put("revokedAt", java.util.Date.from(now.get()));
        context.resourceResolver().commit();

        assertNull(service.active("alice"),
                "a cross-pod revocation must take effect on the next write gate, not after 2 s");
    }

    @Test
    void aGrantIsActiveOneMillisecondBeforeExpiryAndInactiveAtExpiry() {
        ElevationService.State grant = service.grant("alice", "incident", null, 5);
        Instant expiry = grant.expiresAt();
        assertNotNull(expiry);

        service.clock(Clock.fixed(expiry.minusMillis(1), ZoneOffset.UTC));
        assertNotNull(service.active("alice"), "one millisecond before expiry the grant is live");

        service.clock(Clock.fixed(expiry, ZoneOffset.UTC));
        assertNull(service.active("alice"), "at the exact expiry instant the grant is closed");

        service.clock(Clock.fixed(expiry.plusMillis(1), ZoneOffset.UTC));
        assertNull(service.active("alice"));
    }

    @Test
    void clearRevokedRemovesOnlyRevokedRecord() {
        service.grant("alice", "incident", null, 30);
        service.grant("bob", "incident", null, 30);
        service.revoke("alice");

        int cleared = service.clearRevoked();

        assertEquals(1, cleared);
        assertNull(service.active("alice"));
        assertNotNull(service.active("bob"));
    }

    @Test
    void clearRevokedRemovesAllRevokedRecordsAndKeepsActiveOnes() {
        service.grant("alice", "incident", null, 30);
        service.grant("bob", "incident", null, 30);
        service.grant("carol", "incident", null, 30);
        service.revoke("alice");
        service.revoke("carol");

        int cleared = service.clearRevoked();

        assertEquals(2, cleared);
        assertNull(service.active("alice"));
        assertNull(service.active("carol"));
        assertNotNull(service.active("bob"));
    }

    private void field(String name, Object value) throws Exception {
        Field handle = ElevationServiceImpl.class.getDeclaredField(name);
        handle.setAccessible(true);
        handle.set(service, value);
    }
}

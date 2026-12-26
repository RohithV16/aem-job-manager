package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.service.impl.ClaimService;
import io.wcm.testing.mock.aem.junit5.AemContext;
import io.wcm.testing.mock.aem.junit5.AemContextExtension;
import org.apache.sling.api.resource.ModifiableValueMap;
import org.apache.sling.api.resource.Resource;
import org.apache.sling.api.resource.ResourceResolver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.Date;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;


/**
 * Cluster-safe claim ownership: a fresh create is a CAS, a stale reclaim commits a fresh owner
 * and lease and then verifies them on re-read, and a heartbeat renews only the current owner's
 * lease.
 */
@ExtendWith(AemContextExtension.class)
@SuppressWarnings("unchecked")
class ClaimServiceTest {

    private final AemContext context = new AemContext();
    private ResourceResolver resolver;
    private static final String PATH = "/var/aem-job-manager/requests/claim-1";

    @BeforeEach
    void setUp() {
        context.create().resource("/var", "jcr:primaryType", "sling:Folder");
        context.create().resource("/var/aem-job-manager", "jcr:primaryType", "sling:Folder");
        context.create().resource("/var/aem-job-manager/requests", "jcr:primaryType", "sling:Folder");
        resolver = context.resourceResolver();
    }

    @Test
    void createStampsOwnerAndLeaseAndLeaseMillisFallsBackToCreatedForLegacyNodes() throws Exception {
        String owner = ClaimService.newOwner();
        assertTrue(ClaimService.create(resolver, PATH,
                () -> resolver.getResource("/var/aem-job-manager/requests"), "claim-1",
                Map.of("status", "IN_PROGRESS"), owner));

        Resource node = resolver.getResource(PATH);
        assertEquals(owner, node.getValueMap().get(ClaimService.KEY_CLAIM_OWNER, String.class));
        assertTrue(ClaimService.leaseMillis(node.getValueMap()) > 0);
        assertFalse(ClaimService.isStale(node.getValueMap(), 120_000L));
        assertTrue(ClaimService.isOwnedBy(node.getValueMap(), owner));

        Resource legacy = mock(Resource.class);
        org.apache.sling.api.resource.ValueMap values =
                mock(org.apache.sling.api.resource.ValueMap.class);
        when(legacy.getValueMap()).thenReturn(values);
        when(values.get(ClaimService.KEY_CLAIM_LEASE)).thenReturn(null);
        when(values.get("created", Date.class))
                .thenReturn(new Date(System.currentTimeMillis() - 300_000L));
        assertTrue(ClaimService.isStale(values, 120_000L),
                "a legacy claim without a lease uses its created timestamp");
    }

    @Test
    void reclaimTransfersOwnershipAndRenewalOnlySucceedsForTheCurrentOwner() throws Exception {
        String first = ClaimService.newOwner();
        assertTrue(ClaimService.create(resolver, PATH,
                () -> resolver.getResource("/var/aem-job-manager/requests"), "claim-1",
                Map.of("status", "IN_PROGRESS", "created",
                        new Date(System.currentTimeMillis() - 300_000L)), first));

        String second = ClaimService.newOwner();
        assertTrue(ClaimService.reclaim(resolver, PATH, resolver.getResource(PATH), second,
                Map.of("status", "IN_PROGRESS", "created", new Date())));
        assertNotEquals(first, resolver.getResource(PATH)
                .getValueMap().get(ClaimService.KEY_CLAIM_OWNER, String.class));
        assertFalse(ClaimService.renew(resolver, PATH, first),
                "the previous owner cannot renew a stolen lease");

        Thread.sleep(5L);
        assertTrue(ClaimService.renew(resolver, PATH, second));
        assertFalse(ClaimService.isStale(resolver.getResource(PATH).getValueMap(), 120_000L));
    }

    @Test
    void aClaimOverwrittenByAnotherReclaimerIsNotOwnedAfterVerification() throws Exception {
        ResourceResolver racing = mock(ResourceResolver.class);
        Resource node = mock(Resource.class);
        ModifiableValueMap writable = mock(ModifiableValueMap.class);
        org.apache.sling.api.resource.ValueMap concurrent =
                mock(org.apache.sling.api.resource.ValueMap.class);
        when(racing.getResource(PATH)).thenReturn(node);
        when(node.adaptTo(ModifiableValueMap.class)).thenReturn(writable);
        when(node.getValueMap()).thenReturn(concurrent);
        when(concurrent.get(ClaimService.KEY_CLAIM_OWNER, String.class)).thenReturn("winner");

        assertFalse(ClaimService.reclaim(racing, PATH, node, "loser", Map.of("status", "IN_PROGRESS")),
                "a losing CAS must not return true just because its local commit succeeded");
    }

    @Test
    void verifyCatchesADifferentLeaseEvenWithTheSameOwner() throws Exception {
        ResourceResolver racing = mock(ResourceResolver.class);
        Resource node = mock(Resource.class);
        org.apache.sling.api.resource.ValueMap concurrent =
                mock(org.apache.sling.api.resource.ValueMap.class);
        when(racing.getResource(PATH)).thenReturn(node);
        when(node.adaptTo(ModifiableValueMap.class)).thenReturn(mock(ModifiableValueMap.class));
        when(node.getValueMap()).thenReturn(concurrent);
        when(concurrent.get(ClaimService.KEY_CLAIM_OWNER, String.class)).thenReturn("owner");
        when(concurrent.get(ClaimService.KEY_CLAIM_LEASE)).thenReturn(42L);

        assertFalse(ClaimService.renew(racing, PATH, "owner"),
                "a different lease means another attempt superseded this one");
    }

    @Test
    void ownerTokensAreDistinct() {
        assertFalse(ClaimService.newOwner().equals(ClaimService.newOwner()));
    }
}

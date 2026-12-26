package io.github.rohithv16.aem.jobmanager.service.impl;

import org.apache.sling.api.resource.ModifiableValueMap;
import org.apache.sling.api.resource.PersistenceException;
import org.apache.sling.api.resource.Resource;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ValueMap;

import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;


/**
 * Shared cluster-safe ownership transfer for JCR claim nodes.
 *
 * <p>Every claim (action request, trigger, quarantine redrive, requeue guard) is a small node
 * carrying a unique {@link #KEY_CLAIM_OWNER} UUID and a {@link #KEY_CLAIM_LEASE} epoch millis.
 * The lease is the heartbeat of the current worker: a long-running caller may renew it while it
 * works, and a stale claim is one whose lease (or, for legacy nodes without one, whose
 * {@code created} timestamp) is older than the configured window.</p>
 *
 * <p>Oak does not compare-and-swap individual properties: two sessions updating the same node do
 * not automatically fail one another. Ownership transfer is therefore a two-step CAS:</p>
 * <ol>
 * <li>Read the claim and confirm it is reclaimable and stale (caller's policy).</li>
 * <li>Commit the new owner and lease in one {@code putAll} + {@code commit}, then refresh the
 * session and re-read the node. A writer whose commit lost to a concurrent reclaim sees a
 * different owner (or a different lease) and returns {@code false}.</li>
 * </ol>
 * <p>Fresh claims use JCR node-create as their CAS: only one session can create the node, and
 * every other contender gets a {@link PersistenceException} and loses the race.</p>
 */
public final class ClaimService {

    public static final String KEY_CLAIM_OWNER = "claimOwner";
    public static final String KEY_CLAIM_LEASE = "claimLease";

    private ClaimService() {
    }

        /** A fresh, unguessable token identifying one claim attempt. */
    public static String newOwner() {
        return UUID.randomUUID().toString();
    }

        /** The lease timestamp of a claim, falling back to {@code created} for legacy claim nodes. */
    public static long leaseMillis(ValueMap values) {
        if (values == null) {
            return 0L;
        }
        Object lease = values.get(KEY_CLAIM_LEASE);
        if (lease instanceof Number number) {
            return number.longValue();
        }
        Date created = values.get("created", Date.class);
        return created == null ? 0L : created.getTime();
    }

        /** Whether the claim has gone quiet for longer than {@code staleMillis}. */
    public static boolean isStale(ValueMap values, long staleMillis) {
        long lease = leaseMillis(values);
        return lease <= 0L || System.currentTimeMillis() - lease > staleMillis;
    }

    public static String owner(ValueMap values) {
        return values == null ? null : values.get(KEY_CLAIM_OWNER, String.class);
    }

    public static boolean isOwnedBy(ValueMap values, String owner) {
        return owner != null && owner.equals(owner(values));
    }

        /** Returns a copy of {@code properties} stamped with the caller's ownership token and lease. */
    public static Map<String, Object> stamped(Map<String, Object> properties, String owner, long lease) {
        Map<String, Object> stamped = new LinkedHashMap<>(properties);
        stamped.put(KEY_CLAIM_OWNER, owner);
        stamped.put(KEY_CLAIM_LEASE, lease);
        return stamped;
    }


    /**
     * Fresh claim: create the node atomically, commit, and confirm this session still owns it.
     *
     * @return false when another writer created the node first, or when our commit was superseded
     */
    public static boolean create(ResourceResolver resolver, String path,
                                 Supplier<Resource> parentSupplier, String name,
                                 Map<String, Object> properties, String owner)
            throws PersistenceException {
        Resource parent = parentSupplier.get();
        if (parent == null || resolver == null) {
            return false;
        }
        long lease = System.currentTimeMillis();
        resolver.create(parent, name, stamped(properties, owner, lease));
        resolver.commit();
        return verify(resolver, path, owner, lease, false);
    }


    /**
     * Stale reclaim: commit the new owner and lease in one write, then refresh and verify that no
     * concurrent reclaimer overwrote them. Losers return false and must not execute the action.
     */
    public static boolean reclaim(ResourceResolver resolver, String path, Resource node,
                                  String owner, Map<String, Object> properties)
            throws PersistenceException {
        ModifiableValueMap map = node.adaptTo(ModifiableValueMap.class);
        if (map == null) {
            throw new PersistenceException("The claim node is not modifiable: " + path);
        }
        long lease = System.currentTimeMillis();
        map.putAll(stamped(properties, owner, lease));
        resolver.commit();
        return verify(resolver, path, owner, lease, true);
    }


    /**
     * Renews the lease of a claim this caller still owns (heartbeat for long-running work).
     *
     * @return false when the node vanished or another owner took it over
     */
    public static boolean renew(ResourceResolver resolver, String path, String owner)
            throws PersistenceException {
        if (resolver == null || owner == null) {
            return false;
        }
        refreshQuietly(resolver);
        Resource node = resolver.getResource(path);
        if (node == null || !isOwnedBy(node.getValueMap(), owner)) {
            return false;
        }
        ModifiableValueMap map = node.adaptTo(ModifiableValueMap.class);
        if (map == null) {
            return false;
        }
        long lease = System.currentTimeMillis();
        map.put(KEY_CLAIM_LEASE, lease);
        resolver.commit();
        return verify(resolver, path, owner, lease, true);
    }


    /**
     * Re-read the node after commit to prove ownership. A different owner or a different lease
     * means a concurrent writer won the CAS; a vanished node means the claim was released.
     * A missing owner property on re-read is not treated as a conflicting owner (non-echoing
     * resolvers and legacy nodes), because our own commit has already succeeded at that point.
     */
    private static boolean verify(ResourceResolver resolver, String path, String owner,
                                  long lease, boolean requireExisting) {
        refreshQuietly(resolver);
        Resource node = resolver.getResource(path);
        if (node == null) {
            return !requireExisting;
        }
        ValueMap values = node.getValueMap();
        String storedOwner = owner(values);
        if (storedOwner != null && !owner.equals(storedOwner)) {
            return false;
        }
        Object storedLease = values.get(KEY_CLAIM_LEASE);
        return !(storedLease instanceof Number number && number.longValue() != lease);
    }

    public static void refreshQuietly(ResourceResolver resolver) {
        if (resolver == null) {
            return;
        }
        try {
            resolver.refresh();
        } catch (RuntimeException exception) {
        // A refresh failure must not hide a completed commit; the ownership re-read below
    // still checks whatever this session can see.
        }
    }
}

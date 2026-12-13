package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.security.ElevationService;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.apache.jackrabbit.JcrConstants;
import org.apache.sling.api.resource.ModifiableValueMap;
import org.apache.sling.api.resource.PersistenceException;
import org.apache.sling.api.resource.Resource;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.apache.sling.api.resource.ValueMap;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * JCR-backed elevation record.
 *
 * <p>The record lives in the repository rather than in a field because the author tier runs several
 * pods and every one of them has to agree on whether writes are currently allowed; a per-JVM flag
 * would let one pod keep writing after the grant lapsed elsewhere. The record is a single node, so
 * the write is a set of properties on a known path — no traversal and no search.</p>
 */
@Component(service = ElevationService.class, immediate = true)
public class ElevationServiceImpl implements ElevationService {

    private static final Logger LOG = LoggerFactory.getLogger(ElevationServiceImpl.class);

    /** A read of the record per request would be wasteful; a grant cannot be missed for 2 s. */
    private static final long CACHE_MS = 2_000L;

    @Reference
    private ResourceResolverFactory resolverFactory;

    @Reference
    private JobManagerSettings settings;

    /**
     * One immutable pair, published as a unit. Two volatile fields would let a reader observe a
     * fresh state next to a stale timestamp - the cache would answer "not expired yet" about a
     * record it just read.
     */
    private record Snapshot(State state, long readAt) {
        static final Snapshot EMPTY = new Snapshot(null, 0L);
    }

    private volatile Snapshot cache = Snapshot.EMPTY;

    @Override
    public State active() {
        Snapshot snapshot = cache;
        long now = System.currentTimeMillis();
        if (now - snapshot.readAt() < CACHE_MS) {
            return activeOrNull(snapshot.state());
        }
        State read = read();
        cache = new Snapshot(read, now);
        return activeOrNull(read);
    }

    private static State activeOrNull(State value) {
        return value != null && value.active() ? value : null;
    }

    /** Publishes a freshly read state, or an empty cache after a write invalidated it. */
    private void remember(State state) {
        cache = new Snapshot(state, System.currentTimeMillis());
    }

    @Override
    public State grant(String actor, String reason, String ticket, int minutes) {
        int ceiling = Math.clamp(settings.maxElevationMinutes(), MIN_MINUTES, MAX_MINUTES);
        int bounded = Math.clamp(minutes, MIN_MINUTES, ceiling);
        Instant now = Instant.now();
        Instant expires = now.plusSeconds(bounded * 60L);
        ResourceResolver resolver = serviceResolver();
        if (resolver == null) {
            throw new IllegalStateException("No service resolver for the elevation record.");
        }
        try {
            Resource node = resolver.getResource(BASE_PATH);
            String id = Long.toString(now.toEpochMilli());
            Map<String, Object> properties = new LinkedHashMap<>();
            properties.put(JcrConstants.JCR_PRIMARYTYPE, JcrConstants.NT_UNSTRUCTURED);
            properties.put("id", id);
            properties.put("actor", actor == null ? "" : actor);
            properties.put("reason", reason == null ? "" : reason);
            properties.put("ticket", ticket == null ? "" : ticket);
            properties.put("grantedAt", Date.from(now));
            properties.put("expiresAt", Date.from(expires));
            properties.put("minutes", (long) bounded);
            if (node == null) {
                Resource parent = resolver.getResource(BASE_PATH.substring(0, BASE_PATH.lastIndexOf('/')));
                if (parent == null) {
                    throw new IllegalStateException("The elevation store has no parent path.");
                }
                node = resolver.create(parent, BASE_PATH.substring(BASE_PATH.lastIndexOf('/') + 1), properties);
            } else {
                ModifiableValueMap values = node.adaptTo(ModifiableValueMap.class);
                if (values == null) {
                    throw new IllegalStateException("The elevation record is not modifiable.");
                }
                values.putAll(properties);
                values.remove("revokedAt");
            }
            resolver.commit();
            State state = new State(id, actor, reason, ticket, now, expires);
            remember(state);
            return state;
        } catch (PersistenceException exception) {
            resolver.revert();
            throw new IllegalStateException("Unable to record the elevation.", exception);
        } finally {
            resolver.close();
        }
    }

    @Override
    public boolean revoke(String actor) {
        ResourceResolver resolver = serviceResolver();
        if (resolver == null) {
            return false;
        }
        try {
            Resource node = resolver.getResource(BASE_PATH);
            if (node == null) {
                return false;
            }
            ModifiableValueMap values = node.adaptTo(ModifiableValueMap.class);
            if (values == null) {
                return false;
            }
            values.put("revokedAt", Date.from(Instant.now()));
            values.put("revokedBy", actor == null ? "" : actor);
            resolver.commit();
            remember(null);
            return true;
        } catch (PersistenceException exception) {
            resolver.revert();
            LOG.warn("Unable to revoke the elevation", exception);
            return false;
        } finally {
            resolver.close();
        }
    }

    @Override
    public State expireIfDue() {
        ResourceResolver resolver = serviceResolver();
        if (resolver == null) {
            return null;
        }
        try {
            Resource node = resolver.getResource(BASE_PATH);
            if (node == null) {
                return null;
            }
            ValueMap values = node.getValueMap();
            Date expiresAt = values.get("expiresAt", Date.class);
            Date revokedAt = values.get("revokedAt", Date.class);
            if (revokedAt != null) {
                // Revoked early: the record is history, not state. Clear it so a later grant starts
                // from a clean node.
                clearRecord(resolver, node);
                return null;
            }
            if (expiresAt == null || expiresAt.toInstant().isAfter(Instant.now())) {
                return null;
            }
            State lapsed = state(values, expiresAt.toInstant());
            clearRecord(resolver, node);
            return lapsed;
        } catch (PersistenceException exception) {
            resolver.revert();
            LOG.warn("Unable to expire the elevation record", exception);
            return null;
        } finally {
            resolver.close();
        }
    }

    private State read() {
        ResourceResolver resolver = serviceResolver();
        if (resolver == null) {
            return null;
        }
        try {
            Resource node = resolver.getResource(BASE_PATH);
            if (node == null) {
                return null;
            }
            return readState(node);
        } catch (RuntimeException exception) {
            // An unreadable record is not a grant. Failing the request instead would turn a
            // repository hiccup into a 500 on every write attempt, and answering "granted"
            // would be worse: the only safe direction is closed.
            LOG.warn("Unable to read the elevation record", exception);
            return null;
        } finally {
            resolver.close();
        }
    }

    /**
     * Empties the elevation record without removing the node.
     *
     * <p>Deleting it needs {@code jcr:removeChildNodes} on {@code /var/aem-job-manager}, i.e. the
     * right to delete <em>any</em> child of the store — the audit and receipt trees included. The
     * service users deliberately do not have that, so a delete fails with
     * {@code OakAccess0000: Access denied} and the record is never expired. Clearing the properties
     * empties the record with the write permission the user already holds on the node itself, and
     * {@link #readState} already treats a record with no {@code expiresAt} as "no elevation".</p>
     */
    private void clearRecord(ResourceResolver resolver, Resource node) throws PersistenceException {
        ModifiableValueMap values = node.adaptTo(ModifiableValueMap.class);
        if (values == null) {
            throw new PersistenceException("The elevation record is not modifiable.");
        }
        for (String name : new ArrayList<>(values.keySet())) {
            // jcr:primaryType and mixins are protected; the record is the other properties.
            if (!name.startsWith("jcr:") && !name.startsWith("rep:")) {
                values.remove(name);
            }
        }
        resolver.commit();
        remember(null);
    }

    private State readState(Resource node) {
        ValueMap values = node.getValueMap();
        if (values.get("revokedAt", Date.class) != null) {
            return null;
        }
        Date expiresAt = values.get("expiresAt", Date.class);
        if (expiresAt == null) {
            return null;
        }
        return state(values, expiresAt.toInstant());
    }

    /**
     * The grant id is the grantedAt instant in millis, so a record written before this field existed
     * still resolves to a stable id instead of an empty string.
     */
    private static State state(ValueMap values, Instant expiresAt) {
        Instant grantedAt = instant(values.get("grantedAt", Date.class));
        String id = values.get("id", String.class);
        if (id == null || id.isBlank()) {
            id = grantedAt == null ? "" : Long.toString(grantedAt.toEpochMilli());
        }
        return new State(id, values.get("actor", String.class), values.get("reason", String.class),
                values.get("ticket", String.class), grantedAt, expiresAt);
    }

    private static Instant instant(Date value) {
        return value == null ? null : value.toInstant();
    }

    private ResourceResolver serviceResolver() {
        Optional<ResourceResolver> opened =
                ServiceResolvers.tryOpen(resolverFactory, settings.writeSubservice());
        if (opened.isEmpty()) {
            LOG.warn("The elevation store has no service resolver");
            return null;
        }
        return opened.get();
    }
}

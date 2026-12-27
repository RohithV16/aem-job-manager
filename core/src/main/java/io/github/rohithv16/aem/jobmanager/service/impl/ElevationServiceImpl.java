package io.github.rohithv16.aem.jobmanager.service.impl;


import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.security.ElevationService;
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

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * JCR-backed elevation records, one per user.
 *
 * <p>The records live in the repository rather than in a field because the author tier runs several
 * pods and every one of them has to agree on whether writes are currently allowed; a per-JVM flag
 * would let one pod keep writing after the grant lapsed elsewhere. The store is a container node
 * with one child per holder, so a read is a lookup on a known path — no traversal and no search.</p>
 *
 * <p>The child name is a hash of the user id. AEM user ids legitimately contain {@code /}, {@code @}
 * and spaces, none of which are legal in a JCR node name, so the name cannot be the id; the real id
 * is stored as the {@code userId} property and every read compares it before trusting the record.
 * That comparison is what keeps a grant with its holder — it is not a nicety.</p>
 */
@Component(service = ElevationService.class, immediate = true)
public class ElevationServiceImpl implements ElevationService {

    private static final Logger LOG = LoggerFactory.getLogger(ElevationServiceImpl.class);

    /**
     * Short TTL for negative (absent/revoked/lapsed) cache entries only.: an active grant
     * is validated against JCR on every {@link #active(String)} call, so a revocation committed on
     * another author pod is visible immediately rather than after a 2 s staleness window.
     */
    private static final long CACHE_MS = 2_000L;

    /** One entry per distinct user read. The key comes from a request, so the map is bounded. */
    private static final int CACHE_MAX = 256;

    /** Injectable for exact expiry-boundary tests; production uses the system UTC clock. */
    private Clock clock = Clock.systemUTC();

    void clock(Clock clock) {
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    /** In hex, truncated: 160 bits is far more than a collision needs and keeps names short. */
    private static final int NAME_LENGTH = 40;
    private static final String KEY_USER_ID = "userId";
    private static final String KEY_EXPIRES_AT = "expiresAt";
    private static final String KEY_REVOKED_AT = "revokedAt";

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
    }

    /**
     * Per user, because the answer is now per user. A single slot would let one caller's read
     * answer another caller's question — the exact defect this phase removes.
     */
    private final ConcurrentHashMap<String, Snapshot> cache = new ConcurrentHashMap<>();

    /**
     * Per-stripe locks serialise a user's read-then-cache and writes through commit+update. The
     * stripe count keeps different users mostly parallel without an unbounded lock map.
     */
    private static final int CACHE_LOCK_STRIPES = 64;
    private final Object[] cacheLocks = createCacheLocks();

    private static Object[] createCacheLocks() {
        Object[] locks = new Object[CACHE_LOCK_STRIPES];
        for (int index = 0; index < locks.length; index++) {
            locks[index] = new Object();
        }
        return locks;
    }

    private Object cacheLockFor(String userId) {
        int hash = userId == null ? 0 : userId.hashCode();
        return cacheLocks[(hash & 0x7fffffff) % cacheLocks.length];
    }

    @Override
    public State active(String userId) {
        if (isBlank(userId)) {
            return null;
        }
        Snapshot snapshot = cache.get(userId);
        long now = clock.millis();
        if (snapshot != null && now - snapshot.readAt() < CACHE_MS
                && activeOrNull(snapshot.state()) == null) {
        // Cached absence, revocation or lapse stays closed for the short TTL.
            return null;
        }
        synchronized (cacheLockFor(userId)) {
            snapshot = cache.get(userId);
            now = clock.millis();
            if (snapshot != null && now - snapshot.readAt() < CACHE_MS
                    && activeOrNull(snapshot.state()) == null) {
                return null;
            }
            // one getResource on /var/aem-job-manager/elevation/<slot> per write gate.
            // Cross-pod revocation and expiry are immediate; the cache only short-circuits
            // known-negative answers.
            State read = read(userId);
            remember(userId, read);
            return activeOrNull(read);
        }
    }

    private State activeOrNull(State value) {
        return value != null && value.expiresAt() != null
                && value.expiresAt().isAfter(clock.instant()) ? value : null;
    }

    /** Publishes a freshly read state for one user, or an empty entry after a write invalidated it. */
    private void remember(String userId, State state) {
        if (!cache.containsKey(userId) && cache.size() >= CACHE_MAX) {
            // A negative answer is re-read within 2 s anyway, so dropping the whole cache is safe
        // and keeps an id supplied by a caller from growing this map without bound.
            cache.clear();
        }
        cache.put(userId, new Snapshot(state, clock.millis()));
    }

    @Override
    public State grant(String userId, String reason, String ticket, int minutes) {
        if (isBlank(userId)) {
            throw new IllegalArgumentException("USER_REQUIRED");
        }
        String trimmedTicket = ticket == null ? "" : ticket.trim();
        Pattern required = settings.elevationTicketPattern();
        if (required != null && !required.matcher(trimmedTicket).matches()) {
            throw new IllegalArgumentException("TICKET_INVALID");
        }
        int ceiling = Math.clamp(settings.maxElevationMinutes(), MIN_MINUTES, MAX_MINUTES);
        int bounded = Math.clamp(minutes, MIN_MINUTES, ceiling);
        Instant now = clock.instant();
        Instant expires = now.plusSeconds(bounded * 60L);
        ResourceResolver resolver = serviceResolver();
        if (resolver == null) {
            throw new IllegalStateException("No service resolver for the elevation record.");
        }
        try {
            synchronized (cacheLockFor(userId)) {
                String id = Long.toString(now.toEpochMilli());
                Map<String, Object> properties = grantProperties(id, userId, reason, trimmedTicket,
                        now, expires, bounded);
                storeGrant(resolver, userId, properties);
                resolver.commit();
                State state = new State(id, userId, reason, trimmedTicket, now, expires);
                remember(userId, state);
                return state;
            }
        } catch (PersistenceException exception) {
            resolver.revert();
            throw new IllegalStateException("Unable to record the elevation.", exception);
        } finally {
            resolver.close();
        }
    }

    private static Map<String, Object> grantProperties(String id, String userId, String reason,
            String trimmedTicket, Instant now, Instant expires, int bounded) {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put(JcrConstants.JCR_PRIMARYTYPE, JcrConstants.NT_UNSTRUCTURED);
        properties.put("id", id);
        properties.put(KEY_USER_ID, userId);
        properties.put("reason", reason == null ? "" : reason);
        properties.put("ticket", trimmedTicket);
        properties.put("grantedAt", java.util.Date.from(now));
        properties.put(KEY_EXPIRES_AT, java.util.Date.from(expires));
        properties.put("minutes", (long) bounded);
        return properties;
    }

    private void storeGrant(ResourceResolver resolver, String userId,
            Map<String, Object> properties) throws PersistenceException {
        Resource node = resolver.getResource(path(userId));
        if (node == null) {
            Resource store = resolver.getResource(BASE_PATH);
            if (store == null) {
                throw new IllegalStateException("The elevation store has no path.");
            }
            resolver.create(store, nodeName(userId), properties);
            return;
        }
        String stored = node.getValueMap().get(KEY_USER_ID, String.class);
        if (stored != null && !stored.equals(userId)) {
            // A cleared record has no owner and is reused; a record owned by someone else
            // must never be overwritten, however the name collided.
            throw new IllegalStateException("The elevation record for this user is occupied.");
        }
        ModifiableValueMap values = node.adaptTo(ModifiableValueMap.class);
        if (values == null) {
            throw new IllegalStateException("The elevation record is not modifiable.");
        }
        values.putAll(properties);
        values.remove(KEY_REVOKED_AT);
    }

    @Override
    public boolean revoke(String userId) {
        if (isBlank(userId)) {
            return false;
        }
        ResourceResolver resolver = serviceResolver();
        if (resolver == null) {
            throw new IllegalStateException("No service resolver for the elevation record.");
        }
        try {
            synchronized (cacheLockFor(userId)) {
                Resource node = resolver.getResource(path(userId));
                if (node == null || !belongsTo(node, userId)) {
                    return false;
                }
                if (node.getValueMap().get(KEY_REVOKED_AT, java.util.Date.class) != null) {
                    // Already revoked: keep the cache invalidated even on a retry.
                    remember(userId, null);
                    return false;
                }
                ModifiableValueMap values = node.adaptTo(ModifiableValueMap.class);
                if (values == null) {
                    throw new IllegalStateException("The elevation record is not modifiable.");
                }
                // Marked rather than wiped: the record is the evidence that a window existed, and
                // the nightly retention task clears it later. The revoking principal is named in the
                // audit row of the request.
                values.put(KEY_REVOKED_AT, java.util.Date.from(clock.instant()));
                resolver.commit();
                remember(userId, null);
                return true;
            }
        } catch (PersistenceException exception) {
            resolver.revert();
            LOG.warn("Unable to revoke the elevation for {}", userId, exception);
            throw new IllegalStateException("Unable to revoke the elevation.", exception);
        } finally {
            resolver.close();
        }
    }

    @Override
    public List<State> lapsed() {
        ResourceResolver resolver = serviceResolver();
        if (resolver == null) {
            return List.of();
        }
        try {
            Resource store = resolver.getResource(BASE_PATH);
            if (store == null) {
                return List.of();
            }
            List<State> lapsed = new ArrayList<>();
            for (Resource node : store.getChildren()) {
                ValueMap values = node.getValueMap();
                String owner = values.get(KEY_USER_ID, String.class);
                if (owner == null || owner.isBlank()) {
                    // A node this service did not write, or one already cleared. Never touch it.
                    continue;
                }
                if (values.get(KEY_REVOKED_AT, java.util.Date.class) != null) {
                    continue;
                }
                java.util.Date expiresAt = values.get(KEY_EXPIRES_AT, java.util.Date.class);
                if (expiresAt != null && !expiresAt.toInstant().isAfter(clock.instant())) {
                    lapsed.add(state(values, owner, expiresAt.toInstant()));
                }
            }
            return lapsed;
        } catch (RuntimeException exception) {
            LOG.warn("Unable to read the lapsed elevation records", exception);
            return List.of();
        } finally {
            resolver.close();
        }
    }

    @Override
    public State lapsedFor(String userId) {
        if (isBlank(userId)) {
            return null;
        }
        ResourceResolver resolver = serviceResolver();
        if (resolver == null) {
            return null;
        }
        try {
            Resource node = resolver.getResource(path(userId));
            if (node == null || !belongsTo(node, userId)) {
                return null;
            }
            ValueMap values = node.getValueMap();
            if (values.get(KEY_REVOKED_AT, java.util.Date.class) != null) {
                return null;
            }
            java.util.Date expiresAt = values.get(KEY_EXPIRES_AT, java.util.Date.class);
            if (expiresAt == null || expiresAt.toInstant().isAfter(clock.instant())) {
                return null;
            }
            return state(values, userId, expiresAt.toInstant());
        } catch (RuntimeException exception) {
            LOG.warn("Unable to read the lapsed elevation for {}", userId, exception);
            return null;
        } finally {
            resolver.close();
        }
    }

    @Override
    public boolean clearLapsed(State state) {
        if (state == null || isBlank(state.userId())) {
            return false;
        }
        ResourceResolver resolver = serviceResolver();
        if (resolver == null) {
            return false;
        }
        try {
            synchronized (cacheLockFor(state.userId())) {
                // Refresh after acquiring the lock so a grant committed after this resolver was
                // opened is visible. JCR has no property CAS, so a concurrent grant can still race
                // the read-to-commit window.
                ClaimService.refreshQuietly(resolver);
                Resource node = resolver.getResource(path(state.userId()));
                if (node == null || !belongsTo(node, state.userId())) {
                    return false;
                }
                ValueMap values = node.getValueMap();
                if (values.get(KEY_REVOKED_AT, java.util.Date.class) != null) {
                    return false;
                }
                java.util.Date expiresAt = values.get(KEY_EXPIRES_AT, java.util.Date.class);
                if (expiresAt == null || expiresAt.toInstant().isAfter(clock.instant())) {
                    return false;
                }
                String storedId = values.get("id", String.class);
                if (!java.util.Objects.equals(state.id(), storedId)) {
                    // A newer grant replaced the lapsed one; never clear a live window.
                    return false;
                }
                clearRecord(node);
                resolver.commit();
                remember(state.userId(), null);
                return true;
            }
        } catch (PersistenceException exception) {
            resolver.revert();
            LOG.warn("Unable to clear the lapsed elevation for {}", state.userId(), exception);
            return false;
        } finally {
            resolver.close();
        }
    }

    @Override
    public int clearRevoked() {
        int cleared = 0;
        ResourceResolver resolver = serviceResolver();
        if (resolver == null) {
            return 0;
        }
        try {
            Resource store = resolver.getResource(BASE_PATH);
            if (store == null) {
                return 0;
            }
            List<String> owners = new ArrayList<>();
            for (Resource node : store.getChildren()) {
                ValueMap values = node.getValueMap();
                String owner = values.get(KEY_USER_ID, String.class);
                if (owner == null || owner.isBlank()
                        || values.get(KEY_REVOKED_AT, java.util.Date.class) == null) {
                    continue;
                }
                owners.add(owner);
            }
            for (String owner : owners) {
                synchronized (cacheLockFor(owner)) {
                    // The initial child scan may predate a new grant; refresh under the lock before
                    // re-reading. JCR has no property CAS, so the read-to-commit window remains.
                    ClaimService.refreshQuietly(resolver);
                    Resource node = resolver.getResource(path(owner));
                    if (node == null || !belongsTo(node, owner)
                            || node.getValueMap().get(KEY_REVOKED_AT, java.util.Date.class) == null) {
                        continue;
                    }
                    clearRecord(node);
                    resolver.commit();
                    remember(owner, null);
                    cleared++;
                }
            }
            return cleared;
        } catch (PersistenceException exception) {
            resolver.revert();
            LOG.warn("Unable to clear the revoked elevation records", exception);
            return cleared;
        } finally {
            resolver.close();
        }
    }

    private State read(String userId) {
        ResourceResolver resolver = serviceResolver();
        if (resolver == null) {
            return null;
        }
        try {
            Resource node = resolver.getResource(path(userId));
            if (node == null) {
                return null;
            }
            return readState(node, userId);
        } catch (RuntimeException exception) {
            // An unreadable record is not a grant. Failing the request instead would turn a
            // repository hiccup into a 500 on every write attempt, and answering "granted"
            // would be worse: the only safe direction is closed.
            LOG.warn("Unable to read the elevation record for {}", userId, exception);
            return null;
        } finally {
            resolver.close();
        }
    }

    /**
     * Empties one elevation record without removing the node.
     *
     * <p>Deleting it needs {@code jcr:removeChildNodes} on {@code /var/aem-job-manager}, i.e. the
     * right to delete <em>any</em> child of the store — the audit and receipt trees included. The
     * service users deliberately do not have that, so a delete fails with
     * {@code OakAccess0000: Access denied} and the record is never expired. Clearing the properties
     * empties the record with the write permission the user already holds on the node itself, and
     * {@link #readState} already treats a record with no {@code userId} or no {@code expiresAt} as
     * "no elevation".</p>
     */
    private void clearRecord(Resource node) throws PersistenceException {
        ModifiableValueMap values = node.adaptTo(ModifiableValueMap.class);
        if (values == null) {
            throw new PersistenceException("An elevation record is not modifiable.");
        }
        for (String name : new ArrayList<>(values.keySet())) {
            // jcr:primaryType and mixins are protected; the record is the other properties.
            if (!name.startsWith("jcr:") && !name.startsWith("rep:")) {
                values.remove(name);
            }
        }
    }

    private State readState(Resource node, String userId) {
        ValueMap values = node.getValueMap();
        // The node name is a hash, so the stored id is the only proof that this record is *this*
        // user's. A missing or different id is not a grant — the failure direction is closed.
        if (!userId.equals(values.get(KEY_USER_ID, String.class))) {
            return null;
        }
        if (values.get(KEY_REVOKED_AT, java.util.Date.class) != null) {
            return null;
        }
        java.util.Date expiresAt = values.get(KEY_EXPIRES_AT, java.util.Date.class);
        if (expiresAt == null) {
            return null;
        }
        return state(values, userId, expiresAt.toInstant());
    }

    private boolean belongsTo(Resource node, String userId) {
        return userId.equals(node.getValueMap().get(KEY_USER_ID, String.class));
    }

    private static State state(ValueMap values, String userId, Instant expiresAt) {
        Instant grantedAt = asInstant(values.get("grantedAt", java.util.Date.class));
        return new State(values.get("id", String.class), userId, values.get("reason", String.class),
                values.get("ticket", String.class), grantedAt, expiresAt);
    }

    private static Instant asInstant(java.util.Date value) {
        return value == null ? null : value.toInstant();
    }

    private static String path(String userId) {
        return BASE_PATH + "/" + nodeName(userId);
    }

    /**
     * The child name for a user: the first 40 hex characters of {@code sha256(userId)}.
     *
     * <p>An AEM user id may contain {@code /}, {@code @} or a space — none of which a JCR node name
     * accepts — so the id cannot be the name. The id itself is stored on the record and checked on
     * every read; the hash only picks the slot.</p>
     */
    public static String nodeName(String userId) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(userId.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte value : digest) {
                hex.append(String.format(Locale.ROOT, "%02x", value));
            }
            return hex.substring(0, NAME_LENGTH);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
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

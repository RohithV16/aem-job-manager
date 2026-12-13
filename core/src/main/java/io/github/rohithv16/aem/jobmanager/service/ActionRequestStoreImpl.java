package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.util.Json;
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
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.Optional;

/**
 * JCR-backed idempotency store, one small node per request id.
 *
 * <p>The node is claimed before the batch runs ({@code status=IN_PROGRESS}) and completed with the
 * serialised response afterwards. Claiming first means two concurrent submissions of the same id
 * produce one execution and one {@code REQUEST_IN_PROGRESS} answer, not two stops.</p>
 *
 * <p>A claim that never completes (the pod died mid-batch) expires after {@link #STALE_CLAIM_MS}.
 * It is re-claimed <em>in place</em> — the node keeps the {@code applied} multi-value property that
 * every finished item appended to it, so the retry skips those ids instead of stopping, retrying or
 * requeueing them a second time. Deleting the node on reclaim was the bug that made a retry
 * re-execute the whole batch.</p>
 *
 * <p>{@link #complete(String, JobDtos.ActionResponse)} reports whether the result was stored. A
 * false return means the caller must fail the request: claiming success while storing nothing would
 * leave an {@code IN_PROGRESS} node that is later reclaimed and replayed as if it had never run.</p>
 */
@Component(service = ActionRequestStore.class, immediate = true)
public class ActionRequestStoreImpl implements ActionRequestStore {

    private static final Logger LOG = LoggerFactory.getLogger(ActionRequestStoreImpl.class);

    /** A claim older than this is treated as abandoned by a dead caller. */
    public static final long STALE_CLAIM_MS = 120_000L;

    /** The multi-value property that carries per-item completion markers. */
    public static final String APPLIED_PROPERTY = "applied";

    @Reference
    private ResourceResolverFactory resolverFactory;

    @Reference
    private JobManagerSettings settings;

    @Override
    public Entry find(String requestId) {
        ResourceResolver resolver = serviceResolver();
        if (resolver == null) {
            return null;
        }
        try {
            Resource node = resolver.getResource(path(requestId));
            if (node == null) {
                return null;
            }
            ValueMap properties = node.getValueMap();
            String status = properties.get("status", STATUS_IN_PROGRESS);
            Date created = properties.get("created", Date.class);
            String json = properties.get("result", String.class);
            JobDtos.ActionResponse response = null;
            if (json != null && !json.isBlank()) {
                try {
                    response = Json.MAPPER.readValue(json, JobDtos.ActionResponse.class);
                } catch (Exception exception) {
                    // A stored result we cannot read must not be replayed as if it were a success.
                    LOG.warn("Stored action request {} has an unreadable result", requestId, exception);
                }
            }
            return new Entry(status, properties.get("fingerprint", String.class),
                    created == null ? 0L : created.getTime(), response);
        } catch (RuntimeException exception) {
            LOG.warn("Unable to read action request {}", requestId, exception);
            return null;
        } finally {
            resolver.close();
        }
    }

    @Override
    public boolean claim(String requestId, String fingerprint, String action, String actor, int jobCount) {
        ResourceResolver resolver = serviceResolver();
        if (resolver == null) {
            // Without the store the batch would run unguarded; the caller decides, and it decides
            // to refuse rather than risk a double execution.
            throw new IllegalStateException("The action request store is unavailable.");
        }
        try {
            String path = path(requestId);
            Resource existing = resolver.getResource(path);
            if (existing != null) {
                ValueMap properties = existing.getValueMap();
                String status = properties.get("status", STATUS_IN_PROGRESS);
                Date created = properties.get("created", Date.class);
                boolean stale = created == null
                        || System.currentTimeMillis() - created.getTime() > STALE_CLAIM_MS;
                // INCOMPLETE is reclaimable at once: it means the batch ran but its result was
                // not stored, so the retry must skip the marked jobs rather than wait for a stale
                // window or start over.
                if (STATUS_COMPLETED.equals(status)
                        || (!stale && !STATUS_INCOMPLETE.equals(status))) {
                    return false;
                }
                // Recover in place: keep the applied markers, restart the clock. A different
                // fingerprint means the id was reused for another batch, so its markers belong to
                // a different set of jobs: drop the node and start a clean claim instead.
                String stored = properties.get("fingerprint", String.class);
                if (stored != null && !stored.equals(fingerprint)) {
                    resolver.delete(existing);
                    resolver.commit();
                } else {
                    Map<String, Object> reclaim = new LinkedHashMap<>();
                    reclaim.put("status", STATUS_IN_PROGRESS);
                    reclaim.put("fingerprint", fingerprint);
                    reclaim.put("action", action);
                    reclaim.put("actor", actor);
                    reclaim.put("jobCount", (long) jobCount);
                    reclaim.put("created", Date.from(Instant.now()));
                    modify(existing, reclaim);
                    resolver.commit();
                    return true;
                }
            }
            Resource parent;
            try {
                parent = ensureParent(resolver);
            } catch (PersistenceException exception) {
                // The store itself is broken (missing path or ACL). That is not a conflict, and it
                // must be loud: claim()'s caller maps a throw to 503 REQUEST_STORE_UNAVAILABLE. The
                // session is reverted once, by the RuntimeException handler below.
                LOG.warn("Unable to claim action request {}: the request store is not writable",
                        requestId, exception);
                throw new IllegalStateException("The action request store is not writable.", exception);
            }
            Map<String, Object> properties = new LinkedHashMap<>();
            properties.put(JcrConstants.JCR_PRIMARYTYPE, JcrConstants.NT_UNSTRUCTURED);
            properties.put("status", STATUS_IN_PROGRESS);
            properties.put("fingerprint", fingerprint);
            properties.put("action", action);
            properties.put("actor", actor);
            properties.put("jobCount", (long) jobCount);
            properties.put("created", Date.from(Instant.now()));
            resolver.create(parent, requestId, properties);
            resolver.commit();
            return true;
        } catch (PersistenceException exception) {
            resolver.revert();
            // A concurrent submission creates the same node first - that is a race, and the loser
            // must read the winner's record rather than claim a conflict it did not observe.
            LOG.warn("Unable to create the claim for action request {}", requestId, exception);
            return false;
        } catch (RuntimeException exception) {
            resolver.revert();
            throw exception;
        } finally {
            resolver.close();
        }
    }

    @Override
    public Set<String> applied(String requestId) {
        ResourceResolver resolver = serviceResolver();
        if (resolver == null) {
            return Set.of();
        }
        try {
            Resource node = resolver.getResource(path(requestId));
            if (node == null) {
                return Set.of();
            }
            return readApplied(node.getValueMap());
        } catch (RuntimeException exception) {
            LOG.warn("Unable to read applied markers for action request {}", requestId, exception);
            return Set.of();
        } finally {
            resolver.close();
        }
    }

    @Override
    public void markApplied(String requestId, String jobId) {
        if (jobId == null || jobId.isBlank()) {
            return;
        }
        ResourceResolver resolver = serviceResolver();
        if (resolver == null) {
            return;
        }
        try {
            Resource node = resolver.getResource(path(requestId));
            if (node == null) {
                return;
            }
            Set<String> applied = new LinkedHashSet<>(readApplied(node.getValueMap()));
            if (!applied.add(jobId)) {
                return;
            }
            Map<String, Object> properties = new LinkedHashMap<>();
            properties.put(APPLIED_PROPERTY, applied.toArray(new String[0]));
            modify(node, properties);
            resolver.commit();
        } catch (Exception exception) {
            // The marker is the recovery record. If it cannot be written the next reclaim may
            // re-execute this item, so it is logged loudly rather than swallowed silently.
            LOG.warn("Unable to record applied marker {} for action request {}", jobId, requestId, exception);
            resolver.revert();
        } finally {
            resolver.close();
        }
    }

    @Override
    public boolean complete(String requestId, JobDtos.ActionResponse response) {
        ResourceResolver resolver = serviceResolver();
        if (resolver == null) {
            return false;
        }
        try {
            Resource node = resolver.getResource(path(requestId));
            if (node == null) {
                LOG.warn("Unable to store the result of action request {}: the claim is gone", requestId);
                return false;
            }
            Map<String, Object> properties = new LinkedHashMap<>();
            properties.put("status", STATUS_COMPLETED);
            properties.put("result", Json.MAPPER.writeValueAsString(response));
            properties.put("completed", Date.from(Instant.now()));
            modify(node, properties);
            resolver.commit();
            return true;
        } catch (Exception exception) {
            LOG.warn("Unable to store the result of action request {}", requestId, exception);
            resolver.revert();
            return false;
        } finally {
            resolver.close();
        }
    }

    @Override
    public boolean markIncomplete(String requestId) {
        ResourceResolver resolver = serviceResolver();
        if (resolver == null) {
            return false;
        }
        try {
            Resource node = resolver.getResource(path(requestId));
            if (node == null) {
                return false;
            }
            Map<String, Object> values = new LinkedHashMap<>();
            values.put("status", STATUS_INCOMPLETE);
            values.put("incompleteAt", Date.from(Instant.now()));
            modify(node, values);
            resolver.commit();
            return true;
        } catch (PersistenceException exception) {
            resolver.revert();
            LOG.warn("Unable to mark action request {} incomplete", requestId, exception);
            return false;
        } finally {
            resolver.close();
        }
    }

    @Override
    public void abandon(String requestId) {
        ResourceResolver resolver = serviceResolver();
        if (resolver == null) {
            return;
        }
        try {
            Resource node = resolver.getResource(path(requestId));
            if (node != null) {
                resolver.delete(node);
                resolver.commit();
            }
        } catch (Exception exception) {
            LOG.warn("Unable to release action request {}", requestId, exception);
            resolver.revert();
        } finally {
            resolver.close();
        }
    }

    // --- retention ------------------------------------------------------------------------------

    @Override
    public int purgeOlderThan(long maxAgeMillis) {
        ResourceResolver resolver = serviceResolver();
        if (resolver == null) {
            return 0;
        }
        try {
            Resource base = resolver.getResource(BASE_PATH);
            if (base == null) {
                return 0;
            }
            long cutoff = System.currentTimeMillis() - Math.max(60_000L, maxAgeMillis);
            int removed = 0;
            for (Resource child : base.getChildren()) {
                ValueMap values = child.getValueMap();
                // A request record always carries a status. A node without one is not ours (an
                // older build wrote quarantine groups under this tree), so it is left alone.
                if (!values.containsKey("status")) {
                    continue;
                }
                Date created = values.get("created", Date.class);
                // No stamp means the age cannot be proven; a human decides, not the sweeper.
                if (created == null || created.getTime() >= cutoff) {
                    continue;
                }
                resolver.delete(child);
                removed++;
            }
            if (removed > 0) {
                resolver.commit();
            }
            return removed;
        } catch (Exception exception) {
            resolver.revert();
            LOG.warn("Unable to purge old action request records", exception);
            return 0;
        } finally {
            resolver.close();
        }
    }

    // --- plumbing -------------------------------------------------------------------------------

    /**
     * Sling's {@code Resource} is read-only for properties; a mutable map is applied through the
     * ValueMap's own adaptTo, which both {@code Resource} implementations support.
     */
    private static void modify(Resource node, Map<String, Object> properties) throws PersistenceException {
        ModifiableValueMap map = node.adaptTo(ModifiableValueMap.class);
        if (map == null) {
            throw new PersistenceException("The action request node is not modifiable: " + node.getPath());
        }
        map.putAll(properties);
    }

    private static Set<String> readApplied(ValueMap properties) {
        Set<String> ids = new LinkedHashSet<>();
        Object value = properties.get(APPLIED_PROPERTY);
        if (value instanceof String[] array) {
            Collections.addAll(ids, array);
        } else if (value instanceof Collection<?> collection) {
            for (Object item : collection) {
                if (item != null) {
                    ids.add(String.valueOf(item));
                }
            }
        } else if (value instanceof String text && !text.isBlank()) {
            ids.add(text);
        }
        ids.removeIf(id -> id == null || id.isBlank());
        return ids;
    }

    /**
     * Creates the full path down to {@link #BASE_PATH}.
     *
     * <p>Returning the grandparent when {@code requests} was missing silently wrote every request
     * node to {@code /var/aem-job-manager/<uuid>} while every read looked under
     * {@code /var/aem-job-manager/requests/<uuid>} - the idempotency guarantee quietly became
     * "none". So each segment is created explicitly and a segment that cannot be created is a
     * failure, not a fallback.</p>
     */
    private Resource ensureParent(ResourceResolver resolver) throws PersistenceException {
        Resource requests = resolver.getResource(BASE_PATH);
        if (requests != null) {
            return requests;
        }
        Resource var = resolver.getResource("/var");
        if (var == null) {
            throw new PersistenceException("/var does not exist");
        }
        Resource root = resolver.getResource("/var/aem-job-manager");
        if (root == null) {
            root = resolver.create(var, "aem-job-manager", folder());
        }
        requests = resolver.getResource(BASE_PATH);
        if (requests == null) {
            requests = resolver.create(root, "requests", folder());
        }
        return requests;
    }

    private static Map<String, Object> folder() {
        return Map.of(JcrConstants.JCR_PRIMARYTYPE, "sling:Folder");
    }

    private ResourceResolver serviceResolver() {
        Optional<ResourceResolver> opened =
                ServiceResolvers.tryOpen(resolverFactory, settings.writeSubservice());
        if (opened.isEmpty()) {
            LOG.warn("The action request store has no service resolver");
            return null;
        }
        return opened.get();
    }

    private static String path(String requestId) {
        return BASE_PATH + "/" + requestId;
    }
}

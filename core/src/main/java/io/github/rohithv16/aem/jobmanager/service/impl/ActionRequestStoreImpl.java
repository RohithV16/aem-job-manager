package io.github.rohithv16.aem.jobmanager.service.impl;

import io.github.rohithv16.aem.jobmanager.service.ActionRequestStore;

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
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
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
    private static final String KEY_STATUS = "status";
    private static final String KEY_CREATED = "created";
    private static final String KEY_FINGERPRINT = "fingerprint";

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
            String status = properties.get(KEY_STATUS, STATUS_IN_PROGRESS);
            java.util.Date created = properties.get(KEY_CREATED, java.util.Date.class);
            String json = properties.get("result", String.class);
            JobDtos.ActionResponse response = parseResponse(json, requestId);
            return new Entry(status, properties.get(KEY_FINGERPRINT, String.class),
                    created == null ? 0L : created.getTime(), response);
        } catch (RuntimeException exception) {
            LOG.warn("Unable to read action request {}", requestId, exception);
            return null;
        } finally {
            resolver.close();
        }
    }

    private static JobDtos.ActionResponse parseResponse(String json, String requestId) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return Json.MAPPER.readValue(json, JobDtos.ActionResponse.class);
        } catch (Exception exception) {
            // A stored result we cannot read must not be replayed as if it were a success.
            LOG.warn("Stored action request {} has an unreadable result", requestId, exception);
            return null;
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
                String status = properties.get(KEY_STATUS, STATUS_IN_PROGRESS);
                java.util.Date created = properties.get(KEY_CREATED, java.util.Date.class);
                boolean stale = created == null
                        || System.currentTimeMillis() - created.getTime() > STALE_CLAIM_MS;
                // INCOMPLETE is reclaimable at once only when an applied marker exists: it means
                // the batch ran and its result was not stored, so the retry must skip the marked
                // jobs rather than wait for a stale window or start over. INCOMPLETE with no
                // applied marker means the marker write itself failed: which item ran is unknown,
                // so the claim must never be reclaimed and the action must not run again.
                boolean incomplete = STATUS_INCOMPLETE.equals(status);
                boolean hasApplied = !readApplied(properties).isEmpty();
                if (STATUS_COMPLETED.equals(status)
                        || (incomplete && !hasApplied)
                        || (!stale && !incomplete)) {
                    return false;
                }
                // Recover in place: keep the applied markers and restart the clock. A different
                // fingerprint means the id was reused for another batch: refuse instead of
                // deleting the old record and silently running the new batch.
                String stored = properties.get(KEY_FINGERPRINT, String.class);
                if (stored != null && !stored.equals(fingerprint)) {
                    return false;
                } else {
                    Map<String, Object> reclaim = new LinkedHashMap<>();
                    reclaim.put(KEY_STATUS, STATUS_IN_PROGRESS);
                    reclaim.put(KEY_FINGERPRINT, fingerprint);
                    reclaim.put("action", action);
                    reclaim.put("actor", actor);
                    reclaim.put("jobCount", (long) jobCount);
                    reclaim.put(KEY_CREATED, java.util.Date.from(Instant.now()));
                    modify(existing, reclaim);
                    resolver.commit();
                    return true;
                }
            }
            // The store itself is broken (missing path or ACL). That is not a conflict, and it
            // must be loud: claim()'s caller maps a throw to 503 REQUEST_STORE_UNAVAILABLE. The
            // session is reverted once, by the RuntimeException handler below.
            Resource parent = ensureParentOrThrow(resolver, requestId);
            Map<String, Object> properties = new LinkedHashMap<>();
            properties.put(JcrConstants.JCR_PRIMARYTYPE, JcrConstants.NT_UNSTRUCTURED);
            properties.put(KEY_STATUS, STATUS_IN_PROGRESS);
            properties.put(KEY_FINGERPRINT, fingerprint);
            properties.put("action", action);
            properties.put("actor", actor);
            properties.put("jobCount", (long) jobCount);
            properties.put(KEY_CREATED, java.util.Date.from(Instant.now()));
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

    private Resource ensureParentOrThrow(ResourceResolver resolver, String requestId) {
        try {
            return ensureParent(resolver);
        } catch (PersistenceException exception) {
            LOG.warn("Unable to claim action request {}: the request store is not writable",
                    requestId, exception);
            throw new IllegalStateException("The action request store is not writable.", exception);
        }
    }

    @Override
    public Set<String> applied(String requestId) {
        ResourceResolver resolver = serviceResolver();
        if (resolver == null) {
            // Fail closed: treating an unreadable store as "nothing applied" would make a retry
            // re-execute a whole batch that may already have been applied.
            throw new IllegalStateException("The action request store is unavailable.");
        }
        try {
            Resource node = resolver.getResource(path(requestId));
            if (node == null) {
                return Set.of();
            }
            return readApplied(node.getValueMap());
        } catch (RuntimeException exception) {
            LOG.warn("Unable to read applied markers for action request {}", requestId, exception);
            throw new IllegalStateException(
                    "Unable to read the applied markers for this request.", exception);
        } finally {
            resolver.close();
        }
    }

    @Override
    public boolean markApplied(String requestId, String jobId) {
        if (jobId == null || jobId.isBlank()) {
            return true;
        }
        ResourceResolver resolver = serviceResolver();
        if (resolver == null) {
            return false;
        }
        try {
            Resource node = resolver.getResource(path(requestId));
            if (node == null) {
                return false;
            }
            Set<String> applied = new LinkedHashSet<>(readApplied(node.getValueMap()));
            if (!applied.add(jobId)) {
                return true;
            }
            Map<String, Object> properties = new LinkedHashMap<>();
            properties.put(APPLIED_PROPERTY, applied.toArray(new String[0]));
            modify(node, properties);
            resolver.commit();
            return true;
        } catch (Exception exception) {
            // The marker is the recovery record. If it cannot be written the next reclaim may
            // re-execute this item, so the caller must stop the batch and fail the request.
            LOG.warn("Unable to record applied marker {} for action request {}", jobId, requestId, exception);
            resolver.revert();
            return false;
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
            properties.put(KEY_STATUS, STATUS_COMPLETED);
            properties.put("result", Json.MAPPER.writeValueAsString(response));
            properties.put("completed", java.util.Date.from(Instant.now()));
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
            values.put(KEY_STATUS, STATUS_INCOMPLETE);
            values.put("incompleteAt", java.util.Date.from(Instant.now()));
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
            // Fail loud so the nightly retention run records RETENTION / ERROR instead of
            // mistaking an unavailable store for "nothing to remove".
            LOG.warn("Unable to purge old action request records: the store resolver is unavailable");
            throw new IllegalStateException("The action request store is unavailable.");
        }
        try {
            long cutoff = System.currentTimeMillis() - Math.max(60_000L, maxAgeMillis);
            // Two phases: collect every expired path before deleting anything, so deleting a
            // child cannot invalidate the live getChildren() iterator mid-sweep.
            // Both action/trigger requests and quarantine redrive idempotency records share the
            // same retention window and status/created fields.
            List<String> expired = new ArrayList<>();
            for (String rootPath : List.of(BASE_PATH,
                    io.github.rohithv16.aem.jobmanager.config.AemRepositoryPaths.REDRIVE_REQUESTS_PATH)) {
                Resource base = resolver.getResource(rootPath);
                if (base == null) {
                    continue;
                }
                for (Resource child : base.getChildren()) {
                    // A request record always carries a status. A node without one is not ours, so it
                    // is left alone.
                    if (isExpiredRequest(child.getValueMap(), cutoff)) {
                        expired.add(child.getPath());
                    }
                }
            }
            int removed = 0;
            int pending = 0;
            for (String path : expired) {
                Resource child = resolver.getResource(path);
                if (child != null) {
                    resolver.delete(child);
                    removed++;
                    pending++;
                    if (pending >= 200) {
                        resolver.commit();
                        pending = 0;
                    }
                }
            }
            if (pending > 0) {
                resolver.commit();
            }
            return removed;
        } catch (Exception exception) {
            resolver.revert();
            LOG.warn("Unable to purge old action request records", exception);
            throw new IllegalStateException("Unable to purge old action request records.", exception);
        } finally {
            resolver.close();
        }
    }

    private static boolean isExpiredRequest(ValueMap values, long cutoff) {
        if (!values.containsKey(KEY_STATUS)) {
            return false;
        }
        java.util.Date created = values.get(KEY_CREATED, java.util.Date.class);
        // No stamp means the age cannot be proven; a human decides, not the sweeper.
        return created != null && created.getTime() < cutoff;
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
        Resource varResource = resolver.getResource("/var");
        if (varResource == null) {
            throw new PersistenceException("/var does not exist");
        }
        Resource root = resolver.getResource("/var/aem-job-manager");
        if (root == null) {
            root = resolver.create(varResource, "aem-job-manager", folder());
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

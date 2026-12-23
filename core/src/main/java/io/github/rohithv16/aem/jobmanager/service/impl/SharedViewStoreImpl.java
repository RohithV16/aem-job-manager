package io.github.rohithv16.aem.jobmanager.service.impl;

import io.github.rohithv16.aem.jobmanager.service.SharedViewStore;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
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

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * JCR-backed team-wide saved views.
 *
 * <p>One {@code nt:unstructured} child per view under {@link #BASE_PATH}, written through the write
 * service subservice. The id is a slug of the name and is therefore already a legal node name, so
 * unlike the elevation records the node name <em>is</em> the identity — no hash, no second lookup,
 * and {@code owner(id)} is a read of one known path.</p>
 *
 * <p>Validation lives here as well as in the servlet on purpose: the servlet maps the stable codes
 * to HTTP, and the store refuses to write a record the console could not render (an id that is not
 * link-safe, a name longer than the bar can show, a filter blob past the size the endpoint accepts).
 * The two limits are the same numbers {@code ui.frontend/src/lib/views.ts} uses.</p>
 */
@Component(service = SharedViewStore.class, immediate = true)
public class SharedViewStoreImpl implements SharedViewStore {

    private static final Logger LOG = LoggerFactory.getLogger(SharedViewStoreImpl.class);

    /** Exactly the rule the route applies to {@code ?view=} and the browser applies to a saved id. */
    private static final Pattern ID = Pattern.compile("^[a-z0-9][a-z0-9-]{0,31}$");

    private static final String NAME = "name";
    private static final String FILTERS = "filters";
    private static final String CREATED_BY = "createdBy";
    private static final String SAVED_AT = "savedAt";

    @Reference
    private ResourceResolverFactory resolverFactory;

    @Reference
    private JobManagerSettings settings;

    @Override
    public List<View> list() {
        ResourceResolver resolver = serviceResolver();
        if (resolver == null) {
            throw new IllegalStateException(
                    "The shared views store is unavailable: no service resolver.");
        }
        try {
            Resource store = resolver.getResource(BASE_PATH);
            if (store == null) {
                // Repoinit has not created the folder yet: no views is the honest answer.
                return List.of();
            }
            List<View> views = new ArrayList<>();
            for (Resource node : store.getChildren()) {
                View view = map(node);
                if (view != null) {
                    views.add(view);
                }
            }
            // Newest first: the view the team just saved is the one the bar should offer first.
            views.sort(Comparator.comparingLong(View::savedAt).reversed()
                    .thenComparing(View::name, String.CASE_INSENSITIVE_ORDER));
            return views;
        } catch (RuntimeException exception) {
            LOG.warn("Unable to list the shared views", exception);
            throw new IllegalStateException("The shared views store is unavailable.", exception);
        } finally {
            resolver.close();
        }
    }

    @Override
    public synchronized View save(String id, String name, String filtersJson, String createdBy) {
        String viewId = requireId(id);
        String viewName = requireName(name);
        String filters = requireFilters(filtersJson);
        ResourceResolver resolver = serviceResolver();
        if (resolver == null) {
            throw new IllegalStateException(
                    "The shared views store is unavailable: no service resolver.");
        }
        try {
            Resource store = resolver.getResource(BASE_PATH);
            if (store == null) {
                throw new IllegalStateException("The shared views store has no path.");
            }
            Resource node = resolver.getResource(BASE_PATH + "/" + viewId);
            if (hasNameConflict(store, node, viewId, viewName)) {
                throw new IllegalArgumentException("VIEW_NAME_CONFLICT");
            }
            long savedAt = System.currentTimeMillis();
            String owner = createdBy == null || createdBy.isBlank() ? "unknown" : createdBy.trim();
            if (node == null) {
                Map<String, Object> properties = new LinkedHashMap<>();
                properties.put(JcrConstants.JCR_PRIMARYTYPE, JcrConstants.NT_UNSTRUCTURED);
                properties.put(NAME, viewName);
                properties.put(FILTERS, filters);
                properties.put(CREATED_BY, owner);
                properties.put(SAVED_AT, savedAt);
                resolver.create(store, viewId, properties);
            } else {
                ValueMap current = node.getValueMap();
                String storedOwner = current.get(CREATED_BY, String.class);
                if (storedOwner != null && !storedOwner.isBlank()) {
                    // An update never transfers the view: the creator stays the creator, and the
                    // servlet has already refused a save by anyone else.
                    owner = storedOwner;
                }
                ModifiableValueMap values = node.adaptTo(ModifiableValueMap.class);
                if (values == null) {
                    throw new IllegalStateException("The shared view is not modifiable.");
                }
                values.put(NAME, viewName);
                values.put(FILTERS, filters);
                values.put(CREATED_BY, owner);
                values.put(SAVED_AT, savedAt);
            }
            resolver.commit();
            return new View(viewId, viewName, filters, owner, savedAt);
        } catch (PersistenceException exception) {
            resolver.revert();
            throw new IllegalStateException("Unable to write the shared view.", exception);
        } finally {
            resolver.close();
        }
    }

    @Override
    public boolean delete(String id) {
        String viewId = requireId(id);
        ResourceResolver resolver = serviceResolver();
        if (resolver == null) {
            throw new IllegalStateException("The shared views store has no service resolver.");
        }
        try {
            Resource node = resolver.getResource(BASE_PATH + "/" + viewId);
            if (node == null) {
                return false;
            }
            resolver.delete(node);
            resolver.commit();
            return true;
        } catch (PersistenceException exception) {
            resolver.revert();
            // Loud, not "not found": the caller already established that the view exists, so a
            // failed removal must not read as a successful one.
            throw new IllegalStateException("Unable to remove the shared view.", exception);
        } finally {
            resolver.close();
        }
    }

    @Override
    public String owner(String id) {
        String viewId = validateId(id);
        if (viewId == null) {
            return null;
        }
        ResourceResolver resolver = serviceResolver();
        if (resolver == null) {
            throw new IllegalStateException(
                    "The shared views store is unavailable: no service resolver.");
        }
        try {
            Resource node = resolver.getResource(BASE_PATH + "/" + viewId);
            return node == null ? null : node.getValueMap().get(CREATED_BY, String.class);
        } catch (RuntimeException exception) {
            LOG.warn("Unable to read the owner of the shared view {}", viewId, exception);
            throw new IllegalStateException("The shared views store is unavailable.", exception);
        } finally {
            resolver.close();
        }
    }

    /** A stored node as a view, or null when it is not one this console wrote. */
    private static View map(Resource node) {
        ValueMap values = node.getValueMap();
        String id = node.getName();
        if (!ID.matcher(id).matches()) {
            return null;
        }
        String name = values.get(NAME, String.class);
        String filters = values.get(FILTERS, String.class);
        if (name == null || name.isBlank() || filters == null) {
            // A node the console cannot render is not a view; skipping it keeps the list honest.
            return null;
        }
        String createdBy = values.get(CREATED_BY, String.class);
        Long savedAt = values.get(SAVED_AT, Long.class);
        return new View(id, name, filters, createdBy == null ? "" : createdBy,
                savedAt == null ? 0L : savedAt);
    }

    private static String requireId(String id) {
        String viewId = validateId(id);
        if (viewId == null) {
            throw new IllegalArgumentException("VIEW_ID_INVALID");
        }
        return viewId;
    }

    /** The normalised id, or null when it is not link-safe. */
    private static String validateId(String id) {
        String value = id == null ? "" : id.trim().toLowerCase(java.util.Locale.ROOT);
        return ID.matcher(value).matches() ? value : null;
    }

    /**
     * Case-insensitive, whitespace-normalised uniqueness across stored views. The view being
     * updated is exempt so a no-op rename or filter edit never conflicts with itself; legacy
     * duplicate records stay readable and can keep their own names. Synchronized at the save
     * boundary for in-process writers (Sling's shared repository has no distributed lock here).
     */
    private static boolean hasNameConflict(Resource store, Resource targetNode, String targetId,
                                           String name) {
        String wanted = normalizeName(name);
        if (targetNode != null) {
            View target = map(targetNode);
            if (target != null && target.id().equals(targetId)
                    && normalizeName(target.name()).equalsIgnoreCase(wanted)) {
                // A view keeping its own normalized name can still be updated when a legacy
                // duplicate record with the same name predates this check.
                return false;
            }
        }
        for (Resource node : store.getChildren()) {
            View existing = map(node);
            if (existing == null || existing.id().equals(targetId)) {
                continue;
            }
            if (normalizeName(existing.name()).equalsIgnoreCase(wanted)) {
                return true;
            }
        }
        return false;
    }

    private static String requireName(String name) {
        String value = normalizeName(name);
        if (value.isEmpty() || value.length() > MAX_NAME_LENGTH) {
            throw new IllegalArgumentException("VIEW_NAME_INVALID");
        }
        return value;
    }

    private static String normalizeName(String name) {
        return name == null ? "" : name.replaceAll("\\s+", " ").trim();
    }

    private static String requireFilters(String filtersJson) {
        if (filtersJson == null || filtersJson.isBlank()) {
            throw new IllegalArgumentException("VIEW_FILTERS_INVALID");
        }
        if (filtersJson.length() > MAX_FILTERS_LENGTH) {
            throw new IllegalArgumentException("VIEW_TOO_LARGE");
        }
        JsonNode parsed;
        try (JsonParser parser = Json.MAPPER.createParser(filtersJson)) {
            parsed = Json.MAPPER.readTree(parser);
            // readTree stops after the first value, so `{...} trailing` would otherwise be
            // stored even though JSON.parse on the client rejects it and falls back to defaults.
            if (parser.nextToken() != null) {
                parsed = null;
            }
        } catch (IOException | RuntimeException exception) {
            throw new IllegalArgumentException("VIEW_FILTERS_INVALID");
        }
        if (parsed == null || !parsed.isObject()) {
            throw new IllegalArgumentException("VIEW_FILTERS_INVALID");
        }
        return filtersJson;
    }

    private ResourceResolver serviceResolver() {
        Optional<ResourceResolver> opened =
                ServiceResolvers.tryOpen(resolverFactory, settings.writeSubservice());
        if (opened.isEmpty()) {
            LOG.warn("The shared views store has no service resolver");
            return null;
        }
        return opened.get();
    }
}

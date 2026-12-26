package io.github.rohithv16.aem.jobmanager.api.servlet;

import io.github.rohithv16.aem.jobmanager.api.ApiResources;
import io.github.rohithv16.aem.jobmanager.api.service.ConsoleContext;
import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.api.support.ApiServlet;
import io.github.rohithv16.aem.jobmanager.api.support.ApiSupport;
import io.github.rohithv16.aem.jobmanager.api.support.JobActionPolicy;
import io.github.rohithv16.aem.jobmanager.api.support.RequestGuard;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.security.TopicPolicy;
import io.github.rohithv16.aem.jobmanager.service.SharedViewStore;
import io.github.rohithv16.aem.jobmanager.util.Json;
import org.apache.sling.api.SlingHttpServletRequest;
import org.apache.sling.api.SlingHttpServletResponse;
import org.apache.sling.servlets.annotations.SlingServletResourceTypes;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

import javax.servlet.Servlet;
import javax.servlet.ServletException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code …/api/views} team-wide saved filter views, bound to the
 * {@link ApiResources#VIEWS} resource type.
 *
 * <pre>
 * GET                     → {"views":[{"id","name","filters","createdBy","savedAt"}]}
 * POST  {"id","name","filters"}  → upsert; audited VIEW_SAVE
 * DELETE ?id=&lt;id&gt;      → remove; audited VIEW_DELETE
 * </pre>
 *
 * <p>Shared views are curated by administrators: any viewer may use one, but only an
 * administrator ({@link ApiSupport#isAdmin}) may create, replace or remove one, and every write is
 * audited INTENT-first through the one {@link ApiSupport#recordAudit} path. {@code filters} is the
 * serialised filter object the address bar uses, capped at
 * {@link SharedViewStore#MAX_FILTERS_LENGTH} characters.
 * </p>
 */
@Component(service = Servlet.class,
        property = "sling.servlet.description=AEM Job Manager - team-wide saved views")
@SlingServletResourceTypes(
        resourceTypes = ApiResources.VIEWS,
        methods = {"GET", "POST", "DELETE"},
        extensions = "json")
public class ViewsServlet extends ApiServlet {

    private static final String SHARED_VIEW_PREFIX = "Shared view ";

    @Reference
    private transient SharedViewStore views;

    @Reference
    private transient ConsoleContext context;

    @Override
    protected void doGet(SlingHttpServletRequest request, SlingHttpServletResponse response)
            throws ServletException, IOException {
        try {
            // Any role at or above viewer: reading the team's saved views is reading the list.
            JobDtos.Capabilities capabilities = requireView(request, context);
            List<Map<String, Object>> body = new ArrayList<>();
            List<SharedViewStore.View> stored = listViews();
            for (SharedViewStore.View view : stored == null ? List.<SharedViewStore.View>of() : stored) {
                body.add(map(view, capabilities));
            }
            noStore(response);
            writeJson(response, 200, Map.of("views", body));
        } catch (ApiException exception) {
            writeError(response, exception);
        } catch (Exception exception) {
            handle(response, exception);
        }
    }

    @Override
    protected void doPost(SlingHttpServletRequest request, SlingHttpServletResponse response)
            throws ServletException, IOException {
        long started = System.currentTimeMillis();
        try {
            JobDtos.Capabilities capabilities = requireView(request, context);
            // The tier gate is a property of the instance, so it runs before CSRF and before
            // any payload is read; a publish instance never looks like a permission problem.
            context.requireWriteTier();
            RequestGuard.requirePost(request);
            requireAdmin(capabilities);
            if (!capabilities.writable()) {
                throw new ApiException(403, JobActionPolicy.READ_ONLY,
                        "The console is in read-only mode. Shared views cannot be changed.");
            }
            Map<String, Object> payload = ApiSupport.readPayload(request);
            String id = string(payload.get("id"));
            String name = string(payload.get("name"));
            String filters = string(payload.get("filters"));
            if (id == null || name == null || filters == null) {
                throw ApiException.badRequest("A view id, name and filter payload are required.");
            }
            if (filters.length() > SharedViewStore.MAX_FILTERS_LENGTH) {
                // Flagged before the store is touched, because the operator's fix is a narrower
                // filter (usually a smaller `q`), not a repository repair.
                throw new ApiException(400, "VIEW_TOO_LARGE",
                        "The filter payload is " + filters.length() + " characters; the limit is "
                                + SharedViewStore.MAX_FILTERS_LENGTH + ".");
            }
            String actor = ApiSupport.userId(request);
            // requireAdmin above is the whole ownership rule now: an administrator may replace
            // any view, and the original creator is preserved by the store for display/audit.
            Map<String, String> metadata = new LinkedHashMap<>();
            metadata.put("viewId", id);
            metadata.put("viewName", name);
            boolean audited = audit(new ApiSupport.AuditParameters(request, context, capabilities,
                    "VIEW_SAVE", null, null, "INTENT",
                    "Shared view '" + name + "' save requested.", started, metadata));
            // INTENT first, the same rule every other write follows: a change that cannot be
            // audited is not applied.
            if (!audited) {
                throw new ApiException(503, "AUDIT_UNAVAILABLE",
                        "The audit trail is unavailable, so the shared view was not saved.");
            }
            SharedViewStore.View saved;
            try {
                saved = saveView(id, name, filters, actor);
            } catch (RuntimeException exception) {
                auditFailure(request, context, capabilities, "VIEW_SAVE", null, null,
                        "Shared view save failed: " + exception.getMessage(), started, metadata,
                        exception);
                throw exception;
            }
            audit(new ApiSupport.AuditParameters(request, context, capabilities,
                    "VIEW_SAVE", null, null, "OK",
                    "Shared view '" + saved.name() + "' saved as " + saved.id() + ".", started,
                    metadata));
            noStore(response);
            writeJson(response, 200, map(saved, capabilities));
        } catch (ApiException exception) {
            writeError(response, exception);
        } catch (Exception exception) {
            handle(response, exception);
        }
    }

    @Override
    protected void doDelete(SlingHttpServletRequest request, SlingHttpServletResponse response)
            throws ServletException, IOException {
        long started = System.currentTimeMillis();
        try {
            JobDtos.Capabilities capabilities = requireView(request, context);
            context.requireWriteTier();
            // A body-less write has no JSON content type to check, so it uses the CSRF/origin guard.
            RequestGuard.requireWrite(request);
            requireAdmin(capabilities);
            if (!capabilities.writable()) {
                throw new ApiException(403, JobActionPolicy.READ_ONLY,
                        "The console is in read-only mode. Shared views cannot be changed.");
            }
            String id = param(request, "id", null);
            if (id == null) {
                throw new ApiException(400, "VIEW_ID_REQUIRED", "A view id is required.");
            }
            String viewId = normalize(id);
            String owner = readOwner(viewId);
            if (owner == null) {
                throw ApiException.notFound("No shared view with that id exists.");
            }
            // requireAdmin above is the whole ownership rule now (see doPost).
            Map<String, String> metadata = new LinkedHashMap<>();
            metadata.put("viewId", viewId);
            metadata.put("viewOwner", owner);
            boolean audited = audit(new ApiSupport.AuditParameters(request, context, capabilities,
                    "VIEW_DELETE", null, null, "INTENT",
                    SHARED_VIEW_PREFIX + viewId + " removal requested.", started, metadata));
            if (!audited) {
                throw new ApiException(503, "AUDIT_UNAVAILABLE",
                        "The audit trail is unavailable, so the shared view was not removed.");
            }
            boolean removed;
            try {
                removed = deleteView(viewId);
            } catch (RuntimeException exception) {
                auditFailure(request, context, capabilities, "VIEW_DELETE", null, null,
                        "Shared view removal failed: " + exception.getMessage(), started, metadata,
                        exception);
                throw exception;
            }
            audit(new ApiSupport.AuditParameters(request, context, capabilities,
                    "VIEW_DELETE", null, null, removed ? "OK" : "NOT_FOUND",
                    removed ? SHARED_VIEW_PREFIX + viewId + " removed."
                            : SHARED_VIEW_PREFIX + viewId + " was gone.",
                    started, metadata));
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("id", viewId);
            body.put("deleted", removed);
            noStore(response);
            writeJson(response, 200, body);
        } catch (ApiException exception) {
            writeError(response, exception);
        } catch (Exception exception) {
            handle(response, exception);
        }
    }

    /**
     * Creating, replacing or removing a shared view is an administrator action — the admin role
     * ({@link ApiSupport#isAdmin}), never an action flag such as `canStop`, which is false whenever
     * that unrelated action is switched off. Everyone may still read and apply shared views
     * (doGet), so the triage presets stay available to the whole team while the set itself is
     * curated in one place.
     */
    private static void requireAdmin(JobDtos.Capabilities capabilities) {
        if (!io.github.rohithv16.aem.jobmanager.api.support.ApiSupport.isAdmin(capabilities)) {
            throw new ApiException(403, "ROLE_TOO_LOW",
                    "Saving or removing a shared view requires the administrator role.");
        }
    }

    /** The wire shape; {@code filters} stays a JSON string so the client parses one format. */
    private static Map<String, Object> map(SharedViewStore.View view,
                                          JobDtos.Capabilities capabilities) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", view.id());
        body.put("name", view.name());
        body.put("filters", scopeFilters(view.filtersJson(), capabilities));
        body.put("createdBy", view.createdBy());
        body.put("savedAt", view.savedAt());
        return body;
    }

    /**
     * administrators see admin-saved views verbatim. A topic-scoped non-admin must never
     * receive out-of-scope topic names from {@code filters.topics} (or echoed in free-text fields
     * such as {@code q}); in-scope views remain readable and unchanged.
     */
    static String scopeFilters(String filtersJson, JobDtos.Capabilities capabilities) {
        if (filtersJson == null || ApiSupport.isAdmin(capabilities)
                || capabilities == null || capabilities.topicPrefixes() == null) {
            return filtersJson;
        }
        Map<String, Object> filters;
        try {
            filters = Json.MAPPER.readValue(filtersJson,
                    new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() { });
        } catch (Exception exception) {
            return "{}";
        }
        if (filters == null) {
            return "{}";
        }
        List<String> disallowed = new ArrayList<>();
        Object topicField = filters.get("topic");
        if (topicField instanceof String topic && !TopicPolicy.allows(
                capabilities.topicPrefixes(), topic)) {
            disallowed.add(topic);
            filters.remove("topic");
        }
        Object topicsField = filters.get("topics");
        if (topicsField instanceof List<?> topics) {
            List<String> allowed = new ArrayList<>();
            for (Object entry : topics) {
                if (entry instanceof String topic) {
                    if (TopicPolicy.allows(capabilities.topicPrefixes(), topic)) {
                        allowed.add(topic);
                    } else {
                        disallowed.add(topic);
                    }
                }
            }
            filters.put("topics", allowed);
        }
        // Scrub out-of-scope topic names from string filter values (e.g. `q`) without
        // clobbering free-text JCR paths (/content/...), URLs, or dates (2026/01/01).
        for (Map.Entry<String, Object> entry : filters.entrySet()) {
            if (entry.getValue() instanceof String text) {
                String scrubbed = text;
                for (String topic : disallowed) {
                    if (!topic.isEmpty() && scrubbed.contains(topic)) {
                        scrubbed = scrubbed.replace(topic, "[redacted]");
                    }
                }
                if ("topic".equals(entry.getKey()) && !scrubbed.isEmpty()
                        && !"[redacted]".equals(scrubbed)
                        && !TopicPolicy.allows(capabilities.topicPrefixes(), scrubbed)) {
                    scrubbed = "[redacted]";
                }
                entry.setValue(scrubbed);
            }
        }
        try {
            return Json.MAPPER.writeValueAsString(filters);
        } catch (Exception exception) {
            return "{}";
        }
    }

    /** Maps the store's stable reason codes to the endpoint's HTTP answers. */
    private static ApiException refused(IllegalArgumentException exception) {
        String code = exception.getMessage();
        if ("VIEW_TOO_LARGE".equals(code)) {
            return new ApiException(400, "VIEW_TOO_LARGE",
                    "The filter payload is too large; the limit is "
                            + SharedViewStore.MAX_FILTERS_LENGTH + " characters.");
        }
        if ("VIEW_ID_INVALID".equals(code)) {
            return new ApiException(400, "VIEW_ID_INVALID",
                    "A view id is lowercase letters, digits and dashes, at most 32 characters.");
        }
        if ("VIEW_NAME_INVALID".equals(code)) {
            return new ApiException(400, "VIEW_NAME_INVALID",
                    "A view name is required and may not exceed "
                            + SharedViewStore.MAX_NAME_LENGTH + " characters.");
        }
        if ("VIEW_NAME_CONFLICT".equals(code)) {
            return new ApiException(409, "VIEW_NAME_CONFLICT",
                    "Another shared view already uses that name (compared case-insensitively "
                            + "with whitespace collapsed). Choose a different name.");
        }
        if ("VIEW_FILTERS_INVALID".equals(code)) {
            return new ApiException(400, "VIEW_FILTERS_INVALID",
                    "The filters field must be a JSON object serialized as a string within "
                            + SharedViewStore.MAX_FILTERS_LENGTH + " characters.");
        }
        return new ApiException(400, "VIEW_INVALID", "The view is not valid.");
    }

    private List<SharedViewStore.View> listViews() {
        try {
            return views.list();
        } catch (RuntimeException exception) {
            throw storeUnavailable("The shared views could not be read.", exception);
        }
    }

    private SharedViewStore.View saveView(String id, String name, String filters, String actor) {
        try {
            return views.save(id, name, filters, actor);
        } catch (IllegalArgumentException exception) {
            throw refused(exception);
        } catch (IllegalStateException exception) {
            throw new ApiException(503, "VIEW_STORE_UNAVAILABLE",
                    "The shared view could not be written, so nothing changed.", exception);
        }
    }

    private boolean deleteView(String id) {
        try {
            return views.delete(id);
        } catch (IllegalArgumentException exception) {
            throw refused(exception);
        } catch (IllegalStateException exception) {
            throw new ApiException(503, "VIEW_STORE_UNAVAILABLE",
                    "The shared view could not be removed, so nothing changed.", exception);
        }
    }

    /** Ownership is a security decision, so a store read failure must refuse rather than return null. */
    private String readOwner(String id) {
        try {
            return views.owner(id);
        } catch (IllegalArgumentException exception) {
            throw refused(exception);
        } catch (RuntimeException exception) {
            throw storeUnavailable("The shared view ownership could not be read.", exception);
        }
    }

    private static ApiException storeUnavailable(String message, RuntimeException cause) {
        return new ApiException(503, "VIEW_STORE_UNAVAILABLE", message, cause);
    }

    /** Ids are lowercase by contract; normalising here means a link and a save agree on one id. */
    private static String normalize(String value) {
        return value == null ? null : value.trim().toLowerCase(java.util.Locale.ROOT);
    }

    private static String string(Object value) {
        return value instanceof String text && !text.isBlank() ? text.trim() : null;
    }
}

package io.github.rohithv16.aem.jobmanager.api;

import com.fasterxml.jackson.annotation.JsonAnyGetter;
import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.core.type.TypeReference;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.security.RoleResolver;
import io.github.rohithv16.aem.jobmanager.service.JobQuery;
import io.github.rohithv16.aem.jobmanager.service.JobQueryService;
import io.github.rohithv16.aem.jobmanager.util.Json;
import org.apache.sling.api.SlingHttpServletRequest;
import org.apache.sling.api.SlingHttpServletResponse;
import org.apache.sling.models.annotations.Exporter;
import org.apache.sling.models.annotations.Model;
import org.apache.sling.models.annotations.injectorspecific.OSGiService;
import org.apache.sling.models.annotations.injectorspecific.ScriptVariable;
import org.apache.sling.models.annotations.injectorspecific.Self;

import javax.annotation.PostConstruct;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Sling Models exporter for the two read endpoints used by the console:
 *
 * <pre>
 * /apps/aem-job-manager/content/dashboard/jcr:content/api/list.model.json
 * /apps/aem-job-manager/content/dashboard/jcr:content/api/detail.model.json?id=...
 * </pre>
 *
 * <p>This is the same pattern as the M&amp;G jobs dashboard: the read model is a
 * request-scoped Jackson exporter, not a path-bound servlet. Writes and the small
 * meta/audit endpoints remain servlets because they have no natural resource.</p>
 */
@Model(
        adaptables = SlingHttpServletRequest.class,
        resourceType = {
                JobApiExportModel.RESOURCE_TYPE_LIST,
                JobApiExportModel.RESOURCE_TYPE_DETAIL
        }
)
@Exporter(name = "jackson", extensions = "json")
@JsonAutoDetect(
        fieldVisibility = JsonAutoDetect.Visibility.NONE,
        getterVisibility = JsonAutoDetect.Visibility.NONE,
        isGetterVisibility = JsonAutoDetect.Visibility.NONE
)
public class JobApiExportModel {

    public static final String RESOURCE_TYPE_LIST = "aem-job-manager/components/api/list";
    public static final String RESOURCE_TYPE_DETAIL = "aem-job-manager/components/api/detail";

    @Self
    private SlingHttpServletRequest request;

    @ScriptVariable
    private SlingHttpServletResponse response;

    @OSGiService
    private JobQueryService queryService;

    @OSGiService
    private RoleResolver roleResolver;

    @OSGiService
    private JobManagerSettings settings;

    private Map<String, Object> data = Map.of();

    @PostConstruct
    private void initialize() {
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("X-Content-Type-Options", "nosniff");
        try {
            JobDtos.Capabilities capabilities = roleResolver.capabilities(request.getResourceResolver());
            if (!capabilities.canView()) {
                response.setStatus(403);
                data = error("FORBIDDEN", "You are not a member of a Jobs console group.");
                return;
            }
            boolean detail = RESOURCE_TYPE_DETAIL.equals(request.getResource().getResourceType())
                    || request.getParameter("id") != null;
            Object result = detail
                    ? queryService.detail(request.getParameter("id"), capabilities)
                    : queryService.list(query(), capabilities);
            data = Json.MAPPER.convertValue(result, new TypeReference<Map<String, Object>>() { });
            response.setStatus(200);
        } catch (ApiException exception) {
            response.setStatus(exception.status());
            data = error(exception.code(), exception.getMessage());
        } catch (Exception exception) {
            response.setStatus(500);
            data = error("INTERNAL_ERROR", "The jobs query could not be completed.");
        }
    }

    @JsonAnyGetter
    public Map<String, Object> getData() {
        return data;
    }

    private JobQuery query() {
        String scope = param("scope", settings.defaultScope());
        String vendor = param("vendor", null);
        String queue = param("queue", null);
        String search = param("q", "");
        String sort = param("sort", "created");
        String order = param("order", "desc");
        int limit = intParam("limit", settings.defaultLimit());
        int cursor = intParam("cursor", 0);
        boolean includeDetails = booleanParam("includeDetails", false);
        Set<String> topics = ApiParams.values(request, "topic");
        Set<String> states = ApiParams.states(request);
        return new JobQuery(scope, topics, states, vendor, queue, search,
                ApiParams.instant(request, "from"), ApiParams.instant(request, "to"),
                limit, cursor, sort, order, includeDetails);
    }

    private String param(String name, String fallback) {
        String value = request.getParameter(name);
        return value == null || value.isBlank() ? fallback : value.trim();
    }

    private int intParam(String name, int fallback) {
        String value = request.getParameter(name);
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException exception) {
            throw ApiException.badRequest(name + " must be an integer.");
        }
    }

    private boolean booleanParam(String name, boolean fallback) {
        String value = request.getParameter(name);
        return value == null || value.isBlank() ? fallback : Boolean.parseBoolean(value);
    }

    private Map<String, Object> error(String code, String message) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", code);
        error.put("message", message == null ? "The request failed." : message);
        return Map.of("error", error);
    }
}

package io.github.rohithv16.aem.jobmanager.api.model;

import com.fasterxml.jackson.annotation.JsonAnyGetter;
import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.core.type.TypeReference;
import io.github.rohithv16.aem.jobmanager.api.service.ConsoleContext;
import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.api.support.ApiParams;
import io.github.rohithv16.aem.jobmanager.api.support.ApiSupport;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.service.JobQuery;
import io.github.rohithv16.aem.jobmanager.service.JobQueryService;
import io.github.rohithv16.aem.jobmanager.service.impl.JobQueryServiceImpl;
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
 * <p>The read model is a request-scoped Jackson exporter, not a path-bound servlet. Every
 * {@code .model.json} read endpoint is an exporter on the same {@code jcr:content/api} tree; the
 * remaining endpoints (writes, exports and the quarantine, views, trigger and attestation
 * resources) are servlets bound to the resource type rather than to a path.</p>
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

    private static final org.slf4j.Logger LOG =
            org.slf4j.LoggerFactory.getLogger(JobApiExportModel.class);

    public static final String RESOURCE_TYPE_LIST = "aem-job-manager/components/api/list";
    public static final String RESOURCE_TYPE_DETAIL = "aem-job-manager/components/api/detail";

    @Self
    private SlingHttpServletRequest request;

    @ScriptVariable
    private SlingHttpServletResponse response;

    @OSGiService
    private JobQueryService queryService;

    @OSGiService
    private JobManagerSettings settings;

    @OSGiService
    private ConsoleContext context;

    private Map<String, Object> data = Map.of();

    @PostConstruct
    private void initialize() {
        // One helper, one directive: the list/detail exporter and the servlets must not disagree.
        ApiSupport.noStore(response);
        try {
            // requireView, not context.capabilities(): it enforces the authenticated session, the
            // console role gate (canView), the rate limit and the impersonation write guard in one
            // place. Reading capabilities directly would skip those request-level guards.
            JobDtos.Capabilities capabilities = ApiSupport.requireView(request, context);
            long started = System.currentTimeMillis();
            boolean detail = RESOURCE_TYPE_DETAIL.equals(request.getResource().getResourceType());
            String id = detail ? request.getParameter("id") : null;
            if (id != null && !id.isBlank() && !JobQueryServiceImpl.isValid(id.trim())) {
                throw new ApiException(400, "INVALID_JOB_ID",
                        "The job id contains unsupported characters.");
            }
            Object result = detail
                    ? queryService.detail(id, capabilities)
                    : queryService.list(query(), capabilities);
            recordRead(capabilities, detail, result, started);
            data = Json.MAPPER.convertValue(result, new TypeReference<Map<String, Object>>() { });
            response.setStatus(200);
        } catch (ApiException exception) {
            response.setStatus(exception.status());
            data = error(exception.code(), exception.getMessage());
        } catch (Exception exception) {
            LOG.error("Jobs query failed", exception);
            response.setStatus(500);
            data = error("INTERNAL_ERROR", "The jobs query could not be completed.");
        }
    }

    /**
     * Read auditing, behind the single {@code auditReadOperations} switch (off by default).
     *
     * <p>A successful list or detail read is not a security event: at 10-1000 operators the read
     * rows bury the writes and every page view costs a JCR write. An installation that wants the
     * old behaviour turns the flag on.</p>
     */
    private void recordRead(JobDtos.Capabilities capabilities, boolean detail, Object result, long started) {
        if (!settings.auditReadOperations()) {
            return;
        }
        // (settings is used by recordRead and query defaults; keep a single injected reference.)
        try {
            if (detail) {
                if (!(result instanceof JobDtos.Job job)) {
                    return;
                }
                ApiSupport.recordAudit(new ApiSupport.AuditParameters(request, context, capabilities,
                        "VIEW", job.id(), job.topic(), "OK", "Opened job detail.", started,
                        Map.of("state", job.state() == null ? "" : job.state())));
                return;
            }
            if (result instanceof JobDtos.ListResponse page) {
                ApiSupport.recordAudit(new ApiSupport.AuditParameters(request, context, capabilities,
                        "LIST", null, null, "OK", "Listed jobs.", started,
                        Map.of("returned", Integer.toString(page.pagination().returned()),
                                "available", Integer.toString(page.pagination().available()))));
            }
        } catch (RuntimeException exception) {
            // A failed read-audit write must not break the read itself.
            LOG.warn("Unable to record read audit event", exception);
        }
    }

    @JsonAnyGetter
    public Map<String, Object> getData() {
        return data;
    }

    private JobQuery query() {
        String scope = ApiSupport.param(request, "scope", settings.defaultScope());
        String queue = ApiSupport.param(request, "queue", null);
        String search = ApiSupport.param(request, "q", "");
        String sort = ApiSupport.param(request, "sort", "created");
        String order = ApiSupport.param(request, "order", "desc");
        String cursor = ApiSupport.param(request, "cursor", null);
        boolean includeDetails = booleanParam("includeDetails", false);
        String group = ApiSupport.param(request, "group", null);
        String fingerprint = ApiSupport.param(request, "fingerprint", null);
        Set<String> topics = ApiParams.values(request, "topic");
        ApiParams.requireKnownStates(request);
        Set<String> states = ApiParams.states(request);
        Set<String> rawStates = ApiParams.rawStates(request);
        Integer requested = optionalInt("limit");
        // Math.clamp (JDK 21) states the intent: one floor, one ceiling, in that order.
        int effectiveLimit = Math.clamp(
                requested == null || requested <= 0 ? settings.defaultLimit() : requested,
                1, settings.maxLimit());
        java.time.Instant from = ApiParams.instant(request, "from");
        java.time.Instant to = ApiParams.instant(request, "to");
        if (from != null && to != null && to.isBefore(from)) {
            throw ApiException.badRequest("to must not be before from.");
        }
        return new JobQuery(scope, topics, states, rawStates, queue, search,
                from, to,
                effectiveLimit, cursor, sort, order, includeDetails, group, fingerprint);
    }

    /** Null when the caller did not send the parameter, so the server default can apply. */
    private Integer optionalInt(String name) {
        String value = request.getParameter(name);
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException exception) {
            throw ApiException.badRequest(name + " must be an integer.");
        }
    }

    private boolean booleanParam(String name, boolean fallback) {
        String value = request.getParameter(name);
        if (value == null || value.isBlank()) {
            return fallback;
        }
        if ("true".equalsIgnoreCase(value.trim())) {
            return true;
        }
        if ("false".equalsIgnoreCase(value.trim())) {
            return false;
        }
        throw ApiException.badRequest(name + " must be true or false.");
    }

    private Map<String, Object> error(String code, String message) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", code);
        error.put("message", message == null ? "The request failed." : message);
        return Map.of("error", error);
    }
}

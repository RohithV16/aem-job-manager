package io.github.rohithv16.aem.jobmanager.api.model;

import com.fasterxml.jackson.annotation.JsonAnyGetter;
import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.core.type.TypeReference;
import io.github.rohithv16.aem.jobmanager.api.ApiResources;
import io.github.rohithv16.aem.jobmanager.api.service.ConsoleContext;
import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.api.support.ApiParams;
import io.github.rohithv16.aem.jobmanager.api.support.ApiSupport;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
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

/**
 * {@code GET …/api/stats.model.json} — overall, per-topic and trend statistics.
 */
@Model(adaptables = SlingHttpServletRequest.class, resourceType = ApiResources.STATS)
@Exporter(name = "jackson", extensions = "json")
@JsonAutoDetect(
        fieldVisibility = JsonAutoDetect.Visibility.NONE,
        getterVisibility = JsonAutoDetect.Visibility.NONE,
        isGetterVisibility = JsonAutoDetect.Visibility.NONE
)
public class StatsModel {

    private static final org.slf4j.Logger LOG =
            org.slf4j.LoggerFactory.getLogger(StatsModel.class);

    @Self
    private SlingHttpServletRequest request;

    @ScriptVariable
    private SlingHttpServletResponse response;

    @OSGiService
    private ConsoleContext context;

    @OSGiService
    private JobQueryService queryService;

    private Map<String, Object> data = Map.of();

    @PostConstruct
    private void initialize() {
        ApiSupport.noStore(response);
        try {
            JobDtos.Capabilities capabilities = ApiSupport.requireView(request, context);
            JobDtos.Stats stats = queryService.statistics(
                    ApiSupport.param(request, "scope", context.settings().defaultScope()),
                    ApiParams.values(request, "topic"),
                    capabilities);
            response.setStatus(200);
            data = Json.MAPPER.convertValue(stats, new TypeReference<Map<String, Object>>() { });
        } catch (ApiException exception) {
            fail(exception.status(), exception.code(), exception.getMessage());
        } catch (Exception exception) {
            LOG.error("Statistics could not be read", exception);
            fail(500, "INTERNAL_ERROR", "The statistics could not be read.");
        }
    }

    @JsonAnyGetter
    public Map<String, Object> getData() {
        return data;
    }

    private void fail(int status, String code, String message) {
        response.setStatus(status);
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", code);
        error.put("message", message == null ? "The request failed." : message);
        data = Map.of("error", error);
    }
}

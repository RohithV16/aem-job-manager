package io.github.rohithv16.aem.jobmanager.api.model;

import com.fasterxml.jackson.annotation.JsonAnyGetter;
import com.fasterxml.jackson.annotation.JsonAutoDetect;
import io.github.rohithv16.aem.jobmanager.api.ApiResources;
import io.github.rohithv16.aem.jobmanager.api.service.ConsoleContext;
import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.api.support.ApiSupport;
import io.github.rohithv16.aem.jobmanager.config.InstanceId;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.service.ConsoleMetrics;
import io.github.rohithv16.aem.jobmanager.service.DeploymentProfileService;
import org.apache.sling.api.SlingHttpServletRequest;
import org.apache.sling.api.SlingHttpServletResponse;
import org.apache.sling.models.annotations.Exporter;
import org.apache.sling.models.annotations.Model;
import org.apache.sling.models.annotations.injectorspecific.OSGiService;
import org.apache.sling.models.annotations.injectorspecific.ScriptVariable;
import org.apache.sling.models.annotations.injectorspecific.Self;
import org.apache.sling.settings.SlingSettingsService;
import org.osgi.framework.FrameworkUtil;

import javax.annotation.PostConstruct;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code GET …/api/metrics.model.json} — the console's own counters as JSON.
 *
 * <p>Read access requires the viewer role: the numbers describe the console, not job payloads,
 * but they do reveal traffic volume, so they are not public. The Prometheus rendering of the same
 * store is {@code …/api/metrics.prom}.</p>
 */
@Model(adaptables = SlingHttpServletRequest.class, resourceType = ApiResources.METRICS)
@Exporter(name = "jackson", extensions = "json")
@JsonAutoDetect(
        fieldVisibility = JsonAutoDetect.Visibility.NONE,
        getterVisibility = JsonAutoDetect.Visibility.NONE,
        isGetterVisibility = JsonAutoDetect.Visibility.NONE
)
public class MetricsModel {

    private static final org.slf4j.Logger LOG =
            org.slf4j.LoggerFactory.getLogger(MetricsModel.class);

    @Self
    private SlingHttpServletRequest request;

    @ScriptVariable
    private SlingHttpServletResponse response;

    @OSGiService
    private ConsoleContext context;

    @OSGiService
    private ConsoleMetrics metrics;

    @OSGiService
    private DeploymentProfileService deployment;

    @OSGiService
    private SlingSettingsService slingSettings;

    private Map<String, Object> data = Map.of();

    @PostConstruct
    private void initialize() {
        ApiSupport.noStore(response);
        try {
            JobDtos.Capabilities capabilities = ApiSupport.requireView(request, context);
            boolean topicScoped = capabilities != null && capabilities.topicPrefixes() != null;
            // The console counters have no topic dimension. A topic-scoped caller must not receive
            // instance-wide counters it is not allowed to see, so the series is omitted rather than
            // filtered with a misleading subset.
            List<Map<String, Object>> series = topicScoped ? List.of() : metrics.snapshot();
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("generatedAt", java.time.Instant.now().toString());
            body.put("apiCardinality", ConsoleMetrics.apiCardinality());
            body.put("sinkCardinality", ConsoleMetrics.sinkCardinality());
            body.put("series", series);
            Map<String, Object> sampler = new LinkedHashMap<>();
            if (!topicScoped) {
                sampler.put("lastTick", metrics.samplerLastTick());
                sampler.put("lastSuccess", metrics.samplerLastSuccess());
                sampler.put("snapshotLastWrite", metrics.snapshotLastWrite());
                sampler.put("snapshotLastFailure", metrics.snapshotLastFailure());
            }
            body.put("sampler", sampler);
            body.put("topicScoped", topicScoped);
            body.put("info", Map.of("version", version(),
                    "tier", deployment == null ? "unknown" : deployment.tierName(),
                    "instanceId", instanceId()));
            response.setStatus(200);
            data = body;
        } catch (ApiException exception) {
            fail(exception.status(), exception.code(), exception.getMessage());
        } catch (Exception exception) {
            LOG.error("Console metrics could not be read", exception);
            fail(500, "INTERNAL_ERROR", "The console metrics could not be read.");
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

    private String version() {
        try {
            return FrameworkUtil.getBundle(MetricsModel.class).getVersion().toString();
        } catch (RuntimeException exception) {
            return "unknown";
        }
    }

    private String instanceId() {
        return InstanceId.stamp(slingSettings);
    }
}

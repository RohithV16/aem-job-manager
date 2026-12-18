package io.github.rohithv16.aem.jobmanager.api.model;

import com.fasterxml.jackson.annotation.JsonAnyGetter;
import com.fasterxml.jackson.annotation.JsonAutoDetect;
import io.github.rohithv16.aem.jobmanager.api.ApiResources;
import io.github.rohithv16.aem.jobmanager.api.service.ConsoleContext;
import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.api.support.ApiSupport;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.security.RoleResolver;
import io.github.rohithv16.aem.jobmanager.service.ScheduledJobs;
import org.apache.sling.api.SlingHttpServletRequest;
import org.apache.sling.api.SlingHttpServletResponse;
import org.apache.sling.models.annotations.Exporter;
import org.apache.sling.models.annotations.Model;
import org.apache.sling.models.annotations.injectorspecific.OSGiService;
import org.apache.sling.models.annotations.injectorspecific.ScriptVariable;
import org.apache.sling.models.annotations.injectorspecific.Self;

import javax.annotation.PostConstruct;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code GET …/api/scheduled.model.json} — Sling's scheduled jobs (F2.6).
 *
 * <p>Readable by every console role: seeing what is scheduled for tonight is a read. Cancelling it
 * is a write and goes through {@link io.github.rohithv16.aem.jobmanager.api.servlet.ScheduledServlet}.</p>
 */
@Model(adaptables = SlingHttpServletRequest.class, resourceType = ApiResources.SCHEDULED)
@Exporter(name = "jackson", extensions = "json")
@JsonAutoDetect(
        fieldVisibility = JsonAutoDetect.Visibility.NONE,
        getterVisibility = JsonAutoDetect.Visibility.NONE,
        isGetterVisibility = JsonAutoDetect.Visibility.NONE
)
public class ScheduledModel {

    private static final String KEY_ERROR = "error";
    private static final String KEY_MESSAGE = "message";

    @Self
    private SlingHttpServletRequest request;

    @ScriptVariable
    private SlingHttpServletResponse response;

    @OSGiService
    private ScheduledJobs scheduled;

    @OSGiService
    private RoleResolver roleResolver;

    @OSGiService
    private JobManagerSettings settings;

    @OSGiService
    private ConsoleContext context;

    private Map<String, Object> data = Map.of();

    @PostConstruct
    private void initialize() {
        ApiSupport.noStore(response);
        try {
            // requireView, not capabilities(): the IMS org binding lives in that helper, and a model
            // that reaches past it serves a denied caller. Same directive as the list exporter.
            JobDtos.Capabilities capabilities = ApiSupport.requireView(request, context);
            JobDtos.ScheduledPage page = scheduled.listPage(capabilities.topicPrefixes());
            List<JobDtos.ScheduledJob> items = page.items();
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("items", items);
            body.put("total", items.size());
            // A count that excludes rows must say so, or the tab looks like it lost work.
            body.put("filteredOut", page.filteredOut());
            body.put("scopedToConsole", page.scopedToConsole());
            body.put("generatedAt", Instant.now().toString());
            body.put("readOnlyMode", settings.readOnlyMode());
            body.put("writable", capabilities.writable());
            body.put("canCancel", capabilities.writable()
                    && ("operator".equals(capabilities.role()) || "admin".equals(capabilities.role())));
            body.put("horizonDays", settings.scheduleHorizonDays());
            body.put("note", "A scheduled job is an announcement, not a guarantee: it is not queued "
                    + "until it fires, and it has no job id until then. Schedules on platform topics "
                    + "are counted in filteredOut, not listed: they are AEM's own housekeeping.");
            body.put("capabilities", capabilities);
            response.setStatus(200);
            data = body;
        } catch (ApiException exception) {
            // A role or IMS-org refusal is the answer, not an internal error: swallowing it into a
            // 500 hides who was denied and why.
            response.setStatus(exception.status());
            data = Map.of(KEY_ERROR, Map.of("code", exception.code() == null ? "FORBIDDEN" : exception.code(),
                    KEY_MESSAGE, exception.getMessage() == null ? "The request was refused."
                            : exception.getMessage()));
        } catch (IllegalStateException exception) {
            response.setStatus(503);
            data = Map.of(KEY_ERROR, Map.of("code", "SCHEDULE_STORE_UNAVAILABLE",
                    KEY_MESSAGE, "The scheduled jobs could not be read because the job manager store is "
                            + "unavailable."));
        } catch (Exception exception) {
            response.setStatus(500);
            data = Map.of(KEY_ERROR, Map.of("code", "INTERNAL_ERROR",
                    KEY_MESSAGE, "The scheduled jobs could not be read."));
        }
    }

    @JsonAnyGetter
    public Map<String, Object> getData() {
        return data;
    }
}

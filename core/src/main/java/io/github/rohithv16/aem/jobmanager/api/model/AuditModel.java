package io.github.rohithv16.aem.jobmanager.api.model;

import com.fasterxml.jackson.annotation.JsonAnyGetter;
import com.fasterxml.jackson.annotation.JsonAutoDetect;
import io.github.rohithv16.aem.jobmanager.api.ApiResources;
import io.github.rohithv16.aem.jobmanager.api.service.ConsoleContext;
import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.api.support.ApiSupport;
import io.github.rohithv16.aem.jobmanager.api.support.AuditRequest;
import io.github.rohithv16.aem.jobmanager.audit.AuditService;
import io.github.rohithv16.aem.jobmanager.audit.AuditUnavailableException;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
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
import java.util.Map;

/**
 * {@code GET …/api/audit.model.json} — the audit trail, administrator only.
 *
 * <p>CSV export stays a servlet ({@link io.github.rohithv16.aem.jobmanager.api.servlet.AuditCsvServlet}) because a Jackson exporter always
 * serialises JSON.</p>
 */
@Model(adaptables = SlingHttpServletRequest.class, resourceType = ApiResources.AUDIT)
@Exporter(name = "jackson", extensions = "json")
@JsonAutoDetect(
        fieldVisibility = JsonAutoDetect.Visibility.NONE,
        getterVisibility = JsonAutoDetect.Visibility.NONE,
        isGetterVisibility = JsonAutoDetect.Visibility.NONE
)
public class AuditModel {

    private static final org.slf4j.Logger LOG =
            org.slf4j.LoggerFactory.getLogger(AuditModel.class);

    @Self
    private SlingHttpServletRequest request;

    @ScriptVariable
    private SlingHttpServletResponse response;

    @OSGiService
    private ConsoleContext context;

    @OSGiService
    private AuditService auditService;

    private Map<String, Object> data = Map.of();

    @PostConstruct
    private void initialize() {
        ApiSupport.noStore(response);
        try {
            JobDtos.Capabilities capabilities = ApiSupport.requireView(request, context);
            if (!capabilities.canViewAudit()) {
                throw ApiException.forbidden("The audit trail requires the administrator role.");
            }
            JobDtos.AuditPage page = auditService.query(AuditRequest.parse(request));
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("records", page.records());
            body.put("total", page.total());
            body.put("truncated", page.truncated());
            body.put("generatedAt", Instant.now().toString());
            response.setStatus(200);
            data = body;
        } catch (AuditUnavailableException exception) {
            fail(503, AuditUnavailableException.CODE, exception.getMessage());
        } catch (ApiException exception) {
            fail(exception.status(), exception.code(), exception.getMessage());
        } catch (Exception exception) {
            LOG.error("Audit trail could not be read", exception);
            fail(500, "INTERNAL_ERROR", "The audit trail could not be read.");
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

package io.github.rohithv16.aem.jobmanager.api.model;

import com.fasterxml.jackson.annotation.JsonAnyGetter;
import com.fasterxml.jackson.annotation.JsonAutoDetect;
import io.github.rohithv16.aem.jobmanager.api.ApiResources;
import io.github.rohithv16.aem.jobmanager.api.service.ConsoleContext;
import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.api.support.ApiSupport;
import io.github.rohithv16.aem.jobmanager.api.support.AuditRequest;
import io.github.rohithv16.aem.jobmanager.audit.AuditChain;
import io.github.rohithv16.aem.jobmanager.audit.AuditService;
import io.github.rohithv16.aem.jobmanager.audit.LegalHold;
import io.github.rohithv16.aem.jobmanager.audit.LegalHoldService;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.audit.AuditDates;
import org.apache.sling.api.SlingHttpServletRequest;
import org.apache.sling.api.SlingHttpServletResponse;
import org.apache.sling.models.annotations.Exporter;
import org.apache.sling.models.annotations.Model;
import org.apache.sling.models.annotations.injectorspecific.OSGiService;
import org.apache.sling.models.annotations.injectorspecific.ScriptVariable;
import org.apache.sling.models.annotations.injectorspecific.Self;

import javax.annotation.PostConstruct;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code GET …/api/audit.model.json} — the audit trail, administrator only.
 *
 * <p>CSV export stays a servlet ({@link io.github.rohithv16.aem.jobmanager.api.servlet.AuditCsvServlet}) because a Jackson exporter always
 * serialises JSON.</p>
 *
 * <p>F7.2/F7.3: the response also carries the chain head (truncated) and the integrity state of the
 * newest buckets, the purge receipts that survive retention, and the effective legal holds. They are
 * additive keys; the {@code records/total/truncated} shape is unchanged.</p>
 */
@Model(adaptables = SlingHttpServletRequest.class, resourceType = ApiResources.AUDIT)
@Exporter(name = "jackson", extensions = "json")
@JsonAutoDetect(
        fieldVisibility = JsonAutoDetect.Visibility.NONE,
        getterVisibility = JsonAutoDetect.Visibility.NONE,
        isGetterVisibility = JsonAutoDetect.Visibility.NONE
)
public class AuditModel {

    @Self
    private SlingHttpServletRequest request;

    @ScriptVariable
    private SlingHttpServletResponse response;

    @OSGiService
    private ConsoleContext context;

    @OSGiService
    private AuditService auditService;

    @OSGiService(injectionStrategy = org.apache.sling.models.annotations.injectorspecific.InjectionStrategy.OPTIONAL)
    private LegalHoldService holds;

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
            // F7.2: the head is truncated on purpose - the full value is on the verify endpoint.
            String head = auditService.headHash();
            body.put("chainHead", AuditChain.shortHash(head));
            LocalDate today = AuditDates.today();
            LocalDate yesterday = today.minusDays(1);
            AuditChain.Seal seal = auditService.sealOf(yesterday);
            Map<String, Object> chain = new LinkedHashMap<>();
            chain.put("head", AuditChain.shortHash(head));
            chain.put("sealedDay", yesterday.toString());
            chain.put("sealStatus", seal == null ? "UNSEALED" : "SEALED");
            chain.put("sealKeyId", seal == null ? null : seal.keyId());
            // A caller must be able to follow this, so it is a path it can actually request - not a
            // display string with an ellipsis in it.
            String selfPath = request.getResource().getPath();
            String verifyPath = selfPath.substring(0, selfPath.lastIndexOf('/') + 1)
                    + "auditverify.model.json?from=&to=";
            chain.put("verifyEndpoint", verifyPath);
            body.put("chain", chain);
            body.put("receipts", auditService.receipts(10));
            List<JobDtos.LegalHoldView> holdViews = new ArrayList<>();
            LegalHoldService service = holds;
            if (service != null) {
                for (LegalHold hold : service.holds()) {
                    holdViews.add(new JobDtos.LegalHoldView(hold.id(), hold.scope(),
                            hold.from() == null ? null : hold.from().toString(),
                            hold.to() == null ? null : hold.to().toString(),
                            hold.reason(), hold.actor(),
                            hold.createdAt() == null ? null : hold.createdAt().toString(),
                            hold.until() == null ? null : hold.until().toString(),
                            hold.active(), hold.indefinite(), hold.blocks(today)));
                }
            }
            body.put("holds", holdViews);
            body.put("generatedAt", Instant.now().toString());
            response.setStatus(200);
            data = body;
        } catch (ApiException exception) {
            fail(exception.status(), exception.code(), exception.getMessage());
        } catch (Exception exception) {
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

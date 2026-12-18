package io.github.rohithv16.aem.jobmanager.api.servlet;

import io.github.rohithv16.aem.jobmanager.api.ApiResources;
import io.github.rohithv16.aem.jobmanager.api.service.ConsoleContext;
import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.api.support.ApiServlet;
import io.github.rohithv16.aem.jobmanager.api.support.ApiSupport;
import io.github.rohithv16.aem.jobmanager.api.support.ChatOpsRelay;
import io.github.rohithv16.aem.jobmanager.api.support.RequestGuard;
import io.github.rohithv16.aem.jobmanager.audit.AuditService;
import io.github.rohithv16.aem.jobmanager.audit.AuditUnavailableException;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import org.apache.sling.api.SlingHttpServletRequest;
import org.apache.sling.api.SlingHttpServletResponse;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;

import javax.servlet.Servlet;
import javax.servlet.ServletException;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code POST …/api/audit} — purge audit buckets, administrator only, bound to the
 * {@link ApiResources#AUDIT} resource type.
 */
@Component(service = Servlet.class, property = {
        "sling.servlet.resourceTypes=" + ApiResources.AUDIT,
        "sling.servlet.methods=POST",
        "sling.servlet.description=AEM Job Manager - audit purge"
})
public class AuditPurgeServlet extends ApiServlet {

    @Reference
    private transient AuditService auditService;

    @Reference
    private transient ConsoleContext context;

    @Reference(cardinality = ReferenceCardinality.OPTIONAL)
    private transient ChatOpsRelay relay;

    @Override
    protected void doPost(SlingHttpServletRequest request, SlingHttpServletResponse response)
            throws ServletException, IOException {
        long started = System.currentTimeMillis();
        try {
            JobDtos.Capabilities capabilities = requireView(request, context);
            context.requireWriteTier();
            if (!capabilities.writable()) {
                throw ApiException.forbidden("The console is in read-only mode. Turn off read-only mode in "
                        + "the AEM Job Manager configuration to allow write actions.");
            }
            if (!capabilities.canPurgeAudit()) {
                throw ApiException.forbidden("Purging the audit trail requires the administrator role.");
            }
            RequestGuard.requirePost(request);
            Map<String, Object> payload = ApiSupport.readPayload(request);
            int days = settings(context).auditRetentionDays();
            Object requested = payload.get("days");
            if (requested instanceof Number number) {
                days = number.intValue();
            }
            days = Math.max(settings(context).auditRetentionDays(), days);
            // Write-ahead: if the intent cannot be recorded, do not destroy evidence. This matches
            // the rule job actions already follow.
            boolean intentRecorded = audit(new ApiSupport.AuditParameters(request, context, capabilities,
                    "PURGE", null, null, "INTENT",
                    "Purge requested for buckets older than " + days + " days.", started,
                    Map.of("days", Integer.toString(days))));
            if (!intentRecorded) {
                throw new ApiException(503, "AUDIT_UNAVAILABLE",
                        "The audit trail is unavailable, so the purge was not executed.");
            }
            // The service deletes every day bucket older than the cutoff.
            JobDtos.PurgeOutcome outcome = auditService.purge(days, userId(request));
            boolean outcomeRecorded = audit(new ApiSupport.AuditParameters(request, context, capabilities,
                    "PURGE", null, null, outcome.failed() > 0 ? "PARTIAL" : "OK",
                    "Purged " + outcome.buckets() + " bucket(s) / " + outcome.records()
                            + " record(s) older than " + days + " days; " + outcome.failed()
                            + " bucket(s) failed.",
                    started, Map.of("days", Integer.toString(days),
                            "buckets", Integer.toString(outcome.buckets()),
                            "records", Long.toString(outcome.records()),
                            "failed", Integer.toString(outcome.failed()))));
            noStore(response);
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("removedBuckets", outcome.buckets());
            result.put("removedRecords", outcome.records());
            result.put("failedBuckets", outcome.failed());
            result.put("olderThanDays", days);
            result.put("auditRecorded", outcomeRecorded);
            if (relay != null) {
                relay.afterOperation(new ChatOpsRelay.OperationParameters("AUDIT_PURGE",
                        ApiSupport.userId(request), capabilities.role(), null,
                        "Purged " + outcome.buckets() + " bucket(s) / " + outcome.records()
                                + " record(s) older than " + days + " days; " + outcome.failed()
                                + " bucket(s) failed.", List.of(), ApiSupport.consoleUrl(context),
                        io.github.rohithv16.aem.jobmanager.api.support.RequestCorrelation.id(request)));
            }
            writeJson(response, 200, result);
        } catch (AuditUnavailableException exception) {
            writeError(response, new ApiException(503, AuditUnavailableException.CODE,
                    exception.getMessage() == null
                            ? "The audit trail is unavailable, so the purge was not executed."
                            : exception.getMessage()));
        } catch (ApiException exception) {
            writeError(response, exception);
        } catch (Exception exception) {
            handle(response, exception);
        }
    }
}

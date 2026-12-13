package io.github.rohithv16.aem.jobmanager.api.servlet;

import com.fasterxml.jackson.core.type.TypeReference;
import io.github.rohithv16.aem.jobmanager.api.ApiResources;
import io.github.rohithv16.aem.jobmanager.api.service.ConsoleContext;
import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.api.support.ApiServlet;
import io.github.rohithv16.aem.jobmanager.api.support.ApiSupport;
import io.github.rohithv16.aem.jobmanager.api.support.ChatOpsRelay;
import io.github.rohithv16.aem.jobmanager.api.support.RequestGuard;
import io.github.rohithv16.aem.jobmanager.audit.AuditService;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.util.Json;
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
    private AuditService auditService;

    @Reference
    private ConsoleContext context;

    @Reference(cardinality = ReferenceCardinality.OPTIONAL)
    private ChatOpsRelay relay;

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
            String body = RequestGuard.readBody(request);
            int days = settings(context).auditRetentionDays();
            if (!body.isBlank()) {
                Map<String, Object> payload = Json.MAPPER.readValue(body, new TypeReference<Map<String, Object>>() { });
                Object requested = payload.get("days");
                if (requested instanceof Number number) {
                    days = number.intValue();
                }
            }
            days = Math.max(settings(context).auditRetentionDays(), days);
            // Write-ahead: if the intent cannot be recorded, do not destroy evidence. This matches
            // the rule job actions already follow.
            boolean intentRecorded = record(request, context, capabilities, "PURGE", null, null, "INTENT",
                    "Purge requested for buckets older than " + days + " days.", started,
                    Map.of("days", Integer.toString(days)));
            if (!intentRecorded) {
                throw new ApiException(503, "AUDIT_UNAVAILABLE",
                        "The audit trail is unavailable, so the purge was not executed.");
            }
            // F7.3: the service refuses every bucket a legal hold covers and audits HOLD_BLOCKED.
            JobDtos.PurgeOutcome outcome = auditService.purge(days, userId(request));
            boolean outcomeRecorded = record(request, context, capabilities, "PURGE", null, null,
                    outcome.blocked() > 0 ? "PARTIAL" : "OK",
                    "Purged " + outcome.buckets() + " bucket(s) / " + outcome.records()
                            + " record(s) older than " + days + " days; " + outcome.blocked()
                            + " bucket(s) blocked by a legal hold.",
                    started, Map.of("days", Integer.toString(days),
                            "buckets", Integer.toString(outcome.buckets()),
                            "records", Long.toString(outcome.records()),
                            "blocked", Integer.toString(outcome.blocked()),
                            "receipt", outcome.receiptId() == null ? "" : outcome.receiptId()));
            noStore(response);
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("removedBuckets", outcome.buckets());
            result.put("removedRecords", outcome.records());
            result.put("blockedBuckets", outcome.blocked());
            result.put("blockedDays", outcome.blockedDays());
            result.put("olderThanDays", days);
            result.put("auditRecorded", outcomeRecorded);
            // F7.3: the receipt is what survives retention; a purge without one says so.
            result.put("receipt", outcome.receiptId() == null ? null : Map.of(
                    "id", outcome.receiptId(), "hash", outcome.receiptHash()));
            result.put("receiptWritten", outcome.receiptWritten());
            if (relay != null) {
                relay.afterOperation("AUDIT_PURGE", ApiSupport.userId(request), capabilities.role(),
                        null,
                        "Purged " + outcome.buckets() + " bucket(s) / " + outcome.records()
                                + " record(s) older than " + days + " days; " + outcome.blocked()
                                + " bucket(s) blocked by a legal hold.",
                        List.of(), ApiSupport.consoleUrl(request, context));
            }
            writeJson(response, 200, result);
        } catch (ApiException exception) {
            writeError(response, exception);
        } catch (Exception exception) {
            handle(response, exception);
        }
    }
}

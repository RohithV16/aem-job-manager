package io.github.rohithv16.aem.jobmanager.api.servlet;

import io.github.rohithv16.aem.jobmanager.api.ApiResources;
import io.github.rohithv16.aem.jobmanager.api.service.ConsoleContext;
import io.github.rohithv16.aem.jobmanager.api.support.JobActionPolicy;
import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.api.support.ApiServlet;
import io.github.rohithv16.aem.jobmanager.api.support.ApiSupport;
import io.github.rohithv16.aem.jobmanager.api.support.ChatOpsRelay;
import io.github.rohithv16.aem.jobmanager.api.support.RequestGuard;
import io.github.rohithv16.aem.jobmanager.audit.AuditChain;
import io.github.rohithv16.aem.jobmanager.audit.AuditKeyService;
import io.github.rohithv16.aem.jobmanager.audit.AuditService;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.audit.AuditDates;
import org.apache.sling.api.SlingHttpServletRequest;
import org.apache.sling.api.SlingHttpServletResponse;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;

import javax.servlet.Servlet;
import javax.servlet.ServletException;
import java.io.IOException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code GET …/api/auditverify.model.json?from=yyyy-MM-dd&to=yyyy-MM-dd} — F7.2.
 *
 * <p>Administrator only. Returns the chain verdict over the range: totals, the first break (day,
 * index, record id, reason, expected and actual hash), and a per-bucket row with the truncated
 * head and seal state. {@code from} defaults to 7 days before {@code to}, and {@code to} to today.</p>
 *
 * <p>This endpoint verifies and never repairs: there is no write that rewrites a hash. If a break is
 * reported, the only correct follow-up is to preserve the repository and investigate.</p>
 *
 * <p>{@code POST} seals every bucket in the range that has chained rows (the nightly task does the
 * same for yesterday). Sealing is a write, so it is a POST with the usual CSRF header, is refused in
 * read-only mode, and is audited as {@code AUDIT_SEAL} - a GET never writes.</p>
 */
@Component(service = Servlet.class, property = {
        "sling.servlet.resourceTypes=" + ApiResources.AUDIT_VERIFY,
        "sling.servlet.methods=GET",
        "sling.servlet.methods=POST",
        "sling.servlet.extensions=json",
        "sling.servlet.description=AEM Job Manager - audit chain verification"
})
public class AuditVerifyServlet extends ApiServlet {

    @Reference
    private AuditService auditService;

    @Reference
    private AuditKeyService keys;

    @Reference
    private ConsoleContext context;

    @Reference(cardinality = ReferenceCardinality.OPTIONAL)
    private ChatOpsRelay relay;

    @Override
    protected void doGet(SlingHttpServletRequest request, SlingHttpServletResponse response)
            throws ServletException, IOException {
        long started = System.currentTimeMillis();
        try {
            JobDtos.Capabilities capabilities = requireView(request, context);
            if (!capabilities.canViewAudit()) {
                throw ApiException.forbidden("Verifying the audit chain requires the administrator role.");
            }
            LocalDate to = date(param(request, "to", null), AuditDates.today());
            LocalDate from = date(param(request, "from", null), to.minusDays(7));
            JobDtos.AuditVerify verify = auditService.verify(from, to);
            noStore(response);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("verification", verify);
            body.put("key", keys.status());
            body.put("whatItProves",
                    "Each record's SHA-256 covers its canonical fields and the previous record's hash, "
                            + "and the range is walked in storage order, so an edit, deletion, insertion "
                            + "or reorder is reported at the first index where the stored and recomputed "
                            + "chains diverge.");
            body.put("whatItDoesNotProve",
                    "The hash chain is unkeyed. A principal with write access to "
                            + "/var/aem-job-manager/audit can recompute every hash and produce a "
                            + "self-consistent forgery. The chain detects casual edits and enables an "
                            + "external anchor; it is not a signature.");
            body.put("head", AuditChain.shortHash(auditService.headHash()));
            // A verification is itself a privileged read of the audit trail: record it.
            record(request, context, capabilities, "AUDIT_VERIFY", null, null, verify.status(),
                    "Verified the audit chain for " + from + ".." + to + ": " + verify.chained()
                            + " chained / " + verify.unchained() + " unchained row(s), status "
                            + verify.status() + ".",
                    started, Map.of("from", from.toString(), "to", to.toString(),
                            "status", verify.status()));
            writeJson(response, 200, body);
        } catch (ApiException exception) {
            writeError(response, exception);
        } catch (Exception exception) {
            handle(response, exception);
        }
    }

    private static LocalDate date(String value, LocalDate fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            return LocalDate.parse(value.trim());
        } catch (DateTimeParseException exception) {
            throw ApiException.badRequest("Dates must be yyyy-MM-dd.");
        }
    }

    /**
     * Seal the range. Each bucket with chained rows gets (or refreshes) its {@code sealed} node; a
     * bucket with no chained rows is reported as skipped rather than sealed empty, because a seal
     * over nothing proves nothing.
     */
    @Override
    protected void doPost(SlingHttpServletRequest request, SlingHttpServletResponse response)
            throws ServletException, IOException {
        long started = System.currentTimeMillis();
        try {
            JobDtos.Capabilities capabilities = requireView(request, context);
            if (!capabilities.canViewAudit()) {
                throw ApiException.forbidden("Sealing the audit chain requires the administrator role.");
            }
            context.requireWriteTier();
            if (!capabilities.writable()) {
                throw new ApiException(403, JobActionPolicy.READ_ONLY,
                        "The console is in read-only mode. The audit chain cannot be sealed.");
            }
            RequestGuard.requireWrite(request);
            LocalDate to = date(param(request, "to", null), AuditDates.today());
            LocalDate from = date(param(request, "from", null), to);
            boolean intent = record(request, context, capabilities, "AUDIT_SEAL", null, null,
                    "INTENT", "Seal requested for " + from + ".." + to + ".", started,
                    Map.of("from", from.toString(), "to", to.toString()));
            if (!intent) {
                throw new ApiException(503, "AUDIT_UNAVAILABLE",
                        "The audit trail is unavailable, so nothing was sealed.");
            }
            List<Map<String, Object>> sealed = new ArrayList<>();
            for (LocalDate day = from; !day.isAfter(to); day = day.plusDays(1)) {
                AuditChain.Seal seal = auditService.seal(day);
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("day", day.toString());
                row.put("sealed", seal != null);
                if (seal != null) {
                    row.put("count", seal.count());
                    row.put("head", AuditChain.shortHash(seal.head()));
                    row.put("keyId", seal.keyId());
                    row.put("hmac", seal.hmac().substring(0, 12) + "…");
                }
                sealed.add(row);
            }
            long sealedCount = sealed.stream().filter(row -> Boolean.TRUE.equals(row.get("sealed")))
                    .count();
            String message = "Sealed " + sealedCount + " of " + sealed.size() + " day bucket(s).";
            record(request, context, capabilities, "AUDIT_SEAL", null, null, "OK", message, started,
                    Map.of("from", from.toString(), "to", to.toString()));
            if (relay != null) {
                relay.afterOperation("AUDIT_SEAL", ApiSupport.userId(request), capabilities.role(),
                        null, message, java.util.List.of(), ApiSupport.consoleUrl(request, context));
            }
            noStore(response);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("from", from.toString());
            body.put("to", to.toString());
            body.put("sealed", sealed);
            body.put("auditSealEnabled", context.settings().auditSeal());
            body.put("key", keys.status());
            writeJson(response, 200, body);
        } catch (ApiException exception) {
            writeError(response, exception);
        } catch (Exception exception) {
            handle(response, exception);
        }
    }
}

package io.github.rohithv16.aem.jobmanager.api.servlet;

import io.github.rohithv16.aem.jobmanager.api.ApiResources;
import io.github.rohithv16.aem.jobmanager.api.service.ConsoleContext;
import io.github.rohithv16.aem.jobmanager.api.support.JobActionPolicy;
import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.api.support.ApiServlet;
import io.github.rohithv16.aem.jobmanager.api.support.ApiSupport;
import io.github.rohithv16.aem.jobmanager.api.support.ChatOpsRelay;
import io.github.rohithv16.aem.jobmanager.api.support.RequestGuard;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.security.Role;
import io.github.rohithv16.aem.jobmanager.service.QuarantineService;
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
 * {@code …/api/quarantine} — the Parked store (F2.5).
 *
 * <ul>
 *   <li>{@code GET} (administrator only): {@code ?id=<fingerprint>/<jobId>} returns one record,
 *       otherwise the list, optionally narrowed by {@code ?fingerprint=}. Reading a stored payload
 *       is audited as {@code QUARANTINE_READ}: it contains a job's properties, so a read is a
 *       disclosure, not a page view.</li>
 *   <li>{@code POST} {@code {"id":"…","reason":"…"}}: redrives as a new job under {@code REDRIVE},
 *       obeying the role, CSRF, effective write mode and the same requeue switch a clone uses.</li>
 * </ul>
 */
@Component(service = Servlet.class, property = {
        "sling.servlet.resourceTypes=" + ApiResources.QUARANTINE,
        "sling.servlet.methods=GET",
        "sling.servlet.methods=POST",
        "sling.servlet.description=AEM Job Manager - failure quarantine"
})
public class QuarantineServlet extends ApiServlet {

    @Reference
    private QuarantineService quarantine;

    @Reference
    private ConsoleContext context;

    @Reference
    private io.github.rohithv16.aem.jobmanager.service.TopicCatalog catalog;

    @Reference(cardinality = ReferenceCardinality.OPTIONAL)
    private ChatOpsRelay relay;

    @Override
    protected void doGet(SlingHttpServletRequest request, SlingHttpServletResponse response)
            throws ServletException, IOException {
        long started = System.currentTimeMillis();
        try {
            JobDtos.Capabilities capabilities = requireView(request, context);
            if (!capabilities.canViewAudit()) {
                // Parked payloads are operator evidence, not a general read surface.
                throw ApiException.forbidden("Reading the quarantine requires the administrator role.");
            }
            noStore(response);
            String id = param(request, "id", null);
            if (id != null) {
                if (!id.matches("^[0-9a-f]{12}/[A-Za-z0-9_.-]+$")) {
                    throw ApiException.badRequest("The quarantine id is not valid.");
                }
                JobDtos.QuarantineRecord record = quarantine.read(id);
                record(request, context, capabilities, "QUARANTINE_READ", record.jobId(),
                        record.topic(), "OK", "Read a quarantined failure.", started,
                        Map.of("quarantineId", record.id()));
                writeJson(response, 200, record);
                return;
            }
            JobDtos.QuarantinePage page = quarantine.list(param(request, "fingerprint", null),
                    intParam(request, "limit", 100));
            // C1: emit the live write verdict. The Parked tab renders Redrive from this field, so
            // the control can never promise a write the POST below refuses.
            page = page.withCanRedrive(canRedrive(capabilities));
            record(request, context, capabilities, "QUARANTINE_READ", null, null, "OK",
                    "Listed quarantined failures.", started,
                    Map.of("returned", Integer.toString(page.records().size()),
                            "total", Integer.toString(page.total())));
            writeJson(response, 200, page);
        } catch (ApiException exception) {
            writeError(response, exception);
        } catch (Exception exception) {
            handle(response, exception);
        }
    }

    @Override
    protected void doPost(SlingHttpServletRequest request, SlingHttpServletResponse response)
            throws ServletException, IOException {
        long started = System.currentTimeMillis();
        try {
            JobDtos.Capabilities capabilities = requireView(request, context);
            // F5.4: the tier gate is a property of the instance, not of the request. It runs
            // before CSRF and before any job is resolved, so a publish instance always answers
            // TIER_READ_ONLY and never looks like a CSRF or permission problem.
            context.requireWriteTier();
            RequestGuard.requirePost(request);
            Map<String, Object> payload = readPayload(request);
            String id = string(payload.get("id"));
            String reason = string(payload.get("reason"));
            if (id == null) {
                throw ApiException.badRequest("A quarantine id is required.");
            }
            if (!id.matches("^[0-9a-f]{12}/[A-Za-z0-9_.-]+$")) {
                throw ApiException.badRequest("The quarantine id is not valid.");
            }
            if (!capabilities.writable()) {
                throw new ApiException(403, JobActionPolicy.READ_ONLY,
                        "The console is in read-only mode. Redrive is not available.");
            }
            // F7.3: redaction is a separate, administrator-only action on the same resource type.
            // It has its own audit action and its own refusal text; it is never a redrive.
            if ("redact".equalsIgnoreCase(string(payload.get("action")))) {
                redact(request, response, capabilities, id, reason, started);
                return;
            }
            if (!roleAllowsRedrive(capabilities)) {
                throw new ApiException(403, JobActionPolicy.ROLE_TOO_LOW,
                        "Your role does not allow redriving quarantined jobs.");
            }
            if (settings(context).requireReason() && (reason == null
                    || reason.trim().length() < settings(context).minReasonLength())) {
                throw ApiException.badRequest("A reason of at least "
                        + settings(context).minReasonLength() + " characters is required to redrive.");
            }
            JobDtos.QuarantineRecord record = quarantine.read(id);
            if (!settings(context).allowOotbOperations() && !catalog.isCustom(record.topic())) {
                throw new ApiException(403, JobActionPolicy.OOTB_PROTECTED,
                        "Operations on out-of-the-box jobs are disabled.");
            }
            Map<String, String> metadata = new LinkedHashMap<>();
            metadata.put("reason", reason);
            metadata.put("topic", record.topic());
            metadata.put("rootJobId", record.jobId());
            record(request, context, capabilities, "REDRIVE", record.jobId(), record.topic(),
                    "INTENT", "Redrive accepted for execution.", started, metadata);
            JobDtos.RedriveResponse result = quarantine.redrive(id,
                    ApiSupport.userId(request));
            record(request, context, capabilities, "REDRIVE", record.jobId(), record.topic(),
                    result.outcome(), result.message(), started,
                    Map.of("reason", reason == null ? "" : reason, "newJobId",
                            result.jobId() == null ? "" : result.jobId(),
                            "rootJobId", record.jobId()));
            if (relay != null && result.jobId() != null) {
                relay.afterOperation("REDRIVE", ApiSupport.userId(request), capabilities.role(), reason,
                        result.message(), List.of(new ChatOpsRelay.Item(record.jobId(), record.topic(),
                        result.outcome(), result.message())), ApiSupport.consoleUrl(request, context));
            }
            noStore(response);
            writeJson(response, result.jobId() == null ? 500 : 200, result);
        } catch (ApiException exception) {
            writeError(response, exception);
        } catch (Exception exception) {
            handle(response, exception);
        }
    }

    /**
     * F7.3: blank the free text of one stored record.
     *
     * <p>Administrator only. The INTENT row is written before the payload is touched, so a redaction
     * that cannot be audited does not happen; the outcome row names the fields that were cleared and
     * carries the irreversibility caveat, never the cleared values.</p>
     */
    private void redact(SlingHttpServletRequest request, SlingHttpServletResponse response,
                        JobDtos.Capabilities capabilities, String id, String reason, long started)
            throws IOException {
        if (!capabilities.canViewAudit()) {
            throw new ApiException(403, "ROLE_TOO_LOW",
                    "Redacting a quarantined failure requires the administrator role.");
        }
        if (settings(context).requireReason() && (reason == null
                || reason.trim().length() < settings(context).minReasonLength())) {
            throw ApiException.badRequest("A reason of at least " + settings(context).minReasonLength()
                    + " characters is required to redact.");
        }
        JobDtos.QuarantineRecord before = quarantine.read(id);
        boolean intent = record(request, context, capabilities, "REDACT", before.jobId(),
                before.topic(), "INTENT", "Redaction requested for quarantine record " + id + ".",
                started, Map.of("quarantineId", id, "reason", reason == null ? "" : reason));
        if (!intent) {
            throw new ApiException(503, "AUDIT_UNAVAILABLE",
                    "The audit trail is unavailable, so the redaction was not executed.");
        }
        JobDtos.RedactionResult result = quarantine.redact(id, ApiSupport.userId(request), reason);
        record(request, context, capabilities, "REDACTED", before.jobId(), before.topic(), "OK",
                "Cleared " + result.clearedFields().size() + " free-text field(s) from quarantine "
                        + "record " + id + "; versioning: " + result.versioningDetail() + ".",
                started, Map.of("quarantineId", id,
                        "clearedFields", String.join(",", result.clearedFields()),
                        "alreadyRedacted", Boolean.toString(result.alreadyRedacted()),
                        "versioned", Boolean.toString(result.versioned())));
        noStore(response);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("redaction", result);
        // The before/after the reviewer asked for: counts and field names, never the values.
        body.put("before", Map.of(
                "messageLength", before.resultMessage() == null ? 0 : before.resultMessage().length(),
                "stackPresent", before.stack() != null,
                "logTailPresent", before.logTail() != null,
                "properties", before.properties().size()));
        JobDtos.QuarantineRecord after = quarantine.read(id);
        body.put("after", Map.of(
                "messagePresent", after.resultMessage() != null && !after.resultMessage().isBlank(),
                "stackPresent", after.stack() != null,
                "logTailPresent", after.logTail() != null,
                "properties", after.properties().size()));
        body.put("irreversibilityCaveat", result.irreversibilityCaveat());
        if (relay != null) {
            relay.afterOperation("QUARANTINE_REDACT", ApiSupport.userId(request), capabilities.role(),
                    reason, "Cleared " + result.clearedFields().size() + " free-text field(s) from quarantine "
                            + "record " + id + ".",
                    List.of(new ChatOpsRelay.Item(before.jobId(), before.topic(), "REDACTED",
                            "Quarantine record " + id)), ApiSupport.consoleUrl(request, context));
        }
        writeJson(response, 200, body);
    }

    /**
     * The effective redrive verdict for this caller (C1). Both the Parked payload's
     * {@code canRedrive} and the POST above consult this pair, so the button and the endpoint
     * cannot disagree.
     */
    static boolean canRedrive(JobDtos.Capabilities capabilities) {
        return capabilities != null && capabilities.writable() && roleAllowsRedrive(capabilities);
    }

    /** The role half of the redrive gate — a reader of the Parked list is not an operator. */
    static boolean roleAllowsRedrive(JobDtos.Capabilities capabilities) {
        return capabilities != null && role(capabilities.role()).atLeast(Role.OPERATOR)
                && capabilities.canRequeue();
    }

    private static Role role(String id) {
        if (id == null) {
            return Role.NONE;
        }
        for (Role candidate : Role.values()) {
            if (candidate.id().equalsIgnoreCase(id)) {
                return candidate;
            }
        }
        return Role.NONE;
    }

    private static Map<String, Object> readPayload(SlingHttpServletRequest request) {
        try {
            String raw = RequestGuard.readBody(request);
            if (raw == null || raw.isBlank()) {
                return Map.of();
            }
            return Json.MAPPER.readValue(raw,
                    new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() { });
        } catch (IOException exception) {
            throw ApiException.badRequest("The request body is not valid JSON.");
        }
    }

    private static String string(Object value) {
        return value instanceof String text && !text.isBlank() ? text.trim() : null;
    }
}

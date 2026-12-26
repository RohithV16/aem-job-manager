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
import io.github.rohithv16.aem.jobmanager.util.JobMapper;
import org.apache.sling.api.SlingHttpServletRequest;
import org.apache.sling.api.SlingHttpServletResponse;
import org.apache.sling.servlets.annotations.SlingServletResourceTypes;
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
 * {@code …/api/quarantine} — the Parked store.
 *
 * <ul>
 *   <li>{@code GET} (administrator only): {@code ?id=<fingerprint>/<jobId>} returns one record,
 *       otherwise the list, optionally narrowed by {@code ?fingerprint=}. Both reads are audited
 *       as {@code QUARANTINE_READ}: a record contains a job's properties, so disclosure is not a
 *       page view.</li>
 *   <li>{@code POST} {@code {"id":"…","reason":"…"}}: redrives as a new job under {@code REDRIVE},
 *       obeying the role, CSRF, effective write mode and the same requeue switch a clone uses.
 *       A body with {@code "action":"redact"} instead blanks the record's free text
 *       (administrator only, audited {@code REDACT}/{@code REDACTED}).</li>
 * </ul>
 */
@Component(service = Servlet.class,
        property = "sling.servlet.description=AEM Job Manager - failure quarantine")
@SlingServletResourceTypes(
        resourceTypes = ApiResources.QUARANTINE,
        methods = {"GET", "POST"})
public class QuarantineServlet extends ApiServlet {

    private static final String ACTION_REDRIVE = "REDRIVE";
    private static final String KEY_REASON = "reason";
    private static final String KEY_QUARANTINE_ID = "quarantineId";
    private static final String KEY_ROOT_JOB_ID = "rootJobId";

    @Reference
    private transient QuarantineService quarantine;

    @Reference
    private transient ConsoleContext context;

    @Reference
    private transient io.github.rohithv16.aem.jobmanager.service.TopicCatalog catalog;

    @Reference(cardinality = ReferenceCardinality.OPTIONAL)
    private transient ChatOpsRelay relay;

    @Override
    protected void doGet(SlingHttpServletRequest request, SlingHttpServletResponse response)
            throws ServletException, IOException {
        long started = System.currentTimeMillis();
        try {
            JobDtos.Capabilities capabilities = requireView(request, context);
            if (!ApiSupport.isAdmin(capabilities)) {
                // Parked payloads are operator evidence, not a general read surface.
                throw ApiException.forbidden("Reading the quarantine requires the administrator role.");
            }
            noStore(response);
            String id = param(request, "id", null);
            if (id != null) {
                if (!id.matches("^[0-9a-f]{12}/(?!\\.{1,2}$)[A-Za-z0-9_.-]+$")) {
                    throw ApiException.badRequest("The quarantine id is not valid.");
                }
                JobDtos.QuarantineRecord entry = quarantine.read(id);
                boolean audited = audit(new ApiSupport.AuditParameters(request, context,
                        capabilities, "QUARANTINE_READ", entry.jobId(), entry.topic(), "OK",
                        "Read a quarantined failure.", started,
                        Map.of(KEY_QUARANTINE_ID, entry.id())));
                if (!audited) {
                    throw new ApiException(503, "AUDIT_UNAVAILABLE",
                            "The audit trail is unavailable, so the quarantined payload was not disclosed.");
                }
                writeJson(response, 200, entry);
                return;
            }
            JobDtos.QuarantinePage page = quarantine.list(param(request, "fingerprint", null),
                    intParam(request, "limit", 100));
            // emit the live write verdict. The Parked tab renders Redrive from this field, so
            // the control can never promise a write the POST below refuses.
            page = page.withCanRedrive(canRedrive(capabilities));
            boolean audited = audit(new ApiSupport.AuditParameters(request, context, capabilities,
                    "QUARANTINE_READ", null, null, "OK", "Listed quarantined failures.", started,
                    Map.of("returned", Integer.toString(page.records().size()),
                            "total", Integer.toString(page.total()))));
            if (!audited) {
                throw new ApiException(503, "AUDIT_UNAVAILABLE",
                        "The audit trail is unavailable, so the quarantined list was not disclosed.");
            }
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
            // The tier gate is a property of the instance, not of the request. It runs
            // before CSRF and before any job is resolved, so a publish instance always answers
            // TIER_READ_ONLY and never looks like a CSRF or permission problem.
            context.requireWriteTier();
            RequestGuard.requirePost(request);
            Map<String, Object> payload = ApiSupport.readPayload(request);
            String id = string(payload.get("id"));
            String reason = string(payload.get(KEY_REASON));
            String requestId = string(payload.get("requestId"));
            validateRequestId(requestId);
            requireQuarantineId(id);
            requireWritable(capabilities);
            // Redaction is a separate, administrator-only action on the same resource type.
            // It has its own audit action and its own refusal text; it is never a redrive.
            if ("redact".equalsIgnoreCase(string(payload.get("action")))) {
                redact(request, response, capabilities, id, reason, started);
                return;
            }
            redrive(request, response, capabilities, id, reason, requestId, started);
        } catch (ApiException exception) {
            writeError(response, exception);
        } catch (Exception exception) {
            handle(response, exception);
        }
    }

    private static void validateRequestId(String requestId) {
        if (requestId != null && (requestId.length() > 128 || ".".equals(requestId)
                || "..".equals(requestId) || requestId.contains("..")
                || requestId.indexOf('/') >= 0 || requestId.indexOf('\\') >= 0
                || requestId.chars().anyMatch(Character::isISOControl))) {
            throw ApiException.badRequest("The requestId is not valid.");
        }
    }

    private static void requireQuarantineId(String id) {
        if (id == null) {
            throw ApiException.badRequest("A quarantine id is required.");
        }
        if (!id.matches("^[0-9a-f]{12}/(?!\\.{1,2}$)[A-Za-z0-9_.-]+$")) {
            throw ApiException.badRequest("The quarantine id is not valid.");
        }
    }

    private static void requireWritable(JobDtos.Capabilities capabilities) {
        if (!capabilities.writable()) {
            throw new ApiException(403, JobActionPolicy.READ_ONLY,
                    "The console is in read-only mode. Redrive is not available.");
        }
    }

    private void redrive(SlingHttpServletRequest request, SlingHttpServletResponse response,
            JobDtos.Capabilities capabilities, String id, String reason, String requestId,
            long started) throws IOException {
        if (!roleAllowsRedrive(capabilities)) {
            throw new ApiException(403, JobActionPolicy.ROLE_TOO_LOW,
                    "Your role does not allow redriving quarantined jobs.");
        }
        if (settings(context).requireReason() && (reason == null
                || reason.trim().length() < settings(context).minReasonLength())) {
            throw ApiException.badRequest("A reason of at least "
                    + settings(context).minReasonLength() + " characters is required to redrive.");
        }
        // enforce the topic scope before any other verdict (OOTB, redaction, audit).
        // An out-of-scope id must be indistinguishable from a missing one, so no 403 or refusal
                // can act as an existence oracle for another team's quarantined record.
        JobDtos.QuarantineRecord entry = quarantine instanceof io.github.rohithv16.aem.jobmanager.service.impl.QuarantineServiceImpl impl
                ? impl.read(id, capabilities)
                : scopedRead(id, capabilities);
        if (!settings(context).allowOotbOperations() && !catalog.isCustom(entry.topic())) {
            throw new ApiException(403, JobActionPolicy.OOTB_PROTECTED,
                    "Operations on out-of-the-box jobs are disabled.");
        }
        ApiSupport.requireTopic(capabilities, entry.topic());
        if (entry.propertiesOmitted() || hasRedactedValue(entry.properties())) {
            writeRefusal(request, response, capabilities, id, entry, reason, started);
            return;
        }
        Map<String, String> metadata = redriveMetadata(entry, reason, requestId);
        boolean intent = audit(new ApiSupport.AuditParameters(request, context, capabilities,
                ACTION_REDRIVE, entry.jobId(), entry.topic(), "INTENT",
                "Redrive accepted for execution.", started, metadata));
        if (!intent) {
            throw new ApiException(503, "AUDIT_UNAVAILABLE",
                    "The audit trail is unavailable, so nothing was redriven.");
        }
        String actor = ApiSupport.userId(request);
        JobDtos.RedriveResponse result;
        try {
            result = runRedrive(id, actor, requestId);
        } catch (RuntimeException exception) {
            auditFailure(request, context, capabilities, ACTION_REDRIVE, entry.jobId(),
                    entry.topic(), "Redrive failed: " + exception.getMessage(), started, metadata,
                    exception);
            throw exception;
        }
        audit(new ApiSupport.AuditParameters(request, context, capabilities, ACTION_REDRIVE,
                entry.jobId(), entry.topic(), result.outcome(), result.message(), started,
                outcomeMetadata(entry, reason, result)));
        notifyRedrive(request, capabilities, entry, reason, result);
        noStore(response);
        // The RedriveResponse outcome is the contract, including ERROR and REFUSED: a failed
        // redrive is a normal 200 outcome the client reports, not a non-envelope 500.
        writeJson(response, 200, result);
    }

        /** Fallback for a non-JCR QuarantineService double: same 404 for out-of-scope and absent. */
    private JobDtos.QuarantineRecord scopedRead(String id, JobDtos.Capabilities capabilities) {
        JobDtos.QuarantineRecord entry = quarantine.read(id);
        if (capabilities == null
                || !io.github.rohithv16.aem.jobmanager.security.TopicPolicy.allows(
                        capabilities.topicPrefixes(), entry.topic())) {
            throw ApiException.notFound("The quarantine record does not exist.");
        }
        return entry;
    }

    private void writeRefusal(SlingHttpServletRequest request, SlingHttpServletResponse response,
            JobDtos.Capabilities capabilities, String id, JobDtos.QuarantineRecord entry,
            String reason, long started) throws IOException {
        JobDtos.RedriveResponse refused = new JobDtos.RedriveResponse(id, null,
                entry.topic(), "REFUSED",
                "This record was stored with redacted or omitted properties, so it cannot "
                        + "be redriven faithfully. Re-run the source pipeline instead.");
        audit(new ApiSupport.AuditParameters(request, context, capabilities, ACTION_REDRIVE,
                entry.jobId(), entry.topic(), "REFUSED", refused.message(), started,
                Map.of(KEY_REASON, reason == null ? "" : reason, KEY_ROOT_JOB_ID, entry.jobId())));
        noStore(response);
        writeJson(response, 200, refused);
    }

    private static Map<String, String> redriveMetadata(JobDtos.QuarantineRecord entry,
            String reason, String requestId) {
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put(KEY_REASON, reason);
        metadata.put("topic", entry.topic());
        metadata.put(KEY_ROOT_JOB_ID, entry.jobId());
        if (requestId != null) {
            metadata.put("idempotencyKey", requestId);
        }
        return metadata;
    }

    private JobDtos.RedriveResponse runRedrive(String id, String actor, String requestId) {
        if (requestId == null) {
            return quarantine.redrive(id, actor);
        }
        JobDtos.RedriveResponse response = quarantine.redrive(id, actor, requestId);
        return response != null ? response : quarantine.redrive(id, actor);
    }

    private static Map<String, String> outcomeMetadata(JobDtos.QuarantineRecord entry,
            String reason, JobDtos.RedriveResponse result) {
        return Map.of(KEY_REASON, reason == null ? "" : reason, "newJobId",
                result.jobId() == null ? "" : result.jobId(),
                KEY_ROOT_JOB_ID, entry.jobId());
    }

    private void notifyRedrive(SlingHttpServletRequest request, JobDtos.Capabilities capabilities,
            JobDtos.QuarantineRecord entry, String reason, JobDtos.RedriveResponse result) {
        if (relay != null && result.jobId() != null) {
            relay.afterOperation(new ChatOpsRelay.OperationParameters(ACTION_REDRIVE,
                    ApiSupport.userId(request), capabilities.role(), reason, result.message(),
                    List.of(new ChatOpsRelay.Item(entry.jobId(), entry.topic(),
                            result.outcome(), result.message())),
                    ApiSupport.consoleUrl(context),
                    io.github.rohithv16.aem.jobmanager.api.support.RequestCorrelation.id(request)));
        }
    }

    /**
     * Blank the free text of one stored record.
     *
     * <p>Administrator only. The INTENT row is written before the payload is touched, so a redaction
     * that cannot be audited does not happen; the outcome row names the fields that were cleared and
     * records the versioning detail, never the cleared values. The response carries the
     * irreversibility caveat.</p>
     */
    private void redact(SlingHttpServletRequest request, SlingHttpServletResponse response,
                        JobDtos.Capabilities capabilities, String id, String reason, long started)
            throws IOException {
        if (!ApiSupport.isAdmin(capabilities)) {
            throw new ApiException(403, "ROLE_TOO_LOW",
                    "Redacting a quarantined failure requires the administrator role.");
        }
        if (settings(context).requireReason() && (reason == null
                || reason.trim().length() < settings(context).minReasonLength())) {
            throw ApiException.badRequest("A reason of at least " + settings(context).minReasonLength()
                    + " characters is required to redact.");
        }
        JobDtos.QuarantineRecord before = quarantine.readForRedaction(id);
        boolean intent = audit(new ApiSupport.AuditParameters(request, context, capabilities,
                "REDACT", before.jobId(), before.topic(), "INTENT",
                "Redaction requested for quarantine record " + id + ".", started,
                Map.of(KEY_QUARANTINE_ID, id, KEY_REASON, reason == null ? "" : reason)));
        if (!intent) {
            throw new ApiException(503, "AUDIT_UNAVAILABLE",
                    "The audit trail is unavailable, so the redaction was not executed.");
        }
        JobDtos.RedactionResult result;
        try {
            result = quarantine.redact(id, ApiSupport.userId(request), reason);
        } catch (RuntimeException exception) {
            auditFailure(request, context, capabilities, "REDACT", before.jobId(), before.topic(),
                    "Redaction failed: " + exception.getMessage(), started,
                    Map.of(KEY_QUARANTINE_ID, id, KEY_REASON, reason == null ? "" : reason),
                    exception);
            throw exception;
        }
        audit(new ApiSupport.AuditParameters(request, context, capabilities, "REDACTED",
                before.jobId(), before.topic(), "OK",
                "Cleared " + result.clearedFields().size() + " free-text field(s) from quarantine "
                        + "record " + id + "; versioning: " + result.versioningDetail() + ".", started,
                Map.of(KEY_QUARANTINE_ID, id,
                        "clearedFields", String.join(",", result.clearedFields()),
                        "alreadyRedacted", Boolean.toString(result.alreadyRedacted()),
                        "versioned", Boolean.toString(result.versioned()))));
        noStore(response);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("redaction", result);
        // The before/after the reviewer asked for: counts and field names, never the values.
        body.put("before", Map.of(
                "messageLength", before.resultMessage() == null ? 0 : before.resultMessage().length(),
                "stackPresent", before.stack() != null,
                "logTailPresent", before.logTail() != null,
                "properties", before.properties().size()));
        JobDtos.QuarantineRecord after = quarantine.readForRedaction(id);
        body.put("after", Map.of(
                "messagePresent", after.resultMessage() != null && !after.resultMessage().isBlank(),
                "stackPresent", after.stack() != null,
                "logTailPresent", after.logTail() != null,
                "properties", after.properties().size()));
        body.put("irreversibilityCaveat", result.irreversibilityCaveat());
        if (relay != null) {
            relay.afterOperation(new ChatOpsRelay.OperationParameters("QUARANTINE_REDACT",
                    ApiSupport.userId(request), capabilities.role(), reason,
                    "Cleared " + result.clearedFields().size() + " free-text field(s) from quarantine "
                            + "record " + id + ".", List.of(new ChatOpsRelay.Item(before.jobId(),
                            before.topic(), "REDACTED", "Quarantine record " + id)),
                    ApiSupport.consoleUrl(context),
                    io.github.rohithv16.aem.jobmanager.api.support.RequestCorrelation.id(request)));
        }
        writeJson(response, 200, body);
    }

    /**
     * The effective redrive verdict for this caller. Both the Parked payload's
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


    private static boolean hasRedactedValue(Object value) {
        if (value instanceof String text) {
            return text.toUpperCase(java.util.Locale.ROOT).contains(JobMapper.REDACTED);
        }
        if (value instanceof Map<?, ?> map) {
            return containsRedaction(map.values());
        }
        if (value instanceof Iterable<?> iterable) {
            return containsRedaction(iterable);
        }
        if (value != null && value.getClass().isArray()) {
            return hasRedactedValueInArray(value);
        }
        return false;
    }

    private static boolean containsRedaction(Iterable<?> values) {
        for (Object item : values) {
            if (hasRedactedValue(item)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasRedactedValueInArray(Object array) {
        if (array instanceof char[] chars) {
            return hasRedactedValue(new String(chars));
        }
        int length = java.lang.reflect.Array.getLength(array);
        for (int index = 0; index < length; index++) {
            if (hasRedactedValue(java.lang.reflect.Array.get(array, index))) {
                return true;
            }
        }
        return false;
    }

    private static String string(Object value) {
        return value instanceof String text && !text.isBlank() ? text.trim() : null;
    }
}

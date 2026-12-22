package io.github.rohithv16.aem.jobmanager.api.servlet;

import io.github.rohithv16.aem.jobmanager.api.ApiResources;
import io.github.rohithv16.aem.jobmanager.api.service.ConsoleContext;
import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.api.support.ApiServlet;
import io.github.rohithv16.aem.jobmanager.api.support.ApiSupport;
import io.github.rohithv16.aem.jobmanager.api.support.ChatOpsRelay;
import io.github.rohithv16.aem.jobmanager.api.support.JobActionPolicy;
import io.github.rohithv16.aem.jobmanager.api.support.RequestCorrelation;
import io.github.rohithv16.aem.jobmanager.api.support.RequestGuard;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.security.Role;
import io.github.rohithv16.aem.jobmanager.service.JobTriggerService;
import org.apache.sling.api.SlingHttpServletRequest;
import org.apache.sling.api.SlingHttpServletResponse;
import org.apache.sling.servlets.annotations.SlingServletResourceTypes;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;

import javax.servlet.Servlet;
import javax.servlet.ServletException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * {@code …/api/trigger} — the Trigger dashboard's endpoint.
 *
 * <pre>
 * GET  ?jobId=&lt;id&gt;                       template display payload for prefill
 * GET  ?topic=&lt;topic&gt;                     template of the last successful job on the topic
 * POST {"topic","params","removeKeys","templateJobId","reason","requestId"}  create a job now
 * </pre>
 *
 * <p>Triggering is a write with the console's four gates — write tier first (instance property),
 * then CSRF, then role + effective write mode + reason, with an INTENT audit row before the
 * service is asked to create anything. Audit and relay metadata name parameter <em>keys</em>
 * only: values are operator-supplied payload and are never written to the trail or a chat
 * channel by this endpoint. Nothing here schedules; creation is immediate or not at all.</p>
 */
@Component(service = Servlet.class,
        property = "sling.servlet.description=AEM Job Manager - trigger a job from the dashboard")
@SlingServletResourceTypes(
        resourceTypes = ApiResources.TRIGGER,
        methods = {"GET", "POST"},
        extensions = "json")
public class TriggerJobServlet extends ApiServlet {

    private static final String ACTION_TRIGGER = "JOB_TRIGGER";
    private static final String KEY_JOB_ID = "jobId";
    private static final String KEY_TOPIC = "topic";

    @Reference
    private transient JobTriggerService triggerService;

    @Reference
    private transient ConsoleContext context;

    /** Optional so a unit test or an instance without the relay still triggers jobs. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL)
    private transient ChatOpsRelay relay;

    @Override
    protected void doGet(SlingHttpServletRequest request, SlingHttpServletResponse response)
            throws ServletException, IOException {
        try {
            JobDtos.Capabilities capabilities = requireView(request, context);
            String jobId = param(request, KEY_JOB_ID, null);
            String topic = param(request, KEY_TOPIC, null);
            if (jobId != null && topic != null) {
                throw ApiException.badRequest("Pass either jobId or topic, not both.");
            }
            if (jobId == null && topic == null) {
                throw ApiException.badRequest("A jobId or a topic is required to read a template.");
            }
            JobTriggerService.Template template = jobId != null
                    ? triggerService.template(jobId, capabilities)
                    : triggerService.templateByTopic(topic, capabilities);
            List<Map<String, Object>> entries = new ArrayList<>();
            for (JobTriggerService.TemplateEntry entry : template.entries()) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("key", entry.key());
                row.put("value", entry.value());
                row.put("valueType", entry.valueType());
                row.put("redacted", entry.redacted());
                row.put("truncated", entry.truncated());
                entries.add(row);
            }
            Map<String, Object> body = new LinkedHashMap<>();
            body.put(KEY_JOB_ID, template.jobId());
            body.put(KEY_TOPIC, template.topic());
            body.put("omitted", template.omitted());
            body.put("entries", entries);
            noStore(response);
            writeJson(response, 200, body);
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
            // Tier before CSRF and before any payload is read, the order every write follows:
            // a publish instance answers TIER_READ_ONLY, never a permission or CSRF problem.
            context.requireWriteTier();
            RequestGuard.requirePost(request);
            // Role and effective write mode are request-level facts: refuse a caller who could
            // never trigger before parsing or validating their payload (a viewer gets
            // ROLE_TOO_LOW, not a 400 about fields they had no right to send).
            requireTriggerPermission(capabilities);
            Map<String, Object> payload = ApiSupport.readPayload(request);
            String topic = string(payload.get(KEY_TOPIC));
            String reason = string(payload.get("reason"));
            String templateJobId = string(payload.get("templateJobId"));
            String requestId = string(payload.get("requestId"));
            Map<String, Object> params = params(payload.get("params"));
            List<String> removeKeys = stringList(payload.get("removeKeys"));
            if (topic == null) {
                throw ApiException.badRequest("A topic is required to trigger a job.");
            }
            requireTriggerReason(reason);
            ApiSupport.requireTopic(capabilities, topic);

            Map<String, String> metadata = new LinkedHashMap<>();
            metadata.put("reason", reason == null ? "" : reason);
            metadata.put(KEY_TOPIC, topic);
            metadata.put("paramKeys", String.join(",", new TreeSet<>(params.keySet())));
            if (templateJobId != null) {
                metadata.put("templateJobId", templateJobId);
            }
            if (requestId != null) {
                metadata.put("idempotencyKey", requestId);
            }
            boolean intent = audit(new ApiSupport.AuditParameters(request, context, capabilities,
                    ACTION_TRIGGER, null, topic, "INTENT",
                    "Job trigger accepted for execution.", started, metadata));
            if (!intent) {
                throw new ApiException(503, "AUDIT_UNAVAILABLE",
                        "The audit trail is unavailable, so no job was triggered.");
            }
            JobTriggerService.TriggerCommand command =
                    new JobTriggerService.TriggerCommand(topic, params, removeKeys, templateJobId,
                            reason == null ? "" : reason, requestId, userId(request), capabilities);
            JobTriggerService.TriggerResult result =
                    triggerJob(request, capabilities, topic, started, metadata, command);
            String message = "Triggered job " + result.jobId() + " on topic " + topic + ".";
            Map<String, String> okMetadata = new LinkedHashMap<>(metadata);
            okMetadata.put("createdJobId", result.jobId());
            okMetadata.put("replayed", Boolean.toString(result.replayed()));
            audit(new ApiSupport.AuditParameters(request, context, capabilities, ACTION_TRIGGER,
                    result.jobId(), topic, "OK", message, started, okMetadata));
            if (!result.replayed()) {
                notifyRelay(request, capabilities, reason, result, message);
            }
            Map<String, Object> body = new LinkedHashMap<>();
            body.put(KEY_JOB_ID, result.jobId());
            body.put(KEY_TOPIC, result.topic());
            body.put("replayed", result.replayed());
            body.put("message", message);
            noStore(response);
            writeJson(response, 200, body);
        } catch (ApiException exception) {
            writeError(response, exception);
        } catch (Exception exception) {
            handle(response, exception);
        }
    }

    private JobTriggerService.TriggerResult triggerJob(SlingHttpServletRequest request,
                                                       JobDtos.Capabilities capabilities,
                                                       String topic, long started,
                                                       Map<String, String> metadata,
                                                       JobTriggerService.TriggerCommand command) {
        try {
            return triggerService.trigger(command);
        } catch (RuntimeException failure) {
            // INTENT is already on the trail; close it with the refusal/failure instead of
            // leaving an intent that reads as if the trigger happened.
            String message = failure.getMessage() == null
                    ? "The job could not be triggered." : failure.getMessage();
            auditFailure(request, context, capabilities, ACTION_TRIGGER, null, topic, message,
                    started, metadata, failure);
            throw failure;
        }
    }

    private void requireTriggerPermission(JobDtos.Capabilities capabilities) {
        if (!capabilities.writable()) {
            throw new ApiException(403, JobActionPolicy.READ_ONLY,
                    "The console is in read-only mode. A job cannot be triggered.");
        }
        if (!role(capabilities.role()).atLeast(Role.OPERATOR)) {
            throw new ApiException(403, JobActionPolicy.ROLE_TOO_LOW,
                    "Your role does not allow triggering jobs.");
        }
    }

    private void requireTriggerReason(String reason) {
        if (settings(context).requireReason()
                && (reason == null || reason.trim().length() < settings(context).minReasonLength())) {
            throw ApiException.badRequest("A reason of at least "
                    + settings(context).minReasonLength()
                    + " characters is required to trigger a job.");
        }
    }

    private void notifyRelay(SlingHttpServletRequest request, JobDtos.Capabilities capabilities,
                             String reason, JobTriggerService.TriggerResult result, String message) {
        if (relay != null) {
            relay.afterOperation(new ChatOpsRelay.OperationParameters(ACTION_TRIGGER,
                    userId(request), capabilities.role(), reason, message,
                    List.of(new ChatOpsRelay.Item(result.jobId(), result.topic(), "CREATED", message)),
                    ApiSupport.consoleUrl(context), RequestCorrelation.id(request)));
        }
    }

    private static Map<String, Object> params(Object raw) {
        if (raw == null) {
            return Map.of();
        }
        if (!(raw instanceof Map<?, ?> map)) {
            throw ApiException.badRequest("params must be an object of parameter values.");
        }
        Map<String, Object> params = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            params.put(entry.getKey() == null ? "" : String.valueOf(entry.getKey()), entry.getValue());
        }
        return params;
    }

    private static List<String> stringList(Object raw) {
        if (raw == null) {
            return List.of();
        }
        if (!(raw instanceof List<?> list)) {
            throw ApiException.badRequest("removeKeys must be a list of parameter names.");
        }
        List<String> keys = new ArrayList<>();
        for (Object item : list) {
            if (!(item instanceof String key)) {
                throw ApiException.badRequest("removeKeys must be a list of parameter names.");
            }
            keys.add(key);
        }
        return keys;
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

    private static String string(Object value) {
        return value instanceof String text && !text.isBlank() ? text.trim() : null;
    }
}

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
import io.github.rohithv16.aem.jobmanager.service.ScheduledJobs;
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
 * {@code POST …/api/scheduled} — cancel a schedule (F2.6).
 *
 * <pre>
 * {"id":"&lt;opaque&gt;","reason":"..."}   one schedule
 * {"topic":"com/acme/import"}      every schedule for a topic
 * </pre>
 *
 * <p>Audited INTENT then OK, refuses in read-only mode and for a viewer, and never accepts a
 * {@code slingevent:*} property because there is no property surface here at all.</p>
 */
@Component(service = Servlet.class, property = {
        "sling.servlet.resourceTypes=" + ApiResources.SCHEDULED,
        "sling.servlet.methods=POST",
        "sling.servlet.description=AEM Job Manager - cancel a scheduled job"
})
public class ScheduledServlet extends ApiServlet {

    @Reference
    private transient ScheduledJobs scheduledJobs;

    @Reference
    private transient ConsoleContext context;

    /** F8.11: optional so a unit test or an instance without the relay still cancels schedules. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL)
    private transient ChatOpsRelay relay;

    private static final String ACTION_CANCEL = "SCHEDULE_CANCEL";
    private static final String KEY_TOPIC = "topic";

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
            Map<String, Object> payload = ApiSupport.readPayload(request);
            String id = string(payload.get("id"));
            String topic = string(payload.get(KEY_TOPIC));
            String reason = string(payload.get("reason"));
            if (id == null && topic == null) {
                throw ApiException.badRequest("A schedule id or a topic is required.");
            }
            requireCancelPermission(capabilities);
            requireCancelReason(reason);
            // SEC-01: schedule cancel reaches Sling through its own path, so it must make the same
            // topic decision JobActionPolicy makes for a job action. For an id payload the topic
            // is encoded in the opaque id; an unreadable topic stays null and a scoped caller is
            // refused rather than allowed to probe.
            String scheduleTopic = topic != null ? topic : ScheduledJobs.topicOf(id);
            ApiSupport.requireTopic(capabilities, scheduleTopic);
            Map<String, String> metadata = cancelMetadata(id, reason, scheduleTopic);
            boolean intent = audit(new ApiSupport.AuditParameters(request, context, capabilities,
                    ACTION_CANCEL, null, scheduleTopic, "INTENT",
                    "Cancel accepted for execution.", started, metadata));
            if (!intent) {
                throw new ApiException(503, "AUDIT_UNAVAILABLE",
                        "The audit trail is unavailable, so the schedule was not cancelled.");
            }
            int cancelled = scheduledJobs.cancel(id, topic);
            String message = cancelledMessage(cancelled);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("cancelled", cancelled);
            body.put("id", id);
            body.put(KEY_TOPIC, topic);
            body.put("message", message);
            audit(new ApiSupport.AuditParameters(request, context, capabilities, ACTION_CANCEL,
                    null, scheduleTopic, cancelled == 0 ? "NOT_FOUND" : "OK",
                    message, started, metadata));
            notifyRelay(request, capabilities, id, topic, reason, cancelled, message);
            noStore(response);
            writeJson(response, 200, body);
        } catch (ApiException exception) {
            writeError(response, exception);
        } catch (Exception exception) {
            handle(response, exception);
        }
    }

    private void requireCancelPermission(JobDtos.Capabilities capabilities) {
        if (!capabilities.writable()) {
            throw new ApiException(403, JobActionPolicy.READ_ONLY,
                    "The console is in read-only mode. A schedule cannot be cancelled.");
        }
        if (!role(capabilities.role()).atLeast(Role.OPERATOR)) {
            throw new ApiException(403, JobActionPolicy.ROLE_TOO_LOW,
                    "Your role does not allow cancelling scheduled jobs.");
        }
    }

    private void requireCancelReason(String reason) {
        if (settings(context).requireReason()
                && (reason == null || reason.trim().length() < settings(context).minReasonLength())) {
            throw ApiException.badRequest("A reason of at least "
                    + settings(context).minReasonLength()
                    + " characters is required to cancel a scheduled job.");
        }
    }

    private static Map<String, String> cancelMetadata(String id, String reason,
            String scheduleTopic) {
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("reason", reason == null ? "" : reason);
        if (id != null) {
            metadata.put("scheduleId", id);
        }
        if (scheduleTopic != null) {
            metadata.put(KEY_TOPIC, scheduleTopic);
        }
        return metadata;
    }

    private static String cancelledMessage(int cancelled) {
        if (cancelled == 0) {
            return "No matching schedule was found; it may have already fired.";
        }
        return cancelled + " schedule" + (cancelled == 1 ? "" : "s") + " cancelled.";
    }

    private void notifyRelay(SlingHttpServletRequest request, JobDtos.Capabilities capabilities,
            String id, String topic, String reason, int cancelled, String message) {
        if (relay != null && cancelled > 0) {
            relay.afterOperation(new ChatOpsRelay.OperationParameters(ACTION_CANCEL,
                    ApiSupport.userId(request), capabilities.role(), reason, message,
                    List.of(new ChatOpsRelay.Item(id, topic, "CANCELLED", message)),
                    ApiSupport.consoleUrl(context),
                    io.github.rohithv16.aem.jobmanager.api.support.RequestCorrelation.id(request)));
        }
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

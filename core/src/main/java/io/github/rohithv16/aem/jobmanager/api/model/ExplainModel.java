package io.github.rohithv16.aem.jobmanager.api.model;

import com.fasterxml.jackson.annotation.JsonAnyGetter;
import com.fasterxml.jackson.annotation.JsonAutoDetect;
import io.github.rohithv16.aem.jobmanager.api.ApiResources;
import io.github.rohithv16.aem.jobmanager.api.service.ConsoleContext;
import io.github.rohithv16.aem.jobmanager.api.support.JobActionPolicy;
import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.api.support.ApiSupport;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.security.Identity;
import io.github.rohithv16.aem.jobmanager.security.RoleResolver;
import io.github.rohithv16.aem.jobmanager.service.JobControlService;
import io.github.rohithv16.aem.jobmanager.service.impl.JobQueryServiceImpl;
import org.apache.sling.api.SlingHttpServletRequest;
import org.apache.sling.api.SlingHttpServletResponse;
import org.apache.sling.models.annotations.Exporter;
import org.apache.sling.models.annotations.Model;
import org.apache.sling.models.annotations.injectorspecific.OSGiService;
import org.apache.sling.models.annotations.injectorspecific.ScriptVariable;
import org.apache.sling.models.annotations.injectorspecific.Self;

import javax.annotation.PostConstruct;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code GET …/api/explain.model.json?action=STOP&jobId=…[&user=…]} — why was this refused?
 *
 * <p><b>Derived, not guessed.</b> The verdict is produced by {@link JobControlService#plan}, which
 * is the same method a {@code dryRun:true} request runs and therefore the same gate the apply path
 * applies: capability matrix, then per-action switch, then the job's own state. The explainer does
 * not re-implement the policy, so it cannot drift from it. When the gate cannot be run at all (no
 * action, no job id, an unparseable action) the response carries the facts in a verdict block with
 * {@code factsOnly:true} and {@code allowed}/{@code reason} null - it never invents a reason.</p>
 *
 * <p><b>Whose permissions.</b> Without {@code user} the caller's own capabilities are used (any
 * console user may ask why they were refused). Naming another user requires the administrator role
 * and derives that user's capabilities from the same {@link RoleResolver} the request path uses; the
 * response says so in {@code verdict.source}, because a derived answer is not the exact object the
 * other user's request produced.</p>
 */
@Model(adaptables = SlingHttpServletRequest.class, resourceType = ApiResources.EXPLAIN)
@Exporter(name = "jackson", extensions = "json")
@JsonAutoDetect(
        fieldVisibility = JsonAutoDetect.Visibility.NONE,
        getterVisibility = JsonAutoDetect.Visibility.NONE,
        isGetterVisibility = JsonAutoDetect.Visibility.NONE
)
public class ExplainModel {

    private static final org.slf4j.Logger LOG =
            org.slf4j.LoggerFactory.getLogger(ExplainModel.class);

    @Self
    private SlingHttpServletRequest request;

    @ScriptVariable
    private SlingHttpServletResponse response;

    @OSGiService
    private ConsoleContext context;

    @OSGiService
    private RoleResolver roleResolver;

    @OSGiService
    private JobControlService controlService;

    private static final String KEY_FACTS_ONLY = "factsOnly";
    private static final String KEY_ALLOWED = "allowed";
    private static final String KEY_REASON = "reason";
    private static final String KEY_FAILING_CHECK = "failingCheck";
    private static final String KEY_MESSAGE = "message";
    private static final String KEY_SOURCE = "source";

    private Map<String, Object> data = Map.of();

    @PostConstruct
    private void initialize() {
        ApiSupport.noStore(response);
        try {
            JobDtos.Capabilities caller = ApiSupport.requireView(request, context);
            JobManagerSettings settings = context.settings();
            String callerId = ApiSupport.userId(request);
            String subject = ApiSupport.param(request, "user", null);
            boolean named = subject != null && !subject.equals(callerId);
            if (named && !"admin".equals(caller.role())) {
                throw ApiException.forbidden("Explaining another user's access requires the "
                        + "administrator role.");
            }
            JobDtos.Capabilities capabilities = named
                    ? context.capabilitiesFor(request.getResourceResolver(), subject)
                    : caller;
            String userId = named ? subject : callerId;
            Identity identity = Identity.resolve(request, settings);
            if (identity.impersonating()) {
                capabilities = ApiSupport.readOnly(capabilities);
            }

            List<Map<String, Object>> paths = new ArrayList<>();
            for (RoleResolver.MembershipPath path
                    : roleResolver.groupPaths(request.getResourceResolver(), userId)) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("group", path.group());
                row.put("role", path.role());
                row.put("path", path.path());
                row.put("describe", path.describe());
                paths.add(row);
            }

            Map<String, Object> subjectBody = new LinkedHashMap<>();
            subjectBody.put("user", userId);
            subjectBody.put("self", !named);
            subjectBody.put("role", capabilities.role());
            subjectBody.put("capabilities", capabilities);
            subjectBody.put("paths", paths);
            subjectBody.put("grantedBy", "admin".equals(userId)
                    ? "the built-in admin user (not a group membership)"
                    : paths.stream()
                    .filter(row -> !"none".equals(row.get("role")))
                    .map(row -> row.get("describe"))
                    .findFirst().orElse("none"));
            subjectBody.put("note", named
                    ? "Derived for a named user from the same RoleResolver the request path uses."
                    : "Resolved from this request's own resolver, exactly as the request path does.");
            if (paths.isEmpty()) {
                subjectBody.put("derivation", "none: no configured console group is reachable from "
                        + "this user, directly or through a parent group.");
            }

            Map<String, Object> contextBody = new LinkedHashMap<>();
            contextBody.put("tier", context.tierName());
            contextBody.put("readOnlyMode", settings.readOnlyMode());
            boolean elevated = "admin".equals(capabilities.role())
                    && context.elevation().active(userId) != null;
            contextBody.put("elevationActive", elevated);
            contextBody.put("writable", capabilities.writable());
            contextBody.put("impersonating", identity.impersonating());
            contextBody.put("effectiveUser", identity.effectiveUser());
            contextBody.put("authenticatedAs", identity.authenticatedAs());
            contextBody.put("writeBlockedWhileImpersonating", identity.impersonating());

            Map<String, Object> body = new LinkedHashMap<>();
            body.put("generatedAt", Instant.now().toString());
            body.put("subject", subjectBody);
            body.put("context", contextBody);
            body.put("verdict", verdict(capabilities, request));
            response.setStatus(200);
            data = body;
        } catch (ApiException exception) {
            fail(exception.status(), exception.code(), exception.getMessage());
        } catch (Exception exception) {
            LOG.error("Explanation could not be derived", exception);
            fail(500, "INTERNAL_ERROR", "The explanation could not be derived.");
        }
    }

    /**
     * Runs the real gate. Any refusal is the policy's own reason code and message, produced by the
     * object that refuses the action - not a second opinion.
     */
    private Map<String, Object> verdict(JobDtos.Capabilities capabilities,
                                        SlingHttpServletRequest request) {
        Map<String, Object> body = new LinkedHashMap<>();
        String action = ApiSupport.param(request, "action", null);
        // `id` is what /detail takes; accepting it here keeps one job identifier across the API.
        String jobId = ApiSupport.param(request, "jobId", ApiSupport.param(request, "id", null));
        if (jobId != null && !JobQueryServiceImpl.isValid(jobId.trim())) {
            throw new ApiException(400, "INVALID_JOB_ID",
                    "The job id contains unsupported characters.");
        }
        body.put("action", action);
        body.put("jobId", jobId);
        if (action == null || jobId == null) {
            return factsOnly(body, null, missingParameterMessage(action, jobId));
        }
        try {
            JobDtos.ActionRequest actionRequest = new JobDtos.ActionRequest(action,
                    List.of(jobId), "explain", null, null);
            JobDtos.ActionPlan plan = controlService.plan(actionRequest, capabilities);
            if (plan == null || plan.items() == null) {
                return factsOnly(body, "GATE_UNAVAILABLE",
                        "The gate returned no plan, so no verdict is stated.");
            }
            JobDtos.ActionPlanItem item = plan.items().isEmpty() ? null : plan.items().get(0);
            boolean allowed = item != null && item.allowed();
            String reason = item == null ? null : item.reason();
            body.put(KEY_FACTS_ONLY, false);
            body.put(KEY_ALLOWED, allowed);
            body.put(KEY_REASON, reason);
            body.put(KEY_FAILING_CHECK, allowed ? null : failingCheck(reason, capabilities));
            body.put(KEY_MESSAGE, allowed
                    ? "The gate allows this action; if the request still failed, the refusal happened "
                    + "after the gate (job state changed, queue suspended, or the write itself)."
                    : message(reason, action));
            body.put("previousState", item == null ? null : item.previousState());
            body.put("slingState", item == null ? null : item.slingState());
            body.put(KEY_SOURCE, "JobControlService.plan (the same gate POST /api/action applies)");
            return body;
        } catch (ApiException exception) {
            return factsOnly(body, "INVALID_REQUEST",
                    "The gate could not be run: " + exception.getMessage());
        } catch (RuntimeException exception) {
            LOG.warn("Explain gate failed for action {}", action, exception);
            return factsOnly(body, "GATE_UNAVAILABLE",
                    "The gate could not be run: " + exception.getClass().getSimpleName()
                    + ". No verdict is stated.");
        }
    }

    /**
     * Names exactly what the caller still has to send. Answering "supply action and jobId" to a
     * request that already supplied the job reads as a bug in the endpoint, not as guidance.
     */
    private static String missingParameterMessage(String action, String jobId) {
        if (action == null && jobId == null) {
            return "Supply action and jobId to derive a verdict; the facts above are everything this "
                    + "endpoint can state without running the gate.";
        }
        if (action == null) {
            return "Supply action to derive a verdict for job " + jobId + "; without it there is "
                    + "nothing for the gate to decide.";
        }
        return "Supply jobId to derive a verdict for action " + action + ".";
    }

    /**
     * The no-verdict shape: the facts stay, and every verdict field says explicitly that none was
     * derived. One writer for that shape means the three refusal paths cannot drift apart.
     */
    private static Map<String, Object> factsOnly(Map<String, Object> body, String failingCheck,
                                                 String message) {
        body.put(KEY_FACTS_ONLY, true);
        body.put(KEY_ALLOWED, null);
        body.put(KEY_REASON, null);
        body.put(KEY_FAILING_CHECK, failingCheck);
        body.put(KEY_MESSAGE, message);
        body.put(KEY_SOURCE, "none");
        return body;
    }

    /**
     * Maps the policy's own reason code to the fact that produced it, so the answer names the input
     * rather than only the verdict.
     */
    static String failingCheck(String reason, JobDtos.Capabilities capabilities) {
        if (reason == null) {
            return null;
        }
        return switch (reason) {
            case JobActionPolicy.READ_ONLY -> "readOnlyMode (and no live elevation)";
            case JobActionPolicy.ROLE_TOO_LOW -> "role " + capabilities.role()
                    + " is below the role this action needs";
            case JobActionPolicy.ACTION_DISABLED -> "the per-action switch for this action is off";
            case JobActionPolicy.OOTB_PROTECTED -> "allowOotbOperations=false and the topic is not custom";
            case JobActionPolicy.STATE_NOT_STOPPABLE, JobActionPolicy.TERMINAL,
                    JobActionPolicy.RETRIES_EXHAUSTED, JobActionPolicy.RERUN_NOT_ALLOWED,
                    JobActionPolicy.QUEUE_SUSPENDED, JobActionPolicy.UNKNOWN_STATE ->
                    "the job's own state / queue";
            case JobActionPolicy.NOT_FOUND -> "the job id does not resolve on this instance";
            default -> "the action policy returned " + reason;
        };
    }

    static String message(String reason, String action) {
        if (reason == null) {
            return null;
        }
        JobActionPolicy.Action parsed = JobActionPolicy.Action.parse(action);
        if (parsed == null) {
            return "Action '" + (action == null ? "unknown" : action) + "' was refused (" + reason
                    + ").";
        }
        return JobActionPolicy.message(new JobActionPolicy.Decision(parsed, false, reason));
    }

    @JsonAnyGetter
    public Map<String, Object> getData() {
        return data;
    }

    private void fail(int status, String code, String message) {
        response.setStatus(status);
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", code);
        error.put(KEY_MESSAGE, message == null ? "The request failed." : message);
        data = Map.of("error", error);
    }
}

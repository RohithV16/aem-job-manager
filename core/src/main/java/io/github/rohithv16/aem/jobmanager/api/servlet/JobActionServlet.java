package io.github.rohithv16.aem.jobmanager.api.servlet;

import io.github.rohithv16.aem.jobmanager.api.ApiResources;
import io.github.rohithv16.aem.jobmanager.api.service.ConsoleContext;
import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.api.support.ApiServlet;
import io.github.rohithv16.aem.jobmanager.api.support.ApiSupport;
import io.github.rohithv16.aem.jobmanager.api.support.ChatOpsRelay;
import io.github.rohithv16.aem.jobmanager.api.support.RequestCorrelation;
import io.github.rohithv16.aem.jobmanager.api.support.RequestGuard;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.service.JobControlService;
import io.github.rohithv16.aem.jobmanager.util.Json;
import org.apache.sling.api.SlingHttpServletRequest;
import org.apache.sling.api.SlingHttpServletResponse;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

import javax.servlet.Servlet;
import javax.servlet.ServletException;
import java.io.IOException;

/**
 * {@code POST …/api/action} — bound to the {@link ApiResources#ACTION} resource type.
 *
 * <pre>
 * {"action":"STOP","jobIds":["..."],"reason":"...","dryRun":true,"requestId":"<uuid>"}
 * </pre>
 *
 * <p>Three shapes are possible, all with the same body parser:</p>
 * <ul>
 *   <li>{@code dryRun:true} → {@code 200} with an {@link JobDtos.ActionPlan}: per-item
 *       {@code allowed}/{@code reason}, nothing written.</li>
 *   <li>an apply where every item was applied → {@code 200}, or {@code 202} when at least one stop
 *       is still {@code STOP_REQUESTED} (accepted but not yet observed).</li>
 *   <li>a mixed batch → {@code 207 Multi-Status} with per-item results and a
 *       {@code summary {applied, skipped, failed}}.</li>
 * </ul>
 *
 * <p>A repeat POST with the same {@code requestId} returns the stored result with
 * {@code replayed:true} and executes nothing.</p>
 */
@Component(service = Servlet.class, property = {
        "sling.servlet.resourceTypes=" + ApiResources.ACTION,
        "sling.servlet.methods=POST",
        "sling.servlet.description=AEM Job Manager - job actions"
})
public class JobActionServlet extends ApiServlet {

    @Reference
    private JobControlService controlService;

    @Reference
    private ConsoleContext context;

    /**
     * F8.11: the outbound chat-ops relay. It lives in the transport layer on purpose: it sees the
     * applied batch's answer, it is not part of the transaction, and it has no route back into the
     * control service (no inbound command can be expressed by this type).
     */
    @Reference
    private ChatOpsRelay relay;

    @Override
    protected void doPost(SlingHttpServletRequest request, SlingHttpServletResponse response)
            throws ServletException, IOException {
        try {
            JobDtos.Capabilities capabilities = requireView(request, context);
            // F5.4: the tier gate is a property of the instance, not of the request. It runs
            // before CSRF and before any job is resolved, so a publish instance always answers
            // TIER_READ_ONLY and never looks like a CSRF or permission problem.
            context.requireWriteTier();
            RequestGuard.requirePost(request);
            String body = RequestGuard.readBody(request);
            JobDtos.ActionRequest actionRequest;
            try {
                actionRequest = Json.MAPPER.readValue(body, JobDtos.ActionRequest.class);
            } catch (Exception exception) {
                throw ApiException.badRequest("The action payload is not valid JSON.");
            }
            if (actionRequest == null) {
                throw ApiException.badRequest("The action payload is required.");
            }
            noStore(response);
            // F7.5: the request's identity, including both principals when impersonating.
            io.github.rohithv16.aem.jobmanager.security.Identity identity =
                    io.github.rohithv16.aem.jobmanager.security.Identity.resolve(request,
                            settings(context));
            JobControlService.AuditContext auditContext = new JobControlService.AuditContext(
                    identity.actor(), capabilities.role(), remoteIp(request), userAgent(request),
                    // P6-02: the correlation id the filter already put on the response header and
                    // the access log line; without it the STOP/RETRY/... rows had no Request value.
                    RequestCorrelation.id(request),
                    actionRequest.requestId(), identity.metadata());
            if (actionRequest.dryRunRequested()) {
                // A plan reads; it never writes an audit record or a job.
                writeJson(response, 200, controlService.plan(actionRequest, capabilities));
                return;
            }
            JobDtos.ActionResponse result = controlService.execute(actionRequest, capabilities, auditContext);
            // F8.11: one redacted, capped card per applied, non-replayed batch. The relay is not
            // allowed to change the answer (it swallows its own failures), and a replayed request is
            // not a second action, so it is not a second card.
            if (relay != null && !result.replayed()) {
                relay.afterAction(actionRequest.action(), auditContext.actor(), capabilities.role(),
                        actionRequest.reason(), result, ApiSupport.consoleUrl(request, context));
            }
            writeJson(response, status(result), result);
        } catch (ApiException exception) {
            writeError(response, exception);
        } catch (Exception exception) {
            handle(response, exception);
        }
    }

    /**
     * 202 when anything is only <em>requested</em> (the client must keep polling), 207 when the batch
     * is mixed, 200 otherwise (including a batch where nothing could be applied: the per-item
     * reasons and {@code success:false} are the answer, and the old clients read them).
     *
     * <p>L4: the plan asks for 202 "when any item is only requested", so pending wins over 207. A
     * mixed batch whose only non-applied items are {@code STOP_REQUESTED} used to answer 207 and a
     * client keying on 202 for "keep polling" missed the signal.</p>
     */
    static int status(JobDtos.ActionResponse response) {
        int size = response.results() == null ? 0 : response.results().size();
        int applied = response.summary() == null ? (response.success() ? size : 0)
                : response.summary().applied();
        boolean pending = response.results() != null
                && response.results().stream().anyMatch(JobDtos.ActionOutcome::pending);
        if (applied > 0 && pending) {
            return 202;
        }
        if (applied > 0 && applied < size) {
            return 207;
        }
        return 200;
    }
}

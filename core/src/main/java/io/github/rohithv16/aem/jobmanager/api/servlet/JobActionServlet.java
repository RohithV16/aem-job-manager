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
import org.apache.sling.servlets.annotations.SlingServletResourceTypes;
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
 * <p>Every request carries exactly one job id; zero or multiple ids are refused with
 * {@code 400 BULK_NOT_SUPPORTED}. Two shapes are possible, both with the same body parser:</p>
 * <ul>
 *   <li>{@code dryRun:true} → {@code 200} with an {@link JobDtos.ActionPlan}: the item's
 *       {@code allowed}/{@code reason}, nothing written.</li>
 *   <li>an apply → {@code 200}, or {@code 202} when a stop is still {@code STOP_REQUESTED}
 *       (accepted but not yet observed).</li>
 * </ul>
 *
 * <p>A repeat POST with the same {@code requestId} returns the stored result with
 * {@code replayed:true} and executes nothing.</p>
 */
@Component(service = Servlet.class,
        property = "sling.servlet.description=AEM Job Manager - job actions")
@SlingServletResourceTypes(
        resourceTypes = ApiResources.ACTION,
        methods = "POST")
public class JobActionServlet extends ApiServlet {

    @Reference
    private transient JobControlService controlService;

    @Reference
    private transient ConsoleContext context;

    /**
     * F8.11: the outbound chat-ops relay. It lives in the transport layer on purpose: it sees the
     * applied batch's answer, it is not part of the transaction, and it has no route back into the
     * control service (no inbound command can be expressed by this type).
     */
    @Reference(cardinality = org.osgi.service.component.annotations.ReferenceCardinality.OPTIONAL)
    private transient ChatOpsRelay relay;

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
            JobDtos.ActionRequest actionRequest = parseActionRequest(body);
            if (actionRequest == null) {
                throw ApiException.badRequest("The action payload is required.");
            }
            if (actionRequest.jobIds() == null || actionRequest.jobIds().size() != 1
                    || actionRequest.jobIds().get(0) == null
                    || actionRequest.jobIds().get(0).isBlank()) {
                throw new ApiException(400, "BULK_NOT_SUPPORTED",
                        "One job per action request; bulk actions are not supported.");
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
                        actionRequest.reason(), result, ApiSupport.consoleUrl(context),
                        RequestCorrelation.id(request));
            }
            writeJson(response, status(result), result);
        } catch (ApiException exception) {
            writeError(response, exception);
        } catch (Exception exception) {
            handle(response, exception);
        }
    }

    private static JobDtos.ActionRequest parseActionRequest(String body) {
        try {
            return Json.MAPPER.readValue(body, JobDtos.ActionRequest.class);
        } catch (Exception exception) {
            throw ApiException.badRequest("The action payload is not valid JSON.");
        }
    }

    /**
     * 202 when the single stop is only <em>requested</em> (the client must keep polling), 200
     * otherwise — including when nothing could be applied: the per-item reason and
     * {@code success:false} are the answer.
     */
    static int status(JobDtos.ActionResponse response) {
        boolean pending = response.results() != null
                && response.results().stream().anyMatch(JobDtos.ActionOutcome::pending);
        return pending ? 202 : 200;
    }
}

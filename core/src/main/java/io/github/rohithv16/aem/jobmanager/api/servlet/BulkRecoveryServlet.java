package io.github.rohithv16.aem.jobmanager.api.servlet;

import io.github.rohithv16.aem.jobmanager.api.ApiResources;
import io.github.rohithv16.aem.jobmanager.api.service.ConsoleContext;
import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.api.support.ApiServlet;
import io.github.rohithv16.aem.jobmanager.api.support.ApiSupport;
import io.github.rohithv16.aem.jobmanager.api.support.JobActionPolicy;
import io.github.rohithv16.aem.jobmanager.api.support.RequestGuard;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.service.BulkRecoveryService;
import io.github.rohithv16.aem.jobmanager.service.BulkRecoveryServiceImpl;
import org.apache.sling.api.SlingHttpServletRequest;
import org.apache.sling.api.SlingHttpServletResponse;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

import javax.servlet.Servlet;
import javax.servlet.ServletException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * T10.4: {@code …/api/bulk} — a background recovery batch.
 *
 * <ul>
 *   <li>{@code POST} (operator and above): claims a batch under {@code /var/aem-job-manager/bulk}
 *       and answers <em>202</em> with the initial {@code QUEUED} status. The per-job work happens on
 *       the service's own daemon thread, never on this request.</li>
 *   <li>{@code GET ?id=}: the live status. A missing id is {@code 400 BULK_ID_REQUIRED}; an unknown
 *       id is {@code 404}.</li>
 *   <li>{@code DELETE ?id=}: cooperative cancel, by the batch creator or an administrator.</li>
 * </ul>
 *
 * <p>The gating is the elevation endpoint's, in the same order: view, write tier, CSRF/origin, then
 * the role the action needs. Above all, the capabilities captured here are what the runner uses per
 * job, so a batch can never do more than the caller could do by hand.</p>
 */
@Component(service = Servlet.class, property = {
        "sling.servlet.resourceTypes=" + ApiResources.BULK,
        "sling.servlet.methods=GET",
        "sling.servlet.methods=POST",
        "sling.servlet.methods=DELETE",
        "sling.servlet.description=AEM Job Manager - background bulk recovery"
})
public class BulkRecoveryServlet extends ApiServlet {

    static final String ID_REQUIRED = "BULK_ID_REQUIRED";

    @Reference
    private BulkRecoveryService bulk;

    @Reference
    private ConsoleContext context;

    @Override
    protected void doPost(SlingHttpServletRequest request, SlingHttpServletResponse response)
            throws ServletException, IOException {
        long started = System.currentTimeMillis();
        try {
            JobDtos.Capabilities capabilities = requireView(request, context);
            // The tier gate is a property of the instance: a publish instance answers
            // TIER_READ_ONLY before any id is resolved or any record is claimed.
            context.requireWriteTier();
            RequestGuard.requirePost(request);
            if (!capabilities.writable()) {
                throw new ApiException(403, JobActionPolicy.READ_ONLY,
                        "The console is in read-only mode. A recovery batch cannot be started.");
            }
            Map<String, Object> payload = ApiSupport.readPayload(request);
            String action = string(payload.get("action"));
            List<String> jobIds = strings(payload.get("jobIds"));
            String reason = string(payload.get("reason"));
            String requestId = string(payload.get("requestId"));
            // Validate the whole request before recording an INTENT row: a malformed request must
            // not leave an audit trail claiming a batch was requested.
            requireBatchPermission(JobActionPolicy.Action.parse(action), capabilities);
            if (jobIds.isEmpty()) {
                throw new ApiException(400, BulkRecoveryService.IDS_REQUIRED,
                        "A recovery batch needs at least one job id.");
            }
            int maxJobs = Math.max(1, settings(context).bulkRecoveryMaxJobs());
            if (uniqueCount(jobIds) > maxJobs) {
                throw new ApiException(400, BulkRecoveryService.TOO_LARGE,
                        "A background recovery may contain at most " + maxJobs
                                + " jobs. Split the recovery by topic or state.");
            }
            if (settings(context).requireReason()
                    && (reason == null || reason.trim().length() < settings(context).minReasonLength())) {
                throw ApiException.badRequest("A reason of at least "
                        + settings(context).minReasonLength()
                        + " characters is required to start a recovery batch.");
            }
            Map<String, String> metadata = new LinkedHashMap<>();
            metadata.put("action", action == null ? "" : action);
            metadata.put("count", Integer.toString(jobIds.size()));
            if (requestId != null) {
                // The caller's own key is idempotency metadata, never the server correlation id:
                // metadata.requestId is stamped by ApiSupport.record from RequestCorrelation.
                metadata.put("idempotencyKey", requestId);
            }
            // INTENT first: a batch that cannot be audited does not start.
            boolean intent = record(request, context, capabilities, "BULK_START", null, null,
                    "INTENT", "Background recovery requested for " + jobIds.size() + " job(s)"
                            + (action == null ? "" : " (" + action + ")") + ".", started, metadata);
            if (!intent) {
                throw new ApiException(503, "AUDIT_UNAVAILABLE",
                        "The audit trail is unavailable, so the recovery batch was not started.");
            }
            JobDtos.BulkStatus status;
            try {
                status = bulk.start(new JobDtos.BulkRequest(action, jobIds, reason, requestId),
                        capabilities, ApiSupport.userId(request));
            } catch (IllegalArgumentException exception) {
                throw refused(exception);
            } catch (IllegalStateException exception) {
                if (BulkRecoveryServiceImpl.ACTIVE_LIMIT.equals(exception.getMessage())) {
                    throw new ApiException(503, BulkRecoveryServiceImpl.ACTIVE_LIMIT,
                            "Too many recovery batches are already active; wait for one to finish.",
                            exception);
                }
                throw new ApiException(503, "BULK_UNAVAILABLE",
                        "The recovery batch could not be recorded, so nothing was started.",
                        exception);
            }
            if (status == null || !BulkRecoveryServiceImpl.QUEUED.equals(status.status())) {
                String detail = status == null || status.message() == null
                        ? "The recovery batch could not be started."
                        : status.message();
                throw new ApiException(503, "BULK_UNAVAILABLE", detail);
            }
            record(request, context, capabilities, "BULK_START", null, null, "OK",
                    "Batch " + status.id() + " accepted: " + status.total() + " job(s) will run in "
                            + "chunks of at most " + Math.max(1, settings(context).maxBulkActions())
                            + ".", started, withBatch(metadata, status.id()));
            noStore(response);
            writeJson(response, 202, status);
        } catch (ApiException exception) {
            writeError(response, exception);
        } catch (Exception exception) {
            handle(response, exception);
        }
    }

    @Override
    protected void doGet(SlingHttpServletRequest request, SlingHttpServletResponse response)
            throws ServletException, IOException {
        try {
            requireView(request, context);
            noStore(response);
            String id = id(request);
            JobDtos.BulkStatus status = bulk.status(id);
            if (status == null) {
                throw ApiException.notFound("No recovery batch has that id.");
            }
            writeJson(response, 200, status);
        } catch (ApiException exception) {
            writeError(response, exception);
        } catch (IllegalStateException exception) {
            writeUnavailable(response, exception);
        } catch (Exception exception) {
            handle(response, exception);
        }
    }

    @Override
    protected void doDelete(SlingHttpServletRequest request, SlingHttpServletResponse response)
            throws ServletException, IOException {
        long started = System.currentTimeMillis();
        try {
            JobDtos.Capabilities capabilities = requireView(request, context);
            context.requireWriteTier();
            RequestGuard.requireWrite(request);
            if (!capabilities.writable()) {
                throw new ApiException(403, JobActionPolicy.READ_ONLY,
                        "The console is in read-only mode. A recovery batch cannot be cancelled.");
            }
            String id = id(request);
            JobDtos.BulkStatus status = bulk.status(id);
            if (status == null) {
                throw ApiException.notFound("No recovery batch has that id.");
            }
            String actor = ApiSupport.userId(request);
            if (!actor.equals(status.createdBy()) && !capabilities.canViewAudit()) {
                // A batch belongs to the operator who started it; ending someone else's is an
                // administrator decision.
                throw ApiException.forbidden(
                        "Only the operator who started this batch or an administrator may cancel it.");
            }
            boolean audited = record(request, context, capabilities, "BULK_CANCEL", null, null, "INTENT",
                    "Cancellation requested for batch " + id + ".", started,
                    Map.of("batchId", id));
            if (!audited) {
                throw new ApiException(503, "AUDIT_UNAVAILABLE",
                        "The audit trail is unavailable, so the batch was not cancelled.");
            }
            boolean changed = bulk.cancel(id);
            record(request, context, capabilities, "BULK_CANCEL", null, null, "OK",
                    changed ? "Batch " + id + " will stop after the chunk in flight."
                            : "Batch " + id + " had already finished; nothing to cancel.",
                    started, Map.of("batchId", id, "changed", Boolean.toString(changed)));
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("changed", changed);
            body.put("batch", bulk.status(id));
            noStore(response);
            writeJson(response, 200, body);
        } catch (ApiException exception) {
            writeError(response, exception);
        } catch (IllegalStateException exception) {
            writeUnavailable(response, exception);
        } catch (Exception exception) {
            handle(response, exception);
        }
    }

    /** A store outage is a 503, never a 404 that would claim the batch does not exist. */
    private void writeUnavailable(SlingHttpServletResponse response,
                                  IllegalStateException exception) throws IOException {
        if (BulkRecoveryService.STORE_UNAVAILABLE.equals(exception.getMessage())) {
            writeError(response, new ApiException(503, "BULK_UNAVAILABLE",
                    "The recovery batch store is unavailable.", exception));
            return;
        }
        handle(response, exception);
    }

    /** {@code ?id=} or a 400: a status read without one has nothing to read. */
    private String id(SlingHttpServletRequest request) {
        String id = param(request, "id", null);
        if (id == null || id.isBlank()) {
            throw new ApiException(400, ID_REQUIRED,
                    "A batch id is required: GET and DELETE take ?id=<batch id>.");
        }
        return id;
    }

    /** The service's stable refusal codes, mapped to this endpoint's status and wording. */
    private ApiException refused(IllegalArgumentException exception) {
        String code = exception.getMessage();
        if (BulkRecoveryService.TOO_LARGE.equals(code)) {
            return new ApiException(400, BulkRecoveryService.TOO_LARGE,
                    "A background recovery may contain at most "
                            + Math.max(1, settings(context).bulkRecoveryMaxJobs())
                            + " jobs. Split the recovery by topic or state.");
        }
        if (BulkRecoveryService.IDS_REQUIRED.equals(code)) {
            return new ApiException(400, BulkRecoveryService.IDS_REQUIRED,
                    "A recovery batch needs at least one job id.");
        }
        if (BulkRecoveryService.ACTION_UNSUPPORTED.equals(code)) {
            return new ApiException(400, BulkRecoveryService.ACTION_UNSUPPORTED,
                    "A background batch supports STOP, RETRY, REQUEUE and REMOVE.");
        }
        return new ApiException(400, "BULK_REQUEST_INVALID", "The recovery request is not valid.");
    }

    private static Map<String, String> withBatch(Map<String, String> metadata, String batchId) {
        Map<String, String> copy = new LinkedHashMap<>(metadata);
        copy.put("batchId", batchId);
        return copy;
    }

    private static String string(Object value) {
        return value instanceof String text && !text.isBlank() ? text.trim() : null;
    }

    private static int uniqueCount(List<String> values) {
        return (int) values.stream().distinct().count();
    }

    /**
     * The permission each batchable action needs.
     *
     * <p>Checking only one flag would mean an operator whose console permits {@code stop} but not
     * {@code retry} could still batch a retry (or the reverse), because the endpoint would answer
     * for the wrong action. The runner replays these same capabilities per job, so this check is the
     * request-level half of the same answer.</p>
     */
    private static void requireBatchPermission(JobActionPolicy.Action action,
                                               JobDtos.Capabilities capabilities) {
        if (action == null || action == JobActionPolicy.Action.SCHEDULE) {
            throw new ApiException(400, BulkRecoveryService.ACTION_UNSUPPORTED,
                    "A recovery batch runs STOP, RETRY, REQUEUE or REMOVE.");
        }
        boolean allowed = switch (action) {
            case STOP -> capabilities.canStop();
            case RETRY -> capabilities.canRetry();
            case REQUEUE -> capabilities.canRequeue();
            case REMOVE -> capabilities.canRemove();
            case SCHEDULE -> false;
        };
        if (!allowed) {
            throw ApiException.forbidden("Your role does not allow "
                    + action.name().toLowerCase(Locale.ROOT) + " in a recovery batch.");
        }
    }

    /** The id list from the body; anything that is not a non-blank string is dropped. */
    private static List<String> strings(Object value) {
        List<String> values = new ArrayList<>();
        if (value instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof String text && !text.isBlank()) {
                    values.add(text.trim());
                }
            }
        }
        return values;
    }
}

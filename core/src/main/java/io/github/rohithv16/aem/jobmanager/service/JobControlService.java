package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.model.JobDtos;

import java.util.Map;

/**
 * Write-side API. Every operation is individually authorized, validated against the current
 * job state, audited and reported back per job id.
 */
public interface JobControlService {

    /**
     * Resolves every id and evaluates the action policy without writing anything: no audit record,
     * no job mutation, no idempotency entry. This is what {@code dryRun:true} returns.
     */
    JobDtos.ActionPlan plan(JobDtos.ActionRequest request, JobDtos.Capabilities capabilities);

    JobDtos.ActionResponse execute(JobDtos.ActionRequest request, JobDtos.Capabilities capabilities,
                                   AuditContext context);

    /**
     * @param requestId      F6.2/P6-02: the request's correlation id, so every action's INTENT and
     *                       outcome row (and the SIEM record) carries the same id as the access log.
     * @param idempotencyKey the optional client {@code requestId} from the action body, recorded
     *                       alongside the correlation id so a replay can be traced.
     * @param identity       F7.5: the impersonation/IMS facts for this request. Empty for an
     *                       ordinary request. Merged into every action audit row, so an impersonated
     *                       write names both principals.
     */
    record AuditContext(String actor, String role, String remoteIp, String userAgent,
                        String requestId, String idempotencyKey, Map<String, String> identity) {

        /** Backwards-compatible shape for callers that predate the identity stamp. */
        AuditContext(String actor, String role, String remoteIp, String userAgent,
                     String requestId, String idempotencyKey) {
            this(actor, role, remoteIp, userAgent, requestId, idempotencyKey, Map.of());
        }
    }
}

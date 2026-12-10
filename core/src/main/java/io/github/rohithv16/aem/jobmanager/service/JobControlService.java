package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.model.JobDtos;

/**
 * Write-side API. Every operation is individually authorized, validated against the current
 * job state, audited and reported back per job id.
 */
public interface JobControlService {

    JobDtos.ActionResponse execute(JobDtos.ActionRequest request, JobDtos.Capabilities capabilities,
                                   AuditContext context);

    record AuditContext(String actor, String role, String remoteIp, String userAgent) {
    }
}

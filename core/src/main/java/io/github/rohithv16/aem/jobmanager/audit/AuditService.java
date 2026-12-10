package io.github.rohithv16.aem.jobmanager.audit;

import io.github.rohithv16.aem.jobmanager.model.JobDtos;

/**
 * Append-only audit store and read model.
 */
public interface AuditService {

    String BASE_PATH = "/var/aem-job-manager/audit";

    /**
     * Persists an event. Returns false when the service resolver or repository write fails;
     * callers must not fail the underlying operation because auditing failed.
     */
    boolean record(AuditEvent event);

    JobDtos.AuditPage query(AuditQuery query);

    int purge(int olderThanDays);

    long count();
}

package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.model.JobDtos;

/**
 * Read-side query API for the console.
 */
public interface JobQueryService {

    JobDtos.ListResponse list(JobQuery query, JobDtos.Capabilities capabilities);

    JobDtos.Job detail(String jobId, JobDtos.Capabilities capabilities);

    JobDtos.Stats statistics(String scope, java.util.Set<String> topics, String vendor,
                             JobDtos.Capabilities capabilities);
}

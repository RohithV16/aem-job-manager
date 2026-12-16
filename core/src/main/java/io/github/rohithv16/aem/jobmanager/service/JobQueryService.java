package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.model.JobDtos;

/**
 * Read-side query API for the console.
 */
public interface JobQueryService {

    JobDtos.ListResponse list(JobQuery query, JobDtos.Capabilities capabilities);

    /**
     * The same query, declaring whether the caller is rendering a page or writing a file.
     *
     * <p>{@code maxLimit} is the page ceiling: it exists so one screen-sized answer cannot grow with
     * the instance. An export is not a page - {@code maxExportRows} is its documented bound
     * ({@code docs/reference/api.md}, {@code GET …/api/list.csv}) - so the ceiling has to be chosen by the
     * service, which owns the clamp, from the caller's intent. A servlet that clamps to
     * {@code maxLimit} itself makes {@code maxExportRows} unreachable and the export silently
     * shrinks to one page.</p>
     */
    default JobDtos.ListResponse list(JobQuery query, JobDtos.Capabilities capabilities,
                                      boolean export) {
        return list(query, capabilities);
    }

    JobDtos.Job detail(String jobId, JobDtos.Capabilities capabilities);

    JobDtos.Stats statistics(String scope, java.util.Set<String> topics, String vendor,
                             JobDtos.Capabilities capabilities);
}

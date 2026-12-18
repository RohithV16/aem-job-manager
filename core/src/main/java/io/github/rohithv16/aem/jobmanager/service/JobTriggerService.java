package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.model.JobDtos;

import java.util.List;
import java.util.Map;

/**
 * Creates a job on demand from the Trigger dashboard: a catalog topic plus operator-supplied
 * parameters, optionally merged over an existing job's payload used as a template.
 *
 * <p>The template merge is the safety core. The browser only ever sees the display form of a
 * template's payload — the same redacted, truncated strings job detail shows — while the raw
 * values stay server-side: untouched keys keep their raw values, submitted params override,
 * `removeKeys` drop, and the redaction sentinel can never reach `JobManager.createJob`.
 */
public interface JobTriggerService {

    /** One display row of a template payload. `value` is already redacted/truncated for display. */
    record TemplateEntry(String key, String value, String valueType, boolean redacted, boolean truncated) {
    }

    /** A template job's display payload. `omitted` says the display cap dropped keys. */
    record Template(String jobId, String topic, List<TemplateEntry> entries, boolean omitted) {
    }

    /**
     * One trigger attempt. `params` holds only operator-typed values (already type-checked by
     * the servlet); template keys the operator left untouched are absent from it by design.
     */
    record TriggerCommand(String topic, Map<String, Object> params, List<String> removeKeys,
                          String templateJobId, String reason, String requestId, String actor,
                          JobDtos.Capabilities capabilities) {
    }

    /** The created (or replayed) job. `replayed` means an earlier identical request created it. */
    record TriggerResult(String jobId, String topic, boolean replayed) {
    }

    /** The display payload of one job, for template prefill. Scope-checked like job detail. */
    Template template(String jobId, JobDtos.Capabilities capabilities);

    /**
     * The display payload of the last successful job on a topic, for topic-change prefill.
     * Refuses with {@code NO_SUCCESSFUL_JOB} when the retained history has none.
     */
    Template templateByTopic(String topic, JobDtos.Capabilities capabilities);

    /** Validates, merges and creates the job now. Never schedules. */
    TriggerResult trigger(TriggerCommand command);
}

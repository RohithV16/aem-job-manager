package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import org.apache.sling.event.jobs.Job;

import java.util.List;

/**
 * Answers "why is this job not running?" from the Sling queue API (F2.2).
 *
 * <p>The console may only state facts the platform reports: a queue is suspended, a topic has no
 * registered consumer, the job is pinned to another instance, or it is simply behind other work.
 * Nothing here calls a job broken - the wording is "not processing now" plus the cause, because a
 * paused queue and a stuck consumer look identical from the outside and are not the same problem.</p>
 */
public interface QueueInspector {

    /** The queue state for a job, or null when the platform cannot tell us. */
    JobDtos.QueueState inspect(Job job);

    /**
     * @param targetInstance  the instance Sling pinned the job to, or null
     * @param createdInstance the instance that created the job, or null
     */
    JobDtos.QueueState inspect(String queueName, String topic, String targetInstance,
                               String createdInstance);

    /** True when the job's queue is suspended; the policy refuses a clone into such a queue. */
    boolean isSuspended(Job job);

    /** Every queue the job manager knows, for the queue board and health surfaces. */
    List<JobDtos.QueueState> all();
}

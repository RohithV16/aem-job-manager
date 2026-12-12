package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import org.apache.sling.event.jobs.Job;
import org.apache.sling.event.jobs.JobManager;
import org.apache.sling.event.jobs.Queue;
import org.apache.sling.event.jobs.QueueConfiguration;
import org.apache.sling.event.jobs.Statistics;
import org.apache.sling.settings.SlingSettingsService;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Answers "why is this job not running?" from the Sling queue API (F2.2).
 *
 * <p>The console may only state facts the platform reports: a queue is suspended, a topic has no
 * registered consumer, the job is pinned to another instance, or it is simply behind other work.
 * Nothing here calls a job broken - the wording is "not processing now" plus the cause, because a
 * paused queue and a stuck consumer look identical from the outside and are not the same problem.</p>
 */
@Component(service = QueueInspector.class, immediate = true)
public class QueueInspector {

    private static final Logger LOG = LoggerFactory.getLogger(QueueInspector.class);

    @Reference
    private JobManager jobManager;

    @Reference
    private TopicCatalog catalog;

    @Reference
    private SlingSettingsService slingSettings;

    /** The queue state for a job, or null when the platform cannot tell us. */
    public JobDtos.QueueState inspect(Job job) {
        if (job == null || job.getQueueName() == null) {
            return null;
        }
        return inspect(job.getQueueName(), job.getTopic(), job.getTargetInstance(), job.getCreatedInstance());
    }

    /**
     * @param targetInstance  the instance Sling pinned the job to, or null
     * @param createdInstance the instance that created the job, or null
     */
    public JobDtos.QueueState inspect(String queueName, String topic, String targetInstance,
                                      String createdInstance) {
        Queue queue = queue(queueName);
        if (queue == null) {
            return null;
        }
        boolean suspended;
        long pending = 0;
        long active = 0;
        List<String> topics = new ArrayList<>();
        int maxParallel = 0;
        int maxRetries = 0;
        long retryDelayMs = 0;
        try {
            suspended = queue.isSuspended();
            Statistics statistics = queue.getStatistics();
            if (statistics != null) {
                pending = statistics.getNumberOfQueuedJobs();
                active = statistics.getNumberOfActiveJobs();
            }
            QueueConfiguration configuration = queue.getConfiguration();
            if (configuration != null) {
                if (configuration.getTopics() != null) {
                    for (String value : configuration.getTopics()) {
                        if (value != null && !value.isBlank()) {
                            topics.add(value);
                        }
                    }
                }
                maxParallel = configuration.getMaxParallel();
                maxRetries = configuration.getMaxRetries();
                retryDelayMs = configuration.getRetryDelayInMs();
            }
        } catch (RuntimeException exception) {
            LOG.debug("Unable to read queue {}", queueName, exception);
            return null;
        }
        boolean noHandler = noHandler(topic);
        String explanation = explanation(queueName, suspended, noHandler, targetInstance,
                localInstance(), pending, active);
        return new JobDtos.QueueState(queueName, suspended, List.copyOf(topics), pending, active,
                noHandler, createdInstance, targetInstance, maxParallel, maxRetries, retryDelayMs,
                explanation);
    }

    /** True when the job's queue is suspended; the policy refuses a clone into such a queue. */
    public boolean isSuspended(Job job) {
        if (job == null || job.getQueueName() == null) {
            return false;
        }
        Queue queue = queue(job.getQueueName());
        if (queue == null) {
            return false;
        }
        try {
            return queue.isSuspended();
        } catch (RuntimeException exception) {
            LOG.debug("Unable to read the suspension state of queue {}", job.getQueueName(), exception);
            return false;
        }
    }

    /** Every queue the job manager knows, for the "Scheduled"/health surfaces. */
    public List<JobDtos.QueueState> all() {
        List<JobDtos.QueueState> states = new ArrayList<>();
        try {
            Iterable<Queue> queues = jobManager.getQueues();
            if (queues == null) {
                return states;
            }
            for (Queue queue : queues) {
                if (queue == null || queue.getName() == null) {
                    continue;
                }
                JobDtos.QueueState state = inspect(queue.getName(), null, null, null);
                if (state != null) {
                    states.add(state);
                }
            }
        } catch (RuntimeException exception) {
            LOG.debug("Unable to enumerate queues", exception);
        }
        return states;
    }

    private String localInstance() {
        try {
            return slingSettings.getSlingId();
        } catch (RuntimeException exception) {
            return null;
        }
    }

    private boolean noHandler(String topic) {
        if (topic == null || catalog == null || !catalog.handlersKnown()) {
            return false;
        }
        try {
            Set<String> handled = catalog.handlerTopics();
            return !handled.contains(topic);
        } catch (RuntimeException exception) {
            return false;
        }
    }

    /**
     * One sentence, ordered by how decisive the cause is. Null when there is nothing to explain.
     */
    private static String explanation(String queue, boolean suspended, boolean noHandler,
                                      String targetInstance, String localInstance, long pending,
                                      long active) {
        if (suspended) {
            return "Not processing now: the queue “" + queue + "” is suspended.";
        }
        if (noHandler) {
            return "Not processing now: no registered job consumer handles this topic. "
                    + "The consumer bundle may be stopped or the topic name may be wrong.";
        }
        // A target equal to this instance is the normal case and explains nothing. Only a job
        // pinned to another instance is worth mentioning, and even then it is a fact, not a fault.
        if (targetInstance != null && !targetInstance.isBlank()
                && !targetInstance.equals(localInstance)) {
            return "Assigned to instance “" + targetInstance + "”. If that instance is not running, "
                    + "this job waits for it.";
        }
        if (pending > 0 && active == 0) {
            return "Not processing now: " + pending + " job" + (pending == 1 ? "" : "s")
                    + " ahead of it in the queue “" + queue + "” and nothing is running.";
        }
        if (pending > 0) {
            return "Waiting behind " + pending + " other job" + (pending == 1 ? "" : "s")
                    + " in the queue “" + queue + "”.";
        }
        return null;
    }

    private Queue queue(String name) {
        if (name == null) {
            return null;
        }
        try {
            Queue direct = jobManager.getQueue(name);
            if (direct != null) {
                return direct;
            }
            Iterable<Queue> queues = jobManager.getQueues();
            if (queues == null) {
                return null;
            }
            for (Queue candidate : queues) {
                if (candidate != null && name.equals(candidate.getName())) {
                    return candidate;
                }
            }
        } catch (RuntimeException exception) {
            LOG.debug("Unable to look up queue {}", name, exception);
        }
        return null;
    }
}

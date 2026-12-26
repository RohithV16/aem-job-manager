package io.github.rohithv16.aem.jobmanager.service.impl;

import io.github.rohithv16.aem.jobmanager.service.QueueInspector;
import io.github.rohithv16.aem.jobmanager.service.TopicCatalog;

import io.github.rohithv16.aem.jobmanager.config.InstanceId;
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
 * OSGi implementation of {@link QueueInspector}: reads queue suspension, depth, handler discovery
 * and instance pinning straight from the Sling job API and turns them into one factual sentence.
 */
@Component(service = QueueInspector.class, immediate = true)
public class QueueInspectorImpl implements QueueInspector {

    private static final Logger LOG = LoggerFactory.getLogger(QueueInspectorImpl.class);

    @Reference
    private JobManager jobManager;

    @Reference
    private TopicCatalog catalog;

    @Reference
    private SlingSettingsService slingSettings;

    @Override
    public JobDtos.QueueState inspect(Job job) {
        if (job == null || job.getQueueName() == null) {
            return null;
        }
        return inspect(job.getQueueName(), job.getTopic(), job.getTargetInstance(), job.getCreatedInstance());
    }

    @Override
    public JobDtos.QueueState inspect(String queueName, String topic, String targetInstance,
                                      String createdInstance) {
        return row(queue(queueName), queueName, topic, targetInstance, createdInstance);
    }

                                   /** Builds one row from an already-resolved queue; {@link #all} avoids a second lookup. */
    private JobDtos.QueueState row(Queue queue, String queueName, String topic,
                                   String targetInstance, String createdInstance) {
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
        String local = localInstance();
                // A pin to another instance is a fact about the cluster, not a missing local consumer.
        boolean remote = targetInstance != null && !targetInstance.isBlank()
                && !targetInstance.equals(local);
        boolean noHandler = remote ? false : noHandler(topic);
        String explanation = explanation(queueName, suspended, noHandler, targetInstance,
                local, pending, active);
        return new JobDtos.QueueState(queueName, suspended, List.copyOf(topics), pending, active,
                noHandler, createdInstance, targetInstance, maxParallel, maxRetries, retryDelayMs,
                explanation);
    }

    @Override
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

    @Override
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
                JobDtos.QueueState state = row(queue, queue.getName(), null, null, null);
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
        return InstanceId.orNull(slingSettings);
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
        // A target equal to this instance is the normal case and explains nothing. Only a job
        // pinned to another instance is worth mentioning, and even then it is a fact, not a fault.
        if (targetInstance != null && !targetInstance.isBlank()
                && !targetInstance.equals(localInstance)) {
            return "Assigned to instance “" + targetInstance + "”. If that instance is not running, "
                    + "this job waits for it.";
        }
        if (noHandler) {
            return "Not processing now: no registered job consumer handles this topic. "
                    + "The consumer bundle may be stopped or the topic name may be wrong.";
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

package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.api.support.ChatOpsRelay;
import io.github.rohithv16.aem.jobmanager.audit.AuditRetentionJobExecutor;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.service.impl.ServiceResolvers;
import io.github.rohithv16.aem.jobmanager.config.AemRepositoryPaths;
import io.github.rohithv16.aem.jobmanager.util.JobMapper;
import org.apache.jackrabbit.JcrConstants;
import org.apache.sling.api.resource.ModifiableValueMap;
import org.apache.sling.api.resource.Resource;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.apache.sling.event.jobs.Job;
import org.apache.sling.event.jobs.JobManager;
import org.apache.sling.event.jobs.consumer.JobExecutionResult;
import org.apache.sling.event.jobs.consumer.JobExecutionContext;
import org.apache.sling.event.jobs.consumer.JobExecutor;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Sling JobExecutor for the scheduled success digest. The schedule is created and removed by
 * {@link SuccessDigestScheduler}; this executor only runs one digest pass when Sling dispatches
 * the job.
 */
@Component(service = JobExecutor.class, immediate = true,
        property = { JobExecutor.PROPERTY_TOPICS + "=" + SuccessDigestJobExecutor.JOB_TOPIC })
public class SuccessDigestJobExecutor implements JobExecutor {

    /** OSGi EventAdmin topic syntax: slash-separated segments, never dots. */
    public static final String JOB_TOPIC = "io/github/rohithv16/aem/jobmanager/success-digest";

    private static final Logger LOG = LoggerFactory.getLogger(SuccessDigestJobExecutor.class);
    private static final String CURSOR_PATH = AemRepositoryPaths.SUCCESS_CURSOR_PATH;
    private static final String KEY_LAST_RUN = "lastRun";
    private static final int INITIAL_QUERY_LIMIT = 100;
    private static final int MAX_QUERY_LIMIT = 5000;
    /** First run without a stored cursor looks back one day, never the whole history. */
    private static final long INITIAL_LOOKBACK_MS = 24L * 60 * 60 * 1000;

    @Reference
    private JobManager jobManager;

    @Reference
    private JobManagerSettings settings;

    @Reference
    private ChatOpsRelay relay;

    @Reference(cardinality = ReferenceCardinality.OPTIONAL)
    private ResourceResolverFactory resolverFactory;

    private final AtomicLong memoryCursor = new AtomicLong();

    @Override
    public JobExecutionResult process(Job job, JobExecutionContext context) {
        try {
            processDigest();
            return context.result().succeeded();
        } catch (RuntimeException exception) {
            LOG.warn("Success digest job failed", exception);
            return context.result().failed();
        }
    }

    private void processDigest() {
        if (!digestEnabled()) {
            return;
        }
        long queryStart = System.currentTimeMillis();
        long cursor = cursor(queryStart);
        List<Job> fresh = freshJobs(querySuccessfulJobs(cursor), cursor, queryStart);
        fresh.sort(Comparator.comparingLong(SuccessDigestJobExecutor::finishedMillis));
        if (capJobs(fresh)) {
            // The query returns newest first, so keep the newest ceiling jobs and advance the
            // cursor; the previous "hold the cursor" approach re-sent the same batch forever.
            LOG.warn("Success digest reached the {}-job scan ceiling; the {} oldest succeeded "
                    + "jobs since the last cursor are omitted. Use a more frequent "
                    + "relaySuccessCron to report them.", MAX_QUERY_LIMIT, MAX_QUERY_LIMIT + 1);
        }
        List<ChatOpsRelay.Item> items = buildDigestItems(fresh);
        if (items.isEmpty()) {
            storeCursor(queryStart);
            return;
        }
        sendDigest(items, queryStart);
    }

    private boolean digestEnabled() {
        String cron = settings == null ? null : settings.relaySuccessCron();
        if (cron == null || cron.isBlank() || !JobManagerSettings.validCron(cron)) {
            return false;
        }
        return settings.relayEnabled() && settings.relayNotifySuccesses();
    }

    private Collection<Job> querySuccessfulJobs(long cursor) {
        int maxQuery = MAX_QUERY_LIMIT + 1;
        int limit = INITIAL_QUERY_LIMIT;
        Collection<Job> found;
        while (true) {
            found = jobManager.findJobs(JobManager.QueryType.SUCCEEDED, null,
                    limit, (Map<String, Object>[]) null);
            if (found == null || found.size() < limit || limit >= maxQuery
                    || reachesCursor(found, cursor)) {
                break;
            }
            limit = Math.min(maxQuery, limit * 2);
        }
        return found;
    }

    /** The history is newest-first, so once any returned row is at/before the cursor no more is needed. */
    private static boolean reachesCursor(Collection<Job> found, long cursor) {
        for (Job job : found) {
            if (job != null && finishedMillis(job) <= cursor) {
                return true;
            }
        }
        return false;
    }

    private List<Job> freshJobs(Collection<Job> found, long cursor, long queryStart) {
        List<Job> fresh = new ArrayList<>();
        if (found != null) {
            for (Job job : found) {
                if (job != null && job.getId() != null
                        && !JOB_TOPIC.equals(job.getTopic())
                        && !AuditRetentionJobExecutor.JOB_TOPIC.equals(job.getTopic())) {
                    long finished = finishedMillis(job);
                    if (finished > cursor && finished <= queryStart
                            && inDigestScope(job.getTopic())) {
                        fresh.add(job);
                    }
                }
            }
        }
        return fresh;
    }

    /**
     * Same topic scope the console shows: a job on a hidden topic, or outside the configured
     * application prefixes/exact topic mappings, is not a console success and is not relayed.
     */
    private boolean inDigestScope(String topic) {
        if (topic == null || topic.isBlank()) {
            return false;
        }
        java.util.Set<String> hidden = settings.hiddenTopics();
        if (hidden != null && hidden.contains(topic)) {
            return false;
        }
        java.util.Set<String> prefixes = settings.topicPrefixes();
        if (prefixes != null && !prefixes.isEmpty()
                && io.github.rohithv16.aem.jobmanager.security.TopicPolicy.allows(
                new ArrayList<>(prefixes), topic)) {
            return true;
        }
        String[] mappings = settings.topicMappings();
        if (mappings != null) {
            for (String mapping : mappings) {
                if (mapping == null) {
                    continue;
                }
                String mapped = mapping.split("\\|", -1)[0].trim();
                if (!mapped.isEmpty() && mapped.equals(topic)) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean capJobs(List<Job> fresh) {
        if (fresh.size() <= MAX_QUERY_LIMIT) {
            return false;
        }
        List<Job> capped = new ArrayList<>(
                fresh.subList(fresh.size() - MAX_QUERY_LIMIT, fresh.size()));
        fresh.clear();
        fresh.addAll(capped);
        return true;
    }

    private List<ChatOpsRelay.Item> buildDigestItems(List<Job> fresh) {
        List<ChatOpsRelay.Item> items = new ArrayList<>();
        for (Job job : fresh) {
            items.add(new ChatOpsRelay.Item(job.getId(), job.getTopic(), "SUCCEEDED",
                    digestMessage(job)));
        }
        return items;
    }

    private void sendDigest(List<ChatOpsRelay.Item> items, long queryStart) {
        ChatOpsRelay.Delivery delivery = relay.afterSuccessDigest(items, settings.environmentAuthorDomain());
        boolean queued = delivery != null && delivery.outcome() == ChatOpsRelay.Outcome.QUEUED;
        if (queued) {
            storeCursor(queryStart);
        } else {
            LOG.debug("Success digest was not queued ({}); cursor not advanced",
                    delivery == null ? "null" : delivery.outcome());
        }
    }

    private static String digestMessage(Job job) {
        String finished = job.getFinishedDate() == null ? ""
                : "finished " + Instant.ofEpochMilli(job.getFinishedDate().getTimeInMillis());
        String result = JobMapper.redactText(job.getResultMessage());
        if (result == null || result.isBlank()) {
            return finished;
        }
        return finished.isBlank() ? result : finished + " — " + result;
    }

    private static long finishedMillis(Job job) {
        return job.getFinishedDate() == null ? 0L : job.getFinishedDate().getTimeInMillis();
    }

    private long cursor(long now) {
        long memory = memoryCursor.get();
        Long stored = readCursor();
        if (stored != null && stored > 0) {
            return Math.max(stored, memory);
        }
        if (memory > 0) {
            return memory;
        }
        return now - INITIAL_LOOKBACK_MS;
    }

    private void storeCursor(long value) {
        memoryCursor.set(value);
        ResourceResolver resolver = resolver();
        if (resolver == null) {
            return;
        }
        try {
            Resource node = ensurePath(resolver, CURSOR_PATH);
            ModifiableValueMap values = node.adaptTo(ModifiableValueMap.class);
            if (values != null) {
                values.put(KEY_LAST_RUN, value);
                resolver.commit();
            }
        } catch (Exception exception) {
            LOG.debug("Unable to persist the success digest cursor", exception);
            resolver.revert();
        } finally {
            resolver.close();
        }
    }

    private Long readCursor() {
        ResourceResolver resolver = resolver();
        if (resolver == null) {
            return null;
        }
        try {
            Resource node = resolver.getResource(CURSOR_PATH);
            if (node == null) {
                return null;
            }
            Long value = node.getValueMap().get(KEY_LAST_RUN, Long.class);
            return value == null ? null : value;
        } catch (RuntimeException exception) {
            return null;
        } finally {
            resolver.close();
        }
    }

    private ResourceResolver resolver() {
        Optional<ResourceResolver> opened =
                ServiceResolvers.tryOpen(resolverFactory, settings.writeSubservice());
        return opened.orElse(null);
    }

    private Resource ensurePath(ResourceResolver resolver, String path) throws Exception {
        Resource existing = resolver.getResource(path);
        if (existing != null) {
            return existing;
        }
        java.util.Deque<String> missing = new java.util.ArrayDeque<>();
        String parentPath = path;
        Resource parent;
        while (true) {
            int slash = parentPath.lastIndexOf('/');
            if (slash <= 0) {
                throw new IllegalArgumentException("No readable ancestor for " + path);
            }
            missing.addFirst(parentPath.substring(slash + 1));
            parentPath = parentPath.substring(0, slash);
            parent = resolver.getResource(parentPath);
            if (parent != null) {
                break;
            }
        }
        for (String name : missing) {
            String childPath = String.join("/", parentPath, name);
            Resource next = resolver.getResource(childPath);
            if (next == null) {
                try {
                    next = resolver.create(parent, name, Map.of(JcrConstants.JCR_PRIMARYTYPE,
                            JcrConstants.NT_UNSTRUCTURED));
                } catch (org.apache.sling.api.resource.PersistenceException exception) {
                    next = resolver.getResource(childPath);
                    if (next == null) {
                        throw exception;
                    }
                }
            }
            parent = next;
            parentPath = childPath;
        }
        return parent;
    }
}

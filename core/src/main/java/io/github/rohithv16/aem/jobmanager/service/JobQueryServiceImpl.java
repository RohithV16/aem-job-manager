package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.api.ApiException;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.util.JobMapper;
import org.apache.sling.event.jobs.Job;
import org.apache.sling.event.jobs.JobManager;
import org.apache.sling.event.jobs.Statistics;
import org.apache.sling.event.jobs.TopicStatistics;
import org.osgi.framework.FrameworkUtil;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.management.ManagementFactory;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Read model built directly from Sling JobManager.
 *
 * <p>The list query is deliberately two-pass: one bounded scan per query type, then in-memory
 * filtering and pagination. This keeps the expensive JCR/job-manager calls independent of the
 * number of UI filters and prevents a filter change from re-querying every topic.</p>
 */
@Component(service = JobQueryService.class, immediate = true)
public class JobQueryServiceImpl implements JobQueryService {

    private static final Logger LOG = LoggerFactory.getLogger(JobQueryServiceImpl.class);
    private static final int CACHE_MAX = 64;
    private static final List<String> VALID_STATES = List.of("ACTIVE", "QUEUED", "FAILED", "STOPPED", "SUCCEEDED");

    @Reference
    private JobManager jobManager;

    @Reference
    private JobManagerSettings settings;

    @Reference
    private TopicCatalog catalog;

    @Reference
    private VendorRegistry vendors;

    @Reference
    private MetricsService metrics;

    private final Map<String, Cached> cache = new ConcurrentHashMap<>();

    @Override
    public JobDtos.ListResponse list(JobQuery input, JobDtos.Capabilities capabilities) {
        if (!capabilities.canView()) {
            throw ApiException.forbidden("You do not have access to the jobs console.");
        }
        JobQuery query = normalize(input);
        String key = cacheKey(query, capabilities);
        if (settings.queryCacheSeconds() > 0) {
            Cached cached = cache.get(key);
            if (cached != null && System.currentTimeMillis() - cached.at < settings.queryCacheSeconds() * 1000L) {
                return cached.response;
            }
        }
        JobDtos.ListResponse response = query(query, capabilities);
        if (settings.queryCacheSeconds() > 0) {
            if (cache.size() > CACHE_MAX) {
                cache.clear();
            }
            cache.put(key, new Cached(System.currentTimeMillis(), response));
        }
        return response;
    }

    @Override
    public JobDtos.Job detail(String jobId, JobDtos.Capabilities capabilities) {
        if (!capabilities.canView()) {
            throw ApiException.forbidden("You do not have access to the jobs console.");
        }
        if (jobId == null || jobId.isBlank()) {
            throw ApiException.badRequest("A job id is required.");
        }
        Job job = jobManager.getJobById(jobId);
        if (job == null) {
            throw ApiException.notFound("The job is no longer available in the job manager.");
        }
        if (catalog.isHidden(job.getTopic())) {
            throw ApiException.notFound("The job is not available in this console.");
        }
        return JobMapper.toDto(job, catalog, true);
    }

    @Override
    public JobDtos.Stats statistics(String scope, Set<String> topics, String vendor,
                                    JobDtos.Capabilities capabilities) {
        if (!capabilities.canView()) {
            throw ApiException.forbidden("You do not have access to the jobs console.");
        }
        String normalizedScope = normalizeScope(scope, vendor);
        Statistics overall = jobManager.getStatistics();
        Iterable<TopicStatistics> topicStatistics = jobManager.getTopicStatistics();
        String instanceId = instanceId();
        metrics.recordIfDue(overall, topicStatistics, instanceId);

        Map<String, Object> overallMap = new LinkedHashMap<>();
        if (overall != null) {
            overallMap.put("startTime", overall.getStartTime());
            overallMap.put("active", overall.getNumberOfActiveJobs());
            overallMap.put("queued", overall.getNumberOfQueuedJobs());
            overallMap.put("finished", overall.getNumberOfFinishedJobs());
            overallMap.put("failed", overall.getNumberOfFailedJobs());
            overallMap.put("cancelled", overall.getNumberOfCancelledJobs());
            overallMap.put("processed", overall.getNumberOfProcessedJobs());
            overallMap.put("jobs", overall.getNumberOfJobs());
            overallMap.put("averageWaitingTime", overall.getAverageWaitingTime());
            overallMap.put("averageProcessingTime", overall.getAverageProcessingTime());
            overallMap.put("lastActivated", overall.getLastActivatedJobTime());
            overallMap.put("lastFinished", overall.getLastFinishedJobTime());
        }
        List<Map<String, Object>> topicsList = new ArrayList<>();
        if (topicStatistics != null) {
            for (TopicStatistics statistics : topicStatistics) {
                if (statistics == null || statistics.getTopic() == null) {
                    continue;
                }
                if (!inScope(statistics.getTopic(), normalizedScope, topics, vendor)) {
                    continue;
                }
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("topic", statistics.getTopic());
                row.put("label", catalog.label(statistics.getTopic()));
                row.put("vendorId", catalog.vendorId(statistics.getTopic()));
                row.put("finished", statistics.getNumberOfFinishedJobs());
                row.put("failed", statistics.getNumberOfFailedJobs());
                row.put("cancelled", statistics.getNumberOfCancelledJobs());
                row.put("processed", statistics.getNumberOfProcessedJobs());
                row.put("averageWaitingTime", statistics.getAverageWaitingTime());
                row.put("averageProcessingTime", statistics.getAverageProcessingTime());
                row.put("lastActivated", statistics.getLastActivatedJobTime());
                row.put("lastFinished", statistics.getLastFinishedJobTime());
                topicsList.add(row);
            }
        }
        Map<String, Object> health = new LinkedHashMap<>();
        health.put("available", jobManager.getStatistics() != null);
        health.put("instanceId", instanceId);
        health.put("uptimeMs", ManagementFactory.getRuntimeMXBean().getUptime());
        return new JobDtos.Stats(overallMap, topicsList, metrics.history(24), health, capabilities,
                Instant.now().toString());
    }

    private JobDtos.ListResponse query(JobQuery query, JobDtos.Capabilities capabilities) {
        String scope = normalizeScope(query.scope(), query.vendor());
        List<String> scanTopics = catalog.resolveTopics(scope, query.topics(), query.vendor());
        boolean scanAllTopics = scanTopics.isEmpty();
        int perQuery = Math.min(settings.maxQueryLimit(), Math.max(query.limit() * 3, 250));
        List<String> warnings = new ArrayList<>();
        Map<String, Integer> summary = emptySummary();
        List<Observed> observed = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int attempts = 0;
        int successes = 0;
        boolean truncated = false;

        List<String> scopes = scanAllTopics ? java.util.Collections.singletonList(null) : scanTopics;
        for (String topic : scopes) {
            for (JobManager.QueryType type : List.of(JobManager.QueryType.ALL, JobManager.QueryType.HISTORY)) {
                attempts++;
                try {
                    Collection<Job> jobs = find(type, topic, perQuery);
                    if (jobs != null) {
                        truncated |= jobs.size() >= perQuery;
                        for (Job job : jobs) {
                            if (job == null || job.getId() == null || !seen.add(job.getId())) {
                                continue;
                            }
                            if (!accept(job, query, scope)) {
                                continue;
                            }
                            String state = JobMapper.state(job);
                            Instant created = job.getCreated() == null ? null : job.getCreated().toInstant();
                            if (!inTime(created, query)) {
                                continue;
                            }
                            if (!matchesSearch(job, query.search())) {
                                continue;
                            }
                            observed.add(new Observed(job, state, created));
                            summary.merge("total", 1, Integer::sum);
                            increment(summary, state);
                        }
                    }
                    successes++;
                } catch (RuntimeException exception) {
                    LOG.debug("Job query failed for topic {} and type {}", topic, type, exception);
                    warnings.add("Unable to load " + type.name().toLowerCase(Locale.ROOT) + " jobs"
                            + (topic == null ? "" : " for " + catalog.label(topic)) + ".");
                }
            }
        }

        if (attempts > 0 && successes == 0) {
            throw ApiException.unavailable("Sling jobs are temporarily unavailable.");
        }
        if (truncated) {
            warnings.add("The result window reached the per-query limit; narrow the filters to see more.");
        }

        List<Observed> filtered = new ArrayList<>(observed);
        if (!query.states().isEmpty()) {
            filtered.removeIf(item -> !query.states().contains(item.state));
        }
        List<Observed> sorted = sort(filtered, query);
        int from = Math.min(query.cursor(), sorted.size());
        int to = Math.min(from + query.limit(), sorted.size());
        List<JobDtos.Job> jobs = new ArrayList<>(to - from);
        for (Observed item : sorted.subList(from, to)) {
            jobs.add(JobMapper.toDto(item.job, catalog, query.includeDetails()));
        }

        boolean hasMore = to < sorted.size();
        JobDtos.Pagination pagination = new JobDtos.Pagination(jobs.size(), sorted.size(), hasMore,
                hasMore ? to : null, truncated || hasMore, Instant.now().toString());

        Map<String, Map<String, String>> topicGroups = topicGroups(filtered);
        return new JobDtos.ListResponse(
                jobs,
                new JobDtos.Summary(summary.get("total"), summary.get("active"), summary.get("queued"),
                        summary.get("succeeded"), summary.get("failed"), summary.get("stopped")),
                topicGroups,
                catalog.topics(),
                vendors.list(),
                topicStatistics(scope, query.topics(), query.vendor()),
                pagination,
                warnings,
                !warnings.isEmpty(),
                VALID_STATES,
                capabilities,
                Instant.now().toString());
    }

    @SuppressWarnings("unchecked")
    private Collection<Job> find(JobManager.QueryType type, String topic, int limit) {
        return jobManager.findJobs(type, topic, limit, (Map<String, Object>[]) null);
    }

    private boolean accept(Job job, JobQuery query, String scope) {
        String topic = job.getTopic();
        if (topic == null || catalog.isHidden(topic)) {
            return false;
        }
        if (!query.topics().isEmpty() && !query.topics().contains(topic)) {
            return false;
        }
        if (!inScope(topic, scope, query.topics(), query.vendor())) {
            return false;
        }
        if (query.queue() != null && !query.queue().isBlank()
                && !query.queue().equalsIgnoreCase(job.getQueueName())) {
            return false;
        }
        return true;
    }

    private boolean inScope(String topic, String scope, Set<String> topics, String vendor) {
        if (topic == null || catalog.isHidden(topic)) {
            return false;
        }
        if (vendor != null && !vendor.isBlank()) {
            String topicVendor = catalog.vendorId(topic);
            if (!vendor.equals(topicVendor)) {
                return false;
            }
        }
        if (!topics.isEmpty() && !topics.contains(topic)) {
            return false;
        }
        return switch (scope) {
            case "custom" -> catalog.isCustom(topic);
            case "ootb" -> !catalog.isCustom(topic);
            default -> true;
        };
    }

    private boolean inTime(Instant created, JobQuery query) {
        if (created == null) {
            return query.from() == null && query.to() == null;
        }
        if (query.from() != null && created.isBefore(query.from())) {
            return false;
        }
        return query.to() == null || !created.isAfter(query.to());
    }

    private boolean matchesSearch(Job job, String search) {
        if (search == null || search.isBlank()) {
            return true;
        }
        String needle = search.toLowerCase(Locale.ROOT);
        StringBuilder text = new StringBuilder();
        text.append(job.getId()).append(' ')
                .append(job.getTopic()).append(' ')
                .append(catalog.label(job.getTopic())).append(' ')
                .append(job.getQueueName()).append(' ')
                .append(job.getResultMessage());
        return text.toString().toLowerCase(Locale.ROOT).contains(needle);
    }

    private List<Observed> sort(List<Observed> jobs, JobQuery query) {
        Comparator<Observed> comparator = switch (query.sort().toLowerCase(Locale.ROOT)) {
            case "duration" -> Comparator.comparingLong((Observed item) -> duration(item.job))
                    .thenComparing(item -> item.created, Comparator.nullsLast(Comparator.reverseOrder()));
            case "topic" -> Comparator.comparing(item -> catalog.label(item.job.getTopic()),
                    String.CASE_INSENSITIVE_ORDER);
            case "state" -> Comparator.comparingInt((Observed item) -> stateRank(item.state))
                    .thenComparing((Observed item) -> item.created,
                            Comparator.nullsLast(Comparator.reverseOrder()));
            case "started" -> Comparator.comparing(
                            (Observed item) -> item.job.getProcessingStarted() == null ? null : item.job.getProcessingStarted().toInstant(),
                            Comparator.nullsLast(Comparator.reverseOrder()));
            case "finished" -> Comparator.comparing(
                            (Observed item) -> item.job.getFinishedDate() == null ? null : item.job.getFinishedDate().toInstant(),
                            Comparator.nullsLast(Comparator.reverseOrder()));
            default -> Comparator.comparing((Observed item) -> item.created,
                    Comparator.nullsLast(Comparator.reverseOrder()));
        };
        if ("asc".equalsIgnoreCase(query.order())) {
            comparator = comparator.reversed();
        }
        List<Observed> sorted = new ArrayList<>(jobs);
        sorted.sort(comparator);
        return sorted;
    }

    private long duration(Job job) {
        if (job.getProcessingStarted() == null) {
            return -1;
        }
        Instant start = job.getProcessingStarted().toInstant();
        Instant end = job.getFinishedDate() == null ? Instant.now() : job.getFinishedDate().toInstant();
        return Math.max(0, end.toEpochMilli() - start.toEpochMilli());
    }

    private int stateRank(String state) {
        return switch (state) {
            case "ACTIVE" -> 0;
            case "QUEUED" -> 1;
            case "FAILED" -> 2;
            case "STOPPED" -> 3;
            default -> 4;
        };
    }

    private Map<String, Map<String, String>> topicGroups(List<Observed> jobs) {
        Map<String, String> custom = new TreeMap<>(catalog.customTopicMap());
        Map<String, String> ootb = new TreeMap<>();
        Map<String, String> all = new TreeMap<>(custom);
        for (Observed item : jobs) {
            String topic = item.job.getTopic();
            if (topic == null) {
                continue;
            }
            String label = catalog.label(topic);
            if (!catalog.isCustom(topic)) {
                ootb.put(topic, label);
            }
            all.put(topic, label);
        }
        return Map.of("custom", custom, "ootb", ootb, "all_system", all);
    }

    private List<Map<String, Object>> topicStatistics(String scope, Set<String> topics, String vendor) {
        List<Map<String, Object>> rows = new ArrayList<>();
        Iterable<TopicStatistics> statistics = jobManager.getTopicStatistics();
        if (statistics == null) {
            return rows;
        }
        for (TopicStatistics item : statistics) {
            if (item == null || item.getTopic() == null || !inScope(item.getTopic(), scope, topics, vendor)) {
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("topic", item.getTopic());
            row.put("label", catalog.label(item.getTopic()));
            row.put("finished", item.getNumberOfFinishedJobs());
            row.put("failed", item.getNumberOfFailedJobs());
            row.put("cancelled", item.getNumberOfCancelledJobs());
            row.put("averageProcessingTime", item.getAverageProcessingTime());
            rows.add(row);
        }
        return rows;
    }

    private JobQuery normalize(JobQuery input) {
        String scope = normalizeScope(input.scope(), input.vendor());
        int limit = Math.min(Math.max(1, input.limit()), settings.maxLimit());
        return new JobQuery(scope, input.topics(), input.states(), input.vendor(), input.queue(),
                input.search(), input.from(), input.to(), limit, input.cursor(), input.sort(),
                input.order(), input.includeDetails());
    }

    private String normalizeScope(String scope, String vendor) {
        if (vendor != null && !vendor.isBlank()) {
            return "vendor";
        }
        if (scope == null || scope.isBlank()) {
            return settings.defaultScope();
        }
        return switch (scope.trim().toLowerCase(Locale.ROOT)) {
            case "ootb", "system" -> "ootb";
            case "all", "all_system" -> "all";
            case "vendor" -> "vendor";
            default -> "custom";
        };
    }

    private String cacheKey(JobQuery query, JobDtos.Capabilities capabilities) {
        return String.join("|",
                Long.toString(settings.revision()),
                capabilities.role(),
                query.scope(),
                String.join(",", new TreeMap<>(toMap(query.topics())).keySet()),
                String.join(",", new TreeMap<>(toMap(query.states())).keySet()),
                String.valueOf(query.vendor()),
                String.valueOf(query.queue()),
                query.search(),
                String.valueOf(query.from()),
                String.valueOf(query.to()),
                Integer.toString(query.limit()),
                Integer.toString(query.cursor()),
                query.sort(),
                query.order(),
                Boolean.toString(query.includeDetails()));
    }

    private Map<String, String> toMap(Set<String> values) {
        Map<String, String> map = new HashMap<>();
        values.forEach(value -> map.put(value, value));
        return map;
    }

    private Map<String, Integer> emptySummary() {
        Map<String, Integer> summary = new LinkedHashMap<>();
        for (String key : List.of("total", "active", "queued", "succeeded", "failed", "stopped")) {
            summary.put(key, 0);
        }
        return summary;
    }

    private void increment(Map<String, Integer> summary, String state) {
        String key = switch (state) {
            case "ACTIVE" -> "active";
            case "QUEUED" -> "queued";
            case "SUCCEEDED" -> "succeeded";
            case "FAILED" -> "failed";
            case "STOPPED" -> "stopped";
            default -> null;
        };
        if (key != null) {
            summary.merge(key, 1, Integer::sum);
        }
    }

    private String instanceId() {
        try {
            var context = FrameworkUtil.getBundle(JobQueryServiceImpl.class).getBundleContext();
            String id = context == null ? null : context.getProperty("sling.id");
            return id == null || id.isBlank() ? "unknown" : id;
        } catch (RuntimeException exception) {
            return "unknown";
        }
    }

    private record Observed(Job job, String state, Instant created) {
    }

    private record Cached(long at, JobDtos.ListResponse response) {
    }
}

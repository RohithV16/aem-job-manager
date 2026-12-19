package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.security.TopicPolicy;
import io.github.rohithv16.aem.jobmanager.util.CursorCodec;
import io.github.rohithv16.aem.jobmanager.util.FailureFingerprint;
import io.github.rohithv16.aem.jobmanager.util.JobMapper;
import org.apache.sling.event.jobs.Job;
import org.apache.sling.event.jobs.JobManager;
import org.apache.sling.event.jobs.Statistics;
import org.apache.sling.event.jobs.TopicStatistics;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.management.ManagementFactory;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import io.github.rohithv16.aem.jobmanager.config.InstanceId;
import org.apache.sling.settings.SlingSettingsService;
import org.osgi.service.component.annotations.ReferenceCardinality;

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
    /** Facet counts are reused for at least this long even when the page cache is shorter. */
    private static final long FACET_CACHE_MIN_MS = 10_000L;

    /**
     * One unit of this scale is larger than any epoch-millis created value, so a composite
     * {@code rank * scale - created} key keeps the state groups in order while sorting each group
     * newest-first.
     */
    private static final long STATE_KEY_SCALE = 10_000_000_000_000L;

    private static final String STATUS_ACTIVE = "ACTIVE";
    private static final String STATUS_QUEUED = "QUEUED";
    private static final String STATUS_FAILED = "FAILED";
    private static final String STATUS_STOPPED = "STOPPED";
    private static final String STATUS_SUCCEEDED = "SUCCEEDED";

    /** The one refusal message for a caller without read access. */
    private static final String ACCESS_DENIED = "You do not have access to the jobs console.";

    /**
     * The states this endpoint accepts. {@code state=} takes both the projected console states and the
     * raw Sling states the parser folds into them, so both are advertised: a client that builds its
     * filter from {@code validStates} must be able to select everything the endpoint honours.
     */
    private static final List<String> VALID_STATES = List.of(
            STATUS_ACTIVE, STATUS_QUEUED, STATUS_FAILED, STATUS_STOPPED, STATUS_SUCCEEDED, "GIVEN_UP", "DROPPED");

    private static final String KEY_TOPIC = "topic";
    private static final String KEY_FINISHED = "finished";
    private static final String KEY_FAILED = "failed";
    private static final String KEY_CANCELLED = "cancelled";
    private static final String KEY_PROCESSED = "processed";
    private static final String KEY_AVG_WAIT = "averageWaitingTime";
    private static final String KEY_AVG_PROC = "averageProcessingTime";
    private static final String KEY_LAST_ACTIVATED = "lastActivated";
    private static final String KEY_LAST_FINISHED = "lastFinished";
    private static final String KEY_ACTIVE = "active";
    private static final String KEY_QUEUED = "queued";
    private static final String KEY_TOTAL = "total";
    private static final String KEY_STOPPED = "stopped";
    private static final String KEY_SUCCEEDED = "succeeded";
    private static final String SCOPE_CUSTOM = "custom";

    /**
     * Optional: the stamp is diagnostic, so an unbound settings service must degrade to
     * {@code "unknown"} rather than stop the component from activating.
     */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL)
    private SlingSettingsService slingSettings;

    @Reference
    private JobManager jobManager;

    @Reference
    private JobManagerSettings settings;

    @Reference
    private TopicCatalog catalog;

    @Reference
    private MetricsService metrics;

    @Reference
    private QueueInspector queueInspector;

    @Reference
    private JobLineage lineage;

    // Optional on purpose: the query path must still work in a unit test (and on an instance
    // where the ownership service is missing) - annotations are additive, never a gate.
    @Reference
    private OwnershipRegistry ownership;

    /**
     * T8.2: the heartbeat registry. Optional so the query path keeps working without it; a missing
     * or unreadable registry is "topology unknown", which flags nothing.
     */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL)
    private ReadinessService readiness;

    private final Map<String, Cached> cache = Collections.synchronizedMap(
            new LinkedHashMap<>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Cached> eldest) {
                    return size() > CACHE_MAX;
                }
            });

    private final Map<String, FacetCached> facetCache = Collections.synchronizedMap(
            new LinkedHashMap<>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, FacetCached> eldest) {
                    return size() > CACHE_MAX;
                }
            });

    private record Cached(long at, JobDtos.ListResponse response) {
    }

    private record FacetCached(long at, Map<String, Integer> counts) {
    }

    @Override
    public JobDtos.ListResponse list(JobQuery input, JobDtos.Capabilities capabilities) {
        return list(input, capabilities, false);
    }

    @Override
    public JobDtos.ListResponse list(JobQuery input, JobDtos.Capabilities capabilities,
                                     boolean export) {
        if (!capabilities.canView()) {
            throw ApiException.forbidden(ACCESS_DENIED);
        }
        JobQuery query = normalize(input, export);
        String key = cacheKey(query, capabilities);
        if (settings.queryCacheSeconds() > 0) {
            Cached cached = cache.get(key);
            if (cached != null && System.currentTimeMillis() - cached.at < settings.queryCacheSeconds() * 1000L) {
                return cached.response;
            }
        }
        JobDtos.ListResponse response = query(query, capabilities, export);
        if (settings.queryCacheSeconds() > 0) {
            cache.put(key, new Cached(System.currentTimeMillis(), response));
        }
        return response;
    }

    @Override
    public JobDtos.Job detail(String jobId, JobDtos.Capabilities capabilities) {
        if (!capabilities.canView()) {
            throw ApiException.forbidden(ACCESS_DENIED);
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
        if (!visible(job.getTopic(), capabilities)) {
            throw ApiException.notFound("The job is not available in this console.");
        }
        JobDtos.QueueState queueState = queueState(job, new java.util.HashMap<>());
        return JobMapper.toDtoWithDetails(job, catalog, true, capabilities, settings,
                new JobMapper.Details(queueState, queueState != null && queueState.suspended(),
                        cloneOf(job), annotations(job), activeInstances()));
    }

    @Override
    public JobDtos.Stats statistics(String scope, Set<String> topics,
                                    JobDtos.Capabilities capabilities) {
        if (!capabilities.canView()) {
            throw ApiException.forbidden(ACCESS_DENIED);
        }
        String normalizedScope = normalizeScope(scope);
        Statistics overall = jobManager.getStatistics();
        Iterable<TopicStatistics> topicStatistics = jobManager.getTopicStatistics();
        String instanceId = instanceId();
        // Snapshots are written by MetricsSamplerTask on a timer. The query path must not write:
        // a read request should not create repository nodes, and sampling has to continue while
        // nobody is watching.

        List<TopicStatistics> visibleStatistics = new ArrayList<>();
        List<Map<String, Object>> topicsList = new ArrayList<>();
        collectVisibleStatistics(topicStatistics, normalizedScope, topics, capabilities,
                visibleStatistics, topicsList);
        Map<String, Object> overallMap;
        if (capabilities != null && capabilities.topicPrefixes() != null) {
            overallMap = filteredOverallMap(visibleStatistics);
        } else if (overall != null) {
            overallMap = instanceOverallMap(overall);
        } else {
            overallMap = new LinkedHashMap<>();
        }
        Map<String, Object> health = new LinkedHashMap<>();
        health.put("available", overall != null);
        health.put("instanceId", instanceId);
        health.put("uptimeMs", ManagementFactory.getRuntimeMXBean().getUptime());
        // Snapshot history carries instance-wide counters only; it cannot be narrowed to a topic
        // scope, so a scoped caller gets no history rather than another team's metrics.
        List<Map<String, Object>> history = capabilities != null
                && capabilities.topicPrefixes() != null ? List.of() : metrics.history(24);
        return new JobDtos.Stats(overallMap, topicsList, history, health, capabilities,
                Instant.now().toString());
    }

    private void collectVisibleStatistics(Iterable<TopicStatistics> topicStatistics,
            String normalizedScope, Set<String> topics,
            JobDtos.Capabilities capabilities, List<TopicStatistics> visibleStatistics,
            List<Map<String, Object>> topicsList) {
        if (topicStatistics == null) {
            return;
        }
        for (TopicStatistics statistics : topicStatistics) {
            if (statistics != null && statistics.getTopic() != null
                    && inScope(statistics.getTopic(), normalizedScope, topics)
                    && visible(statistics.getTopic(), capabilities)) {
                visibleStatistics.add(statistics);
                topicsList.add(topicRow(statistics));
            }
        }
    }

    private Map<String, Object> topicRow(TopicStatistics statistics) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put(KEY_TOPIC, statistics.getTopic());
        row.put("label", catalog.label(statistics.getTopic()));
        row.put(KEY_FINISHED, statistics.getNumberOfFinishedJobs());
        row.put(KEY_FAILED, statistics.getNumberOfFailedJobs());
        row.put(KEY_CANCELLED, statistics.getNumberOfCancelledJobs());
        row.put(KEY_PROCESSED, statistics.getNumberOfProcessedJobs());
        row.put(KEY_AVG_WAIT, statistics.getAverageWaitingTime());
        row.put(KEY_AVG_PROC, statistics.getAverageProcessingTime());
        row.put(KEY_LAST_ACTIVATED, statistics.getLastActivatedJobTime());
        row.put(KEY_LAST_FINISHED, statistics.getLastFinishedJobTime());
        return row;
    }

    private static Map<String, Object> filteredOverallMap(List<TopicStatistics> visibleStatistics) {
        long finished = 0L;
        long failed = 0L;
        long cancelled = 0L;
        long processed = 0L;
        long lastActivated = 0L;
        long lastFinished = 0L;
        long waitWeighted = 0L;
        long processingWeighted = 0L;
        long weight = 0L;
        for (TopicStatistics statistics : visibleStatistics) {
            finished += statistics.getNumberOfFinishedJobs();
            failed += statistics.getNumberOfFailedJobs();
            cancelled += statistics.getNumberOfCancelledJobs();
            processed += statistics.getNumberOfProcessedJobs();
            lastActivated = Math.max(lastActivated, statistics.getLastActivatedJobTime());
            lastFinished = Math.max(lastFinished, statistics.getLastFinishedJobTime());
            long itemWeight = Math.max(0L, statistics.getNumberOfProcessedJobs());
            if (itemWeight > 0) {
                weight += itemWeight;
                waitWeighted += statistics.getAverageWaitingTime() * itemWeight;
                processingWeighted += statistics.getAverageProcessingTime() * itemWeight;
            }
        }
        Map<String, Object> overallMap = new LinkedHashMap<>();
        overallMap.put("scope", "filtered");
        overallMap.put("note", "Topic-scoped numbers derived only from the topic statistics "
                + "this caller may see. Instance-wide active, queued, jobs and startTime "
                + "counters are not exposed to a topic-scoped viewer.");
        overallMap.put(KEY_FINISHED, finished);
        overallMap.put(KEY_FAILED, failed);
        overallMap.put(KEY_CANCELLED, cancelled);
        overallMap.put(KEY_PROCESSED, processed);
        overallMap.put(KEY_AVG_WAIT, weight == 0L ? 0L : waitWeighted / weight);
        overallMap.put(KEY_AVG_PROC, weight == 0L ? 0L : processingWeighted / weight);
        overallMap.put(KEY_LAST_ACTIVATED, lastActivated);
        overallMap.put(KEY_LAST_FINISHED, lastFinished);
        return overallMap;
    }

    private static Map<String, Object> instanceOverallMap(Statistics overall) {
        Map<String, Object> overallMap = new LinkedHashMap<>();
        overallMap.put("scope", "instance");
        overallMap.put("note", "Instance-wide numbers from the Sling JobManager; scope and topic "
                + "filters do not apply to this block, only to the topic rows.");
        overallMap.put("startTime", overall.getStartTime());
        overallMap.put(KEY_ACTIVE, overall.getNumberOfActiveJobs());
        overallMap.put(KEY_QUEUED, overall.getNumberOfQueuedJobs());
        overallMap.put(KEY_FINISHED, overall.getNumberOfFinishedJobs());
        overallMap.put(KEY_FAILED, overall.getNumberOfFailedJobs());
        overallMap.put(KEY_CANCELLED, overall.getNumberOfCancelledJobs());
        overallMap.put(KEY_PROCESSED, overall.getNumberOfProcessedJobs());
        overallMap.put("jobs", overall.getNumberOfJobs());
        overallMap.put(KEY_AVG_WAIT, overall.getAverageWaitingTime());
        overallMap.put(KEY_AVG_PROC, overall.getAverageProcessingTime());
        overallMap.put(KEY_LAST_ACTIVATED, overall.getLastActivatedJobTime());
        overallMap.put(KEY_LAST_FINISHED, overall.getLastFinishedJobTime());
        return overallMap;
    }

    /**
     * The narrowest set of Sling query types that can contain the requested states.
     *
     * <p>Scanning {@code ALL + HISTORY} and filtering in memory is only correct when no state is
     * requested: with a filter, the per-query limit is spent on jobs the caller did not ask for, so
     * {@code state=FAILED} could return nothing while failures sat just past the window. Sling has a
     * query type per finished state, so the filter can be pushed down instead.</p>
     */
    public static List<JobManager.QueryType> queryTypes(JobQuery query) {
        boolean noStateFilter = query.states().isEmpty() && query.rawStates().isEmpty();
        if (noStateFilter) {
            return List.of(JobManager.QueryType.ALL, JobManager.QueryType.HISTORY);
        }
        java.util.EnumSet<JobManager.QueryType> types =
                java.util.EnumSet.noneOf(JobManager.QueryType.class);
        for (String state : query.states()) {
            switch (state) {
                case STATUS_ACTIVE -> types.add(JobManager.QueryType.ACTIVE);
                case STATUS_QUEUED -> types.add(JobManager.QueryType.QUEUED);
                case STATUS_SUCCEEDED -> types.add(JobManager.QueryType.SUCCEEDED);
                case STATUS_STOPPED -> types.add(JobManager.QueryType.STOPPED);
                case STATUS_FAILED -> types.addAll(java.util.EnumSet.of(JobManager.QueryType.ERROR,
                        JobManager.QueryType.GIVEN_UP, JobManager.QueryType.DROPPED));
                // An unknown state value cannot be placed in a query type, so we cannot claim a
                // narrow scan is complete. Fall back to the wide scan and let the in-memory filter
                // drop what does not match.
                default -> {
                    return List.of(JobManager.QueryType.ALL, JobManager.QueryType.HISTORY);
                }
            }
        }
        if (!query.rawStates().isEmpty()) {
            // A raw state is narrower than the bucket it belongs to, so it replaces the FAILED
            // expansion rather than adding to it.
            types.removeAll(java.util.EnumSet.of(JobManager.QueryType.ERROR,
                    JobManager.QueryType.GIVEN_UP, JobManager.QueryType.DROPPED));
            for (String raw : query.rawStates()) {
                // The accepted raw states are the platform's own query types; an unknown value
                // still means "scan everything" rather than silently scanning nothing.
                try {
                    types.add(JobManager.QueryType.valueOf(raw));
                } catch (IllegalArgumentException unknown) {
                    return List.of(JobManager.QueryType.ALL, JobManager.QueryType.HISTORY);
                }
            }
        }
        return types.isEmpty() ? List.of(JobManager.QueryType.ALL, JobManager.QueryType.HISTORY)
                : new ArrayList<>(types);
    }

    private JobDtos.ListResponse query(JobQuery query, JobDtos.Capabilities capabilities,
                                        boolean export) {
        String scope = normalizeScope(query.scope());
        List<String> scanTopics = catalog.resolveTopics(scope, query.topics());
        JobDtos.ListResponse empty = emptyScopeResponse(scope, scanTopics, capabilities);
        if (empty != null) {
            return empty;
        }
        boolean scanAllTopics = scanTopics.isEmpty();
        int queryCeiling = export
                ? Math.max(1, settings.maxExportRows())
                : Math.max(1, settings.maxQueryLimit());
        int perQuery = Math.clamp((long) query.limit() * 3, Math.min(250, queryCeiling), queryCeiling);
        List<TopicStatistics> topicStats = topicStatisticsSnapshot();
        // Ask for one more than the window: `size() == perQuery` is a complete scan, and treating it
        // as truncation warned on every query that happened to land exactly on the limit (L3).
        int probe = perQuery + 1;
        // Deduplicated: a FAILED filter fans out to three query types, and three identical
        // truncation lines say nothing a single one does not.
        Set<String> warnings = new LinkedHashSet<>();
        List<String> scopes = scopes(scanAllTopics, scanTopics);
        Scan scan = scan(query, scope, queryTypes(query), scopes, probe, capabilities);
        if (scan.attempts() > 0 && scan.successes() == 0) {
            throw ApiException.unavailable("Sling jobs are temporarily unavailable.");
        }
        warnings.addAll(scan.warnings());
        List<Observed> observed = scan.rows();
        boolean truncated = scan.truncated();
        // M1: `partial` means a query actually failed. Truncation is routine and is reported by
        // pagination.truncated plus its warning; folding the two together trained operators to
        // ignore the banner.
        boolean failedQuery = scan.failed();
        int windowSize = scan.windowSize();
        CursorCodec.Decoded cursor = CursorCodec.decode(query.cursor());
        // A cursor minted for another filter or sort is not applied to this one: that is how a page
        // silently skips rows. It is reported and the page starts at the top instead.
        boolean cursorExpired = cursor != null && !CursorCodec.sameQuery(cursor, query);

        List<Observed> filtered = filterRows(query, observed);

        // M2: counted AFTER both state filters, from the same list `pagination.available` is
        // derived from, so the KPI strip and the footer cannot report two totals for one query.
        Map<String, Integer> summary = summarize(filtered);
        // Counted BEFORE the state filter, so a chip can say how many jobs selecting it would show.
        // The scan itself is narrowed by state (queryTypes), so this needs its own pass over the
        // types the filter excluded - and only when a filter is actually applied.
        Map<String, Integer> countsByState =
                query.states().isEmpty() && query.rawStates().isEmpty()
                        ? summary
                        : facetCountsCached(query, scope, scanTopics, scanAllTopics, perQuery,
                                capabilities);

        if (query.grouping() && query.fingerprint() == null) {
            return groupedResponse(query, filtered, summary, countsByState,
                    topicsToOffer(scope, query.topics(), observed, capabilities, topicStats),
                    topicGroups(observed, capabilities), warnings, truncated, windowSize,
                    capabilities, cursor, cursorExpired, failedQuery, topicStats);
        }

        List<Observed> sorted = sort(filtered, query);
        int from = 0;
        if (cursor != null && !cursorExpired) {
            from = seek(sorted, cursor, query.sort());
        }
        int to = Math.min(from + query.limit(), sorted.size());
        Map<String, JobDtos.QueueState> queueCache = new HashMap<>();
        // T8.2: one registry read for the page, never one per row.
        Set<String> active = activeInstances();
        List<JobDtos.Job> jobs = new ArrayList<>(Math.max(0, to - from));
        for (Observed item : sorted.subList(Math.min(from, sorted.size()), to)) {
            jobs.add(toDto(item.job, query, capabilities, queueCache, active));
        }

        boolean hasMore = to < sorted.size();
        String nextToken = hasMore && sorted.size() > from && to > from
                ? CursorCodec.encode(query, sortKey(sorted.get(to - 1), query.sort()),
                        String.valueOf(sorted.get(to - 1).job.getId()))
                : null;
        JobDtos.Pagination pagination = new JobDtos.Pagination(jobs.size(), sorted.size(), hasMore,
                null, truncated, Instant.now().toString(), nextToken, cursorExpired,
                windowSize);

        Map<String, Map<String, String>> topicGroups = topicGroups(filtered, capabilities);
        return new JobDtos.ListResponse(
                jobs,
                toSummary(summary),
                topicGroups,
                topicsToOffer(scope, query.topics(), observed, capabilities, topicStats),
                topicStatistics(scope, query.topics(), capabilities, topicStats),
                pagination,
                // The response contract is a list; the scan dedupes, so it builds a set first.
                new ArrayList<>(warnings),
                failedQuery,
                VALID_STATES,
                capabilities,
                Instant.now().toString(),
                List.of(),
                query.group(),
                null,
                toSummary(countsByState));
    }

    private JobDtos.ListResponse emptyScopeResponse(String scope, List<String> scanTopics,
            JobDtos.Capabilities capabilities) {
        if (SCOPE_CUSTOM.equals(scope) && scanTopics.isEmpty()) {
            return emptyCustomResponse(capabilities);
        }
        return null;
    }

    private List<Observed> filterRows(JobQuery query, List<Observed> observed) {
        List<Observed> filtered = new ArrayList<>(observed);
        if (!query.states().isEmpty()) {
            filtered.removeIf(item -> !query.states().contains(item.state));
        }
        if (!query.rawStates().isEmpty()) {
            // GIVEN_UP / DROPPED narrow the FAILED bucket to one raw Sling state.
            filtered.removeIf(item -> !query.rawStates().contains(JobMapper.rawState(item.job)));
        }
        if (query.grouping() && query.fingerprint() != null) {
            // Members of one issue: same rows, narrowed by the fingerprint that produced them.
            filtered.removeIf(item -> !query.fingerprint().equals(fingerprint(item)));
        }
        return filtered;
    }

    private static JobDtos.Summary toSummary(Map<String, Integer> counts) {
        return new JobDtos.Summary(counts.get(KEY_TOTAL), counts.get(KEY_ACTIVE),
                counts.get(KEY_QUEUED), counts.get(KEY_SUCCEEDED), counts.get(KEY_FAILED),
                counts.get(KEY_STOPPED));
    }

    /**
     * F2.4: one row per fingerprint. The sample job is the first member in the requested sort, so
     * "open the sample" is the job the operator would have opened first anyway. The summary is
     * untouched by grouping: the footer still counts jobs, not issues.
     */
    @SuppressWarnings("java:S107")
    private JobDtos.ListResponse groupedResponse(JobQuery query, List<Observed> filtered,
                                                 Map<String, Integer> summary,
                                                 Map<String, Integer> countsByState,
                                                 List<JobDtos.Topic> topicsToOffer,
                                                 Map<String, Map<String, String>> topicGroups,
                                                 Set<String> warnings, boolean truncated, int windowSize,
                                                 JobDtos.Capabilities capabilities,
                                                 CursorCodec.Decoded cursor, boolean cursorExpired,
                                                 boolean partial, List<TopicStatistics> topicStats) {
        List<Observed> sorted = sort(filtered, query);
        List<JobDtos.Issue> issues = issuesFor(groupFailures(sorted), truncated);
        issues.sort(java.util.Comparator
                .comparingInt(JobDtos.Issue::count).reversed()
                .thenComparing(JobDtos.Issue::lastSeen,
                        java.util.Comparator.nullsLast(java.util.Comparator.reverseOrder())));
        int available = issues.size();
        int from = Math.min(groupedFrom(cursor, cursorExpired), available);
        int to = Math.min(from + query.limit(), available);
        Set<String> active = activeInstances();
        Map<String, JobDtos.QueueState> queueCache = new HashMap<>();
        List<JobDtos.Job> samples = sampleJobs(sorted, issues.subList(from, to), query, capabilities,
                queueCache, active);
        String nextToken = to < available && !issues.isEmpty()
                ? CursorCodec.encode(query, String.valueOf(to), "issue-" + to)
                : null;
        JobDtos.Pagination pagination = new JobDtos.Pagination(samples.size(), available, to < available,
                null, truncated || to < available, Instant.now().toString(), nextToken, cursorExpired,
                windowSize);
        return new JobDtos.ListResponse(
                samples,
                toSummary(summary),
                topicGroups,
                topicsToOffer,
                topicStatistics(query.scope(), query.topics(), capabilities, topicStats),
                pagination,
                new ArrayList<>(warnings),
                partial,
                VALID_STATES,
                capabilities,
                Instant.now().toString(),
                List.copyOf(issues),
                "fingerprint",
                null,
                toSummary(countsByState));
    }

    private Map<String, List<Observed>> groupFailures(List<Observed> sorted) {
        Map<String, List<Observed>> groups = new LinkedHashMap<>();
        for (Observed item : sorted) {
            if (STATUS_FAILED.equals(item.state)) {
                groups.computeIfAbsent(fingerprint(item), key -> new ArrayList<>()).add(item);
            }
        }
        return groups;
    }

    private List<JobDtos.Issue> issuesFor(Map<String, List<Observed>> groups, boolean truncated) {
        List<JobDtos.Issue> issues = new ArrayList<>();
        for (Map.Entry<String, List<Observed>> entry : groups.entrySet()) {
            List<Observed> members = entry.getValue();
            Observed sample = members.get(0);
            issues.add(new JobDtos.Issue(entry.getKey(), sample.job.getTopic(),
                    catalog.label(sample.job.getTopic()), members.size(), members.size(), truncated,
                    JobMapper.iso(earliest(members)), JobMapper.iso(latest(members)),
                    sample.job.getId(), sample.job.getQueueName(),
                    JobMapper.redactText(sample.job.getResultMessage())));
        }
        return issues;
    }

    private static Instant earliest(List<Observed> members) {
        Instant first = null;
        for (Observed member : members) {
            if (member.created != null && (first == null || member.created.isBefore(first))) {
                first = member.created;
            }
        }
        return first;
    }

    private static Instant latest(List<Observed> members) {
        Instant last = null;
        for (Observed member : members) {
            if (member.created != null && (last == null || member.created.isAfter(last))) {
                last = member.created;
            }
        }
        return last;
    }

    private static int groupedFrom(CursorCodec.Decoded cursor, boolean cursorExpired) {
        if (cursor == null || cursorExpired) {
            return 0;
        }
        // Grouped pages carry the offset consumed so far in the cursor key; a cursor from a
        // different filter/sort is reported as expired and starts at the top.
        try {
            return Math.max(0, Integer.parseInt(cursor.key() == null ? "0" : cursor.key()));
        } catch (NumberFormatException exception) {
            return 0;
        }
    }

    private List<JobDtos.Job> sampleJobs(List<Observed> sorted, List<JobDtos.Issue> page,
            JobQuery query, JobDtos.Capabilities capabilities,
            Map<String, JobDtos.QueueState> queueCache, Set<String> active) {
        List<JobDtos.Job> samples = new ArrayList<>();
        for (JobDtos.Issue issue : page) {
            JobDtos.Job sample = sampleJob(sorted, issue, query, capabilities, queueCache, active);
            if (sample != null) {
                samples.add(sample);
            }
        }
        return samples;
    }

    private JobDtos.Job sampleJob(List<Observed> sorted, JobDtos.Issue issue, JobQuery query,
            JobDtos.Capabilities capabilities, Map<String, JobDtos.QueueState> queueCache,
            Set<String> active) {
        for (Observed item : sorted) {
            if (item.job.getId().equals(issue.sampleJobId())) {
                return toDto(item.job, query, capabilities, queueCache, active);
            }
        }
        return null;
    }

    private String fingerprint(Observed item) {
        return FailureFingerprint.of(item.job.getTopic(), item.job.getQueueName(),
                item.job.getResultMessage());
    }

    private JobDtos.Job toDto(Job job, JobQuery query, JobDtos.Capabilities capabilities,
                              Map<String, JobDtos.QueueState> cache, Set<String> activeInstances) {
        JobDtos.QueueState state = queueState(job, cache);
        return JobMapper.toDtoWithDetails(job, catalog, query.includeDetails(), capabilities, settings,
                new JobMapper.Details(state, state != null && state.suspended(), null,
                        annotations(job), activeInstances));
    }

    /**
     * T8.2: the heartbeat registry, or {@code null} when it cannot be read.
     *
     * <p>{@code null} is passed down as "topology unknown", which suppresses the orphan flag. A
     * query must never fail because an observation could not be made.</p>
     */
    @SuppressWarnings("java:S1168")
    private Set<String> activeInstances() {
        if (readiness == null) {
            return null;
        }
        try {
            return readiness.activeInstances(ReadinessService.ORPHAN_WINDOW_MS);
        } catch (RuntimeException exception) {
            LOG.debug("Unable to read the instance registry; orphan flags are suppressed", exception);
            return null;
        }
    }

    /**
     * F2.1: the clone this job produced, if any. Only the detail path pays for this lookup; the list
     * stays one query per topic so a page of 500 rows does not become 500 extra job lookups.
     */
    @SuppressWarnings("java:S1168")
    private String cloneOf(Job job) {
        try {
            Job clone = lineage == null ? null : lineage.cloneOf(job);
            return clone == null ? null : clone.getId();
        } catch (RuntimeException exception) {
            return null;
        }
    }

    /** One queue lookup per distinct queue name per request. */
    private JobDtos.QueueState queueState(Job job, Map<String, JobDtos.QueueState> cache) {
        if (queueInspector == null || job == null || job.getQueueName() == null) {
            return null;
        }
        String key = job.getQueueName() + "|" + job.getTopic() + "|" + job.getTargetInstance();
        JobDtos.QueueState cached = cache.get(key);
        if (cached != null || cache.containsKey(key)) {
            return cached;
        }
        JobDtos.QueueState state;
        try {
            state = queueInspector.inspect(job);
        } catch (RuntimeException exception) {
            state = null;
        }
        cache.put(key, state);
        return state;
    }

    /**
     * A {@code scope=custom} console with no configured topics. The response is empty on purpose
     * and carries a notice that names the two configuration keys and the one scope that still
     * works, so the answer cannot be mistaken for "this application has no jobs".
     */
    private JobDtos.ListResponse emptyCustomResponse(JobDtos.Capabilities capabilities) {
        String message = "This console has no topic prefixes or topic mappings configured, so the "
                + "application-jobs scope is empty. Configure topicPrefixes or topicMappings, or "
                + "switch to All topics.";
        JobDtos.Pagination pagination = new JobDtos.Pagination(0, 0, false, null, false,
                Instant.now().toString(), null, false, 0);
        return new JobDtos.ListResponse(
                List.of(),
                JobDtos.Summary.empty(),
                Map.of(),
                visibleTopics(capabilities),
                List.of(),
                pagination,
                List.of(message),
                false,
                VALID_STATES,
                capabilities,
                Instant.now().toString(),
                List.of(),
                null,
                new JobDtos.Notice("NO_TOPICS_CONFIGURED", message));
    }

    private Collection<Job> find(JobManager.QueryType type, String topic, int limit) {
        return jobManager.findJobs(type, topic, limit, (Map<String, Object>[]) null);
    }

    private boolean accept(Job job, JobQuery query, String scope,
                           JobDtos.Capabilities capabilities) {
        String topic = job.getTopic();
        if (topic == null || catalog.isHidden(topic)) {
            return false;
        }
        if (!visible(topic, capabilities)) {
            return false;
        }
        if (!query.topics().isEmpty() && !query.topics().contains(topic)) {
            return false;
        }
        if (!inScope(topic, scope, query.topics())) {
            return false;
        }
        if (query.queue() != null && !query.queue().isBlank()
                && !query.queue().equalsIgnoreCase(job.getQueueName())) {
            return false;
        }
        String site = query.siteScope();
        if (site != null) {
            OwnershipRegistry.Ownership owner = ownershipFor(topic);
            if (owner == null || !site.equalsIgnoreCase(owner.site())) {
                return false;
            }
        }
        return true;
    }

    /** F5.6: annotation only. Returns null when nothing owns the topic. */
    private OwnershipRegistry.Ownership ownershipFor(String topic) {
        try {
            return ownership == null ? null : ownership.forTopic(topic, catalog.isCustom(topic));
        } catch (RuntimeException exception) {
            return null;
        }
    }

    private JobMapper.Annotations annotations(Job job) {
        OwnershipRegistry.Ownership owner = ownershipFor(job.getTopic());
        return new JobMapper.Annotations(
                owner == null ? null : owner.site(),
                owner == null ? null : owner.owner(),
                owner == null ? 0 : owner.slaMinutes());
    }

    private boolean inScope(String topic, String scope, Set<String> topics) {
        if (topic == null || catalog.isHidden(topic)) {
            return false;
        }
        if (!topics.isEmpty() && !topics.contains(topic)) {
            return false;
        }
        return switch (scope) {
            case SCOPE_CUSTOM -> catalog.isCustom(topic);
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
        // SEC-13: search runs over the same redacted text the DTO returns. Matching the raw result
        // message would let a caller confirm a secret by searching for its prefix.
        text.append(job.getId()).append(' ')
                .append(job.getTopic()).append(' ')
                .append(catalog.label(job.getTopic())).append(' ')
                .append(job.getQueueName()).append(' ')
                .append(JobMapper.redactText(job.getResultMessage()));
        if (text.toString().toLowerCase(Locale.ROOT).contains(needle)) {
            return true;
        }
        Set<String> names = job.getPropertyNames();
        if (names != null) {
            Map<String, Object> properties = new LinkedHashMap<>();
            for (String name : names) {
                if (name != null) {
                    Object value = job.getProperty(name);
                    properties.put(name, value == null ? "" : JobMapper.format(value));
                }
            }
            Map<String, Object> redacted = JobMapper.redactProperties(properties,
                    settings.redactPropertyPatterns());
            redacted.forEach((name, value) -> text.append(' ').append(name).append(' ')
                    .append(JobMapper.redactText(String.valueOf(value))));
        }
        return text.toString().toLowerCase(Locale.ROOT).contains(needle);
    }

    /**
     * Sorts by the requested key, then by job id. The id tie-break is what makes the order
     * deterministic: without it two jobs created in the same millisecond could swap places between
     * two requests, and a keyset page would repeat or skip one.
     */
    private List<Observed> sort(List<Observed> jobs, JobQuery query) {
        String sort = query.sort().toLowerCase(Locale.ROOT);
        boolean ascending = "asc".equalsIgnoreCase(query.order());
        Comparator<Observed> comparator = (left, right) -> {
            int compared = compareKeys(sortKey(left, sort), sortKey(right, sort), sort, ascending);
            if (compared != 0) {
                return compared;
            }
            return compareIds(String.valueOf(left.job.getId()),
                    String.valueOf(right.job.getId()), ascending);
        };
        List<Observed> sorted = new ArrayList<>(jobs);
        sorted.sort(comparator);
        return sorted;
    }

    /** Tie-break id direction: ascending puts smaller ids first, descending puts larger ids first. */
    static int compareIds(String leftId, String rightId, boolean ascending) {
        int compared = String.valueOf(leftId).compareTo(String.valueOf(rightId));
        return ascending ? compared : -compared;
    }

    /**
     * The sort value of one row, as an opaque string. Numeric sorts encode the epoch millis;
     * topic encodes the lower-cased label.
     *
     * <p>{@code state} is the console's triage order: ACTIVE, then QUEUED, then every terminal
     * state in one group. Within each group the newest created job comes first, so the tail of the
     * list is a timeline rather than a second status grouping. The composite key is numeric, so it
     * keeps working as a keyset cursor without a second column.</p>
     */
    static String sortKey(Observed item, String sort) {
        return switch (sort) {
            case "duration" -> Long.toString(durationStatic(item.job));
            case KEY_TOPIC -> {
                String topic = item.job.getTopic();
                yield topic == null ? null : topic.toLowerCase(Locale.ROOT);
            }
            case "state" -> {
                long created = item.created == null ? 0L : item.created.toEpochMilli();
                yield Long.toString(stateRankStatic(item.state) * STATE_KEY_SCALE - created);
            }
            case "started" -> epoch(item.job.getProcessingStarted());
            case KEY_FINISHED -> epoch(item.job.getFinishedDate());
            default -> item.created == null ? null : Long.toString(item.created.toEpochMilli());
        };
    }

    private static String epoch(java.util.Calendar value) {
        return value == null ? null : Long.toString(value.getTimeInMillis());
    }

    public static int stateRankStatic(String state) {
        return switch (state) {
            case STATUS_ACTIVE -> 0;
            case STATUS_QUEUED -> 1;
            // Every terminal state shares one bucket; the created tie-break gives that bucket its
            // timeline. Splitting FAILED/STOPPED/SUCCEEDED into further ranks turned the tail of
            // the list into a status report instead of a recent-jobs feed.
            default -> 2;
        };
    }

    public static long durationStatic(Job job) {
        if (job.getProcessingStarted() == null) {
            return -1;
        }
        Instant start = job.getProcessingStarted().toInstant();
        Instant end = job.getFinishedDate() == null ? Instant.now() : job.getFinishedDate().toInstant();
        return Math.max(0, end.toEpochMilli() - start.toEpochMilli());
    }

    /** Ascending is the base order; nulls sort first in it, so descending puts them last. */
    public static int compareKeys(String left, String right, String sort, boolean ascending) {
        int result;
        if (left == null && right == null) {
            result = 0;
        } else if (left == null) {
            result = -1;
        } else if (right == null) {
            result = 1;
        } else if ("duration".equals(sort) || "state".equals(sort)
                || "created".equals(sort) || "started".equals(sort) || KEY_FINISHED.equals(sort)) {
            result = Long.compare(Long.parseLong(left), Long.parseLong(right));
        } else {
            result = left.compareTo(right);
        }
        return ascending ? result : -result;
    }

    /**
     * The first row strictly after the cursor. When the cursor's own row is still present we start
     * right after it; when it was deleted mid-paging we start after the last key that sorts before
     * it, which is the same position - that is why the cursor survives a mutation.
     */
    static int seek(List<Observed> sorted, CursorCodec.Decoded cursor, String sort) {
        boolean ascending = "asc".equalsIgnoreCase(cursor.order());
        String sortKey = sort.toLowerCase(Locale.ROOT);
        for (int index = 0; index < sorted.size(); index++) {
            Observed item = sorted.get(index);
            if (cursor.jobId().equals(item.job.getId())
                    && java.util.Objects.equals(cursor.key(), sortKey(item, sortKey))) {
                return index + 1;
            }
        }
        for (int index = 0; index < sorted.size(); index++) {
            Observed item = sorted.get(index);
            int compared = compareKeys(sortKey(item, sortKey), cursor.key(), sortKey, ascending);
            if (compared > 0) {
                return index;
            }
            if (compared == 0) {
                int byId = compareIds(String.valueOf(item.job.getId()), cursor.jobId(), ascending);
                if (byId > 0) {
                    return index;
                }
            }
        }
        return sorted.size();
    }

    /**
     * The topic filter list for this answer: everything configured, plus every topic that actually
     * appears in the rows.
     *
     * <p>Under {@code scope=all} the rows are platform jobs, so listing only the configured
     * catalogue left the filter claiming those rows could not be selected — you would pick
     * "platform" and still be offered the application's topics. Configuration order is kept, then
     * the observed extras in a stable order, so the dropdown does not reshuffle between polls.</p>
     */
    private List<JobDtos.Topic> topicsToOffer(String scope, Set<String> requestedTopics,
                                             List<Observed> observed,
                                             JobDtos.Capabilities capabilities,
                                             List<TopicStatistics> topicStats) {
        Map<String, JobDtos.Topic> byTopic = new LinkedHashMap<>();
        addConfiguredTopics(byTopic, scope, requestedTopics, capabilities);
        Set<String> extras = new TreeSet<>();
        addStatisticTopics(extras, scope, requestedTopics, capabilities, topicStats);
        addObservedTopics(extras, observed, capabilities);
        for (String topic : extras) {
            byTopic.computeIfAbsent(topic,
                    key -> new JobDtos.Topic(key, catalog.label(key)));
        }
        return new ArrayList<>(byTopic.values());
    }

    private void addConfiguredTopics(Map<String, JobDtos.Topic> byTopic, String scope,
            Set<String> requestedTopics, JobDtos.Capabilities capabilities) {
        // The configured catalogue is instance-wide; a scoped request is only offered what that
        // scope scans.
        for (JobDtos.Topic topic : catalog.topics()) {
            if (inScope(topic.topic(), scope, requestedTopics)
                    && visible(topic.topic(), capabilities)) {
                byTopic.put(topic.topic(), topic);
            }
        }
    }

    private void addStatisticTopics(Set<String> extras, String scope, Set<String> requestedTopics,
            JobDtos.Capabilities capabilities, List<TopicStatistics> statistics) {
        // Every topic the job manager knows about, narrowed to this scope: page-derived only would
        // hide a platform topic whose jobs happen to sit outside the current window.
        if (statistics == null) {
            return;
        }
        for (TopicStatistics item : statistics) {
            if (item != null && item.getTopic() != null
                    && inScope(item.getTopic(), scope, requestedTopics)
                    && visible(item.getTopic(), capabilities)) {
                extras.add(item.getTopic());
            }
        }
    }

    private List<TopicStatistics> topicStatisticsSnapshot() {
        Iterable<TopicStatistics> statistics = jobManager.getTopicStatistics();
        if (statistics == null) {
            return List.of();
        }
        List<TopicStatistics> snapshot = new ArrayList<>();
        for (TopicStatistics item : statistics) {
            if (item != null) {
                snapshot.add(item);
            }
        }
        return snapshot;
    }

    private static void addObservedTopics(Set<String> extras, List<Observed> observed,
            JobDtos.Capabilities capabilities) {
        for (Observed item : observed) {
            String topic = item.job.getTopic();
            if (topic != null && visible(topic, capabilities)) {
                extras.add(topic);
            }
        }
    }

    private Map<String, Map<String, String>> topicGroups(List<Observed> jobs,
                                                         JobDtos.Capabilities capabilities) {
        // The configured catalogue is shared by every caller but the caller's prefix scope is not:
        // only the topics this caller may see may be offered as filter groups.
        Map<String, String> custom = new TreeMap<>();
        catalog.customTopicMap().forEach((topic, label) -> {
            if (visible(topic, capabilities)) {
                custom.put(topic, label);
            }
        });
        Map<String, String> ootb = new TreeMap<>();
        Map<String, String> all = new TreeMap<>(custom);
        for (Observed item : jobs) {
            String topic = item.job.getTopic();
            if (topic == null || !visible(topic, capabilities)) {
                continue;
            }
            String label = catalog.label(topic);
            if (!catalog.isCustom(topic)) {
                ootb.put(topic, label);
            }
            all.put(topic, label);
        }
        return Map.of(SCOPE_CUSTOM, custom, "ootb", ootb, "all_system", all);
    }

    /** The configured topic catalogue narrowed to the topics this caller may see. */
    private List<JobDtos.Topic> visibleTopics(JobDtos.Capabilities capabilities) {
        List<JobDtos.Topic> visible = new ArrayList<>();
        for (JobDtos.Topic topic : catalog.topics()) {
            if (topic != null && visible(topic.topic(), capabilities)) {
                visible.add(topic);
            }
        }
        return visible;
    }

    private List<Map<String, Object>> topicStatistics(String scope, Set<String> topics,
                                                      JobDtos.Capabilities capabilities,
                                                      List<TopicStatistics> statistics) {
        List<Map<String, Object>> rows = new ArrayList<>();
        if (statistics == null) {
            return rows;
        }
        for (TopicStatistics item : statistics) {
            if (item == null || item.getTopic() == null
                    || !inScope(item.getTopic(), scope, topics)
                    || !visible(item.getTopic(), capabilities)) {
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put(KEY_TOPIC, item.getTopic());
            row.put("label", catalog.label(item.getTopic()));
            row.put(KEY_FINISHED, item.getNumberOfFinishedJobs());
            row.put(KEY_FAILED, item.getNumberOfFailedJobs());
            row.put(KEY_CANCELLED, item.getNumberOfCancelledJobs());
            row.put(KEY_AVG_PROC, item.getAverageProcessingTime());
            rows.add(row);
        }
        return rows;
    }

    private JobQuery normalize(JobQuery input, boolean export) {
        String requested = input.scope() == null ? "" : input.scope().trim();
        String scope = normalizeScope(requested);
        // Two different bounds, one clamp. A page is bounded by maxLimit so a screen-sized answer
        // cannot grow with the instance; an export is bounded by maxExportRows, which is what
        // docs/reference/api.md promises for list.csv and what the configuration describes. Clamping both to
        // maxLimit made maxExportRows unreachable and every CSV download one page long.
        int ceiling = export ? settings.maxExportRows() : settings.maxLimit();
        int limit = Math.clamp(input.limit(), 1, Math.max(1, ceiling));
        return new JobQuery(scope, input.topics(), input.states(), input.rawStates(), input.queue(),
                input.search(), input.from(), input.to(), limit, input.cursor(), input.sort(),
                input.order(), input.includeDetails(), input.group(), input.fingerprint());
    }

    private String normalizeScope(String scope) {
        if (scope == null || scope.isBlank()) {
            return settings.defaultScope();
        }
        if (scope.trim().toLowerCase(Locale.ROOT).startsWith("site:")) {
            // F5.6: the site filter is part of the scope string, resolved by the ownership
            // registry per job; it must survive normalization unchanged.
            return scope.trim();
        }
        return switch (scope.trim().toLowerCase(Locale.ROOT)) {
            case "ootb", "system" -> "ootb";
            case "all", "all_system" -> "all";
            default -> SCOPE_CUSTOM;
        };
    }

    private String cacheKey(JobQuery query, JobDtos.Capabilities capabilities) {
        return String.join("|",
                Long.toString(settings.revision()),
                capabilities.role(),
                // The mode is part of the answer: a response cached before the freeze would otherwise
                // keep offering actions the console now refuses.
                Boolean.toString(capabilities.writable()),
                // Topic scope changes which jobs this caller may act on, so two operators scoped to
                // different prefixes must never share an entry.
                String.valueOf(capabilities.topicPrefixes()),
                query.scope(),
                String.join(",", new TreeMap<>(toMap(query.topics())).keySet()),
                String.join(",", new TreeMap<>(toMap(query.states())).keySet()),
                String.join(",", new TreeMap<>(toMap(query.rawStates())).keySet()),
                String.valueOf(query.queue()),
                query.search(),
                String.valueOf(query.from()),
                String.valueOf(query.to()),
                Integer.toString(query.limit()),
                String.valueOf(query.cursor()),
                query.sort(),
                query.order(),
                Boolean.toString(query.includeDetails()),
                String.valueOf(query.group()),
                String.valueOf(query.fingerprint()));
    }

    private Map<String, String> toMap(Set<String> values) {
        Map<String, String> map = new HashMap<>();
        values.forEach(value -> map.put(value, value));
        return map;
    }

    private Map<String, Integer> emptySummary() {
        Map<String, Integer> summary = new LinkedHashMap<>();
        for (String key : List.of(KEY_TOTAL, KEY_ACTIVE, KEY_QUEUED, KEY_SUCCEEDED, KEY_FAILED, KEY_STOPPED)) {
            summary.put(key, 0);
        }
        return summary;
    }

    /** The per-state tally of an already-filtered list. */
    private Map<String, Integer> summarize(List<Observed> jobs) {
        Map<String, Integer> summary = emptySummary();
        for (Observed item : jobs) {
            summary.merge(KEY_TOTAL, 1, Integer::sum);
            increment(summary, item.state);
        }
        return summary;
    }

    /** The rows one scan returns, plus what the scan observed about its own window. */
    private record Scan(List<Observed> rows, Set<String> warnings, boolean truncated, boolean failed,
                        int attempts, int successes, int windowSize) {
    }

    /** One scope list: a single null KEY_TOPIC means scan every topic. */
    private static List<String> scopes(boolean scanAllTopics, List<String> scanTopics) {
        return scanAllTopics ? java.util.Collections.singletonList(null) : scanTopics;
    }

    /**
     * One pass over the topic x query-type grid, de-duplicated by job id and narrowed by the
     * query's own scope, time and search filters.
     *
     * <p>The list request and the facet pass count the same rows the same way; they differ only in
     * which query types they ask for. Two copies of this loop let the two definitions of "a job in
     * this window" drift, which is exactly what the KPI chips and the table must not do.</p>
     *
     * @param limit the per-query row cap; reaching it means the window is truncated
     */
    private Scan scan(JobQuery query, String scope, List<JobManager.QueryType> types,
                      List<String> scopes, int limit, JobDtos.Capabilities capabilities) {
        ScanState state = new ScanState();
        for (String topic : scopes) {
            for (JobManager.QueryType type : types) {
                scanOne(query, scope, topic, type, limit, capabilities, state);
            }
        }
        return new Scan(state.rows, state.warnings, state.truncated, state.failed, state.attempts,
                state.successes, state.seen.size());
    }

    private void scanOne(JobQuery query, String scope, String topic, JobManager.QueryType type,
            int limit, JobDtos.Capabilities capabilities, ScanState state) {
        state.attempts++;
        try {
            Collection<Job> jobs = find(type, topic, limit);
            if (jobs != null) {
                if (jobs.size() >= limit) {
                    state.truncated = true;
                    state.warnings.add("The " + type.name().toLowerCase(Locale.ROOT)
                            + " window for " + (topic == null ? "all topics" : catalog.label(topic))
                            + " reached the " + (limit - 1)
                            + " job limit; narrow the filters to see the rest.");
                }
                collect(jobs, query, scope, state.seen, state.rows, capabilities);
            }
            state.successes++;
        } catch (RuntimeException exception) {
            LOG.debug("Job query failed for topic {} and type {}", topic, type, exception);
            state.failed = true;
            state.warnings.add("Unable to load " + type.name().toLowerCase(Locale.ROOT) + " jobs"
                    + (topic == null ? "" : " for " + catalog.label(topic)) + ".");
        }
    }

    private static final class ScanState {
        private final List<Observed> rows = new ArrayList<>();
        private final Set<String> warnings = new LinkedHashSet<>();
        private final Set<String> seen = new HashSet<>();
        private int attempts;
        private int successes;
        private boolean truncated;
        private boolean failed;
    }

    /** Adds the rows from one query result that belong to this window, ignoring repeats. */
    private void collect(Collection<Job> jobs, JobQuery query, String scope, Set<String> seen,
                         List<Observed> rows, JobDtos.Capabilities capabilities) {
        for (Job job : jobs) {
            if (job == null || job.getId() == null || !seen.add(job.getId())) {
                continue;
            }
            String state = JobMapper.state(job);
            Instant created = job.getCreated() == null ? null : job.getCreated().toInstant();
            if (accept(job, query, scope, capabilities) && inTime(created, query)
                    && matchesSearch(job, query.search())) {
                rows.add(new Observed(job, state, created));
            }
        }
    }

    /**
     * Per-state counts for the KPI chips: the same window, counted without the state filter.
     *
     * <p>Only worth running when a state filter is applied. The ordinary scan is narrowed to the
     * query types that filter implies ({@link #queryTypes}), so the rows it returns cannot answer
     * "how many would Succeeded show" - that needs a pass over the types the filter excluded. With
     * no state filter the summary already is the facet set, and the caller reuses it.</p>
     *
     * <p>The counts are a snapshot from the same instance at the same moment as the rows, so a chip
     * and its row set can differ by jobs that arrived between the two scans. That is the same
     * eventual consistency the list itself has.</p>
     */
    private Map<String, Integer> facetCountsCached(JobQuery query, String scope,
                                                   List<String> scanTopics,
                                                   boolean scanAllTopics, int perQuery,
                                                   JobDtos.Capabilities capabilities) {
        boolean cacheEnabled = settings.queryCacheSeconds() > 0;
        String key = facetCacheKey(query, capabilities, perQuery);
        long now = System.currentTimeMillis();
        long ttl = Math.max(FACET_CACHE_MIN_MS, settings.queryCacheSeconds() * 1000L);
        if (cacheEnabled) {
            FacetCached cached = facetCache.get(key);
            if (cached != null && now - cached.at() < ttl) {
                return cached.counts();
            }
        }
        Map<String, Integer> counts = facetCounts(query, scope, scanTopics, scanAllTopics,
                perQuery, capabilities);
        if (cacheEnabled) {
            facetCache.put(key, new FacetCached(now, counts));
        }
        return counts;
    }

    private String facetCacheKey(JobQuery query, JobDtos.Capabilities capabilities, int perQuery) {
        return String.join("|",
                Long.toString(settings.revision()),
                String.valueOf(capabilities == null ? null : capabilities.topicPrefixes()),
                query.scope(),
                String.join(",", new TreeMap<>(toMap(query.topics())).keySet()),
                String.valueOf(query.queue()),
                String.valueOf(query.search()),
                String.valueOf(query.from()),
                String.valueOf(query.to()),
                Integer.toString(perQuery));
    }

    private Map<String, Integer> facetCounts(JobQuery query, String scope, List<String> scanTopics,
                                             boolean scanAllTopics, int perQuery,
                                             JobDtos.Capabilities capabilities) {
        Scan scan = scan(query, scope,
                List.of(JobManager.QueryType.ALL, JobManager.QueryType.HISTORY),
                scopes(scanAllTopics, scanTopics), perQuery + 1, capabilities);
        // A failed facet pass must not fail the list: the chips show what this pass counted, and
        // the rows are already authoritative.
        return summarize(scan.rows());
    }

    private void increment(Map<String, Integer> summary, String state) {
        String key = switch (state) {
            case STATUS_ACTIVE -> KEY_ACTIVE;
            case STATUS_QUEUED -> KEY_QUEUED;
            case STATUS_SUCCEEDED -> KEY_SUCCEEDED;
            case STATUS_FAILED -> KEY_FAILED;
            case STATUS_STOPPED -> KEY_STOPPED;
            default -> null;
        };
        if (key != null) {
            summary.merge(key, 1, Integer::sum);
        }
    }

    private static boolean visible(String topic, JobDtos.Capabilities capabilities) {
        return TopicPolicy.allows(capabilities == null ? List.of() : capabilities.topicPrefixes(),
                topic);
    }

    private String instanceId() {
        return InstanceId.stamp(slingSettings);
    }

    private record Observed(Job job, String state, Instant created) {
    }
}

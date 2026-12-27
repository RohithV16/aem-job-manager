package io.github.rohithv16.aem.jobmanager.service.impl;

import io.github.rohithv16.aem.jobmanager.service.QueueHealthService;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.apache.sling.event.jobs.Job;
import org.apache.sling.event.jobs.JobManager;
import org.apache.sling.event.jobs.Queue;
import org.apache.sling.event.jobs.QueueConfiguration;
import org.apache.sling.event.jobs.Statistics;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.List;
import java.util.Map;

/**
 * OSGi implementation of {@link QueueHealthService}: a bounded per-queue sample taken on demand
 * when the cache is missing or stale, plus the SLO, rate, ETA and stall readings computed from it.
 */
@Component(service = QueueHealthService.class, immediate = true)
public class QueueHealthServiceImpl implements QueueHealthService {

    private static final Logger LOG = LoggerFactory.getLogger(QueueHealthServiceImpl.class);

    private static final int WINDOW_MINUTES = 60;
    private static final String STATUS_UNKNOWN = "UNKNOWN";
    private static final JobManager.QueryType[] SAMPLE_TYPES = {
            JobManager.QueryType.QUEUED, JobManager.QueryType.ACTIVE
    };

    @Reference
    private JobManager jobManager;

    @Reference
    private JobManagerSettings settings;

    /** Queue state history, keyed by queue name. */
    private final Map<String, QueueState> states = new LinkedHashMap<>();
    private final AtomicReference<CachedSample> cached = new AtomicReference<>();
    private volatile long lastSampleDurationMs;

    /** Board and the timestamp it was sampled at, published as one immutable snapshot. */
    private record CachedSample(Board board, long at) {
    }

    /** One queue's fixed-size history: 60 one-minute buckets of samples and breaches. */
    private static final class QueueState {
        final long[] sampleBuckets = new long[WINDOW_MINUTES];
        final long[] breachBuckets = new long[WINDOW_MINUTES];
        long lastMinuteEpoch = Long.MIN_VALUE;
        long lastTick;
        long previousFinished = -1;
        long previousDepth = -1;
        long lastCompletionAt;
    }

    private final Object refreshLock = new Object();

    // --- sampling -------------------------------------------------------------------------------

    public void sample() {
        synchronized (refreshLock) {
            sampleLocked();
        }
    }

    private void sampleLocked() {
        long startedAt = now();
        long sloMs = sloMs();
        Iterable<Queue> queues;
        try {
            queues = jobManager.getQueues();
        } catch (RuntimeException exception) {
            LOG.debug("Unable to enumerate queues", exception);
            cached.set(new CachedSample(unknown("The JobManager could not enumerate queues: "
                    + exception.getClass().getSimpleName(), sloMs), startedAt));
            return;
        }
        if (queues == null) {
            cached.set(new CachedSample(
                    unknown("The JobManager reported no queue collection.", sloMs), startedAt));
            return;
        }
        List<QueueRow> rows = new ArrayList<>();
        // One sample pass shares topic query results across queues: the same topic configured on two
        // queues must not hit findJobs twice.
        Map<String, Collection<Job>> sampleCache = new HashMap<>();
        boolean truncated = collectRows(queues, startedAt, sloMs, rows, sampleCache);
        rows.sort(Comparator
                .comparing((QueueRow row) -> !row.stalled())
                .thenComparing(row -> row.drainEtaSeconds() == null ? Long.MAX_VALUE
                        : -row.drainEtaSeconds()));
        String sloState = "NO_DATA";
        for (QueueRow row : rows) {
            sloState = worse(sloState, row.slo().state());
        }
        long duration = Math.max(0L, now() - startedAt);
        lastSampleDurationMs = duration;
        cached.set(new CachedSample(new Board(Instant.now().toString(), sloState, sloMs,
                SAMPLE_PER_TOPIC, truncated, List.copyOf(rows), List.of(), false, 0L,
                staleAfterMs(), duration), startedAt));
    }

    private boolean collectRows(Iterable<Queue> queues, long startedAt, long sloMs,
            List<QueueRow> rows, Map<String, Collection<Job>> sampleCache) {
        boolean truncated = false;
        List<Queue> snapshot = new ArrayList<>();
        for (Queue queue : queues) {
            if (queue != null && queue.getName() != null) {
                snapshot.add(queue);
            }
        }
        for (Queue queue : snapshot) {
            QueueState state;
            synchronized (states) {
                state = states.get(queue.getName());
                if (state == null) {
                    if (states.size() >= MAX_QUEUES) {
                        truncated = true;
                        continue;
                    }
                    state = new QueueState();
                    states.put(queue.getName(), state);
                }
            }
            try {
                rows.add(row(queue, state, startedAt, sloMs, sampleCache));
            } catch (RuntimeException exception) {
                LOG.debug("Unable to describe queue {}", queue.getName(), exception);
            }
        }
        return truncated;
    }

    private Board unknown(String note, long sloMs) {
        return new Board(Instant.now().toString(), STATUS_UNKNOWN, sloMs, SAMPLE_PER_TOPIC, true,
                List.of(), List.of(note), true, -1L, staleAfterMs(), lastSampleDurationMs);
    }

    @Override
    public Board board() {
        CachedSample snapshot = cached.get();
        long staleAfter = staleAfterMs();
        long now = now();
        if (snapshot == null || now - snapshot.at() > staleAfter) {
            synchronized (refreshLock) {
                snapshot = cached.get();
                now = now();
                if (snapshot == null || now - snapshot.at() > staleAfter) {
                    sampleLocked();
                    snapshot = cached.get();
                    now = now();
                }
            }
        }
        Board current = snapshot == null ? null : snapshot.board();
        if (current == null) {
            return unknown("The queue board has not been sampled yet.", sloMs());
        }
        if (current.stale()) {
            return current;
        }
        long age = Math.max(0L, now - snapshot.at());
        boolean stale = age > staleAfter;
        return new Board(current.generatedAt(), current.sloState(), current.sloMs(),
                current.sampleLimitPerTopic(), current.truncated(), current.queues(),
                current.notes(), stale, age, staleAfter, current.sampleDurationMs());
    }

    private long staleAfterMs() {
        int configured;
        try {
            configured = settings.queueBoardStaleAfterSeconds();
        } catch (RuntimeException exception) {
            configured = 180;
        }
        return Math.clamp(configured, 30, 86_400) * 1000L;
    }

    private QueueRow row(Queue queue, QueueState state, long now, long sloMs,
            Map<String, Collection<Job>> sampleCache) {
        QueueFacts facts = readFacts(queue);
        Rates rates = facts.statsRead ? rates(state, facts, now) : new Rates();
        long previousTick = state.lastTick;
        if (facts.statsRead) {
            updateState(state, facts, now);
        }

        List<String> sampleTopics = new ArrayList<>(facts.topics);
        sampleTopics.remove("*");
        boolean idle = facts.depth == 0 && facts.active == 0;
        long[] waits = idle ? new long[0]
                : sampleWaits(queue.getName(), facts.allTopics ? List.of() : sampleTopics, now,
                        sampleCache);
        Long waitP50 = QueueHealthService.percentile(waits, 50);
        // A "p95" computed from one observation is that observation, not a percentile.
        Long waitP95 = waits.length < MIN_SAMPLES ? null : QueueHealthService.percentile(waits, 95);
        Long oldest = waits.length == 0 ? null : max(waits);

        DrainEta eta = drainEta(facts, rates.completionPerMin);
        // Stalled: work waiting and nothing completed since the previous sample. The first sample
        // cannot decide (no previous observation) and says so instead of guessing.
        String stallDetail = stallDetail(facts, rates.completionPerMin, now, previousTick,
                state.lastCompletionAt);
        Slo slo = slo(state, waits, now, sloMs);
        boolean sampled = waits.length > 0 || !facts.topics.isEmpty();
        List<String> topicsCopy = new ArrayList<>(facts.topics);
        if (facts.topicsTruncated) {
            topicsCopy.add("…");
        }
        return new QueueRow(queue.getName(), facts.depth, facts.active, List.copyOf(topicsCopy),
                facts.suspended, rates.arrivalPerMin, rates.completionPerMin, waitP50, waitP95,
                oldest, facts.serviceAvg, eta.seconds, eta.capped, stallDetail != null,
                stallDetail, facts.maxParallel, slo, sampled);
    }

    private QueueFacts readFacts(Queue queue) {
        QueueFacts facts = new QueueFacts();
        try {
            facts.suspended = queue.isSuspended();
            Statistics statistics = queue.getStatistics();
            if (statistics != null) {
                facts.depth = statistics.getNumberOfQueuedJobs();
                facts.active = statistics.getNumberOfActiveJobs();
                facts.finished = statistics.getNumberOfFinishedJobs();
                facts.serviceAvg = statistics.getAverageProcessingTime();
                facts.statsRead = true;
            }
            QueueConfiguration configuration = queue.getConfiguration();
            if (configuration != null) {
                facts.maxParallel = configuration.getMaxParallel();
                collectTopics(configuration.getTopics(), facts);
            }
        } catch (RuntimeException exception) {
            LOG.debug("Unable to read queue statistics for {}", queue.getName(), exception);
        }
        return facts;
    }

    private static void collectTopics(String[] configured, QueueFacts facts) {
        if (configured == null) {
            return;
        }
        for (String topic : configured) {
            if (topic == null || topic.isBlank()) {
                continue;
            }
            String trimmed = topic.trim();
            if (isWildcardTopic(trimmed)) {
                // Sling queue topics accept "*", a trailing "*" (subpackages) or a trailing "."
                // (package). findJobs compares topics literally, so query all topics instead and
                // let the queue-name filter keep only this queue's jobs.
                facts.allTopics = true;
                if (facts.topics.size() < TOPICS_PER_QUEUE) {
                    facts.topics.add("*".equals(trimmed) ? "*" : trimmed);
                } else {
                    facts.topicsTruncated = true;
                }
            } else if (facts.topics.size() < TOPICS_PER_QUEUE) {
                facts.topics.add(topic);
            } else {
                facts.topicsTruncated = true;
            }
        }
    }

    private static boolean isWildcardTopic(String topic) {
        return "*".equals(topic) || topic.endsWith("*") || topic.endsWith(".");
    }

    private static Rates rates(QueueState state, QueueFacts facts, long now) {
        Rates rates = new Rates();
        if (state.lastTick > 0 && now > state.lastTick && state.previousFinished >= 0
                && facts.finished >= state.previousFinished) {
            double minutes = (now - state.lastTick) / 60_000.0d;
            if (minutes > 0) {
                double completion = (facts.finished - state.previousFinished) / minutes;
                rates.completionPerMin = completion;
                if (state.previousDepth >= 0) {
                    // Flow balance: arrivals = completions + change in waiting depth.
                    rates.arrivalPerMin = Math.max(0d,
                            completion + (facts.depth - state.previousDepth) / minutes);
                }
            }
        }
        return rates;
    }

    private static void updateState(QueueState state, QueueFacts facts, long now) {
        if (state.previousFinished >= 0 && facts.finished > state.previousFinished) {
            state.lastCompletionAt = now;
        }
        state.previousFinished = facts.finished;
        state.previousDepth = facts.depth;
        state.lastTick = now;
    }

    private static DrainEta drainEta(QueueFacts facts, Double completionPerMin) {
        DrainEta eta = new DrainEta();
        if (facts.depth > 0 && completionPerMin != null && completionPerMin > 0) {
            long raw = Math.round(facts.depth / (completionPerMin / 60.0d));
            if (raw > MAX_DRAIN_ETA_SECONDS) {
                eta.seconds = MAX_DRAIN_ETA_SECONDS;
                eta.capped = true;
            } else {
                eta.seconds = raw;
            }
        }
        return eta;
    }

    private static String stallDetail(QueueFacts facts, Double completionPerMin, long now,
            long previousTick, long lastCompletionAt) {
        if (facts.depth > 0 && completionPerMin != null && completionPerMin <= 0) {
            String detail = facts.depth + " job(s) waiting and no completion since the previous sample "
                    + "(" + Math.max(1, Math.round((now - previousTick) / 1000.0d)) + " s ago)";
            if (lastCompletionAt > 0) {
                detail += "; last observed completion "
                        + Math.round((now - lastCompletionAt) / 60_000.0d) + " min ago";
            }
            return detail + ".";
        }
        return null;
    }

    private static final class QueueFacts {
        private long depth;
        private long active;
        private long finished;
        private long serviceAvg;
        private boolean suspended;
        private int maxParallel;
        private boolean statsRead;
        private boolean topicsTruncated;
        private boolean allTopics;
        private final List<String> topics = new ArrayList<>();
    }

    private static final class Rates {
        private Double completionPerMin;
        private Double arrivalPerMin;
    }

    private static final class DrainEta {
        private Long seconds;
        private boolean capped;
    }

    /** Samples waiting jobs. Only timestamps are read; no properties are touched. */
    private long[] sampleWaits(String queueName, List<String> topics, long now,
            Map<String, Collection<Job>> sampleCache) {
        List<Long> waits = new ArrayList<>();
        if (topics.isEmpty()) {
            // The default queue has no explicit topic list. Querying with a null topic is the
            // bounded "all topics" form; the results are then filtered to this queue by name.
            for (JobManager.QueryType type : SAMPLE_TYPES) {
                sampleDefaultQueue(waits, type, now, queueName, sampleCache);
            }
            return toArray(waits);
        }
        for (String topic : topics) {
            if (waits.size() >= SAMPLE_PER_TOPIC * TOPICS_PER_QUEUE) {
                break;
            }
            for (JobManager.QueryType type : SAMPLE_TYPES) {
                sampleTopic(waits, type, topic, now, queueName, sampleCache);
            }
        }
        return toArray(waits);
    }

    private Collection<Job> cachedJobs(Map<String, Collection<Job>> sampleCache,
            JobManager.QueryType type, String topic) {
        String key = type.name() + "|" + (topic == null ? "*" : topic);
        Collection<Job> cached = sampleCache.get(key);
        if (cached != null) {
            return cached;
        }
        Collection<Job> jobs;
        try {
            jobs = jobManager.findJobs(type, topic, SAMPLE_PER_TOPIC, (Map<String, Object>[]) null);
        } catch (RuntimeException exception) {
            LOG.debug("Unable to sample {} jobs for topic {}", type, topic, exception);
            jobs = List.of();
        }
        if (jobs == null) {
            jobs = List.of();
        }
        sampleCache.put(key, jobs);
        return jobs;
    }

    private void sampleDefaultQueue(List<Long> waits, JobManager.QueryType type, long now,
            String queueName, Map<String, Collection<Job>> sampleCache) {
        for (Job job : cachedJobs(sampleCache, type, null)) {
            if (job != null && queueName.equals(job.getQueueName())) {
                addWait(waits, job, now);
            }
        }
    }

    private void sampleTopic(List<Long> waits, JobManager.QueryType type, String topic, long now,
            String queueName, Map<String, Collection<Job>> sampleCache) {
        for (Job job : cachedJobs(sampleCache, type, topic)) {
            // A shared topic appears in more than one queue: only this queue's jobs contribute.
            if (job != null && queueName.equals(job.getQueueName())) {
                addWait(waits, job, now);
            }
        }
    }

    /** Only timestamps are read: no properties, no payloads. */
    private static void addWait(List<Long> waits, Job job, long now) {
        if (job == null) {
            return;
        }
        long created = job.getCreated() == null ? 0 : job.getCreated().getTimeInMillis();
        if (created <= 0) {
            return;
        }
        java.util.Calendar started = job.getProcessingStarted();
        long wait = (started == null ? now : started.getTimeInMillis()) - created;
        if (wait >= 0) {
            waits.add(wait);
        }
    }

    private static long[] toArray(List<Long> waits) {
        long[] values = new long[waits.size()];
        for (int i = 0; i < values.length; i++) {
            values[i] = waits.get(i);
        }
        return values;
    }

    private Slo slo(QueueState state, long[] waits, long now, long sloMs) {
        long minuteEpoch = Math.floorDiv(now, 60_000L);
        int minute = (int) Math.floorMod(minuteEpoch, (long) WINDOW_MINUTES);
        if (state.lastMinuteEpoch != minuteEpoch) {
            long firstToClear = state.lastMinuteEpoch == Long.MIN_VALUE
                    ? minuteEpoch : state.lastMinuteEpoch + 1;
            long from = Math.max(firstToClear, minuteEpoch - WINDOW_MINUTES + 1);
            for (long m = from; m <= minuteEpoch; m++) {
                int slot = (int) Math.floorMod(m, (long) WINDOW_MINUTES);
                state.sampleBuckets[slot] = 0;
                state.breachBuckets[slot] = 0;
            }
            state.lastMinuteEpoch = minuteEpoch;
        }
        long breaches = 0;
        for (long wait : waits) {
            if (wait > sloMs) {
                breaches++;
            }
        }
        state.sampleBuckets[minute] += waits.length;
        state.breachBuckets[minute] += breaches;

        long samples = 0;
        long breachTotal = 0;
        long samples5 = 0;
        long breaches5 = 0;
        for (int i = 0; i < WINDOW_MINUTES; i++) {
            samples += state.sampleBuckets[i];
            breachTotal += state.breachBuckets[i];
        }
        for (int offset = 0; offset < 5; offset++) {
            int index = Math.floorMod(minute - offset, WINDOW_MINUTES);
            samples5 += state.sampleBuckets[index];
            breaches5 += state.breachBuckets[index];
        }
        // No waiting jobs now is NO_DATA, even if older buckets hold samples: the current state of
        // the queue is unknown, not proven good.
        String status;
        if (waits.length == 0) {
            status = "NO_DATA";
        } else if (breaches == 0) {
            status = "PASS";
        } else {
            status = "BREACH";
        }
        // Below MIN_SAMPLES the "share" is one job, not a rate. Report null, not 1.0 or 0.0.
        Double burn5 = samples5 < MIN_SAMPLES ? null : (double) breaches5 / samples5;
        Double burn60 = samples < MIN_SAMPLES ? null : (double) breachTotal / samples;
        return new Slo(sloMs, status, waits.length, breaches, burn5, burn60, samples5, samples);
    }

    // --- health ---------------------------------------------------------------------------------

    @Override
    public List<Map<String, String>> healthRows() {
        return healthRows(board());
    }

    @Override
    public List<Map<String, String>> healthRows(Board current) {
        if (current == null) {
            return List.of();
        }
        List<Map<String, String>> rows = new ArrayList<>();
        for (QueueRow row : current.queues()) {
            Long oldest = row.oldestWaitMs();
            if (oldest != null && oldest > current.sloMs()) {
                Map<String, String> value = new LinkedHashMap<>();
                value.put("id", "queue-" + row.name());
                value.put("queue", row.name());
                value.put("status", "WARN");
                value.put("detail", "The oldest waiting job in queue '" + row.name() + "' has waited "
                        + Math.round(oldest / 60_000.0d) + " min (SLO "
                        + Math.round(current.sloMs() / 60_000.0d) + " min); depth " + row.depth() + ".");
                value.put("fix", "Check the consumers for this queue: a stopped bundle, a suspended "
                        + "queue or a pinned target instance all look like this.");
                rows.add(value);
            }
        }
        return rows;
    }

    @Override
    public long sloMs() {
        long configured;
        try {
            configured = settings.queueWaitSloMs();
        } catch (RuntimeException exception) {
            configured = 300_000L;
        }
        return Math.clamp(configured, 1_000L, 86_400_000L);
    }

    @Override
    public boolean stalledAny() {
        for (QueueRow row : board().queues()) {
            if (row.stalled()) {
                return true;
            }
        }
        return false;
    }

    @Override
    public long now() {
        return System.currentTimeMillis();
    }

    private static long max(long[] values) {
        long max = 0;
        for (long value : values) {
            max = Math.max(max, value);
        }
        return max;
    }

    private static String worse(String left, String right) {
        return rank(right) > rank(left) ? right : left;
    }

    private static int rank(String status) {
        return switch (status) {
            case "BREACH" -> 4;
            case STATUS_UNKNOWN -> 3;
            case "PASS" -> 2;
            default -> 1; // NO_DATA
        };
    }
}

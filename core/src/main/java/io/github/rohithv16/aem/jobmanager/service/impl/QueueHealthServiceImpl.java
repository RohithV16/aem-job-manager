package io.github.rohithv16.aem.jobmanager.service.impl;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.service.ConsoleMetrics;
import io.github.rohithv16.aem.jobmanager.service.QueueHealthService;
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
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * OSGi implementation of {@link QueueHealthService}: a bounded per-queue sampler plus the SLO,
 * rate, ETA and stall readings computed from the last sampler snapshot.
 */
@Component(service = QueueHealthService.class, immediate = true)
public class QueueHealthServiceImpl implements QueueHealthService {

    private static final Logger LOG = LoggerFactory.getLogger(QueueHealthServiceImpl.class);

    private static final int WINDOW_MINUTES = 60;

    @Reference
    private JobManager jobManager;

    @Reference
    private JobManagerSettings settings;

    @Reference
    private ConsoleMetrics metrics;

    private final Map<String, QueueState> states = new LinkedHashMap<>();
    private volatile Board cached;
    private volatile long cachedAt;
    private volatile long lastSampleDurationMs;

    /** One queue's fixed-size history: 60 one-minute buckets of samples and breaches. */
    private static final class QueueState {
        final long[] sampleBuckets = new long[WINDOW_MINUTES];
        final long[] breachBuckets = new long[WINDOW_MINUTES];
        int minuteSlot = -1;
        long lastTick;
        long previousFinished = -1;
        long previousDepth = -1;
        long lastCompletionAt;
    }

    // --- sampling -------------------------------------------------------------------------------

    @Override
    public synchronized void sample() {
        long startedAt = now();
        long sloMs = sloMs();
        List<QueueRow> rows = new ArrayList<>();
        boolean truncated = false;
        Iterable<Queue> queues;
        try {
            queues = jobManager.getQueues();
        } catch (RuntimeException exception) {
            LOG.debug("Unable to enumerate queues", exception);
            cached = unknown("The JobManager could not enumerate queues: "
                    + exception.getClass().getSimpleName(), sloMs);
            cachedAt = startedAt;
            return;
        }
        if (queues == null) {
            cached = unknown("The JobManager reported no queue collection.", sloMs);
            cachedAt = startedAt;
            return;
        }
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
                rows.add(row(queue, state, startedAt, sloMs));
            } catch (RuntimeException exception) {
                LOG.debug("Unable to describe queue {}", queue.getName(), exception);
            }
        }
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
        cached = new Board(Instant.now().toString(), sloState, sloMs, SAMPLE_PER_TOPIC,
                truncated, List.copyOf(rows), List.of(), false, 0L, staleAfterMs(), duration);
        cachedAt = startedAt;
    }

    private Board unknown(String note, long sloMs) {
        return new Board(Instant.now().toString(), "UNKNOWN", sloMs, SAMPLE_PER_TOPIC, true,
                List.of(), List.of(note), true, -1L, staleAfterMs(), lastSampleDurationMs);
    }

    @Override
    public Board board() {
        Board current = cached;
        long staleAfter = staleAfterMs();
        if (current == null) {
            return new Board(Instant.now().toString(), "UNKNOWN", sloMs(), SAMPLE_PER_TOPIC, true,
                    List.of(), List.of("The queue board has not been sampled yet; sampling runs on "
                            + "the metrics tick (" + metricsIntervalSeconds() + " s)."),
                    true, -1L, staleAfter, 0L);
        }
        long age = Math.max(0L, now() - cachedAt);
        boolean stale = age > staleAfter;
        if (!stale && !current.stale()) {
            return current;
        }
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
        return Math.max(30, configured) * 1000L;
    }

    private int metricsIntervalSeconds() {
        try {
            return Math.max(1, settings.metricsIntervalSeconds());
        } catch (RuntimeException exception) {
            return 60;
        }
    }

    private QueueRow row(Queue queue, QueueState state, long now, long sloMs) {
        long depth = 0;
        long active = 0;
        long finished = 0;
        long serviceAvg = 0;
        boolean suspended = false;
        int maxParallel = 0;
        boolean topicsTruncated = false;
        boolean allTopics = false;
        List<String> topics = new ArrayList<>();
        try {
            suspended = queue.isSuspended();
            Statistics statistics = queue.getStatistics();
            if (statistics != null) {
                depth = statistics.getNumberOfQueuedJobs();
                active = statistics.getNumberOfActiveJobs();
                finished = statistics.getNumberOfFinishedJobs();
                serviceAvg = statistics.getAverageProcessingTime();
            }
            QueueConfiguration configuration = queue.getConfiguration();
            if (configuration != null) {
                maxParallel = configuration.getMaxParallel();
                String[] configured = configuration.getTopics();
                if (configured != null) {
                    for (String topic : configured) {
                        if (topic == null || topic.isBlank()) {
                            continue;
                        }
                        if ("*".equals(topic.trim())) {
                            // Sling's default queue subscribes with "*"; there is no topic to query.
                            allTopics = true;
                            topics.add("*");
                            continue;
                        }
                        if (topics.size() < TOPICS_PER_QUEUE) {
                            topics.add(topic);
                        } else {
                            topicsTruncated = true;
                        }
                    }
                }
            }
        } catch (RuntimeException exception) {
            LOG.debug("Unable to read queue statistics for {}", queue.getName(), exception);
        }

        List<String> sampleTopics = new ArrayList<>(topics);
        sampleTopics.remove("*");
        long[] waits = sampleWaits(queue.getName(), allTopics ? List.of() : sampleTopics, now);
        Long waitP50 = QueueHealthService.percentile(waits, 50);
        // P6-09: a "p95" computed from one observation is that observation, not a percentile.
        Long waitP95 = waits.length < MIN_SAMPLES ? null : QueueHealthService.percentile(waits, 95);
        Long oldest = waits.length == 0 ? null : max(waits);

        // Rates need two observations; the first sample reports null rather than an invented zero.
        Double completionPerMin = null;
        Double arrivalPerMin = null;
        if (state.lastTick > 0 && now > state.lastTick && state.previousFinished >= 0
                && finished >= state.previousFinished) {
            double minutes = (now - state.lastTick) / 60_000.0d;
            if (minutes > 0) {
                double completion = (finished - state.previousFinished) / minutes;
                completionPerMin = completion;
                if (state.previousDepth >= 0) {
                    // Flow balance: arrivals = completions + change in waiting depth.
                    arrivalPerMin = Math.max(0d, completion + (depth - state.previousDepth) / minutes);
                }
            }
        }
        if (state.previousFinished >= 0 && finished > state.previousFinished) {
            state.lastCompletionAt = now;
        }
        state.previousFinished = finished;
        state.previousDepth = depth;
        long previousTick = state.lastTick;
        state.lastTick = now;

        Long drainEta = null;
        boolean drainEtaCapped = false;
        if (depth > 0 && completionPerMin != null && completionPerMin > 0) {
            long raw = Math.round(depth / (completionPerMin / 60.0d));
            if (raw > MAX_DRAIN_ETA_SECONDS) {
                drainEta = MAX_DRAIN_ETA_SECONDS;
                drainEtaCapped = true;
            } else {
                drainEta = raw;
            }
        }

        // Stalled: work waiting and nothing completed since the previous sample. The first sample
        // cannot decide (no previous observation) and says so instead of guessing.
        boolean stalled = false;
        String stallDetail = null;
        if (depth > 0 && completionPerMin != null && completionPerMin <= 0) {
            stalled = true;
            stallDetail = depth + " job(s) waiting and no completion since the previous sample "
                    + "(" + Math.max(1, Math.round((now - previousTick) / 1000.0d)) + " s ago)"
                    + (state.lastCompletionAt > 0
                    ? "; last observed completion " + Math.round((now - state.lastCompletionAt) / 60_000.0d)
                    + " min ago" : "") + ".";
        }

        Slo slo = slo(state, waits, now, sloMs);
        metrics.add(ConsoleMetrics.Named.QUEUE_SAMPLE_JOBS, waits.length);
        boolean sampled = waits.length > 0 || !topics.isEmpty();
        List<String> topicsCopy = new ArrayList<>(topics);
        if (topicsTruncated) {
            topicsCopy.add("…");
        }
        return new QueueRow(queue.getName(), depth, active, List.copyOf(topicsCopy), suspended,
                arrivalPerMin, completionPerMin, waitP50, waitP95, oldest, serviceAvg, drainEta,
                drainEtaCapped, stalled, stallDetail, maxParallel, slo, sampled);
    }

    /** Samples waiting jobs. Only timestamps are read; no properties are touched. */
    private long[] sampleWaits(String queueName, List<String> topics, long now) {
        List<Long> waits = new ArrayList<>();
        if (topics.isEmpty()) {
            // The default queue has no explicit topic list. Querying with a null topic is the
            // bounded "all topics" form; the results are then filtered to this queue by name.
            for (JobManager.QueryType type : new JobManager.QueryType[] {
                    JobManager.QueryType.QUEUED, JobManager.QueryType.ACTIVE }) {
                try {
                    java.util.Collection<Job> jobs = jobManager.findJobs(type, null,
                            SAMPLE_PER_TOPIC, Map.of());
                    if (jobs == null) {
                        continue;
                    }
                    for (Job job : jobs) {
                        if (job == null || !queueName.equals(job.getQueueName())) {
                            continue;
                        }
                        addWait(waits, job, now);
                    }
                } catch (RuntimeException exception) {
                    LOG.debug("Unable to sample {} jobs for queue {}", type, queueName, exception);
                }
            }
            return toArray(waits);
        }
        for (String topic : topics) {
            if (waits.size() >= SAMPLE_PER_TOPIC * TOPICS_PER_QUEUE) {
                break;
            }
            for (JobManager.QueryType type : new JobManager.QueryType[] {
                    JobManager.QueryType.QUEUED, JobManager.QueryType.ACTIVE }) {
                try {
                    java.util.Collection<Job> jobs = jobManager.findJobs(type, topic,
                            SAMPLE_PER_TOPIC, Map.of());
                    if (jobs == null) {
                        continue;
                    }
                    for (Job job : jobs) {
                        addWait(waits, job, now);
                    }
                } catch (RuntimeException exception) {
                    LOG.debug("Unable to sample {} jobs for topic {}", type, topic, exception);
                }
            }
        }
        return toArray(waits);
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
        int minute = (int) Math.floorMod(now / 60_000L, (long) WINDOW_MINUTES);
        if (state.minuteSlot != minute) {
            state.sampleBuckets[minute] = 0;
            state.breachBuckets[minute] = 0;
            state.minuteSlot = minute;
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
        String status = waits.length == 0 ? "NO_DATA" : (breaches == 0 ? "PASS" : "BREACH");
        // P6-08: below MIN_SAMPLES the "share" is one job, not a rate. Report null, not 1.0 or 0.0.
        Double burn5 = samples5 < MIN_SAMPLES ? null : (double) breaches5 / samples5;
        Double burn60 = samples < MIN_SAMPLES ? null : (double) breachTotal / samples;
        return new Slo(sloMs, status, waits.length, breaches, burn5, burn60, samples5, samples);
    }

    // --- health ---------------------------------------------------------------------------------

    @Override
    public List<Map<String, String>> healthRows() {
        Board current = board();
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
        return Math.max(1_000L, settings.queueWaitSloMs());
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
            case "UNKNOWN" -> 3;
            case "PASS" -> 2;
            default -> 1; // NO_DATA
        };
    }
}

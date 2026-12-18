package io.github.rohithv16.aem.jobmanager.service;

import java.util.List;
import java.util.Map;

/**
 * F6.4: the queue health board and its wait SLO.
 *
 * <p><b>What the SLO measures.</b> {@code created → started}, per queue, over the jobs waiting
 * right now: for a queued job the wait so far, for an active job the wait it actually served
 * ({@code processingStarted − created}). That is a lower bound on the final wait of the jobs still
 * queued, which is the signal an operator needs: if the current head is already past the target,
 * the queue has missed it whatever happens next. Service time is the queue statistics' average
 * processing time and is labelled as an average; no percentiles are invented for it.</p>
 *
 * <p><b>What it does not do.</b> It reads no job properties (no payloads, no titles): only the
 * timestamps Sling publishes on {@code Job}. A queue with nothing waiting reports {@code NO_DATA}
 * for its SLO, never PASS. An empty board is a fact, not a 100% success.</p>
 *
 * <p><b>Bounds.</b> At most {@link #SAMPLE_PER_TOPIC} jobs per topic and {@link #TOPICS_PER_QUEUE}
 * topics per queue. Rates and burn windows live in a fixed 60-slot per-queue ring, and the state
 * map is capped at {@link #MAX_QUEUES}; a queue past the cap is marked untracked rather than
 * growing the map.</p>
 */
public interface QueueHealthService {

    public static final int MAX_QUEUES = 64;
    public static final int TOPICS_PER_QUEUE = 16;
    public static final int SAMPLE_PER_TOPIC = 50;
    /** P6-08/P6-09: no share and no p95 below this many observations. */
    public static final int MIN_SAMPLES = 20;
    /** P6-20: an ETA beyond this horizon is clamped and flagged instead of printed absurdly. */
    public static final long MAX_DRAIN_ETA_SECONDS = 30L * 24 * 3600;

    /** SLO outcome for a queue. {@code NO_DATA} is deliberately not a pass. */
    public record Slo(long targetMs, String state, long samples, long breaches,
                      Double burnRate5m, Double burnRate60m, long samples5m, long samples60m) {
    }

    public record QueueRow(String name, long depth, long active, List<String> topics,
                           boolean suspended, Double arrivalPerMin, Double completionPerMin,
                           Long waitP50Ms, Long waitP95Ms, Long oldestWaitMs, long serviceAvgMs,
                           Long drainEtaSeconds, boolean drainEtaCapped, boolean stalled,
                           String stallDetail, Integer maxParallel, Slo slo, boolean sampled) {
    }

    /**
     * @param stale          P6-03: true when the last sampler snapshot is older than the
     *                       configured bound. The board is never re-sampled to clear this.
     * @param ageMs          how old that snapshot is, or -1 when none has been taken.
     * @param staleAfterMs   the configured bound the age is compared with.
     * @param sampleDurationMs how long the last sampling pass took, so the cost is visible.
     */
    public record Board(String generatedAt, String sloState, long sloMs, int sampleLimitPerTopic,
                        boolean truncated, List<QueueRow> queues, List<String> notes,
                        boolean stale, long ageMs, long staleAfterMs, long sampleDurationMs) {
    }

    /**
     * One sampling pass. Called by the metrics tick only (P6-03); readers never trigger it.
     */
    void sample();

    /**
     * P6-03: the last sampler snapshot, never a new sample.
     *
     * <p>Sampling on this thread was the day-one failure: the 10 s cache was shorter than every
     * caller's poll period, so each Queue/About poll and each Sling health check ran the full
     * {@code findJobs} loop. The sampler owns sampling now. A snapshot past the configured bound is
     * reported as {@code stale} with its age, which the UI, diagnostics and both health checks
     * surface instead of hiding behind a fresh-looking answer.</p>
     */
    Board board();

    /**
     * One row per queue whose oldest waiting job is over the SLO. WARN-level facts about AEM's
     * queue, not evidence that the console is broken.
     */
    List<Map<String, String>> healthRows();

    /** The SLO target in milliseconds: configuration, and never invented from sample data. */
    long sloMs();

    boolean stalledAny();

    /** Test seam: the clock, so stall and SLO windows can be asserted without sleeping. */
    long now();

    public static Long percentile(long[] values, int percentile) {
        if (values == null || values.length == 0) {
            return null;
        }
        long[] sorted = values.clone();
        java.util.Arrays.sort(sorted);
        int rank = (int) Math.ceil(percentile / 100.0d * sorted.length);
        int index = Math.clamp(rank, 1, sorted.length) - 1;
        return sorted[index];
    }
}

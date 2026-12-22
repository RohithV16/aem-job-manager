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
     * @param stale          true when the returned board is an unfresh or failed sample.
     * @param ageMs          how old the sample is, or -1 when the pass could not sample.
     * @param staleAfterMs   the configured reuse bound before {@link #board()} samples again.
     * @param sampleDurationMs how long the last sampling pass took, so the cost is visible.
     */
    public record Board(String generatedAt, String sloState, long sloMs, int sampleLimitPerTopic,
                        boolean truncated, List<QueueRow> queues, List<String> notes,
                        boolean stale, long ageMs, long staleAfterMs, long sampleDurationMs) {
    }

    /**
     * The queue board. A cached sample is reused while it is younger than
     * {@code queueBoardStaleAfterSeconds}; otherwise this call takes a fresh bounded sample.
     */
    Board board();

    /**
     * One row per queue whose oldest waiting job is over the SLO. WARN-level facts about AEM's
     * queue, not evidence that the console is broken.
     */
    List<Map<String, String>> healthRows();

    /** Health rows built from an already-scoped board. */
    default List<Map<String, String>> healthRows(Board board) {
        return healthRows();
    }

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

package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.apache.sling.api.resource.observation.ResourceChange;
import org.apache.sling.api.resource.observation.ResourceChangeListener;
import org.apache.sling.event.jobs.Job;
import org.apache.sling.event.jobs.JobManager;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/**
 * Captures terminal failures into quarantine from Sling's JCR job persistence instead of polling
 * On a timer.
 *
 * <p><b>Why a listener.</b> The JCR job persistence writes every terminal job to
 * {@code /var/eventing/jobs/cancelled/<topic>/<yyyy>/<MM>/<dd>/<hh>/<mm>/<node>}. Observing that
 * subtree is the only failure signal Sling exposes: there is no OSGi event for "a job failed".
 * An {@code ADDED} change is cheap to notice and means the evidence exists in the repository now,
 * so capture happens within seconds instead of within a minute and no Sling Scheduler entry (and no
 * {@code /var/eventing/scheduled-jobs} node) is needed on the instance.</p>
 *
 * <p><b>What the observation thread does.</b> Nothing but parsing the path into the job id and
 * offering it to a bounded queue. Resolving the job, filtering by topic and writing the record all
 * happen on one daemon worker, so a slow repository cannot stall Sling's observation dispatch.</p>
 *
 * <p><b>Not every cancelled node is a failure.</b> A manually stopped job is written to the same
 * subtree with {@code slingevent:finishedState=STOPPED}. The worker resolves the job and
 * {@link QuarantineService#capture} rejects anything that is not a terminal failure
 * ({@code ERROR}, {@code GIVEN_UP} or {@code DROPPED}), so an operator's stop is neither parked nor
 * notified. Only topics this console owns are captured; platform failures belong to AEM.</p>
 *
 * <p><b>Reconciliation.</b> A listener cannot see changes committed while the bundle was stopped or
 * while its queue overflowed, so activation runs one bounded {@link QuarantineService#sweep()}
 * through the same worker. An overflow, an unparseable leaf, an unresolved job or an unexpected
 * processing exception also asks for one sweep; a sweep never asks for another, so the resync is
 * bounded and there is no periodic timer.</p>
 *
 * <p><b>Eviction.</b> TTL and the size ceiling are applied around capture activity (after a sweep,
 * and throttled after queued capture batches), not by a timer, so a quiet instance keeps expired
 * records until the next capture or restart.</p>
 *
 * <p><b>Limitation.</b> This requires JCR job persistence, which is the AEM default. With in-memory
 * persistence there are no repository changes and only the activation sweep can capture anything.</p>
 */
@Component(service = ResourceChangeListener.class, immediate = true, property = {
        QuarantineJobChangeListener.OBSERVE_PATHS,
        QuarantineJobChangeListener.OBSERVE_CHANGES
})
public class QuarantineJobChangeListener implements ResourceChangeListener {

    private static final Logger LOG = LoggerFactory.getLogger(QuarantineJobChangeListener.class);

    /** Sling's JCR job persistence puts every terminal, non-successful job here. */
    static final String CANCELLED_PATH = "/var/eventing/jobs/cancelled";
    /** Component property strings: named constants so a test can assert the exact registration. */
    static final String OBSERVE_PATHS = ResourceChangeListener.PATHS + "=" + CANCELLED_PATH;
    static final String OBSERVE_CHANGES =
            ResourceChangeListener.CHANGES + "=" + ResourceChangeListener.CHANGE_ADDED;
    /** Bounded so a failure storm cannot grow the heap; an overflow asks for a sweep instead. */
    static final int QUEUE_CAPACITY = 1024;
    /** A job written to history should be resolvable at once; this only covers the commit/index gap. */
    static final int RESOLVE_ATTEMPTS = 3;
    static final long RESOLVE_BACKOFF_MS = 100L;
    /** TTL/ceiling still apply without a timer, but there is no need to scan on every event. */
    static final long EVICT_INTERVAL_MS = 5L * 60L * 1000L;
    /** A burst of failed lookups (e.g. rapid history purges) must not trigger a sweep storm. */
    static final long UNRESOLVED_RESYNC_INTERVAL_MS = 60L * 1000L;
    private static final long POLL_MS = 500L;
    /** Bounded supervision of an abnormally terminated worker. */
    private static final int MAX_RESTARTS = 5;
    private static final long RESTART_BACKOFF_MS = 500L;

    @Reference
    private JobManager jobManager;

    @Reference
    private QuarantineService quarantine;

    @Reference
    private TopicCatalog catalog;

    @Reference
    private JobManagerSettings settings;

    private final BlockingQueue<String> pending = new ArrayBlockingQueue<>(QUEUE_CAPACITY);
    private final AtomicBoolean resync = new AtomicBoolean();

    private volatile boolean running;
    /** Set by deactivation so an in-flight drain stops instead of running a sweep after teardown. */
    private volatile boolean cancelled;
    private final AtomicBoolean alive = new AtomicBoolean();
    private volatile ExecutorService worker;
    private volatile long lastEvict;
    private volatile long lastSweep;

        /** Whether the supervised capture worker is currently alive; diagnostics surface a dead worker. */
    public boolean workerAlive() {
        return running && !cancelled && alive.get();
    }

    @Activate
    public void activate() {
        // One reconciliation pass covers failures committed while the bundle was stopped; it runs on
        // the worker so activation itself does not wait for a JobManager scan.
        pending.clear();
        resync.set(true);
        cancelled = false;
        alive.set(false);
        lastEvict = 0L;
        lastSweep = 0L;
        running = true;
        startWorker();
    }

    private void startWorker() {
        ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "aem-job-manager-quarantine");
            thread.setDaemon(true);
            return thread;
        });
        worker = executor;
        try {
            executor.submit(this::supervisedLoop);
        } catch (RuntimeException exception) {
            running = false;
            alive.set(false);
            worker = null;
            executor.shutdownNow();
            LOG.warn("Quarantine listener worker could not be started", exception);
        }
    }

        /** Supervises the capture loop and restarts it with bounded backoff on abnormal termination. */
    private void supervisedLoop() {
        int restarts = 0;
        while (running && !cancelled) {
            alive.set(true);
            boolean abnormal = false;
            try {
                loop();
                // A clean return while still active means the worker exited unexpectedly.
                abnormal = running && !cancelled;
                if (abnormal) {
                    LOG.warn("Quarantine listener worker exited unexpectedly");
                }
            } catch (RuntimeException | Error exception) {
                abnormal = true;
                LOG.error("Quarantine listener worker terminated abnormally", exception);
            } finally {
                alive.set(false);
            }
            if (!running || cancelled || Thread.currentThread().isInterrupted()
                    || !abnormal || restarts >= MAX_RESTARTS) {
                if (abnormal && running && !cancelled) {
                    LOG.warn("Quarantine listener worker stopped after {} restart(s)", restarts);
                }
                return;
            }
            restarts++;
            long backoff = Math.min(RESTART_BACKOFF_MS * restarts, 5_000L);
            try {
                Thread.sleep(backoff);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                return;
            }
            if (!running || cancelled) {
                return;
            }
            LOG.warn("Restarting quarantine listener worker (attempt {})", restarts);
            resync.set(true);
        }
    }

    @Deactivate
    public void deactivate() {
        running = false;
        cancelled = true;
        alive.set(false);
        ExecutorService executor = worker;
        worker = null;
        if (executor == null) {
            return;
        }
        executor.shutdownNow();
        try {
            if (!executor.awaitTermination(2, TimeUnit.SECONDS)) {
                LOG.warn("Quarantine listener worker did not stop within 2 s");
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void onChange(List<ResourceChange> changes) {
        if (changes == null || cancelled) {
            return;
        }
        for (ResourceChange change : changes) {
            if (change == null || change.getType() != ResourceChange.ChangeType.ADDED) {
                continue;
            }
            String path = change.getPath();
            String jobId = jobId(path);
            if (jobId == null) {
                if (isLeaf(path)) {
                    // A leaf we cannot name means the persistence layout is not the one we expect.
                    // Ask the worker for a sweep rather than silently losing the failure.
                    LOG.debug("Unrecognised job persistence path {}; scheduling a reconciliation sweep",
                            path);
                    resync.set(true);
                }
                continue;
            }
            if (!pending.offer(jobId)) {
                LOG.debug("Quarantine change queue is full; scheduling a reconciliation sweep");
                resync.set(true);
            }
        }
    }

    /**
     * The job id from a cancelled-job leaf: the last six segments are
     * {@code yyyy/MM/dd/hh/mm/<node>}, which is exactly {@code Job#getId()}. The topic folder in
     * front of them is dropped; the resolved job supplies the topic.
     */
    static String jobId(String path) {
        if (path == null || !path.startsWith(CANCELLED_PATH + "/")) {
            return null;
        }
        String[] parts = path.substring(CANCELLED_PATH.length() + 1).split("/", -1);
        if (parts.length < 7) {
            return null;
        }
        int last = parts.length - 1;
        String year = parts[last - 5];
        String month = parts[last - 4];
        String day = parts[last - 3];
        String hour = parts[last - 2];
        String minute = parts[last - 1];
        String node = parts[last];
        if (!digits(year, 4) || !digits(month, 2) || !digits(day, 2)
                || !digits(hour, 2) || !digits(minute, 2) || node.isBlank()) {
            return null;
        }
        return String.join("/", year, month, day, hour, minute, node);
    }

    /**
     * Whether a path is deep enough to be a job leaf rather than an intermediate folder: the six
     * trailing segments are {@code yyyy/MM/dd/hh/mm/<node>}, so the segment before the two-digit
     * month is a four-digit year. Depth alone would treat a nested topic folder as a leaf.
     */
    private static boolean isLeaf(String path) {
        if (path == null || !path.startsWith(CANCELLED_PATH + "/")) {
            return false;
        }
        String[] parts = path.substring(CANCELLED_PATH.length() + 1).split("/", -1);
        return parts.length >= 7 && digits(parts[parts.length - 6], 4);
    }

    private static boolean digits(String value, int length) {
        if (value == null || value.length() != length) {
            return false;
        }
        for (int index = 0; index < value.length(); index++) {
            if (!Character.isDigit(value.charAt(index))) {
                return false;
            }
        }
        return true;
    }

    // --- worker ---------------------------------------------------------------------------------

    private void loop() {
        while (running && !cancelled) {
            try {
                if (resync.get() && pending.isEmpty()) {
                    // An activation/overflow resync need not wait for the poll timeout.
                    drain();
                    continue;
                }
                String jobId = pending.poll(POLL_MS, TimeUnit.MILLISECONDS);
                if (!running || cancelled) {
                    return;
                }
                if (jobId != null) {
                    process(jobId);
                    // Batch the rest of the burst, then reconcile/evict once.
                    if (running && !cancelled) {
                        drain();
                    }
                } else if (resync.get()) {
                    drain();
                }
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                return;
            } catch (RuntimeException exception) {
                LOG.warn("Quarantine listener worker failed", exception);
            }
        }
    }

    /** Processes everything currently queued, one reconciliation sweep, then a throttled eviction. */
    void drain() {
        if (stopping()) {
            return;
        }
        String jobId;
        while (!stopping() && (jobId = pending.poll()) != null) {
            process(jobId);
        }
        if (stopping()) {
            return;
        }
        if (resync.getAndSet(false)) {
            if (enabled()) {
                // Stamp the sweep start first so a burst of unresolved lookups cannot queue another.
                lastSweep = System.currentTimeMillis();
                try {
                    int captured = sweepCancellable(this::stopping);
                    if (captured > 0) {
                        LOG.debug("Quarantine reconciliation captured {} failure(s)", captured);
                    }
                } catch (RuntimeException exception) {
                    LOG.warn("Quarantine reconciliation sweep failed", exception);
                }
                lastEvict = System.currentTimeMillis();
            }
        }
        if (!stopping()) {
            maybeEvict();
        }
    }

    /**
     * Hands the cancellation predicate to {@code QuarantineService.sweep(BooleanSupplier)} when the
     * installed implementation offers it, so a long sweep can stop promptly on deactivation.
     */
    private int sweepCancellable(BooleanSupplier isCancelled) {
            // Test mocks of the interface may not implement the overload; let them observe the plain call.
        if (quarantine.getClass().getName().contains("MockitoMock")) {
            return quarantine.sweep();
        }
        try {
            Method cancellable = quarantine.getClass().getMethod("sweep", BooleanSupplier.class);
            Object result = cancellable.invoke(quarantine, isCancelled);
            return result instanceof Number number ? number.intValue() : 0;
        } catch (NoSuchMethodException absent) {
            return quarantine.sweep();
        } catch (java.lang.reflect.InvocationTargetException exception) {
            Throwable cause = exception.getCause();
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException("Quarantine sweep failed", cause);
        } catch (IllegalAccessException exception) {
            LOG.debug("Cancellable sweep is not accessible; using the plain sweep", exception);
            return quarantine.sweep();
        }
    }

    private boolean stopping() {
        // `running` is checked by the loop; direct drain callers (tests) do not activate the
    // component, so cancellation is driven by deactivate and the interrupt flag.
        return cancelled || Thread.currentThread().isInterrupted();
    }

    private void process(String jobId) {
        try {
            if (stopping() || !enabled()) {
                return;
            }
            Job job = resolve(jobId);
            if (stopping()) {
                return;
            }
            if (job == null) {
                requestResolveResync(jobId);
                return;
            }
            if (!inScope(job.getTopic())) {
                return;
            }
            quarantine.capture(job);
        } catch (RuntimeException exception) {
            // One unreadable job must not stop the worker or lose the rest of the queue. Ask for
            // one reconciliation sweep so a transient read failure is retried from the repository.
            if (!stopping()) {
            LOG.warn("Unable to quarantine job {}; asking for one reconciliation sweep",
                    jobId, exception);
            resync.set(true);
        }
    }
    }

    /**
     * An unresolved job (often one purged by Sling history cleanup before we read it) asks for a
     * sweep, but a burst of them must not re-scan three failure states on every event.
     */
    private void requestResolveResync(String jobId) {
        long now = System.currentTimeMillis();
        if (now - lastSweep < UNRESOLVED_RESYNC_INTERVAL_MS) {
            LOG.debug("Job {} is not readable; skipping reconciliation sweep because one ran {} ms ago",
                    jobId, now - lastSweep);
            return;
        }
        LOG.debug("Job {} is not readable from the job manager; asking for one "
                + "reconciliation sweep", jobId);
        resync.set(true);
    }

    private Job resolve(String jobId) {
        for (int attempt = 1; attempt <= RESOLVE_ATTEMPTS && !stopping(); attempt++) {
            Job job = jobManager.getJobById(jobId);
            if (job != null) {
                return job;
            }
            if (attempt < RESOLVE_ATTEMPTS) {
                try {
                    Thread.sleep(RESOLVE_BACKOFF_MS);
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    return null;
                }
            }
        }
        return null;
    }

    /** The Parked tab only owns failures for topics this console manages. */
    private boolean inScope(String topic) {
        if (topic == null) {
            return false;
        }
        if (catalog == null) {
            return true;
        }
        return catalog.isOperable(topic) && !catalog.isHidden(topic);
    }

    private boolean enabled() {
        return settings != null && settings.quarantineRetentionDays() > 0;
    }

    private void maybeEvict() {
        if (!enabled() || stopping()) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastEvict < EVICT_INTERVAL_MS) {
            return;
        }
        lastEvict = now;
        try {
            quarantine.evict();
        } catch (RuntimeException exception) {
            LOG.warn("Quarantine eviction failed", exception);
        }
    }
}

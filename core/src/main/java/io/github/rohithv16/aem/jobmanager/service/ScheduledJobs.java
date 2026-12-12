package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.util.JobMapper;
import org.apache.sling.event.jobs.JobManager;
import org.apache.sling.event.jobs.ScheduledJobInfo;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Reads and cancels Sling's scheduled jobs (F2.6).
 *
 * <p>A scheduled job is an announcement, not a guarantee: it is not in a queue, it has no id until
 * it fires, and it disappears if the bundle that scheduled it is deactivated. The DTO says so, and
 * the id here is derived from the topic and the next execution because Sling does not give the
 * schedule one.</p>
 *
 * <p>Properties are redacted exactly like the job detail: the same allowlist, the same
 * credential scrub, the same cap. A scheduled job's payload is not a lower-trust copy.</p>
 */
@Component(service = ScheduledJobs.class, immediate = true)
public class ScheduledJobs {

    private static final Logger LOG = LoggerFactory.getLogger(ScheduledJobs.class);
    private static final int MAX_PROPERTY_BYTES = 32 * 1024;

    @Reference
    private JobManager jobManager;

    @Reference
    private TopicCatalog catalog;

    @Reference
    private JobManagerSettings settings;

    public List<JobDtos.ScheduledJob> list() {
        return listPage().items();
    }

    public JobDtos.ScheduledPage listPage() {
        List<JobDtos.ScheduledJob> rows = new ArrayList<>();
        int filteredOut = 0;
        java.util.Collection<ScheduledJobInfo> scheduled;
        try {
            scheduled = jobManager.getScheduledJobs();
        } catch (RuntimeException exception) {
            LOG.debug("Unable to read scheduled jobs", exception);
            return new JobDtos.ScheduledPage(rows, filteredOut, false);
        }
        if (scheduled == null) {
            return new JobDtos.ScheduledPage(rows, filteredOut, false);
        }
        for (ScheduledJobInfo info : scheduled) {
            if (info == null || info.getJobTopic() == null) {
                continue;
            }
            // A topic outside the console's scope is never listed here, and the cancel path below
            // asks the same question, so an id the page refuses to show is never actionable.
            if (!inScope(info.getJobTopic())) {
                // A platform topic is counted, so the page can say what it filtered out; a hidden
                // topic is silent, because the console was told never to mention it.
                if (catalog != null && !catalog.isHidden(info.getJobTopic())) {
                    filteredOut++;
                }
                continue;
            }
            Date next = info.getNextScheduledExecution();
            Map<String, Object> raw = new LinkedHashMap<>();
            Map<String, Object> properties = info.getJobProperties();
            if (properties != null) {
                properties.forEach((name, value) -> {
                    // Never expose or accept the platform's own bookkeeping.
                    if (name != null && !name.startsWith("event.job.") && !name.startsWith("slingevent:")) {
                        raw.put(name, value);
                    }
                });
            }
            JobMapper.Sanitized sanitized = JobMapper.sanitize(raw, MAX_PROPERTY_BYTES);
            rows.add(new JobDtos.ScheduledJob(
                    id(info.getJobTopic(), next),
                    info.getJobTopic(),
                    catalog == null ? info.getJobTopic() : catalog.label(info.getJobTopic()),
                    next == null ? null : next.toInstant().toString(),
                    info.isSuspended(),
                    info.getSchedules() == null ? 0 : info.getSchedules().size(),
                    sanitized.properties(),
                    sanitized.omitted()));
        }
        rows.sort(Comparator.comparing(JobDtos.ScheduledJob::nextExecution,
                Comparator.nullsLast(Comparator.naturalOrder())));
        return new JobDtos.ScheduledPage(List.copyOf(rows), filteredOut, !settings.allowOotbOperations());
    }

    /**
     * Cancels one schedule by id, or every schedule for a topic.
     *
     * @return the number of schedules cancelled
     */
    public int cancel(String id, String topic) {
        if ((id == null || id.isBlank()) && (topic == null || topic.isBlank())) {
            throw io.github.rohithv16.aem.jobmanager.api.ApiException.badRequest(
                    "A schedule id or a topic is required.");
        }
        java.util.Collection<ScheduledJobInfo> scheduled;
        try {
            scheduled = jobManager.getScheduledJobs();
        } catch (RuntimeException exception) {
            LOG.warn("Unable to read scheduled jobs for cancel", exception);
            return 0;
        }
        if (scheduled == null) {
            return 0;
        }
        String wantedTopic = topic == null || topic.isBlank() ? null : topic.trim();
        String wantedId = id == null || id.isBlank() ? null : id.trim();
        int cancelled = 0;
        for (ScheduledJobInfo info : scheduled) {
            if (info == null || info.getJobTopic() == null) {
                continue;
            }
            // The list refuses to show a topic outside the console's scope; the cancel path must
            // refuse to act on one too, otherwise an id derived from a filtered topic could
            // unschedule Sling's own maintenance work - or the schedule of a topic the
            // configuration says must never be listed or operated on (`hiddenTopics`).
            if (!inScope(info.getJobTopic())) {
                continue;
            }
            String candidateId = id(info.getJobTopic(), info.getNextScheduledExecution());
            if (wantedId != null && !wantedId.equals(candidateId)) {
                continue;
            }
            if (wantedTopic != null && !wantedTopic.equals(info.getJobTopic())) {
                continue;
            }
            try {
                info.unschedule();
                cancelled++;
            } catch (RuntimeException exception) {
                LOG.warn("Unable to unschedule {} at {}", info.getJobTopic(),
                        info.getNextScheduledExecution(), exception);
            }
        }
        return cancelled;
    }

    /**
     * The console's scope rule for one topic, asked by both the list and the cancel path.
     *
     * <p>Two exclusions, for different reasons: a platform topic this console does not own is
     * counted but not listed, and a topic configured as hidden is "never listed or operated on".
     * Following the list is not enough on its own - the page skips hidden topics silently, so a
     * cancel path that only mirrored the {@code filteredOut} rule would still unschedule them.</p>
     */
    private boolean inScope(String topic) {
        return catalog == null || (!catalog.isHidden(topic) && catalog.isOperable(topic));
    }

    /** True when {@code at} is inside the configured horizon and in the future. */
    public boolean withinHorizon(java.time.Instant at) {
        java.time.Instant now = java.time.Instant.now();
        return at != null && at.isAfter(now)
                && !at.isAfter(now.plus(java.time.Duration.ofDays(settings.scheduleHorizonDays())));
    }

    /**
     * The opaque id for a schedule. Topic + next execution is unique per scheduled job: Sling
     * permits several schedules for one topic and they can only be told apart by their next run.
     */
    public static String id(String topic, Date next) {
        if (topic == null) {
            return null;
        }
        String canonical = topic + "|" + (next == null ? 0L : next.getTime());
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(canonical.getBytes(StandardCharsets.UTF_8));
    }

    /** The topic encoded in an id, for logging; null when the id is not ours. */
    static String topicOf(String id) {
        try {
            String canonical = new String(Base64.getUrlDecoder().decode(pad(id)), StandardCharsets.UTF_8);
            int pipe = canonical.lastIndexOf('|');
            return pipe < 0 ? null : canonical.substring(0, pipe);
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    private static String pad(String value) {
        int remainder = value.length() % 4;
        return remainder == 0 ? value : value + "=".repeat(4 - remainder);
    }

}

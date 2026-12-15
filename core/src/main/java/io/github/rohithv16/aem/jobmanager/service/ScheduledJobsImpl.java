package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.security.TopicPolicy;
import io.github.rohithv16.aem.jobmanager.util.JobMapper;
import org.apache.sling.event.jobs.JobManager;
import org.apache.sling.event.jobs.ScheduledJobInfo;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * OSGi implementation of {@link ScheduledJobs}: lists Sling's schedules within the console's scope,
 * with the same property redaction as the job detail, and cancels them by derived id or topic.
 */
@Component(service = ScheduledJobs.class, immediate = true)
public class ScheduledJobsImpl implements ScheduledJobs {

    private static final Logger LOG = LoggerFactory.getLogger(ScheduledJobsImpl.class);
    private static final int MAX_PROPERTY_BYTES = 32 * 1024;

    @Reference
    private JobManager jobManager;

    @Reference
    private TopicCatalog catalog;

    @Reference
    private JobManagerSettings settings;

    @Override
    public JobDtos.ScheduledPage listPage(List<String> topicPrefixes) {
        List<JobDtos.ScheduledJob> rows = new ArrayList<>();
        int filteredOut = 0;
        for (ScheduledJobInfo info : loadScheduled()) {
            if (info == null || info.getJobTopic() == null) {
                continue;
            }
            String topic = info.getJobTopic();
            // A topic outside the console's scope is never listed here, and the cancel path below
            // asks the same question, so an id the page refuses to show is never actionable.
            if (!inScope(topic)) {
                // A platform topic is counted, so the page can say what it filtered out; a hidden
                // topic is silent, because the console was told never to mention it.
                if (catalog != null && !catalog.isHidden(topic)) {
                    filteredOut++;
                }
            } else if (TopicPolicy.allows(topicPrefixes, topic)) {
                rows.add(toRow(info));
            }
        }
        rows.sort(Comparator.comparing(JobDtos.ScheduledJob::nextExecution,
                Comparator.nullsLast(Comparator.naturalOrder())));
        return new JobDtos.ScheduledPage(List.copyOf(rows), filteredOut, !settings.allowOotbOperations());
    }

    private java.util.Collection<ScheduledJobInfo> loadScheduled() {
        java.util.Collection<ScheduledJobInfo> scheduled;
        try {
            scheduled = jobManager.getScheduledJobs();
        } catch (RuntimeException exception) {
            LOG.warn("Unable to read scheduled jobs", exception);
            throw new IllegalStateException("The scheduled jobs store is unavailable.", exception);
        }
        if (scheduled == null) {
            throw new IllegalStateException("The scheduled jobs store is unavailable.");
        }
        return scheduled;
    }

    private JobDtos.ScheduledJob toRow(ScheduledJobInfo info) {
        java.util.Date next = info.getNextScheduledExecution();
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
        // The configured patterns are part of the display contract, not a detail view path:
        // a scheduled job must not show a value the detail view would mask.
        Map<String, Object> redacted = JobMapper.redactProperties(sanitized.properties(),
                settings.redactPropertyPatterns());
        return new JobDtos.ScheduledJob(
                ScheduledJobs.id(info.getJobTopic(), next),
                info.getJobTopic(),
                catalog == null ? info.getJobTopic() : catalog.label(info.getJobTopic()),
                next == null ? null : next.toInstant().toString(),
                info.isSuspended(),
                info.getSchedules() == null ? 0 : info.getSchedules().size(),
                redacted,
                sanitized.omitted());
    }

    @Override
    public int cancel(String id, String topic) {
        if ((id == null || id.isBlank()) && (topic == null || topic.isBlank())) {
            throw io.github.rohithv16.aem.jobmanager.api.support.ApiException.badRequest(
                    "A schedule id or a topic is required.");
        }
        java.util.Collection<ScheduledJobInfo> scheduled = scheduledForCancel();
        if (scheduled == null) {
            return 0;
        }
        String wantedTopic = topic == null || topic.isBlank() ? null : topic.trim();
        String wantedId = id == null || id.isBlank() ? null : id.trim();
        int cancelled = 0;
        for (ScheduledJobInfo info : scheduled) {
            if (matches(info, wantedId, wantedTopic)) {
                try {
                    info.unschedule();
                    cancelled++;
                } catch (RuntimeException exception) {
                    LOG.warn("Unable to unschedule {} at {}", info.getJobTopic(),
                            info.getNextScheduledExecution(), exception);
                }
            }
        }
        return cancelled;
    }

    private java.util.Collection<ScheduledJobInfo> scheduledForCancel() {
        try {
            return jobManager.getScheduledJobs();
        } catch (RuntimeException exception) {
            LOG.warn("Unable to read scheduled jobs for cancel", exception);
            return List.of();
        }
    }

    private boolean matches(ScheduledJobInfo info, String wantedId, String wantedTopic) {
        if (info == null || info.getJobTopic() == null) {
            return false;
        }
        // The list refuses to show a topic outside the console's scope; the cancel path must
        // refuse to act on one too, otherwise an id derived from a filtered topic could
        // unschedule Sling's own maintenance work - or the schedule of a topic the
        // configuration says must never be listed or operated on (`hiddenTopics`).
        if (!inScope(info.getJobTopic())) {
            return false;
        }
        String candidateId = ScheduledJobs.id(info.getJobTopic(), info.getNextScheduledExecution());
        if (wantedId != null && !wantedId.equals(candidateId)) {
            return false;
        }
        return wantedTopic == null || wantedTopic.equals(info.getJobTopic());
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

    @Override
    public boolean withinHorizon(java.time.Instant at) {
        java.time.Instant now = java.time.Instant.now();
        return at != null && at.isAfter(now)
                && !at.isAfter(now.plus(java.time.Duration.ofDays(settings.scheduleHorizonDays())));
    }
}

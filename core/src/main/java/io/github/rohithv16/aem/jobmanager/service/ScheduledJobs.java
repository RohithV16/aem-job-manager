package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.model.JobDtos;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.List;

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
public interface ScheduledJobs {

    List<JobDtos.ScheduledJob> list();

    JobDtos.ScheduledPage listPage();

    /**
     * The page narrowed to the schedules whose topic the caller may see. {@code topicPrefixes} is
     * {@code null} for an unrestricted caller; the implementation applies
     * {@link io.github.rohithv16.aem.jobmanager.security.TopicPolicy#allows(List, String)}.
     */
    default JobDtos.ScheduledPage listPage(List<String> topicPrefixes) {
        return listPage();
    }

    /**
     * Cancels one schedule by id, or every schedule for a topic.
     *
     * @return the number of schedules cancelled
     */
    int cancel(String id, String topic);

    /** True when {@code at} is inside the configured horizon and in the future. */
    boolean withinHorizon(Instant at);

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
    public static String topicOf(String id) {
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

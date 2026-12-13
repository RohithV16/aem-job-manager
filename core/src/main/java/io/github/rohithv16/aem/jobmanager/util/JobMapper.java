package io.github.rohithv16.aem.jobmanager.util;

import io.github.rohithv16.aem.jobmanager.api.support.JobActionPolicy;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.service.TopicCatalog;
import org.apache.sling.event.jobs.Job;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Maps Sling {@link Job} instances to the console transport model.
 */
public final class JobMapper {

    private static final DateTimeFormatter ISO = DateTimeFormatter
            .ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSXXX")
            .withZone(ZoneOffset.UTC);
    /** Bounded separators instead of overlapping \\s* groups: no path backtracks over the tail. */
    private static final Pattern PHASE = Pattern.compile(
            "^Phase[ \\t]+(\\d{1,9})[ \\t]{0,8}(?:[:\\-][ \\t]{0,8})?(.*)$",
            Pattern.CASE_INSENSITIVE);
    private static final int MAX_PROPERTIES = 200;
    private static final int MAX_PHASES = 40;
    private static final int MAX_PROPERTY_LENGTH = 4000;

    private JobMapper() {
    }

    public static String state(Job job) {
        Job.JobState state = job.getJobState();
        if (state == null) {
            return "FAILED";
        }
        return switch (state) {
            case ACTIVE -> "ACTIVE";
            case QUEUED -> "QUEUED";
            case SUCCEEDED -> "SUCCEEDED";
            case STOPPED -> "STOPPED";
            case GIVEN_UP, ERROR, DROPPED -> "FAILED";
        };
    }

    /**
     * The raw Sling job state, exactly as {@link Job#getJobState()} reports it.
     *
     * <p>A missing state is reported as {@code UNKNOWN} rather than being folded into
     * {@code FAILED}: an unreadable state must not look like a failure the operator can act on.</p>
     */
    public static String rawState(Job job) {
        Job.JobState state = job.getJobState();
        return state == null ? "UNKNOWN" : state.name();
    }

    public static boolean terminal(String state) {
        return !"ACTIVE".equals(state) && !"QUEUED".equals(state);
    }

    /**
     * A job whose state cannot be read is never terminal. Callers that gate Remove/Requeue must use
     * this overload: the normalised {@code FAILED} bucket would otherwise turn a null into an
     * actionable failure.
     */
    public static boolean terminal(Job job) {
        return job.getJobState() != null && terminal(state(job));
    }

    /**
     * Maps one job, deriving every action affordance from {@link JobActionPolicy}.
     *
     * <p>The four legacy booleans ({@code stoppable}, {@code retryable}, {@code removable},
     * {@code requeueable}) are the matrix result, not a second rule set: a client that reads only
     * them and the endpoint that enforces the write cannot disagree. A null
     * {@code capabilities} is treated as nobody: the policy gate fails closed with
     * {@link JobActionPolicy#ROLE_TOO_LOW}, so a caller that forgot the capabilities gets an
     * explanation rather than a permissive answer.</p>
     */
    public static JobDtos.Job toDto(Job job, TopicCatalog catalog, boolean includeDetails,
                                    JobDtos.Capabilities capabilities, JobManagerSettings settings) {
        return toDto(job, catalog, includeDetails, capabilities, settings, null);
    }

    /**
     * @param queueState F2.2's explanation of the queue, or null when it could not be read. It is
     *                   passed in rather than looked up here so this class stays a pure mapper.
     */
    public static JobDtos.Job toDto(Job job, TopicCatalog catalog, boolean includeDetails,
                                    JobDtos.Capabilities capabilities, JobManagerSettings settings,
                                    JobDtos.QueueState queueState) {
        return toDto(job, catalog, includeDetails, capabilities, settings, queueState, false);
    }

    /**
     * @param queueSuspended whether the job's queue is suspended. Only REQUEUE consults it, so the
     *                       affordance and the write path agree (F2.2).
     */
    public static JobDtos.Job toDto(Job job, TopicCatalog catalog, boolean includeDetails,
                                    JobDtos.Capabilities capabilities, JobManagerSettings settings,
                                    JobDtos.QueueState queueState, boolean queueSuspended) {
        return toDto(job, catalog, includeDetails, capabilities, settings, queueState, queueSuspended,
                null);
    }

    /**
     * @param requeuedAs the id of the clone this job produced, resolved by the caller (the detail
     *                   path only), so the source can link to it.
     */
    public static JobDtos.Job toDto(Job job, TopicCatalog catalog, boolean includeDetails,
                                    JobDtos.Capabilities capabilities, JobManagerSettings settings,
                                    JobDtos.QueueState queueState, boolean queueSuspended,
                                    String requeuedAs) {
        return toDto(job, catalog, includeDetails, capabilities, settings, queueState,
                queueSuspended, requeuedAs, Annotations.NONE);
    }

    /**
     * F5.6 annotations that describe a job but never change what may be done to it.
     *
     * @param site      owning site from the ownership registry, or null when nothing claims it
     * @param slaMinutes the owner's SLA; 0 disables the breached flag
     */
    public record Annotations(String site, String owner, int slaMinutes) {

        public static final Annotations NONE = new Annotations(null, null, 0);
    }

    public static JobDtos.Job toDto(Job job, TopicCatalog catalog, boolean includeDetails,
                                    JobDtos.Capabilities capabilities, JobManagerSettings settings,
                                    JobDtos.QueueState queueState, boolean queueSuspended,
                                    String requeuedAs, Annotations annotations) {
        Annotations notes = annotations == null ? Annotations.NONE : annotations;
        String state = state(job);
        String slingState = rawState(job);
        Instant created = instant(job.getCreated());
        Instant started = instant(job.getProcessingStarted());
        Instant finished = instant(job.getFinishedDate());
        Instant end = finished != null ? finished : ("ACTIVE".equals(state) ? Instant.now() : null);
        Long durationMs = started != null && end != null ? Math.max(0, end.toEpochMilli() - started.toEpochMilli()) : null;
        int step = Math.max(0, job.getFinishedProgressStep());
        int steps = Math.max(0, job.getProgressStepCount());
        Integer percent = percent(step, steps, state);
        String topic = job.getTopic();
        List<JobDtos.Phase> phases = includeDetails
                ? phases(job.getProgressLog(), step, steps, state) : List.of();
        List<String> log = includeDetails && job.getProgressLog() != null
                ? redactAll(job.getProgressLog()) : null;
        Map<String, Object> properties = includeDetails ? properties(job) : null;
        boolean terminal = terminal(job);
        Map<JobActionPolicy.Action, JobActionPolicy.Decision> decisions =
                JobActionPolicy.decide(job, capabilities, catalog, settings, queueSuspended);
        List<String> allowedActions = new ArrayList<>();
        Map<String, String> blockedReasons = new LinkedHashMap<>();
        for (JobActionPolicy.Decision decision : decisions.values()) {
            if (decision.allowed()) {
                allowedActions.add(decision.action().name());
            } else {
                blockedReasons.put(decision.action().name(), decision.reason());
            }
        }
        String topicLabel = catalog == null ? TopicLabels.format(topic) : catalog.label(topic);
        return new JobDtos.Job(
                job.getId(),
                topic,
                topicLabel,
                catalog == null ? null : catalog.vendorId(topic),
                state,
                slingState,
                iso(created),
                iso(started),
                iso(finished),
                durationMs,
                duration(durationMs),
                step,
                steps,
                percent,
                job.getProgressETA() == null ? null : iso(job.getProgressETA().toInstant()),
                job.getQueueName(),
                redactText(job.getResultMessage()),
                job.getRetryCount(),
                job.getNumberOfRetries(),
                terminal,
                decisions.get(JobActionPolicy.Action.STOP).allowed(),
                decisions.get(JobActionPolicy.Action.RETRY).allowed(),
                decisions.get(JobActionPolicy.Action.REMOVE).allowed(),
                decisions.get(JobActionPolicy.Action.REQUEUE).allowed(),
                phases,
                log,
                properties,
                List.copyOf(allowedActions),
                java.util.Collections.unmodifiableMap(new LinkedHashMap<>(blockedReasons)),
                lineage(job, "ajm:requeuedFrom"),
                lineage(job, "ajm:requeuedAt"),
                lineage(job, "ajm:requeuedBy"),
                lineage(job, "ajm:rootJobId"),
                job.getCreatedInstance(),
                job.getTargetInstance(),
                queueState,
                requeuedAs,
                notes.site(),
                notes.owner(),
                slaBreached(notes.slaMinutes(), created, finished, state));
    }

    /**
     * True only when the owner published an SLA and the job has been running (or ran) longer
     * than it. A job with no start time cannot be judged, and is not called late.
     */
    static boolean slaBreached(int slaMinutes, java.time.Instant created, java.time.Instant finished,
                               String state) {
        if (slaMinutes <= 0 || created == null) {
            return false;
        }
        java.time.Instant end = finished != null ? finished
                : ("ACTIVE".equals(state) || "QUEUED".equals(state) ? java.time.Instant.now() : null);
        if (end == null) {
            return false;
        }
        return end.toEpochMilli() - created.toEpochMilli() > slaMinutes * 60_000L;
    }

    /**
     * Reads one of the console's own lineage properties. These are the only job properties the list
     * path reads; the payload itself stays behind {@code includeDetails}.
     */
    private static String lineage(Job job, String name) {
        try {
            Object value = job.getProperty(name);
            return value == null ? null : format(value);
        } catch (RuntimeException exception) {
            return null;
        }
    }

    /**
     * Builds the phase list for a job.
     *
     * <p>Two sources: {@code Phase N: ...} lines in the progress log, and the job's own progress
     * step counter ({@code getProgressStepCount()}). The counter is the primary source for most
     * jobs - a job that reports "step 3 of 10" through the Sling API logs whatever text it likes,
     * so requiring a particular log format used to leave the Phases view empty.</p>
     */
    public static List<JobDtos.Phase> phases(String[] progressLog, int completedStep, int stepCount, String state) {
        Map<Integer, JobDtos.Phase> phases = new TreeMap<>();
        if (progressLog != null) {
            for (String line : progressLog) {
                if (line == null || line.isBlank()) {
                    continue;
                }
                Matcher matcher = PHASE.matcher(line.trim());
                if (!matcher.matches()) {
                    continue;
                }
                int number;
                try {
                    number = Integer.parseInt(matcher.group(1));
                } catch (NumberFormatException exception) {
                    continue;
                }
                String detail = matcher.group(2) == null ? "" : matcher.group(2).trim();
                phases.put(number, new JobDtos.Phase(number, line.trim(), detail,
                        phaseStatus(number, completedStep, state)));
            }
        }
        int steps = Math.min(Math.max(stepCount, 0), MAX_PHASES);
        for (int number = 1; number <= steps; number++) {
            phases.putIfAbsent(number, new JobDtos.Phase(number, "",
                    "Step " + number + " of " + steps, phaseStatus(number, completedStep, state)));
        }
        return new ArrayList<>(phases.values());
    }

    private static String phaseStatus(int number, int completedStep, String state) {
        if ("SUCCEEDED".equals(state) || completedStep >= number) {
            return "COMPLETED";
        }
        if ("ACTIVE".equals(state) && completedStep == number - 1) {
            return "IN_PROGRESS";
        }
        if ("FAILED".equals(state) && completedStep == number - 1) {
            return "FAILED";
        }
        return "PENDING";
    }

    private static Integer percent(int step, int steps, String state) {
        if ("SUCCEEDED".equals(state)) {
            return 100;
        }
        if (steps <= 0) {
            return null;
        }
        return Math.max(0, Math.min(100, Math.round((step * 100f) / steps)));
    }

    public static String duration(Long durationMs) {
        if (durationMs == null) {
            return null;
        }
        if (durationMs < 1000) {
            return durationMs + " ms";
        }
        if (durationMs < 60_000) {
            return String.format(Locale.ROOT, "%.1f s", durationMs / 1000.0);
        }
        long minutes = durationMs / 60_000;
        long seconds = (durationMs % 60_000) / 1000;
        if (minutes < 60) {
            return minutes + "m " + seconds + "s";
        }
        long hours = minutes / 60;
        return hours + "h " + (minutes % 60) + "m";
    }

    private static Map<String, Object> properties(Job job) {
        Map<String, Object> values = new LinkedHashMap<>();
        List<String> names = new ArrayList<>(job.getPropertyNames());
        names.sort(Comparator.naturalOrder());
        for (String name : names) {
            if (name == null || values.size() >= MAX_PROPERTIES
                    || name.startsWith("event.job.") || name.startsWith("slingevent:")
                    || name.startsWith("jcr:") || name.startsWith("rep:")
                    || isSensitive(name)) {
                continue;
            }
            Object value = job.getProperty(name);
            if (value != null) {
                values.put(name, format(value));
            }
        }
        return values;
    }

    /**
     * The one allowlist shared by the detail DTO, the scheduled exporter and the quarantine
     * snapshot: platform keys and credential-shaped names are dropped, values are formatted and the
     * whole map is capped. {@code omitted} says whether the cap or the allowlist dropped anything a
     * caller might have expected, so a snapshot never pretends to be complete.
     */
    public static Sanitized sanitize(Map<String, Object> source, int maxBytes) {
        Map<String, Object> values = new LinkedHashMap<>();
        if (source == null) {
            return new Sanitized(values, false);
        }
        List<String> names = new ArrayList<>(source.keySet());
        names.sort(Comparator.naturalOrder());
        boolean omitted = false;
        int bytes = 0;
        for (String name : names) {
            if (name == null || name.startsWith("event.job.") || name.startsWith("slingevent:")
                    || name.startsWith("sling:") || name.startsWith("jcr:") || name.startsWith("rep:")
                    || isSensitive(name)) {
                // Platform keys are not payload: dropping them is not a truncation, so the flag
                // stays false and "payload truncated" keeps meaning what it says.
                continue;
            }
            Object value = source.get(name);
            if (value == null) {
                continue;
            }
            String text = format(value);
            // Size the cap on the value as it exists, not on the already length-limited rendering,
            // or a huge value would slip under the ceiling and lose its tail silently.
            String raw = value instanceof String string ? string : text;
            int size = name.length() + raw.length();
            if (values.size() >= MAX_PROPERTIES || bytes + size > maxBytes) {
                omitted = true;
                continue;
            }
            if (text.length() < raw.length()) {
                omitted = true;
            }
            values.put(name, text);
            bytes += size;
        }
        return new Sanitized(values, omitted);
    }

    /** A sanitized property map plus whether anything was dropped. */
    public record Sanitized(Map<String, Object> properties, boolean omitted) {
    }

    private static boolean isSensitive(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.contains("password") || lower.contains("passwd") || lower.contains("pwd")
                || lower.contains("secret") || lower.contains("token") || lower.contains("apikey")
                || lower.contains("api_key") || lower.contains("api-key") || lower.contains("credential")
                // Prefix, not substring: `author`, `authoring` and `authorEmail` are ordinary
                // payload keys, and redacting them hides the field support needs. `author*` is
                // therefore excluded from the auth prefix match explicitly — the comment above is
                // only true if the code agrees with it.
                || lower.contains("authorization")
                || (lower.startsWith("auth") && !lower.startsWith("author"))
                || lower.contains("cookie")
                || lower.contains("session") || lower.contains("privatekey") || lower.contains("private_key")
                || lower.contains("dsn") || lower.contains("connectionstring")
                || lower.endsWith("pass") || lower.equals("key") || lower.endsWith("_key")
                || lower.endsWith("-key") || lower.startsWith("key_");
    }

    /**
     * Scrubs credential-shaped fragments out of free text (result messages, progress log lines).
     * Names are covered by {@link #isSensitive(String)}; this covers values that mention a secret
     * inline, which a viewer-level read would otherwise expose.
     */
    private static final java.util.regex.Pattern SECRET_IN_TEXT = java.util.regex.Pattern.compile(
            "(?i)\\b(password|passwd|pwd|secret|token|api[_-]?key|authorization|bearer|credential)\\b"
                    + "(\\s*[:=]\\s*|\\s+)(\\S+)");

    /** Scrubs credential-shaped values out of free text; public for the quarantine/schedule paths. */
    public static String redactText(String value) {
        if (value == null || value.isEmpty()) {
            return value;
        }
        return SECRET_IN_TEXT.matcher(value).replaceAll("$1$2[redacted]");
    }

    /** Redacts every line of a job progress log. */
    private static List<String> redactAll(String[] lines) {
        return Arrays.stream(lines).map(JobMapper::redactText).collect(java.util.stream.Collectors.toList());
    }

    public static String format(Object value) {
        if (value instanceof Calendar calendar) {
            return iso(calendar.toInstant());
        }
        if (value instanceof Date date) {
            return iso(date.toInstant());
        }
        if (value.getClass().isArray()) {
            String rendered = Arrays.deepToString(new Object[]{ value });
            return limit(rendered.substring(1, rendered.length() - 1));
        }
        return limit(String.valueOf(value));
    }

    private static String limit(String value) {
        return value.length() <= MAX_PROPERTY_LENGTH ? value : value.substring(0, MAX_PROPERTY_LENGTH) + "…";
    }

    private static Instant instant(Calendar value) {
        return value == null ? null : value.toInstant();
    }

    public static String iso(Instant value) {
        return value == null ? null : ISO.format(value);
    }
}

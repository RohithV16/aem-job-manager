package io.github.rohithv16.aem.jobmanager.util;

import io.github.rohithv16.aem.jobmanager.api.PhaseLog;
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
import java.util.Set;
import java.util.TreeMap;

/**
 * Maps Sling {@link Job} instances to the console transport model.
 */
public final class JobMapper {

    private static final DateTimeFormatter ISO = DateTimeFormatter
            .ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSXXX")
            .withZone(ZoneOffset.UTC);
    private static final int MAX_PROPERTIES = 200;
    private static final int MAX_PHASES = 40;
    private static final int MAX_PROPERTY_LENGTH = 4000;

    private JobMapper() {
    }

        /** Normalised buckets, named once: they are compared against in six places. */
    private static final String ACTIVE = "ACTIVE";
    private static final String QUEUED = "QUEUED";
    private static final String SUCCEEDED = "SUCCEEDED";
    private static final String FAILED = "FAILED";

    public static String state(Job job) {
        Job.JobState state = job.getJobState();
        if (state == null) {
            return FAILED;
        }
        return switch (state) {
            // Four buckets are the platform's own names; the failure family collapses into one.
            case GIVEN_UP, ERROR, DROPPED -> FAILED;
            default -> state.name();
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
        return toDto(job, catalog, includeDetails, capabilities, settings, queueState, queueSuspended,
                requeuedAs, annotations, null);
    }

    /**
     * @param activeInstances T8.2: the {@code slingId}s the heartbeat registry reports as live.
     *                        {@code null} means the topology is unknown, in which case nothing is
     *                        flagged - see {@link #orphaned(Job, Set)}.
     */
    public static JobDtos.Job toDto(Job job, TopicCatalog catalog, boolean includeDetails,
                                    JobDtos.Capabilities capabilities, JobManagerSettings settings,
                                    JobDtos.QueueState queueState, boolean queueSuspended,
                                    String requeuedAs, Annotations annotations,
                                    Set<String> activeInstances) {
        Annotations notes = annotations == null ? Annotations.NONE : annotations;
        String state = state(job);
        String slingState = rawState(job);
        Instant created = instant(job.getCreated());
        Instant started = instant(job.getProcessingStarted());
        Instant finished = instant(job.getFinishedDate());
        Instant end = finished;
        if (end == null && ACTIVE.equals(state)) {
            // A running job has no finish date; its duration is measured to now.
            end = Instant.now();
        }
        Long durationMs = started != null && end != null ? Math.max(0, end.toEpochMilli() - started.toEpochMilli()) : null;
        int step = Math.max(0, job.getFinishedProgressStep());
        int steps = Math.max(0, job.getProgressStepCount());
        Integer percent = percent(step, steps, state);
        String topic = job.getTopic();
        // One redaction pass, before the log is parsed as well as before it is returned: the phase
        // rows carry the same free text, so redacting only the `log` list left the token visible in
        // `phases[].text`.
        String[] rawLog = job.getProgressLog();
        String[] redactedLog = includeDetails && rawLog != null ? redactAll(rawLog) : rawLog;
        List<JobDtos.Phase> phases = includeDetails
                ? phases(redactedLog, step, steps, state) : List.of();
        List<String> log = includeDetails && redactedLog != null
                ? java.util.Arrays.asList(redactedLog) : null;
        Map<String, Object> properties = includeDetails ? properties(job, settings) : null;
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
                slaBreached(notes.slaMinutes(), created, finished, state),
                orphaned(job, activeInstances));
    }

    /**
     * T8.2: true when a <em>pinned</em> job is non-terminal and the instance it is pinned to is not
     * in the heartbeat registry.
     *
     * <p>Rules, each of which exists because the alternative lies:</p>
     * <ul>
     *   <li>A {@code null} active set means the topology is unknown, so nothing is flagged. Treating
     *       an unreadable registry as "no instance is alive" would flag every active job at once.</li>
     *   <li>A terminal job is never flagged: its instance no longer matters, and flagging finished
     *       work trains operators to ignore the pill.</li>
     *   <li>Only {@code targetInstance} is judged. For an unpinned job the only other fact is
     *       <em>which pod enqueued it</em> — that pod may have scaled down while another pod is
     *       running the job perfectly well, so using it produced false positives. An unpinned job
     *       carries no executing instance and is therefore not flagged.</li>
     * </ul>
     */
    public static boolean orphaned(Job job, Set<String> activeInstances) {
        if (activeInstances == null || job == null || terminal(job)) {
            return false;
        }
        String instance = job.getTargetInstance();
        return instance != null && !instance.isBlank() && !activeInstances.contains(instance);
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
        java.time.Instant end = finished;
        if (end == null && (ACTIVE.equals(state) || QUEUED.equals(state))) {
            end = java.time.Instant.now();
        }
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
            // One parser for the format: the same class a producing bundle calls to write the line.
            for (String line : progressLog) {
                // Blank lines and lines that are not phase markers are both "nothing to add": one
                // guard keeps the loop to a single continue.
                PhaseLog.Parsed parsed = line == null || line.isBlank()
                        ? null : PhaseLog.parse(line).orElse(null);
                if (parsed != null) {
                    phases.put(parsed.number(), new JobDtos.Phase(parsed.number(), parsed.line(),
                            parsed.text(), phaseStatus(parsed.number(), completedStep, state)));
                }
            }
        }
        int steps = Math.clamp(stepCount, 0, MAX_PHASES);
        for (int number = 1; number <= steps; number++) {
            phases.putIfAbsent(number, new JobDtos.Phase(number, "",
                    "Step " + number + " of " + steps, phaseStatus(number, completedStep, state)));
        }
        return new ArrayList<>(phases.values());
    }

    private static String phaseStatus(int number, int completedStep, String state) {
        if (SUCCEEDED.equals(state) || completedStep >= number) {
            return "COMPLETED";
        }
        if (ACTIVE.equals(state) && completedStep == number - 1) {
            return "IN_PROGRESS";
        }
        if (FAILED.equals(state) && completedStep == number - 1) {
            return "FAILED";
        }
        return "PENDING";
    }

    private static Integer percent(int step, int steps, String state) {
        if (SUCCEEDED.equals(state)) {
            return 100;
        }
        if (steps <= 0) {
            return null;
        }
        return Math.clamp(Math.round((step * 100f) / steps), 0, 100);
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

    /**
     * The detail property map: platform bookkeeping is dropped, every payload name is kept and a
     * sensitive value is replaced with {@link #REDACTED}.
     *
     * <p>Names are kept on purpose. Dropping a `token` row left support unable to tell "the token
     * was wrong" from "there was no token"; a {@code [REDACTED]} placeholder answers the first
     * question without exposing the value. The map is redacted here, before the DTO exists, so the
     * JSON, the CSV and the job popup - all of which read the DTO - cannot bypass it.</p>
     */
    private static Map<String, Object> properties(Job job, JobManagerSettings settings) {
        Map<String, Object> values = new LinkedHashMap<>();
        List<String> names = new ArrayList<>(job.getPropertyNames());
        names.sort(Comparator.naturalOrder());
        for (String name : names) {
            if (name == null || values.size() >= MAX_PROPERTIES
                    || name.startsWith("event.job.") || name.startsWith("slingevent:")
                    || name.startsWith("jcr:") || name.startsWith("rep:")) {
                continue;
            }
            Object value = job.getProperty(name);
            if (value != null) {
                values.put(name, format(value));
            }
        }
        return redactProperties(values, settings == null ? null : settings.redactPropertyPatterns());
    }

    /** The placeholder a redacted property value is replaced with. The name is never replaced. */
    public static final String REDACTED = "[REDACTED]";

    /**
     * Replaces the value of every property whose <em>name</em> is sensitive; the name survives.
     *
     * <p>Two rules apply together: the configured glob patterns (Phase 9), and the built-in
     * credential allowlist, which is the floor. An operator who configures patterns adds to the
     * floor and cannot switch it off - a typo in the list must not start printing tokens.</p>
     *
     * <p>The input map is not mutated, and a map that needs no change is returned as it is, so the
     * common case costs nothing.</p>
     */
    public static Map<String, Object> redactProperties(Map<String, Object> properties,
                                                       List<java.util.regex.Pattern> patterns) {
        if (properties == null || properties.isEmpty()) {
            return properties;
        }
        Map<String, Object> redacted = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : properties.entrySet()) {
            String name = entry.getKey();
            redacted.put(name, redactName(name, patterns) ? REDACTED : entry.getValue());
        }
        return redacted;
    }

    /** Whether this property name is sensitive by the configured patterns or the built-in rule. */
    private static boolean redactName(String name, List<java.util.regex.Pattern> patterns) {
        if (name == null) {
            return false;
        }
        if (isSensitive(name)) {
            return true;
        }
        if (patterns == null || patterns.isEmpty()) {
            return false;
        }
        for (java.util.regex.Pattern pattern : patterns) {
            if (pattern != null && pattern.matcher(name).matches()) {
                return true;
            }
        }
        return false;
    }

    /**
     * The one allowlist shared by the detail DTO, the scheduled exporter and the quarantine
     * snapshot: platform keys are dropped, values are formatted, sensitive values are replaced with
     * {@link #REDACTED} (the name survives) and the whole map is capped. {@code omitted} says
     * whether the cap or the length limit dropped anything a caller might have expected, so a
     * snapshot never pretends to be complete.
     *
     * <p>Dropping a sensitive <em>name</em> used to be the behaviour; keeping it and redacting the
     * value is what lets an operator see which payload keys a failure carried without seeing their
     * values. The redaction happens here, before the payload is stored or exported, so no reader can
     * opt out of it.</p>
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
                    || name.startsWith("sling:") || name.startsWith("jcr:") || name.startsWith("rep:")) {
                // Platform keys are not payload: dropping them is not a truncation, so the flag
                // stays false and "payload truncated" keeps meaning what it says.
                continue;
            }
            Object value = source.get(name);
            if (value == null) {
                continue;
            }
            String text = redactName(name, null) ? REDACTED : format(value);
            // Size the cap on the value as it exists, not on the already length-limited rendering,
            // or a huge value would slip under the ceiling and lose its tail silently.
            String raw = REDACTED.equals(text) ? REDACTED
                    : value instanceof String string ? string : text;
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
        // Bearer first: the generic rule below would consume the word "Bearer" as if it were the
        // credential and leave the token itself in place.
        String bearer = BEARER_IN_TEXT.matcher(value).replaceAll("$1 [redacted]");
        return SECRET_IN_TEXT.matcher(bearer).replaceAll("$1$2[redacted]");
    }

    /**
     * {@code Authorization: Bearer <jwt>} needs its own rule: the generic pattern consumes the word
     * "Bearer" as the credential and leaves the token itself in the text.
     */
    private static final java.util.regex.Pattern BEARER_IN_TEXT = java.util.regex.Pattern.compile(
            "(?i)\\b(bearer)\\s+([A-Za-z0-9._~+/=-]{8,})");

    /** Redacts every line of a job progress log. */
    private static String[] redactAll(String[] lines) {
        String[] redacted = new String[lines.length];
        for (int index = 0; index < lines.length; index++) {
            redacted[index] = redactText(lines[index]);
        }
        return redacted;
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

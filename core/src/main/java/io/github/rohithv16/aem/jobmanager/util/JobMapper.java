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
import java.util.Comparator;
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
    /** Payload caps shared with the trigger endpoint, so a created job obeys the same bounds a read does. */
    public static final int MAX_PROPERTIES = 200;
    private static final int MAX_PHASES = 40;
    public static final int MAX_PROPERTY_LENGTH = 4000;
    private static final String REDACTED_LOWER = "[redacted]";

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
        return !ACTIVE.equals(state) && !QUEUED.equals(state);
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
        return toDtoWithDetails(job, catalog, includeDetails, capabilities, settings, Details.NONE);
    }

    public static JobDtos.Job toDto(Job job, TopicCatalog catalog, boolean includeDetails,
                                    JobDtos.Capabilities capabilities, JobManagerSettings settings,
                                    JobDtos.QueueState queueState) {
        return toDtoWithDetails(job, catalog, includeDetails, capabilities, settings,
                new Details(queueState, false, null, Annotations.NONE, null));
    }

    public static JobDtos.Job toDto(Job job, TopicCatalog catalog, boolean includeDetails,
                                    JobDtos.Capabilities capabilities, JobManagerSettings settings,
                                    JobDtos.QueueState queueState, boolean queueSuspended) {
        return toDtoWithDetails(job, catalog, includeDetails, capabilities, settings,
                new Details(queueState, queueSuspended, null, Annotations.NONE, null));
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

    /** Optional per-call mapping context, grouped so the mapper does not take ten parameters. */
    public record Details(JobDtos.QueueState queueState, boolean queueSuspended,
                          String requeuedAs, Annotations annotations,
                          Set<String> activeInstances) {

        public static final Details NONE = new Details(null, false, null, Annotations.NONE, null);
    }

    public static JobDtos.Job toDtoWithDetails(Job job, TopicCatalog catalog, boolean includeDetails,
                                               JobDtos.Capabilities capabilities,
                                               JobManagerSettings settings, Details details) {
        Details view = details == null ? Details.NONE : details;
        Annotations notes = view.annotations() == null ? Annotations.NONE : view.annotations();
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
                JobActionPolicy.decide(job, capabilities, catalog, settings, view.queueSuspended());
        ActionDecisions actions = actionDecisions(decisions);
        String topicLabel = catalog == null ? TopicLabels.format(topic) : catalog.label(topic);
        return new JobDtos.Job(
                job.getId(),
                topic,
                topicLabel,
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
                actions.allowed(),
                actions.blocked(),
                lineage(job, "ajm:requeuedFrom"),
                lineage(job, "ajm:requeuedAt"),
                lineage(job, "ajm:requeuedBy"),
                lineage(job, "ajm:rootJobId"),
                job.getCreatedInstance(),
                job.getTargetInstance(),
                view.queueState(),
                view.requeuedAs(),
                notes.site(),
                notes.owner(),
                slaBreached(notes.slaMinutes(), created, finished, state),
                orphaned(job, view.activeInstances()));
    }

    private record ActionDecisions(List<String> allowed, Map<String, String> blocked) {
    }

    private static ActionDecisions actionDecisions(
            Map<JobActionPolicy.Action, JobActionPolicy.Decision> decisions) {
        List<String> allowed = new ArrayList<>();
        Map<String, String> blocked = new LinkedHashMap<>();
        for (JobActionPolicy.Decision decision : decisions.values()) {
            if (decision.allowed()) {
                allowed.add(decision.action().name());
            } else {
                blocked.put(decision.action().name(), decision.reason());
            }
        }
        return new ActionDecisions(List.copyOf(allowed),
                java.util.Collections.unmodifiableMap(new LinkedHashMap<>(blocked)));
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
            return FAILED;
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
        List<java.util.regex.Pattern> patterns =
                settings == null ? null : settings.redactPropertyPatterns();
        for (String name : names) {
            if (name == null || values.size() >= MAX_PROPERTIES
                    || name.startsWith("event.job.") || name.startsWith("slingevent:")
                    || name.startsWith("jcr:") || name.startsWith("rep:")) {
                continue;
            }
            Object value = job.getProperty(name);
            if (value != null) {
                // Scrub nested structures before formatting so configured pattern names do not
                // survive inside a map/array that is about to become one display string.
                values.put(name, format(scrubValue(value, patterns)));
            }
        }
        return redactProperties(values, patterns);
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
            redacted.put(name, redactName(name, patterns) ? REDACTED
                    : scrubValue(entry.getValue(), patterns));
        }
        return redacted;
    }

    /** Scrubs inline credentials from a property value without changing its primitive type. */
    private static Object scrubValue(Object value, List<java.util.regex.Pattern> patterns) {
        if (value instanceof String string) {
            return redactText(string);
        }
        if (value instanceof Map<?, ?> map) {
            Map<Object, Object> copy = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                Object nested = entry.getValue();
                copy.put(entry.getKey(),
                        entry.getKey() instanceof String key && redactName(key, patterns)
                                ? REDACTED : scrubValue(nested, patterns));
            }
            return copy;
        }
        if (value instanceof java.util.Collection<?> collection) {
            List<Object> copy = new ArrayList<>(collection.size());
            for (Object item : collection) {
                copy.add(scrubValue(item, patterns));
            }
            return copy;
        }
        if (value != null && value.getClass().isArray()) {
            int length = java.lang.reflect.Array.getLength(value);
            List<Object> copy = new ArrayList<>(length);
            for (int index = 0; index < length; index++) {
                copy.add(scrubValue(java.lang.reflect.Array.get(value, index), patterns));
            }
            return copy;
        }
        return value;
    }

    /** Public name-only check for diagnostics/notifications that redact one key at a time. */
    public static boolean isSensitiveName(String name, List<java.util.regex.Pattern> patterns) {
        return redactName(name, patterns);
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
     * The one allowlist shared by the detail DTO and the quarantine snapshot: platform keys are
     * dropped, values are formatted, sensitive values are replaced with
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
        return sanitize(source, maxBytes, null);
    }

    public static Sanitized sanitize(Map<String, Object> source, int maxBytes,
                                     List<java.util.regex.Pattern> patterns) {
        Map<String, Object> values = new LinkedHashMap<>();
        if (source == null) {
            return new Sanitized(values, false);
        }
        List<String> names = new ArrayList<>(source.keySet());
        names.sort(Comparator.naturalOrder());
        Budget budget = new Budget();
        for (String name : names) {
            if (!isPlatformKey(name)) {
                Object value = source.get(name);
                if (value != null) {
                    addSanitizedEntry(name, value, maxBytes, patterns, values, budget);
                }
            }
        }
        return new Sanitized(values, budget.omitted);
    }

    private static void addSanitizedEntry(String name, Object value, int maxBytes,
            List<java.util.regex.Pattern> patterns, Map<String, Object> values, Budget budget) {
        SanitizeEntry entry = sanitizeEntry(name, value, patterns);
        int size = name.length() + entry.raw().length();
        if (values.size() >= MAX_PROPERTIES || budget.bytes + size > maxBytes) {
            budget.omitted = true;
        } else {
            if (entry.text().length() < entry.raw().length()) {
                budget.omitted = true;
            }
            values.put(name, entry.text());
            budget.bytes += size;
        }
    }

    private static SanitizeEntry sanitizeEntry(String name, Object value,
            List<java.util.regex.Pattern> patterns) {
        boolean sensitive = redactName(name, patterns);
        if (sensitive) {
            return new SanitizeEntry(REDACTED, REDACTED);
        }
        if (value instanceof String string) {
            String scrubbed = redactText(string);
            return new SanitizeEntry(limit(scrubbed), scrubbed);
        }
        String rendered = format(scrubValue(value, patterns));
        return new SanitizeEntry(rendered, rendered);
    }

    private record SanitizeEntry(String text, String raw) {
    }

    private static final class Budget {
        private int bytes;
        private boolean omitted;
    }

    /** A sanitized typed property map, the type tags needed to restore dates/arrays, and omissions. */
    public record TypedSanitized(Map<String, Object> properties, Map<String, String> types,
                                 boolean omitted) {
    }

    /**
     * The quarantine variant of {@link #sanitize(Map, int)} that keeps numbers, booleans,
     * dates and arrays typed across the JSON round-trip instead of turning every value into text.
     * Credential-shaped names still lose their value and inline secrets are scrubbed from strings.
     */
    public static TypedSanitized sanitizeTyped(Map<String, Object> source, int maxBytes,
                                               List<java.util.regex.Pattern> patterns) {
        Map<String, Object> values = new LinkedHashMap<>();
        Map<String, String> types = new LinkedHashMap<>();
        if (source == null) {
            return new TypedSanitized(values, types, false);
        }
        List<String> names = new ArrayList<>(source.keySet());
        names.sort(Comparator.naturalOrder());
        Budget budget = new Budget();
        for (String name : names) {
            if (!isPlatformKey(name)) {
                Object value = source.get(name);
                if (value != null) {
                    addTypedEntry(name, value, maxBytes, patterns, values, types, budget);
                }
            }
        }
        return new TypedSanitized(values, types, budget.omitted);
    }

    private static void addTypedEntry(String name, Object value, int maxBytes,
            List<java.util.regex.Pattern> patterns, Map<String, Object> values,
            Map<String, String> types, Budget budget) {
        StoredValue stored = storedValue(value, redactName(name, patterns), patterns);
        int size = name.length() + stored.raw().length();
        if (values.size() >= MAX_PROPERTIES || budget.bytes + size > maxBytes) {
            budget.omitted = true;
        } else {
            if (stored.truncated()) {
                budget.omitted = true;
            }
            values.put(name, stored.value());
            if (stored.type() != null) {
                types.put(name, stored.type());
            }
            budget.bytes += size;
        }
    }

    private static StoredValue storedValue(Object value, boolean sensitive,
                                           List<java.util.regex.Pattern> patterns) {
        if (sensitive) {
            return new StoredValue(REDACTED, null, REDACTED, false);
        }
        if (value instanceof String string) {
            String scrubbed = redactText(string);
            String stored = limit(scrubbed);
            return new StoredValue(stored, null, scrubbed, stored.length() < scrubbed.length());
        }
        if (value instanceof Number number) {
            return new StoredValue(number, "number:" + number.getClass().getName(),
                    String.valueOf(number), false);
        }
        if (value instanceof Boolean) {
            return new StoredValue(value, null, String.valueOf(value), false);
        }
        if (value instanceof Character character) {
            return new StoredValue(redactText(String.valueOf(character)), null,
                    String.valueOf(character), false);
        }
        if (value instanceof java.util.Date date) {
            String iso = iso(date.toInstant());
            return new StoredValue(iso, "date", iso, false);
        }
        if (value instanceof java.util.Calendar calendar) {
            String iso = iso(calendar.toInstant());
            return new StoredValue(iso, "calendar", iso, false);
        }
        if (value.getClass().isArray()) {
            return storedArray(value, patterns);
        }
        if (value instanceof java.util.Collection<?> collection) {
            return storedCollection(value, collection, patterns);
        }
        if (value instanceof Map<?, ?> map) {
            String raw = format(value);
            return new StoredValue(scrubValue(map, patterns), null, raw, false);
        }
        String rendered = redactText(format(value));
        return new StoredValue(rendered, null, rendered, rendered.length() < format(value).length());
    }

    private static StoredValue storedArray(Object value, List<java.util.regex.Pattern> patterns) {
        int length = java.lang.reflect.Array.getLength(value);
        List<Object> items = new ArrayList<>(length);
        boolean truncated = false;
        for (int index = 0; index < length; index++) {
            SanitizedItem item = sanitizeArrayItem(java.lang.reflect.Array.get(value, index),
                    patterns);
            items.add(item.value());
            truncated = truncated || item.truncated();
        }
        return new StoredValue(items, "array:" + value.getClass().getComponentType().getName(),
                format(value), truncated);
    }

    private static StoredValue storedCollection(Object value,
            java.util.Collection<?> collection, List<java.util.regex.Pattern> patterns) {
        List<Object> items = new ArrayList<>(collection.size());
        for (Object item : collection) {
            items.add(sanitizeCollectionItem(item, patterns));
        }
        return new StoredValue(items, "list", format(value), false);
    }

    private static SanitizedItem sanitizeArrayItem(Object item,
                                                   List<java.util.regex.Pattern> patterns) {
        return switch (item) {
            case null -> new SanitizedItem(null, false);
            case String text -> {
                String scrubbed = redactText(text);
                String limited = limit(scrubbed);
                yield new SanitizedItem(limited, limited.length() < scrubbed.length());
            }
            case Character character ->
                    new SanitizedItem(redactText(String.valueOf(character)), false);
            case Map<?, ?> ignored -> new SanitizedItem(scrubValue(item, patterns), false);
            case java.util.Collection<?> ignored ->
                    new SanitizedItem(scrubValue(item, patterns), false);
            default -> item != null && item.getClass().isArray()
                    ? new SanitizedItem(scrubValue(item, patterns), false)
                    : new SanitizedItem(item, false);
        };
    }

    private static Object sanitizeCollectionItem(Object item,
                                                 List<java.util.regex.Pattern> patterns) {
        return switch (item) {
            case null -> null;
            case String text -> redactText(text);
            case Character character -> redactText(String.valueOf(character));
            case Map<?, ?> ignored -> scrubValue(item, patterns);
            case java.util.Collection<?> ignored -> scrubValue(item, patterns);
            default -> item != null && item.getClass().isArray()
                    ? scrubValue(item, patterns) : item;
        };
    }

    private record StoredValue(Object value, String type, String raw, boolean truncated) {
    }

    private record SanitizedItem(Object value, boolean truncated) {
    }

    private static boolean isPlatformKey(String name) {
        return name == null || name.startsWith("event.job.") || name.startsWith("slingevent:")
                || name.startsWith("sling:") || name.startsWith("jcr:") || name.startsWith("rep:");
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
                || lower.contains("passphrase") || lower.contains("passcode")
                || lower.endsWith("pass") || lower.equals("key") || lower.endsWith("_key")
                || lower.endsWith("-key") || lower.startsWith("key_")
                // Camel-case suffixes such as signingKey/clientKey are key material, while a
                // lowercase word that merely ends in "key" (monkey) is not.
                || name.endsWith("Key") || name.endsWith("Passphrase");
    }

    /**
     * Scrubs credential-shaped fragments out of free text (result messages, progress log lines).
     * Names are covered by {@link #isSensitive(String)}; this covers values that mention a secret
     * inline, which a viewer-level read would otherwise expose.
     */
    @SuppressWarnings({"java:S5843", "java:S5855", "java:S5869"})
    private static final String SENSITIVE_KEY = "[\\w.-]*"
            + "(?:password|passwd|pwd|passphrase|passcode|secret|token|api[_-]?key"
            + "|authorization|credential|private[_-]?key|cookie|session|dsn"
            // Disable case folding only for the last alternative; the group restores it.
            + "|connection[_-]?string|auth(?!or)|(?-i)Key)[\\w.-]*";

    /** JSON/quoted key form, including values with spaces: {"password":"foo bar"}. */
    @SuppressWarnings({"java:S5843", "java:S5852", "java:S5998", "java:S8786"})
    private static final java.util.regex.Pattern JSON_SECRET = java.util.regex.Pattern.compile(
            "(?i)([\"']" + SENSITIVE_KEY + "[\"']\\s*:\\s*)"
                    + "(\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*'|[^,}\\]\\s]+)");

    /** Authorization headers, including Basic and scheme-prefixed credentials. */
    @SuppressWarnings({"java:S5843", "java:S5852", "java:S5998", "java:S8786"})
    private static final java.util.regex.Pattern AUTH_HEADER_IN_TEXT =
            java.util.regex.Pattern.compile(
                    "(?i)\\b((?:proxy-)?authorization)(\\s*[:=]\\s*)"
                            + "(?:(bearer|basic)\\s+)?"
                            + "(\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*'|[^\\s,;}\\]]+)");

    /** Snake_case, camelCase and ordinary key assignments; quoted values may contain spaces. */
    @SuppressWarnings({"java:S5843", "java:S5852", "java:S5998", "java:S8786"})
    private static final java.util.regex.Pattern SECRET_IN_TEXT = java.util.regex.Pattern.compile(
            "(?i)(?<![\\w.-])(" + SENSITIVE_KEY + ")(\\s*[:=]\\s*|\\s+)"
                    + "(\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*'|[^\\s,;]+)");

    /** Scrubs credential-shaped values out of free text; public for the quarantine path. */
    public static String redactText(String value) {
        if (value == null || value.isEmpty()) {
            return value;
        }
        // Every rule needs one of these key words or an auth scheme word. Most result messages and
        // property values hit none of them, so skip the three regex passes entirely.
        String lower = value.toLowerCase(Locale.ROOT);
        if (!mayContainSecret(lower)) {
            return value;
        }
        // JSON/quoted keys first, so a quoted value with spaces is replaced as one credential.
        String text = replaceJsonSecrets(value);
        // Authorization headers before the generic rule: otherwise the rule consumes the scheme
        // word ("Bearer"/"Basic") and leaves the actual credential in place.
        text = replaceAuthHeaders(text);
        // Standalone Bearer tokens, regardless of their length.
        text = BEARER_IN_TEXT.matcher(text).replaceAll("$1 [redacted]");
        return replaceAssignments(text);
    }

    private static boolean mayContainSecret(String lower) {
        return lower.contains("password") || lower.contains("passwd") || lower.contains("pwd")
                || lower.contains("passphrase") || lower.contains("passcode")
                || lower.contains("secret") || lower.contains("token") || lower.contains("key")
                || lower.contains("auth") || lower.contains("credential")
                || lower.contains("cookie") || lower.contains("session")
                || lower.contains("dsn") || lower.contains("connection")
                || lower.contains("bearer");
    }

    private static String replaceJsonSecrets(String input) {
        java.util.regex.Matcher matcher = JSON_SECRET.matcher(input);
        StringBuilder builder = new StringBuilder();
        int last = 0;
        while (matcher.find()) {
            builder.append(input, last, matcher.start());
            builder.append(matcher.group(1));
            builder.append(replacement(matcher.group(2)));
            last = matcher.end();
        }
        builder.append(input, last, input.length());
        return builder.toString();
    }

    private static String replaceAuthHeaders(String input) {
        java.util.regex.Matcher matcher = AUTH_HEADER_IN_TEXT.matcher(input);
        StringBuilder builder = new StringBuilder();
        int last = 0;
        while (matcher.find()) {
            builder.append(input, last, matcher.start());
            builder.append(matcher.group(1)).append(matcher.group(2));
            builder.append(REDACTED_LOWER);
            last = matcher.end();
        }
        builder.append(input, last, input.length());
        return builder.toString();
    }

    private static String replaceAssignments(String input) {
        java.util.regex.Matcher matcher = SECRET_IN_TEXT.matcher(input);
        StringBuilder builder = new StringBuilder();
        int last = 0;
        while (matcher.find()) {
            builder.append(input, last, matcher.start());
            String raw = matcher.group(3);
            if (isRedacted(raw)) {
                builder.append(input, matcher.start(), matcher.end());
            } else {
                builder.append(matcher.group(1)).append(matcher.group(2));
                builder.append(replacement(raw));
            }
            last = matcher.end();
        }
        builder.append(input, last, input.length());
        return builder.toString();
    }

    private static boolean isRedacted(String raw) {
        return REDACTED_LOWER.equals(raw) || "\"[redacted]\"".equals(raw)
                || "'[redacted]'".equals(raw);
    }

    private static String replacement(String raw) {
        if (raw.startsWith("\"")) {
            return "\"[redacted]\"";
        }
        if (raw.startsWith("'")) {
            return "'[redacted]'";
        }
        return REDACTED_LOWER;
    }

    /**
     * Standalone {@code Bearer <token>} needs its own rule: the generic pattern consumes the word
     * "Bearer" as if it were the credential and leaves the token itself in the text.
     */
    private static final java.util.regex.Pattern BEARER_IN_TEXT = java.util.regex.Pattern.compile(
            "(?i)\\b(bearer)\\s+([^\\s\"',;]+)");

    /** Redacts every line of a job progress log. */
    private static String[] redactAll(String[] lines) {
        String[] redacted = new String[lines.length];
        for (int index = 0; index < lines.length; index++) {
            redacted[index] = redactText(lines[index]);
        }
        return redacted;
    }

    public static String format(Object value) {
        if (value instanceof java.util.Calendar calendar) {
            return iso(calendar.toInstant());
        }
        if (value instanceof java.util.Date date) {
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

    private static Instant instant(java.util.Calendar value) {
        return value == null ? null : value.toInstant();
    }

    public static String iso(Instant value) {
        return value == null ? null : ISO.format(value);
    }
}

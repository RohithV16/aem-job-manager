package io.github.rohithv16.aem.jobmanager.util;

import io.github.rohithv16.aem.jobmanager.api.PhaseLog;
import io.github.rohithv16.aem.jobmanager.api.support.JobActionPolicy;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.service.TopicCatalog;
import org.apache.sling.event.jobs.Job;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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

    /**
     * A single free-text line is bounded before the redaction regexes run: an unbounded hostile
     * result message must not make the regex passes or their allocations linear in attacker input.
     */
    private static final int MAX_REDACT_LINE_LENGTH = 8 * 1024;
    private static final String REDACT_LINE_TRUNCATED = "…[truncated]";
    /** Hard cap on array/collection/map elements before any boxing or JSON serialisation. */
    private static final int MAX_CONTAINER_ITEMS = 1024;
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
     * <p>{@code allowedActions} and {@code blockedReasons} are the matrix result: a client that
     * renders from them and the endpoint that enforces the write cannot disagree. A null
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
                new Details(queueState, false, null, Annotations.NONE));
    }

    public static JobDtos.Job toDto(Job job, TopicCatalog catalog, boolean includeDetails,
                                    JobDtos.Capabilities capabilities, JobManagerSettings settings,
                                    JobDtos.QueueState queueState, boolean queueSuspended) {
        return toDtoWithDetails(job, catalog, includeDetails, capabilities, settings,
                new Details(queueState, queueSuspended, null, Annotations.NONE));
    }

    /**
     * Annotations that describe a job but never change what may be done to it.
     *
     * @param site      owning site from the ownership registry, or null when nothing claims it
     * @param slaMinutes the owner's SLA; 0 disables the breached flag
     */
    public record Annotations(String site, String owner, int slaMinutes) {

        public static final Annotations NONE = new Annotations(null, null, 0);
    }

    /** Optional per-call mapping context, grouped so the mapper does not take ten parameters. */
    public record Details(JobDtos.QueueState queueState, boolean queueSuspended,
                          String requeuedAs, Annotations annotations) {

        public static final Details NONE = new Details(null, false, null, Annotations.NONE);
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
                slaBreached(notes.slaMinutes(), created, finished, state));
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
     * JSON and the job popup, which read the DTO, cannot bypass it; the CSV exports do not carry a
     * properties map at all.</p>
     */
    private static Map<String, Object> properties(Job job, JobManagerSettings settings) {
        Map<String, Object> values = new LinkedHashMap<>();
        List<String> names = new ArrayList<>(job.getPropertyNames());
        names.sort(Comparator.naturalOrder());
        List<java.util.regex.Pattern> patterns =
                settings == null ? null : settings.redactPropertyPatterns();
        for (String name : names) {
            if (values.size() >= MAX_PROPERTIES || isPlatformKey(name)) {
                continue;
            }
            if (isSensitiveName(name, patterns)) {
                values.put(name, REDACTED);
                continue;
            }
            Object value = job.getProperty(name);
            if (value != null) {
                // Scrub every leaf (including non-String CharSequences/custom objects) before
                // formatting so configured pattern names do not survive inside a map/array and
                // container text is not re-scrubbed after formatting (which would eat its closing
                // brace/bracket).
                Object scrubbed = scrubValue(value, patterns);
                values.put(name, format(scrubbed));
            }
        }
        return values;
    }

    /** The placeholder a redacted property value is replaced with. The name is never replaced. */
    public static final String REDACTED = "[REDACTED]";

    /**
     * Replaces the value of every property whose <em>name</em> is sensitive; the name survives.
     *
     * <p>Two rules apply together: the configured glob patterns, and the built-in
     * sensitive-name denylist, which is the floor. An operator who configures patterns adds to the
     * floor and cannot switch it off - a typo in the list must not start printing tokens.</p>
     *
     * <p>The input map is not mutated; a non-empty map always produces a new map, while null or
     * empty input is returned unchanged.</p>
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
        return scrubValue(value, patterns, 0);
    }

    /**
     * Bounded variant used inside quarantine sanitisation. {@code remainingBytes <= 0} means the
     * budget is enforced by the caller's outer loop, not here; otherwise nested containers stop as
     * soon as their serialized UTF-8 cost exceeds the budget.
     */
    private static Object scrubValue(Object value, List<java.util.regex.Pattern> patterns,
                                     int remainingBytes) {
        if (value instanceof String string) {
            return redactText(string);
        }
        if (value instanceof CharSequence sequence) {
            return redactText(sequence.toString());
        }
        if (value instanceof Map<?, ?> map) {
            Map<Object, Object> copy = new LinkedHashMap<>();
            int bytes = 2;
            int index = 0;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (index++ >= MAX_CONTAINER_ITEMS) {
                    break;
                }
                Object originalKey = entry.getKey();
                Object key = scrubbedKey(originalKey);
                Object nested = entry.getValue();
                // redactName runs on the rendered key so a non-String key that reads as a
                // sensitive name (or matches a configured glob) cannot carry a raw value.
                Object scrubbed = key instanceof String text && redactName(text, patterns)
                        ? REDACTED : scrubValue(nested, patterns, remainingBytes);
                int cost = budgetSize(key) + 1 + budgetSize(scrubbed)
                        + (copy.isEmpty() ? 0 : 1);
                if (remainingBytes > 0 && bytes + cost > remainingBytes) {
                    break;
                }
                copy.put(key, scrubbed);
                bytes += cost;
            }
            return copy;
        }
        if (value instanceof java.util.Collection<?> collection) {
            List<Object> copy = new ArrayList<>(Math.min(collection.size(), 64));
            int bytes = 2;
            int index = 0;
            for (Object item : collection) {
                if (index++ >= MAX_CONTAINER_ITEMS) {
                    break;
                }
                Object scrubbed = scrubValue(item, patterns, remainingBytes);
                int cost = budgetSize(scrubbed) + (copy.isEmpty() ? 0 : 1);
                if (remainingBytes > 0 && bytes + cost > remainingBytes) {
                    break;
                }
                copy.add(scrubbed);
                bytes += cost;
            }
            return copy;
        }
        if (value != null && value.getClass().isArray()) {
            int length = Math.min(java.lang.reflect.Array.getLength(value), MAX_CONTAINER_ITEMS);
            List<Object> copy = new ArrayList<>(Math.min(length, 64));
            int bytes = 2;
            for (int index = 0; index < length; index++) {
                Object scrubbed = scrubValue(java.lang.reflect.Array.get(value, index),
                        patterns, remainingBytes);
                int cost = budgetSize(scrubbed) + (copy.isEmpty() ? 0 : 1);
                if (remainingBytes > 0 && bytes + cost > remainingBytes) {
                    break;
                }
                copy.add(scrubbed);
                bytes += cost;
            }
            return copy;
        }
        if (value == null || value instanceof Boolean
                || value instanceof java.util.Date || value instanceof java.util.Calendar
                || isStandardNumber(value)) {
            return value;
        }
        return redactText(String.valueOf(value));
    }

    private static boolean isStandardNumber(Object value) {
        return value instanceof Integer || value instanceof Long || value instanceof Short
                || value instanceof Byte || value instanceof Double || value instanceof Float
                || value instanceof java.math.BigDecimal || value instanceof java.math.BigInteger;
    }

    /** Renders every map key and scrubs it so serialising or formatting cannot leak credentials. */
    private static Object scrubbedKey(Object key) {
        if (key == null) {
            return null;
        }
        return redactText(key instanceof String text ? text : String.valueOf(key));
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
        // The quarantine budget is measured against the serialized JSON entry: escaped key and
        // value text plus quotes, the colon and a brace/comma reserve.
        int size = jsonStringBytes(name) + 1 + jsonStringBytes(entry.text()) + 2;
        if (values.size() >= MAX_PROPERTIES || budget.bytes + size > maxBytes) {
            budget.omitted = true;
        } else {
            if (entry.text().length() < entry.raw().length() || entry.truncated()) {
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
            return new SanitizeEntry(REDACTED, REDACTED, false);
        }
        if (value instanceof String string) {
            String scrubbed = redactText(string);
            boolean truncated = scrubbed.length() > MAX_PROPERTY_LENGTH;
            return new SanitizeEntry(limit(scrubbed), scrubbed, truncated);
        }
        boolean[] truncated = {false};
        Object scrubbed = scrubValue(value, patterns);
        String rendered = format(scrubbed, truncated);
        return new SanitizeEntry(rendered, rendered, truncated[0]);
    }

    private record SanitizeEntry(String text, String raw, boolean truncated) {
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
        int keySize = jsonStringBytes(name) + 1 + 2;
        int remaining = Math.max(0, maxBytes - budget.bytes - keySize);
        StoredValue stored = storedValue(value, redactName(name, patterns), patterns, remaining);
        int size = keySize + stored.bytes();
        // A string shortened by limit is still useful and is kept with omitted=true; a nested
        // container truncated by the byte budget is dropped rather than stored half-empty.
        boolean truncatedContainer = stored.truncated() && !(stored.value() instanceof String);
        if (values.size() >= MAX_PROPERTIES || budget.bytes + size > maxBytes
                || truncatedContainer) {
            budget.omitted = true;
        } else {
            values.put(name, stored.value());
            if (stored.type() != null) {
                types.put(name, stored.type());
            }
            budget.bytes += size;
            if (stored.truncated()) {
                budget.omitted = true;
            }
        }
    }

    private static StoredValue storedValue(Object value, boolean sensitive,
            List<java.util.regex.Pattern> patterns, int remainingBytes) {
        if (sensitive) {
            return new StoredValue(REDACTED, null, REDACTED, false, jsonStringBytes(REDACTED));
        }
        if (value instanceof String string) {
            String scrubbed = redactText(string);
            String stored = limit(scrubbed);
            return new StoredValue(stored, null, scrubbed,
                    scrubbed.length() > MAX_PROPERTY_LENGTH, jsonStringBytes(stored));
        }
        if (value instanceof Number number && isStandardNumber(number)) {
            String raw = String.valueOf(number);
            return new StoredValue(number, "number:" + number.getClass().getName(),
                    raw, false, budgetSize(number));
        }
        if (value instanceof Boolean bool) {
            String raw = String.valueOf(bool);
            return new StoredValue(bool, null, raw, false, utf8Bytes(raw));
        }
        if (value instanceof Character character) {
            String rendered = redactText(String.valueOf(character));
            return new StoredValue(rendered, null, String.valueOf(character), false,
                    jsonStringBytes(rendered));
        }
        if (value instanceof java.util.Date date) {
            String iso = iso(date.toInstant());
            return new StoredValue(iso, "date", iso, false, jsonStringBytes(iso));
        }
        if (value instanceof java.util.Calendar calendar) {
            String iso = iso(calendar.toInstant());
            return new StoredValue(iso, "calendar", iso, false, jsonStringBytes(iso));
        }
        if (value.getClass().isArray()) {
            return storedArray(value, patterns, remainingBytes);
        }
        if (value instanceof java.util.Collection<?> collection) {
            return storedCollection(collection, patterns, remainingBytes);
        }
        if (value instanceof Map<?, ?> map) {
            return storedMap(map, patterns, remainingBytes);
        }
        boolean[] truncated = {false};
        String raw = format(value, truncated);
        String rendered = redactText(raw);
        return new StoredValue(rendered, null, rendered,
                truncated[0] || rendered.length() < raw.length(), jsonStringBytes(rendered));
    }

    /**
     * Streams an array into a bounded list. Both the element count and the serialized UTF-8 byte
     * budget are enforced while iterating, so a large primitive array is never fully boxed or
     * serialised before the cap applies.
     */
    private static StoredValue storedArray(Object value, List<java.util.regex.Pattern> patterns,
            int remainingBytes) {
        int length = java.lang.reflect.Array.getLength(value);
        int capped = Math.min(length, MAX_CONTAINER_ITEMS);
        List<Object> items = new ArrayList<>(Math.min(capped, 64));
        boolean truncated = capped < length;
        int bytes = 2; // []
        for (int index = 0; index < capped; index++) {
            SanitizedItem item = sanitizeArrayItem(java.lang.reflect.Array.get(value, index),
                    patterns);
            if (item.value() instanceof String text && text.endsWith(REDACT_LINE_TRUNCATED)) {
                truncated = true;
                break;
            }
            int cost = budgetSize(item.value()) + (items.isEmpty() ? 0 : 1);
            if (bytes + cost > remainingBytes) {
                truncated = true;
                break;
            }
            items.add(item.value());
            bytes += cost;
            truncated = truncated || item.truncated();
        }
        return new StoredValue(items, "array:" + value.getClass().getComponentType().getName(),
                Integer.toString(bytes), truncated, bytes);
    }

            /** Same incremental budget as {@link #storedArray}, for arbitrary collections. */
    private static StoredValue storedCollection(java.util.Collection<?> collection,
            List<java.util.regex.Pattern> patterns, int remainingBytes) {
        List<Object> items = new ArrayList<>(Math.min(collection.size(), 64));
        boolean truncated = collection.size() > MAX_CONTAINER_ITEMS;
        int bytes = 2; // []
        int index = 0;
        for (Object element : collection) {
            if (index++ >= MAX_CONTAINER_ITEMS) {
                truncated = true;
                break;
        }
            Object item = sanitizeCollectionItem(element, patterns);
            if (item instanceof String text && text.endsWith(REDACT_LINE_TRUNCATED)) {
                truncated = true;
                break;
            }
            int cost = budgetSize(item) + (items.isEmpty() ? 0 : 1);
            if (bytes + cost > remainingBytes) {
                truncated = true;
                break;
            }
            items.add(item);
            bytes += cost;
        }
        return new StoredValue(items, "list", Integer.toString(bytes), truncated, bytes);
    }

            /** Scrubs and serialises a nested map under the incremental byte budget. */
    private static StoredValue storedMap(Map<?, ?> map, List<java.util.regex.Pattern> patterns,
            int remainingBytes) {
        Map<Object, Object> copy = new LinkedHashMap<>();
        boolean truncated = map.size() > MAX_CONTAINER_ITEMS;
        int bytes = 2; // {}
        int index = 0;
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (index++ >= MAX_CONTAINER_ITEMS) {
                truncated = true;
                break;
            }
            Object originalKey = entry.getKey();
            Object key = scrubbedKey(originalKey);
            Object nested = entry.getValue();
            Object scrubbed = key instanceof String text && redactName(text, patterns)
                    ? REDACTED : scrubValue(nested, patterns, remainingBytes);
            int cost = budgetSize(key) + 1 + budgetSize(scrubbed)
                    + (copy.isEmpty() ? 0 : 1);
            if (bytes + cost > remainingBytes) {
                truncated = true;
                break;
            }
            copy.put(key, scrubbed);
            bytes += cost;
        }
        return new StoredValue(copy, null, Integer.toString(bytes), truncated, bytes);
    }

        /** UTF-8 serialized cost of one value, used for the incremental budget. */
    private static int budgetSize(Object value) {
        if (value == null) {
            return 4;
        }
        if (value instanceof Boolean bool) {
            return bool ? 4 : 5;
        }
        if (value instanceof Number number) {
            boolean nonFinite = (number instanceof Double d && !Double.isFinite(d))
                    || (number instanceof Float f && !Float.isFinite(f));
            if (!nonFinite) {
                return number.toString().length();
            }
        }
        if (value instanceof String str) {
            if (needsJsonEscaping(str)) {
                return jsonStringBytes(str);
            }
            return utf8Bytes(str) + 2;
        }
        try {
            return utf8Bytes(Json.MAPPER.writeValueAsString(value));
        } catch (Exception exception) {
            return utf8Bytes(String.valueOf(value));
        }
    }

    private static boolean needsJsonEscaping(String value) {
        for (int index = 0; index < value.length(); index++) {
            char ch = value.charAt(index);
            if (ch < 0x20 || ch == 0x7f || ch == '"' || ch == '\\'
                    || Character.isSurrogate(ch)) {
                return true;
            }
        }
        return false;
    }

    private static int jsonStringBytes(String value) {
        try {
            return utf8Bytes(Json.MAPPER.writeValueAsString(value));
        } catch (Exception exception) {
            // Every UTF-16 code unit can become at most six ASCII bytes (escaped) plus quotes.
            return value.length() * 6 + 2;
        }
    }

    private static int utf8Bytes(String value) {
        return value == null ? 0 : value.getBytes(StandardCharsets.UTF_8).length;
    }

    private static SanitizedItem sanitizeArrayItem(Object item,
                                                   List<java.util.regex.Pattern> patterns) {
        return switch (item) {
            case null -> new SanitizedItem(null, false);
            case String text -> {
                String scrubbed = redactText(text);
                String limited = limit(scrubbed);
                yield new SanitizedItem(limited, scrubbed.length() > MAX_PROPERTY_LENGTH);
            }
            default -> new SanitizedItem(scrubValue(item, patterns, 0), false);
        };
    }

    private static Object sanitizeCollectionItem(Object item,
                                                 List<java.util.regex.Pattern> patterns) {
        return switch (item) {
            case null -> null;
            case String text -> redactText(text);
            default -> scrubValue(item, patterns, 0);
        };
    }

    private record StoredValue(Object value, String type, String raw, boolean truncated,
                               int bytes) {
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
        // Bound the line before the regex passes: a hostile multi-megabyte message must not make
        // regex scanning or StringBuilder growth unbounded.
        String input = value;
        if (input.length() > MAX_REDACT_LINE_LENGTH) {
            input = safeCut(input, MAX_REDACT_LINE_LENGTH) + REDACT_LINE_TRUNCATED;
        }
        // Every rule needs one of these key words or an auth scheme word. Most result messages and
        // property values hit none of them, so skip the three regex passes without allocating a
            // lowercased copy of the text.
        if (!mayContainSecret(input)) {
            return input;
        }
        // JSON/quoted keys first, so a quoted value with spaces is replaced as one credential.
        String text = replaceJsonSecrets(input);
        // Authorization headers before the generic rule: otherwise the rule consumes the scheme
        // word ("Bearer"/"Basic") and leaves the actual credential in place.
        text = replaceAuthHeaders(text);
        // Standalone Bearer tokens, regardless of their length.
        text = BEARER_IN_TEXT.matcher(text).replaceAll("$1 [redacted]");
        return replaceAssignments(text);
    }

    private static final String[] SECRET_HINTS = {
            "password", "passwd", "pwd", "passphrase", "passcode", "secret", "token", "key",
            "auth", "credential", "cookie", "session", "dsn", "connection", "bearer"
    };

        /** Case-insensitive substring check with no lowercased allocation. */
    private static boolean mayContainSecret(String value) {
        for (String hint : SECRET_HINTS) {
            int length = hint.length();
            int limit = value.length() - length;
            for (int index = 0; index <= limit; index++) {
                if (value.regionMatches(true, index, hint, 0, length)) {
                    return true;
                }
            }
        }
        return false;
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
        return format(value, null);
    }

    private static String format(Object value, boolean[] truncated) {
        if (value instanceof java.util.Calendar calendar) {
            return iso(calendar.toInstant());
        }
        if (value instanceof java.util.Date date) {
            return iso(date.toInstant());
        }
        if (value.getClass().isArray()) {
            // Stream the array into the display bound instead of allocating a full deepToString
            // copy of a potentially huge property first.
            StringBuilder out = new StringBuilder(128);
            appendArray(out, value, 0, truncated);
            return out.toString();
        }
        return limit(String.valueOf(value), truncated);
    }

    private static void appendArray(StringBuilder out, Object array, int depth, boolean[] truncated) {
        int length = java.lang.reflect.Array.getLength(array);
        out.append('[');
        for (int index = 0; index < length && out.length() < MAX_PROPERTY_LENGTH; index++) {
            if (index > 0) {
                out.append(", ");
            }
            Object item = java.lang.reflect.Array.get(array, index);
            if (item != null && item.getClass().isArray() && depth < 16) {
                appendArray(out, item, depth + 1, truncated);
            } else if (item != null && item.getClass().isArray()) {
                out.append("[...]");
            } else {
                out.append(item);
            }
        }
        if (out.length() >= MAX_PROPERTY_LENGTH) {
            out.setLength(cutWithoutSplittingSurrogate(out, MAX_PROPERTY_LENGTH));
            out.append('…');
            if (truncated != null) {
                truncated[0] = true;
            }
            return;
        }
        out.append(']');
    }

    private static String limit(String value) {
        return limit(value, null);
    }

    private static String limit(String value, boolean[] truncated) {
        if (value.length() <= MAX_PROPERTY_LENGTH) {
            return value;
        }
        if (truncated != null) {
            truncated[0] = true;
        }
        return safeCut(value, MAX_PROPERTY_LENGTH) + "…";
    }

    private static int cutWithoutSplittingSurrogate(CharSequence value, int end) {
        int cut = Math.min(end, value.length());
        while (cut > 0) {
            char last = value.charAt(cut - 1);
            if (Character.isHighSurrogate(last)) {
                cut--;
            } else if (Character.isLowSurrogate(last)
                    && (cut < 2 || !Character.isHighSurrogate(value.charAt(cut - 2)))) {
                cut--;
            } else {
                break;
            }
        }
        return cut;
    }

    private static String safeCut(String value, int end) {
        return value.substring(0, cutWithoutSplittingSurrogate(value, end));
    }

    private static Instant instant(java.util.Calendar value) {
        return value == null ? null : value.toInstant();
    }

    public static String iso(Instant value) {
        return value == null ? null : ISO.format(value);
    }
}

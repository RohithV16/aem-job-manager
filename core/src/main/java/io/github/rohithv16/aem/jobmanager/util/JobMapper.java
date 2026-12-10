package io.github.rohithv16.aem.jobmanager.util;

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
    private static final Pattern PHASE = Pattern.compile("^Phase\\s+(\\d+)\\s*(?:[:\\-]\\s*)?(.*)$",
            Pattern.CASE_INSENSITIVE);
    private static final int MAX_PROPERTIES = 200;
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

    public static boolean terminal(String state) {
        return !"ACTIVE".equals(state) && !"QUEUED".equals(state);
    }

    public static JobDtos.Job toDto(Job job, TopicCatalog catalog, boolean includeDetails) {
        String state = state(job);
        Instant created = instant(job.getCreated());
        Instant started = instant(job.getProcessingStarted());
        Instant finished = instant(job.getFinishedDate());
        Instant end = finished != null ? finished : ("ACTIVE".equals(state) ? Instant.now() : null);
        Long durationMs = started != null && end != null ? Math.max(0, end.toEpochMilli() - started.toEpochMilli()) : null;
        int step = job.getFinishedProgressStep();
        int steps = job.getProgressStepCount();
        Integer percent = percent(step, steps, state);
        String topic = job.getTopic();
        List<JobDtos.Phase> phases = includeDetails ? phases(job.getProgressLog(), step, state) : List.of();
        List<String> log = includeDetails && job.getProgressLog() != null
                ? List.of(job.getProgressLog()) : null;
        Map<String, Object> properties = includeDetails ? properties(job) : null;
        boolean terminal = terminal(state);
        return new JobDtos.Job(
                job.getId(),
                topic,
                catalog == null ? TopicLabels.format(topic) : catalog.label(topic),
                catalog == null ? null : catalog.vendorId(topic),
                state,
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
                job.getResultMessage(),
                job.getRetryCount(),
                job.getNumberOfRetries(),
                terminal,
                !terminal,
                "FAILED".equals(state) || "STOPPED".equals(state),
                terminal,
                terminal && topic != null && !topic.isBlank(),
                phases,
                log,
                properties);
    }

    public static List<JobDtos.Phase> phases(String[] progressLog, int completedStep, String state) {
        if (progressLog == null || progressLog.length == 0) {
            return List.of();
        }
        Map<Integer, JobDtos.Phase> phases = new TreeMap<>();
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

    private static boolean isSensitive(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.contains("password") || lower.contains("passwd") || lower.contains("secret")
                || lower.contains("token") || lower.contains("apikey") || lower.contains("api_key")
                || lower.contains("api-key") || lower.contains("credential")
                || lower.contains("authorization") || lower.contains("cookie")
                || lower.contains("privatekey") || lower.contains("private_key");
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

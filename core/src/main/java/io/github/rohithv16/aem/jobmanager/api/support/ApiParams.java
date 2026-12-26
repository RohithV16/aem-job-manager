package io.github.rohithv16.aem.jobmanager.api.support;

import org.apache.sling.api.SlingHttpServletRequest;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Request parameter helpers shared by the API servlets.
 */
public final class ApiParams {

    private ApiParams() {
    }

    public static Set<String> values(SlingHttpServletRequest request, String name) {
        String[] values = request.getParameterValues(name);
        Set<String> result = new LinkedHashSet<>();
        if (values != null) {
            for (String value : values) {
                if (value != null && !value.isBlank()) {
                    result.add(value.trim());
                }
            }
        }
        return result;
    }

    public static Set<String> states(SlingHttpServletRequest request) {
        Set<String> states = new LinkedHashSet<>();
        for (String value : stateValues(request)) {
            if (isRawState(value)) {
                // GIVEN_UP / DROPPED are raw Sling states, not buckets; rawStates() carries them.
                // Treating them as FAILED here would widen "given up" to every failure.
                continue;
            }
            String normalized = normalizeState(value);
            if (normalized != null) {
                states.add(normalized);
            }
        }
        return states;
    }

    /**
     * Raw-state filters that the normalised model cannot express. A caller may ask for
     * {@code state=GIVEN_UP} or {@code state=DROPPED} on their own; combined with a bucket such as
     * {@code state=FAILED&state=GIVEN_UP} they form a union, so adding a raw state never narrows a
     * bucket query.
     */
    public static Set<String> rawStates(SlingHttpServletRequest request) {
        Set<String> raw = new LinkedHashSet<>();
        for (String value : stateValues(request)) {
            if (isRawState(value)) {
                raw.add(value.trim().toUpperCase(Locale.ROOT));
            }
        }
        return raw;
    }

    /**
     * Both {@code state} (the documented parameter) and {@code states} are accepted so a caller
     * that pluralises the name still gets a filter instead of an unfiltered page.
     */
    private static Set<String> stateValues(SlingHttpServletRequest request) {
        Set<String> values = new LinkedHashSet<>(values(request, "state"));
        values.addAll(values(request, "states"));
        return values;
    }

    private static boolean isRawState(String value) {
        String upper = value.trim().toUpperCase(Locale.ROOT);
        return "GIVEN_UP".equals(upper) || "DROPPED".equals(upper);
    }

    /**
     * An unrecognised {@code state} used to normalise to nothing, so the request became
     * unfiltered while the URL claimed a filter - the API answered a different question. Refuse it
     * and say what is accepted.
     */
    public static void requireKnownStates(SlingHttpServletRequest request) {
        for (String value : stateValues(request)) {
            if (isRawState(value) || normalizeState(value) != null) {
                continue;
            }
            throw ApiException.badRequest("Unknown state '" + value + "'. Valid states: ACTIVE, "
                    + "QUEUED, SUCCEEDED, FAILED, STOPPED, or the raw states GIVEN_UP and DROPPED.");
        }
    }

    static String normalizeState(String value) {
        if (value == null) {
            return null;
        }
        // Only the documented buckets (plus the raw GIVEN_UP/DROPPED handled above) are accepted;
        // undocumented aliases and ALL are a 400 rather than a silently dropped filter.
        return switch (value.trim().toUpperCase(Locale.ROOT)) {
            case "ACTIVE" -> "ACTIVE";
            case "QUEUED" -> "QUEUED";
            case "SUCCEEDED" -> "SUCCEEDED";
            case "STOPPED" -> "STOPPED";
            case "FAILED", "GIVEN_UP", "DROPPED" -> "FAILED";
            default -> null;
        };
    }

    public static Instant instant(SlingHttpServletRequest request, String name) {
        String value = request.getParameter(name);
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(value.trim());
        } catch (DateTimeParseException exception) {
            throw ApiException.badRequest(name + " must be an ISO-8601 instant.");
        }
    }

    /**
     * A whole number, or a 400. {@code /list} already refuses a non-integer {@code limit}; the audit
     * endpoints silently ignored it, so the same parameter name had two contracts.
     */
    public static Integer strictInt(SlingHttpServletRequest request, String name) {
        String value = request.getParameter(name);
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException exception) {
            throw ApiException.badRequest(name + " must be an integer.");
        }
    }
}

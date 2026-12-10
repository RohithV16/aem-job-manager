package io.github.rohithv16.aem.jobmanager.api;

import org.apache.sling.api.SlingHttpServletRequest;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Request parameter helpers shared by the API servlets.
 */
final class ApiParams {

    private ApiParams() {
    }

    static Set<String> values(SlingHttpServletRequest request, String name) {
        String[] values = request.getParameterValues(name);
        Set<String> result = new LinkedHashSet<>();
        if (values != null) {
            for (String value : values) {
                if (value != null && !value.isBlank() && !"ALL".equalsIgnoreCase(value.trim())) {
                    result.add(value.trim());
                }
            }
        }
        return result;
    }

    static Set<String> states(SlingHttpServletRequest request) {
        Set<String> states = new LinkedHashSet<>();
        for (String value : values(request, "state")) {
            String normalized = normalizeState(value);
            if (normalized != null) {
                states.add(normalized);
            }
        }
        return states;
    }

    static String normalizeState(String value) {
        if (value == null) {
            return null;
        }
        return switch (value.trim().toUpperCase(Locale.ROOT)) {
            case "ACTIVE", "PROCESSING", "RUNNING" -> "ACTIVE";
            case "QUEUED", "SUBMITTED", "SCHEDULED", "UNASSIGNED" -> "QUEUED";
            case "SUCCEEDED", "SUCCESS", "COMPLETED", "OK" -> "SUCCEEDED";
            case "STOPPED", "CANCELLED" -> "STOPPED";
            case "FAILED", "ERROR", "GIVEN_UP", "DROPPED", "PARTIAL_SUCCESS" -> "FAILED";
            default -> null;
        };
    }

    static Instant instant(SlingHttpServletRequest request, String name) {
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
}

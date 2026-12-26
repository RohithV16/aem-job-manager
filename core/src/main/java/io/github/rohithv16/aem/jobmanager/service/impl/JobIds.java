package io.github.rohithv16.aem.jobmanager.service.impl;

import java.util.regex.Pattern;


/**
 * Validation for job ids before they reach Sling's {@code JobManager.getJobById}.
 *
 * <p>Sling concatenates the id unescaped into an XPath predicate
 * ({@code [@slingevent:eventId = '<id>']}). A quote or an XPath metacharacter therefore either
 * turns a lookup into a 500 or lets it select an unintended node. An allowlist of the characters
 * that occur in real Sling job ids ({@code yyyy/MM/dd/hh/m/<instance>_<n>}) plus plain test ids
 * rejects quotes, parentheses, brackets, pipes, operators, whitespace and control characters
 * before any repository call.</p>
 */
public final class JobIds {

    private static final Pattern VALID = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9_./-]{0,255}$");

    private JobIds() {
    }

        /** Whether {@code raw} is safe to pass to the Sling JobManager as a job id. */
    public static boolean isValid(String raw) {
        if (raw == null || raw.isBlank()) {
            return false;
        }
        String value = raw.trim();
        return VALID.matcher(value).matches()
                && !value.contains("..")
                && !value.contains("//");
    }
}

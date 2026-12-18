package io.github.rohithv16.aem.jobmanager.service;

import java.util.regex.Pattern;

/**
 * F5.3: the identity of the environment the console describes.
 *
 * <p>The label is what makes two runs distinguishable — in the header, in {@code /meta}, in every
 * audit row and in the CSV header. A literal {@code $[env:...]} placeholder is not a label: it
 * means the deployment variable was never substituted, so it is reported as
 * {@code unresolved} and the shell shows a banner instead of quietly printing the placeholder
 * as if it were an environment name.</p>
 */
public interface EnvironmentIdentity {

    /** AEM substitutes this shape at config-install time; seeing it at runtime is an error. */
    /** Unanchored on purpose: {@code find()} answers "does one appear", with no leading .* to backtrack. */
    Pattern PLACEHOLDER = Pattern.compile("\\$\\[env:[^\\]]{1,200}]");

    /**
     * @param configured   a label was actually set (empty is a valid "not configured")
     * @param unresolved   a placeholder survived substitution
     */
    record Identity(String label, boolean configured, boolean unresolved, String detail) {

        /**
         * The single environment stamp every audit row and export carries. A literal placeholder
         * is {@code unresolved}, an unconfigured instance is {@code unconfigured}, and a real
         * environment is its label.
         */
        public String stamp() {
            if (unresolved) {
                return "unresolved";
            }
            return configured ? label : "unconfigured";
        }
    }

    Identity current();

    /** Pure, so placeholder detection can be unit-tested without OSGi. */
    static Identity of(String environmentLabel) {
        String label = trim(environmentLabel);
        boolean unresolved = isPlaceholder(label);
        boolean configured = !label.isEmpty();
        String detail;
        if (unresolved) {
            detail = "An environment placeholder is still literal: " + label
                    + ". Set the deployment variable or the configuration value.";
        } else if (!configured) {
            detail = "No environment label is configured; the instance is identified by its Sling id only.";
        } else {
            detail = "environment " + label;
        }
        return new Identity(label, configured, unresolved, detail);
    }

    static boolean isPlaceholder(String value) {
        return value != null && PLACEHOLDER.matcher(value).find();
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }
}

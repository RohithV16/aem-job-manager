package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

import java.util.regex.Pattern;

/**
 * F5.3: the identity of the environment the console describes.
 *
 * <p>The id is what makes two runs distinguishable — in the header, in {@code /meta}, in every
 * audit row and in the CSV header. A literal {@code $[env:...]} placeholder is not a label: it
 * means the deployment variable was never substituted, so it is reported as
 * {@code unresolved} and the shell shows a banner instead of quietly printing the placeholder
 * as if it were an environment name.</p>
 */
@Component(service = EnvironmentIdentity.class, immediate = true)
public class EnvironmentIdentity {

    /** AEM substitutes this shape at config-install time; seeing it at runtime is an error. */
    /** Unanchored on purpose: {@code find()} answers "does one appear", with no leading .* to backtrack. */
    private static final Pattern PLACEHOLDER = Pattern.compile("\\$\\[env:[^\\]]{1,200}]");

    @Reference
    private JobManagerSettings settings;

    /**
     * @param configured   an id or label was actually set (empty is a valid "not configured")
     * @param unresolved   a placeholder survived substitution
     */
    public record Identity(String id, String region, String label, boolean configured,
                           boolean unresolved, String detail) {

        /**
         * The single environment stamp every audit row and export carries. A literal placeholder
         * is {@code unresolved}, an unconfigured instance is {@code unconfigured}, and a real
         * environment is its label (which falls back from the id) so a label-only install still
         * stamps something an operator can recognise.
         */
        public String stamp() {
            if (unresolved) {
                return "unresolved";
            }
            return configured ? label : "unconfigured";
        }
    }

    public Identity current() {
        return of(settings.environmentId(), settings.regionId(), settings.environmentLabel());
    }

    /** Pure, so placeholder detection can be unit-tested without OSGi. */
    public static Identity of(String environmentId, String regionId, String environmentLabel) {
        String id = trim(environmentId);
        String region = trim(regionId);
        String label = trim(environmentLabel);
        boolean unresolved = isPlaceholder(id) || isPlaceholder(region) || isPlaceholder(label);
        boolean configured = !id.isEmpty() || !label.isEmpty();
        String display = !label.isEmpty() ? label : (!id.isEmpty() ? id : "");
        String detail;
        if (unresolved) {
            detail = "An environment placeholder is still literal: " + firstPlaceholder(id, region, label)
                    + ". Set the deployment variable or the configuration value.";
        } else if (!configured) {
            detail = "No environment id is configured; the instance is identified by its Sling id only.";
        } else {
            detail = "environment " + display + (region.isEmpty() ? "" : " in " + region);
        }
        return new Identity(id, region, display, configured, unresolved, detail);
    }

    public static boolean isPlaceholder(String value) {
        return value != null && PLACEHOLDER.matcher(value).find();
    }

    private static String firstPlaceholder(String... values) {
        for (String value : values) {
            if (isPlaceholder(value)) {
                return value;
            }
        }
        return "";
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }
}

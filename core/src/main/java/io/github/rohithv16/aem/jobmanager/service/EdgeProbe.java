package io.github.rohithv16.aem.jobmanager.service;

/**
 * Answers the question a dispatcher review always starts with: <em>can an anonymous caller reach the
 * console's API through the CDN?</em>
 *
 * <p>The probe is deliberately indistinguishable from "not protected": the three outcomes are
 * {@code OK} (redirected to a login page, or refused), {@code FAIL} (a 2xx — the API is being served)
 * and {@code WARN} (unreachable, unconfigured, or a server error, which proves nothing either way).
 * Reporting {@code OK} for an unreachable URL is the mistake this type exists to avoid.</p>
 */
public interface EdgeProbe {

    /** @param status {@code OK}, {@code FAIL}, {@code WARN} or {@code SKIPPED} */
    record Result(String status, String url, String detail, long checkedAt) {
    }

    Result check();
}

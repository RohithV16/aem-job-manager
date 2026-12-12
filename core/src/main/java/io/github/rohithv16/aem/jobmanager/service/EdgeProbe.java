package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.HttpURLConnection;
import java.net.URI;
import java.util.Locale;

/**
 * Answers the question a dispatcher review always starts with: <em>can an anonymous caller reach the
 * console's API through the CDN?</em>
 *
 * <p>The probe is deliberately indistinguishable from "not protected": the three outcomes are
 * {@code OK} (redirected to a login page, or refused), {@code FAIL} (a 2xx — the API is being served)
 * and {@code WARN} (unreachable, unconfigured, or a server error, which proves nothing either way).
 * Reporting {@code OK} for an unreachable URL is the mistake this type exists to avoid.</p>
 */
@Component(service = EdgeProbe.class, immediate = true)
public class EdgeProbe {

    private static final Logger LOG = LoggerFactory.getLogger(EdgeProbe.class);

    /** The probe must never be a load source; one check per minute is enough for a dashboard. */
    private static final long CACHE_MS = 60_000L;
    private static final int TIMEOUT_MS = 2_000;

    @Reference
    private JobManagerSettings settings;

    private volatile Result cached;
    private volatile long checkedAt;

    /** @param status {@code OK}, {@code FAIL}, {@code WARN} or {@code SKIPPED} */
    public record Result(String status, String url, String detail, long checkedAt) {
    }

    public Result check() {
        long now = System.currentTimeMillis();
        Result value = cached;
        if (value != null && now - checkedAt < CACHE_MS) {
            return value;
        }
        Result result = probe(settings.edgeProbeUrl());
        cached = result;
        checkedAt = now;
        return result;
    }

    private Result probe(String url) {
        if (url == null || url.isBlank()) {
            return new Result("SKIPPED", null,
                    "No edgeProbeUrl is configured, so anonymous reachability was not checked.", System.currentTimeMillis());
        }
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) URI.create(url).toURL().openConnection();
            connection.setRequestMethod("GET");
            connection.setConnectTimeout(TIMEOUT_MS);
            connection.setReadTimeout(TIMEOUT_MS);
            // A redirect to a login page is the healthy answer, so do not follow it.
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("Accept", "application/json");
            int code = connection.getResponseCode();
            if (code >= 200 && code < 300) {
                return new Result("FAIL", url,
                        "The API answered " + code + " to an unauthenticated request: it is being served "
                                + "through the edge. Deny the console path in the dispatcher filters.", System.currentTimeMillis());
            }
            if (code >= 300 && code < 400) {
                // A redirect is only evidence of protection when it goes to a login page. A CDN or
                // marketing 302 used to be scored the same as a Granite login redirect (L2).
                String location = connection.getHeaderField("Location");
                String target = location == null ? "" : location.toLowerCase(Locale.ROOT);
                if (target.contains("/libs/granite/core/content/login") || target.contains("resource=")) {
                    return new Result("OK", url, "Unauthenticated requests are redirected to a login page ("
                            + code + ").", System.currentTimeMillis());
                }
                return new Result("WARN", url, "Unauthenticated requests are redirected (" + code + ") to "
                        + (location == null ? "an unknown target" : location)
                        + ", which is not a login page: that proves neither protection nor exposure.",
                        System.currentTimeMillis());
            }
            if (code == 401 || code == 403) {
                return new Result("OK", url, "Unauthenticated requests are refused (" + code + ").",
                        System.currentTimeMillis());
            }
            return new Result("WARN", url, "The probe got " + code + ", which proves neither protection nor exposure.",
                    System.currentTimeMillis());
        } catch (Exception exception) {
            LOG.debug("Edge probe failed for {}", url, exception);
            return new Result("WARN", url,
                    "The probe could not reach " + url + ": " + exception.getClass().getSimpleName()
                            + ". Unreachable is not the same as protected.", System.currentTimeMillis());
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }
}

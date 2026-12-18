package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.config.AemRepositoryPaths;

import org.apache.sling.api.resource.ResourceResolver;

import java.util.List;
import java.util.Set;

/**
 * F5.1: the readiness doctor behind the About panel and the Sling health check.
 *
 * <p>Every check answers "can this console do its job with this configuration?" with a row an
 * operator can act on. A broken group name, a service user that cannot log in, an unwritable
 * audit path, a topic prefix that matches nothing, a topic owned twice and an author/publish
 * version skew each get their own row. The point is that a misconfiguration reads as a named
 * FAIL with a fix, never as a 403 from a page that will not load.</p>
 *
 * <p>Two invariants keep the doctor honest:</p>
 * <ul>
 *   <li>Every check runs on the <em>service</em> resolver. The caller's resolver buys nothing
 *       (the doctor reads configuration and the console's own ACLs, not user data) and using it
 *       made a viewer and an administrator see different doctors for the same instance.</li>
 *   <li>A check that cannot run is {@code SKIP}, never {@code PASS}; a check whose inputs are
 *       missing names the missing input in its detail instead of inventing a count.</li>
 * </ul>
 */
public interface ReadinessService {

    public static final String AUDIT_PATH = AemRepositoryPaths.AUDIT_PATH;
    public static final String INSTANCES_PATH = AemRepositoryPaths.INSTANCES_PATH;
    /**
     * T8.1: how stale a heartbeat may be before its instance counts as gone. Two missed 15-minute
     * beats, so one dropped beat does not flag a live pod's jobs.
     */
    public static final long ORPHAN_WINDOW_MS = 30 * 60_000L;

    public record Check(String id, String label, String status, String detail, String fix) {

        public static Check pass(String id, String label, String detail) {
            return new Check(id, label, "PASS", detail, null);
        }

        public static Check warn(String id, String label, String detail, String fix) {
            return new Check(id, label, "WARN", detail, fix);
        }

        public static Check fail(String id, String label, String detail, String fix) {
            return new Check(id, label, "FAIL", detail, fix);
        }

        public static Check skip(String id, String label, String detail) {
            return new Check(id, label, "SKIP", detail, null);
        }
    }

    /**
     * @param fail number of FAIL rows, so a caller does not have to count to decide whether to
     *             turn red; {@code status} is the worst row.
     * @param skip number of rows the probe could not judge; reported so "all checks passed" is
     *             never said over a report that verified nothing.
     */
    public record Report(String status, int fail, int warn, int skip, String generatedAt,
                         List<Check> checks) {

        public boolean healthy() {
            return fail == 0;
        }
    }

    /**
     * @param ignored deliberately unused: every check runs on the service resolver so two callers
     *                cannot get two different answers for the same instance.
     */
    Report report(ResourceResolver ignored);

    /** The bundle version of this instance, for the registration and the skew check. */
    String version();

    /**
     * T8.1: the {@code slingId}s that wrote a heartbeat within {@code withinMillis}, read from the
     * children of {@link #INSTANCES_PATH} and their {@code lastSeen} stamps.
     *
     * <p>{@code null} means "the registry could not be read" (a fresh install, a missing path, a
     * resolver failure) and every caller must treat it as <em>unknown</em>, never as "no instance is
     * alive": the second reading would flag every non-terminal job as orphaned on a bad read. An
     * empty set is a readable registry with nothing in it, which is a different, honest fact.</p>
     */
    Set<String> activeInstances(long withinMillis);
}

package io.github.rohithv16.aem.jobmanager.api;

/**
 * Resource types of the console API, one resource per endpoint under
 * {@code /apps/aem-job-manager/content/dashboard/jcr:content/api}.
 *
 * <p>Read endpoints are resolved by a Sling Models exporter ({@code .model.json}); the write
 * endpoints are bound to the same resource types through {@code sling.servlet.resourceTypes}. No
 * endpoint uses {@code sling.servlet.paths}.</p>
 */
public final class ApiResources {

    private static final String BASE = "aem-job-manager/components/api";

    public static final String META = BASE + "/meta";
    public static final String STATS = BASE + "/stats";
    public static final String AUDIT = BASE + "/audit";
    public static final String HEALTH = BASE + "/health";
    public static final String ACTION = BASE + "/action";
    public static final String ELEVATION = BASE + "/elevation";
    /** F2.5: the Parked tab. GET lists/reads, POST redrives. */
    public static final String QUARANTINE = BASE + "/quarantine";
    /** F2.6: scheduled jobs. GET (.model.json) lists, POST cancels. */
    public static final String SCHEDULED = BASE + "/scheduled";
    /** F6.1: the console's own counters (JSON and `.prom`). */
    public static final String METRICS = BASE + "/metrics";
    /** F6.4: the queue health board and its wait SLO (JSON and `.csv`). */
    public static final String QUEUE = BASE + "/queue";
    /** F6.5: administrator-only self-diagnosis. */
    public static final String DIAGNOSTICS = BASE + "/diagnostics";
    /** F7.4: why an action was refused, derived from the same gate the action uses. */
    public static final String EXPLAIN = BASE + "/explain";
    /** F7.4: the access attestation export (JSON or CSV). */
    public static final String ATTESTATION = BASE + "/attestation";
    /** Gap #2: team-wide saved views. GET lists, POST saves, DELETE removes. */
    public static final String VIEWS = BASE + "/views";
    /** Trigger dashboard: GET reads a template job's display payload, POST creates a job now. */
    public static final String TRIGGER = BASE + "/trigger";

    private ApiResources() {
    }
}

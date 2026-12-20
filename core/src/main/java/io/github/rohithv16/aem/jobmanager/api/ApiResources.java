package io.github.rohithv16.aem.jobmanager.api;

/**
 * Resource types of the console API, one resource per endpoint under
 * {@code /apps/aem-job-manager/content/dashboard/jcr:content/api}.
 *
 * <p>The {@code .model.json} read endpoints are resolved by Sling Models exporters; the remaining
 * endpoints (writes, exports and non-JSON reads) are servlets bound to the same resource types
 * through {@code sling.servlet.resourceTypes}. No endpoint uses {@code sling.servlet.paths}.</p>
 */
public final class ApiResources {

    private static final String BASE = "aem-job-manager/components/api";

    public static final String META = BASE + "/meta";
    public static final String STATS = BASE + "/stats";
    public static final String AUDIT = BASE + "/audit";
    public static final String HEALTH = BASE + "/health";
    public static final String ACTION = BASE + "/action";
    public static final String ELEVATION = BASE + "/elevation";
    /** The Parked tab. GET lists/reads, POST redrives (or redacts with action=redact). */
    public static final String QUARANTINE = BASE + "/quarantine";
    /** The console's own counters (JSON and `.prom`). */
    public static final String METRICS = BASE + "/metrics";
    /** The queue health board and its wait SLO (JSON and `.csv`). */
    public static final String QUEUE = BASE + "/queue";
    /** Administrator-only self-diagnosis. */
    public static final String DIAGNOSTICS = BASE + "/diagnostics";
    /** Why an action was refused, derived from the same gate the action uses. */
    public static final String EXPLAIN = BASE + "/explain";
    /** The access attestation export (JSON or CSV). */
    public static final String ATTESTATION = BASE + "/attestation";
    /** Team-wide saved views. GET lists, POST saves, DELETE removes. */
    public static final String VIEWS = BASE + "/views";
    /** Trigger dashboard: GET reads a template job's display payload, POST creates a job now. */
    public static final String TRIGGER = BASE + "/trigger";
    /** The jobs list exporter resource type. */
    public static final String LIST = BASE + "/list";
    /** The job detail exporter resource type. */
    public static final String DETAIL = BASE + "/detail";

    private ApiResources() {
    }
}

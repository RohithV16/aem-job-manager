package io.github.rohithv16.aem.jobmanager.config;

/**
 * Shared AEM repository paths used by the Job Manager's durable stores and admin tools.
 */
public final class AemRepositoryPaths {

    private static final String JOB_MANAGER_NAME = "aem-job-manager";

    public static final String JOB_MANAGER_VAR_ROOT =
            String.join("/", "/var", JOB_MANAGER_NAME);
    private static final String JOB_MANAGER_CONF_ROOT =
            String.join("/", "/conf", JOB_MANAGER_NAME);
    private static final String JOB_MANAGER_APPS_ROOT =
            String.join("/", "/apps", JOB_MANAGER_NAME);

    public static final String ELEVATION_PATH =
            String.join("/", JOB_MANAGER_VAR_ROOT, "elevation");
    public static final String REQUESTS_PATH =
            String.join("/", JOB_MANAGER_VAR_ROOT, "requests");
    public static final String REDRIVE_REQUESTS_PATH =
            String.join("/", JOB_MANAGER_VAR_ROOT, "redrive-requests");
    public static final String QUARANTINE_PATH =
            String.join("/", JOB_MANAGER_VAR_ROOT, "quarantine");
    public static final String METRICS_PATH =
            String.join("/", JOB_MANAGER_VAR_ROOT, "metrics");
    public static final String AUDIT_PATH =
            String.join("/", JOB_MANAGER_VAR_ROOT, "audit");
    public static final String INSTANCES_PATH =
            String.join("/", JOB_MANAGER_VAR_ROOT, "instances");
    public static final String SUCCESS_CURSOR_PATH =
            String.join("/", JOB_MANAGER_VAR_ROOT, "notify", "success-cursor");
    public static final String VIEWS_PATH =
            String.join("/", JOB_MANAGER_CONF_ROOT, "views");
    public static final String DASHBOARD_API_PATH =
            String.join("/", JOB_MANAGER_APPS_ROOT, "content", "dashboard", "jcr:content", "api");

    public static final String PACKAGES_TOOL_PATH =
            String.join("/", "/etc", "packages");
    public static final String CONSOLE_TOOL_PATH =
            String.join("/", "/system", "console");
    public static final String CONFIG_MANAGER_TOOL_PATH =
            String.join("/", CONSOLE_TOOL_PATH, "configMgr");
    public static final String CRX_DE_TOOL_PATH =
            String.join("/", "/crx", "de");
    public static final String PACKAGE_MANAGER_TOOL_PATH =
            String.join("/", "/crx", "packmgr");

    private AemRepositoryPaths() {
    }
}

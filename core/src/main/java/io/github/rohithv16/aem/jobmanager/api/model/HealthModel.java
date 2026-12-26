package io.github.rohithv16.aem.jobmanager.api.model;

import com.fasterxml.jackson.annotation.JsonAnyGetter;
import com.fasterxml.jackson.annotation.JsonAutoDetect;
import io.github.rohithv16.aem.jobmanager.api.ApiResources;
import io.github.rohithv16.aem.jobmanager.api.service.ConsoleContext;
import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.api.support.ApiSupport;
import io.github.rohithv16.aem.jobmanager.config.InstanceId;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.service.DeploymentProfileService;
import io.github.rohithv16.aem.jobmanager.service.EnvironmentIdentity;
import io.github.rohithv16.aem.jobmanager.service.ReadinessService;
import io.github.rohithv16.aem.jobmanager.service.impl.ReadinessServiceImpl;
import org.apache.sling.api.SlingHttpServletRequest;
import org.apache.sling.api.SlingHttpServletResponse;
import org.apache.sling.models.annotations.Exporter;
import org.apache.sling.models.annotations.Model;
import org.apache.sling.models.annotations.injectorspecific.InjectionStrategy;
import org.apache.sling.models.annotations.injectorspecific.OSGiService;
import org.apache.sling.models.annotations.injectorspecific.ScriptVariable;
import org.apache.sling.models.annotations.injectorspecific.Self;
import org.apache.sling.settings.SlingSettingsService;
import org.apache.sling.event.jobs.JobManager;
import org.osgi.framework.FrameworkUtil;

import javax.annotation.PostConstruct;
import java.lang.management.ManagementFactory;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * {@code GET …/api/health.model.json} — liveness and {@code JobManager} availability.
 */
@Model(adaptables = SlingHttpServletRequest.class, resourceType = ApiResources.HEALTH)
@Exporter(name = "jackson", extensions = "json")
@JsonAutoDetect(
        fieldVisibility = JsonAutoDetect.Visibility.NONE,
        getterVisibility = JsonAutoDetect.Visibility.NONE,
        isGetterVisibility = JsonAutoDetect.Visibility.NONE
)
public class HealthModel {

    private static final org.slf4j.Logger LOG =
            org.slf4j.LoggerFactory.getLogger(HealthModel.class);
    private static final String DEGRADED_VALUE = "DEGRADED";
    private static final String STATUS_KEY = "status";

    @Self
    private SlingHttpServletRequest request;

    @ScriptVariable
    private SlingHttpServletResponse response;

    @OSGiService
    private ConsoleContext context;

    // Optional on purpose: a missing JobManager must still render the DEGRADED/503 envelope
    // instead of failing model creation with a Sling error page.
    @OSGiService(injectionStrategy = InjectionStrategy.OPTIONAL)
    private JobManager jobManager;

    @OSGiService
    private SlingSettingsService slingSettings;

    @OSGiService
    private ReadinessService readiness;

    @OSGiService
    private EnvironmentIdentity environment;

    @OSGiService
    private DeploymentProfileService deployment;

    /** The console's own checks, exposed through {@code /api/health.model.json}. */
    @OSGiService
    private io.github.rohithv16.aem.jobmanager.service.ConsoleHealthService consoleHealth;

    private Map<String, Object> data = Map.of();

    @PostConstruct
    private void initialize() {
        ApiSupport.noStore(response);
        try {
            JobDtos.Capabilities capabilities = ApiSupport.requireView(request, context);
            boolean available = jobManager != null;
            // The console block below can say FAIL while this endpoint stayed UP/200,
            // so an uptime probe stayed green through a total write-path failure. The top-level
            // status now reflects the console verdict: FAIL -> 503 DEGRADED, WARN -> 200 DEGRADED.
            io.github.rohithv16.aem.jobmanager.service.ConsoleHealthService.Report report =
                    consoleHealth.report(capabilities);
            String consoleStatus = report.status();
            boolean consoleFailed = "FAIL".equals(consoleStatus);
            boolean consoleWarned = "WARN".equals(consoleStatus);
            // An all-UNKNOWN console cannot decide, so it must not report UP. UNKNOWN is
            // named in `monitor.reason` below; `status` is DEGRADED for anything that is not PASS.
            boolean consoleUnknown = !consoleFailed && !consoleWarned && !"PASS".equals(consoleStatus);
            String status = statusFor(available, consoleStatus);
            JobDtos.Health health = new JobDtos.Health(status,
                    version(), instanceId(), available, ManagementFactory.getRuntimeMXBean().getUptime());
            response.setStatus(httpStatusFor(available, consoleStatus));
            Map<String, Object> body = new LinkedHashMap<>();
            body.put(STATUS_KEY, health.status());
            body.put("version", health.version());
            body.put("instanceId", health.instanceId());
            body.put("jobManagerAvailable", health.jobManagerAvailable());
            body.put("uptimeMs", health.uptimeMs());
            // Monitors key on `status` (and its HTTP code). `console.fail` is the count behind a
            // DEGRADED answer; `console.rows` names each cause.
            String monitorReason = monitorReason(consoleFailed, consoleWarned, consoleUnknown,
                    available);
            body.put("monitor", Map.of(
                    "key", STATUS_KEY,
                    "degradedValues", java.util.List.of(DEGRADED_VALUE),
                    "reason", monitorReason));
            EnvironmentIdentity.Identity identity = environment.current();
            Map<String, Object> env = new LinkedHashMap<>();
            env.put("label", identity.label());
            env.put("configured", identity.configured());
            env.put("unresolved", identity.unresolved());
            env.put("detail", identity.detail());
            body.put("environment", env);
            DeploymentProfileService.Topology topology = deployment.topology(request.getResourceResolver());
            body.put("topology", topology);
            body.put("tier", topology.tier());
            // the doctor's detail/fix text discloses configuration (group names, topic
            // prefixes, console URL), so only administrators receive it. Viewers get the same
            // status counts and detail-free check rows.
            ReadinessService.Report reportForCaller = readiness.report(request.getResourceResolver());
            body.put("readiness", ReadinessServiceImpl.forCapabilities(
                    reportForCaller, ApiSupport.isAdmin(capabilities)));
            // The console's own health report, with rows scoped console or platform.
            Map<String, Object> console = new LinkedHashMap<>();
            console.put(STATUS_KEY, report.status());
            console.put("fail", report.fail());
            console.put("warn", report.warn());
            console.put("unknown", report.unknown());
            console.put("generatedAt", report.generatedAt());
            console.put("rows", report.rows());
            body.put("console", console);
            data = body;
        } catch (ApiException exception) {
            fail(exception.status(), exception.code(), exception.getMessage());
        } catch (Exception exception) {
            LOG.error("Health check could not be completed", exception);
            fail(500, "INTERNAL_ERROR", "The health check could not be completed.");
        }
    }

    @JsonAnyGetter
    public Map<String, Object> getData() {
        return data;
    }

    /**
     * One mapping, testable without a Sling model. A missing JobManager or a console FAIL maps to
     * status DEGRADED and HTTP 503; a console WARN or UNKNOWN maps to DEGRADED with HTTP 200 -
     * "cannot tell" is never "well". An uptime probe keyed on the HTTP code still sees 200 for
     * WARN/UNKNOWN (the endpoint is serviceable), but a probe keyed on {@code status} - which the
     * response advertises via {@code monitor.key} - turns red.
     */
    static String statusFor(boolean jobManagerAvailable, String consoleStatus) {
        if (!jobManagerAvailable || "FAIL".equals(consoleStatus)) {
            return DEGRADED_VALUE;
        }
        // PASS is the only value that may read UP. WARN, UNKNOWN (and any future state we do not
        // recognize) are all less than healthy.
        return "PASS".equals(consoleStatus) ? "UP" : DEGRADED_VALUE;
    }

    private static String monitorReason(boolean consoleFailed, boolean consoleWarned,
                                        boolean consoleUnknown, boolean available) {
        if (!available) {
            return "no JobManager service";
        }
        if (consoleFailed) {
            return "console health FAIL";
        }
        if (consoleWarned) {
            return "console health WARN";
        }
        if (consoleUnknown) {
            return "console health UNKNOWN (the console cannot decide)";
        }
        return "all console checks passed";
    }

    /** 503 only when the endpoint is genuinely not serviceable; WARN and UNKNOWN stay 200. */
    static int httpStatusFor(boolean jobManagerAvailable, String consoleStatus) {
        return jobManagerAvailable && !"FAIL".equals(consoleStatus) ? 200 : 503;
    }

    private void fail(int status, String code, String message) {
        response.setStatus(status);
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", code);
        error.put("message", message == null ? "The request failed." : message);
        data = Map.of("error", error);
    }

    private String version() {
        try {
            return FrameworkUtil.getBundle(HealthModel.class).getVersion().toString();
        } catch (RuntimeException exception) {
            return "unknown";
        }
    }

    private String instanceId() {
        return InstanceId.stamp(slingSettings);
    }
}

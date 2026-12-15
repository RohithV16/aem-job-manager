package io.github.rohithv16.aem.jobmanager.service;

import org.apache.sling.hc.api.HealthCheck;
import org.apache.sling.hc.api.Result;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

import java.util.ArrayList;
import java.util.List;

/**
 * F6.3: the console's own health as a Sling health check, under a dedicated tag.
 *
 * <p>Only {@code scope=console} rows are considered: a failed audit write or a missing JobManager
 * turns this CRITICAL, while a slow AEM queue does not - that belongs to
 * {@link PlatformHealthCheck}. {@code UNKNOWN} is reported as WARN, never OK.</p>
 */
@Component(service = { ConsoleHealthCheck.class, HealthCheck.class }, property = {
        "hc.name=AEM Job Manager console",
        "hc.tags=aem-job-manager-console",
        "hc.mbean.name=AEM Job Manager Console"
})
@SuppressWarnings("deprecation")
public class ConsoleHealthCheckImpl implements ConsoleHealthCheck {

    @Reference
    private ConsoleHealthService health;

    @Override
    public Result execute() {
        try {
            ConsoleHealthService.Report report = health.report();
            List<String> rows = new ArrayList<>();
            boolean critical = false;
            boolean warn = false;
            for (ConsoleHealthService.Row row : report.rows()) {
                if ("console".equals(row.scope())) {
                    critical = critical || "FAIL".equals(row.status());
                    warn = warn || "WARN".equals(row.status()) || "UNKNOWN".equals(row.status());
                    if (!"PASS".equals(row.status())) {
                        rows.add(rowLine(row));
                    }
                }
            }
            if (rows.isEmpty()) {
                return new Result(Result.Status.OK, "All console checks passed.");
            }
            Result.Status status;
            if (critical) {
                status = Result.Status.CRITICAL;
            } else if (warn) {
                status = Result.Status.WARN;
            } else {
                status = Result.Status.OK;
            }
            return new Result(status, String.join(" | ", rows));
        } catch (RuntimeException exception) {
            // A health check that cannot answer is not healthy.
            return new Result(Result.Status.HEALTH_CHECK_ERROR,
                    "The console health check could not run: " + exception.getMessage());
        }
    }

    private static String rowLine(ConsoleHealthService.Row row) {
        return row.status() + " " + row.label() + ": " + row.detail()
                + (row.fix() == null ? "" : " Fix: " + row.fix());
    }
}

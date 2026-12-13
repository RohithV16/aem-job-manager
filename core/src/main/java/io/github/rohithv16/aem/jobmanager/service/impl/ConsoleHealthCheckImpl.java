package io.github.rohithv16.aem.jobmanager.service.impl;

import io.github.rohithv16.aem.jobmanager.service.ConsoleHealthCheck;
import io.github.rohithv16.aem.jobmanager.service.ConsoleHealthService;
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
                if (!"console".equals(row.scope())) {
                    continue;
                }
                if ("FAIL".equals(row.status())) {
                    critical = true;
                }
                if ("WARN".equals(row.status()) || "UNKNOWN".equals(row.status())) {
                    warn = true;
                }
                if (!"PASS".equals(row.status())) {
                    rows.add(row.status() + " " + row.label() + ": " + row.detail()
                            + (row.fix() == null ? "" : " Fix: " + row.fix()));
                }
            }
            if (rows.isEmpty()) {
                return new Result(Result.Status.OK, "All console checks passed.");
            }
            Result.Status status = critical ? Result.Status.CRITICAL
                    : warn ? Result.Status.WARN : Result.Status.OK;
            return new Result(status, String.join(" | ", rows));
        } catch (RuntimeException exception) {
            // A health check that cannot answer is not healthy.
            return new Result(Result.Status.HEALTH_CHECK_ERROR,
                    "The console health check could not run: " + exception.getMessage());
        }
    }
}

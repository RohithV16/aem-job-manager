package io.github.rohithv16.aem.jobmanager.service.impl;

import io.github.rohithv16.aem.jobmanager.service.ConsoleHealthService;
import io.github.rohithv16.aem.jobmanager.service.PlatformHealthCheck;
import org.apache.sling.hc.api.HealthCheck;
import org.apache.sling.hc.api.Result;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

import java.util.ArrayList;
import java.util.List;

/**
 * F6.3: AEM-side health (queue wait SLO, readiness findings) on its own tag, so a slow platform is
 * never confused with a broken console.
 *
 * <p>This check can never return CRITICAL: nothing it measures is the console's failure. UNKNOWN
 * rows (no queue data) are reported as WARN, so an empty board never reads as green.</p>
 */
@Component(service = { PlatformHealthCheck.class, HealthCheck.class }, property = {
        "hc.name=AEM Job Manager platform",
        "hc.tags=aem-job-manager-platform",
        "hc.mbean.name=AEM Job Manager Platform"
})
public class PlatformHealthCheckImpl implements PlatformHealthCheck {

    @Reference
    private ConsoleHealthService health;

    @Override
    public Result execute() {
        try {
            ConsoleHealthService.Report report = health.report();
            List<String> rows = new ArrayList<>();
            boolean warn = false;
            for (ConsoleHealthService.Row row : report.rows()) {
                if (!"platform".equals(row.scope())) {
                    continue;
                }
                if (!"PASS".equals(row.status())) {
                    warn = true;
                    rows.add(row.status() + " " + row.label() + ": " + row.detail()
                            + (row.fix() == null ? "" : " Fix: " + row.fix()));
                }
            }
            if (rows.isEmpty()) {
                return new Result(Result.Status.OK, "No platform-side finding.");
            }
            return new Result(warn ? Result.Status.WARN : Result.Status.OK,
                    String.join(" | ", rows));
        } catch (RuntimeException exception) {
            return new Result(Result.Status.HEALTH_CHECK_ERROR,
                    "The platform health check could not run: " + exception.getMessage());
        }
    }
}

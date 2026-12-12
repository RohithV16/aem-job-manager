package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.apache.sling.hc.api.HealthCheck;
import org.apache.sling.hc.api.Result;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

import java.util.ArrayList;
import java.util.List;

/**
 * F5.1: the readiness doctor as a real Sling health check, so the same FAIL rows the About
 * panel shows are also visible to the platform's health console and to a monitoring probe.
 *
 * <p>The result message names every broken thing in one line per row; the aggregate status is
 * CRITICAL when any check fails, WARN when only warnings remain, OK otherwise.</p>
 */
@Component(service = HealthCheck.class, property = {
        "hc.name=AEM Job Manager readiness",
        "hc.tags=aem-job-manager",
        "hc.mbean.name=AEM Job Manager Readiness"
})
public class ReadinessHealthCheck implements HealthCheck {

    @Reference
    private ReadinessService readiness;

    @Reference
    private JobManagerSettings settings;

    @Reference
    private ResourceResolverFactory resolverFactory;

    @Override
    public Result execute() {
        try (ResourceResolver resolver = ServiceResolvers.open(resolverFactory, settings.readSubservice())) {
            ReadinessService.Report report = readiness.report(resolver);
            List<String> rows = new ArrayList<>();
            for (ReadinessService.Check check : report.checks()) {
                if ("FAIL".equals(check.status()) || "WARN".equals(check.status())) {
                    rows.add(check.status() + " " + check.label() + ": " + check.detail()
                            + (check.fix() == null ? "" : " Fix: " + check.fix()));
                }
            }
            if (rows.isEmpty()) {
                return new Result(Result.Status.OK,
                        "All " + report.checks().size() + " readiness checks passed"
                                + (report.skip() > 0 ? " (" + report.skip() + " skipped and not verified)" : "")
                                + ".");
            }
            Result.Status status = report.fail() > 0 ? Result.Status.CRITICAL : Result.Status.WARN;
            return new Result(status, String.join(" | ", rows));
        } catch (RuntimeException exception) {
            return new Result(Result.Status.HEALTH_CHECK_ERROR,
                    "The readiness check could not run: " + exception.getMessage());
        }
    }
}

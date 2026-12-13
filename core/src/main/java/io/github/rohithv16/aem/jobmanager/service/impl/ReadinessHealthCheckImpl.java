package io.github.rohithv16.aem.jobmanager.service.impl;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.service.ReadinessHealthCheck;
import io.github.rohithv16.aem.jobmanager.service.ReadinessService;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.apache.sling.hc.api.HealthCheck;
import org.apache.sling.hc.api.Result;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

import java.util.ArrayList;
import java.util.List;

/**
 * OSGi implementation of {@link ReadinessHealthCheck}. Registered as a Sling {@link HealthCheck},
 * which is the service the platform consumes.
 */
@Component(service = { ReadinessHealthCheck.class, HealthCheck.class }, property = {
        "hc.name=AEM Job Manager readiness",
        "hc.tags=aem-job-manager",
        "hc.mbean.name=AEM Job Manager Readiness"
})
public class ReadinessHealthCheckImpl implements ReadinessHealthCheck {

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

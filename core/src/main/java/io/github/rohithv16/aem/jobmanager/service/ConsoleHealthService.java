package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.model.JobDtos;

import java.util.List;

/**
 * Console health report for the console itself.
 *
 * <p>Two things this must get right:</p>
 * <ul>
 *   <li><b>Unknown is not green.</b> When a check cannot decide - no queue can be measured, a
 *       readiness row is skipped, or no audit sink is enabled - it returns {@code UNKNOWN}.
 *       {@link #status(List)} ranks FAIL over WARN over UNKNOWN over PASS.</li>
 *   <li><b>Console broken vs AEM slow.</b> Rows carry a {@code scope}: {@code console} rows describe
 *       this bundle and the configured audit sinks; {@code platform} rows describe AEM's own queue
 *       and readiness, so a slow queue is never misreported as a broken console.</li>
 * </ul>
 *
 * <p>The report backs {@code /api/health.model.json}; there are no Sling {@code HealthCheck}
 * services.</p>
 */
public interface ConsoleHealthService {

    record Row(String id, String label, String status, String detail, String fix,
               String scope) {
    }

    record Report(String status, int fail, int warn, int unknown, String generatedAt,
                  List<Row> rows) {
        public Shield shield() {
            return new Shield(status, fail, warn, unknown);
        }
    }

    /** The compact form the health endpoint and the console header use. */
    record Shield(String status, int fail, int warn, int unknown) {
    }

    Report report();

    /** Same report with queue evidence narrowed to the caller's topic scope. */
    Report report(JobDtos.Capabilities capabilities);

    /** Worst row wins. UNKNOWN is deliberately below WARN and above PASS. */
    static String status(List<Row> rows) {
        int rank = 0;
        String status = "PASS";
        for (Row row : rows) {
            int rowRank = rank(row.status());
            if (rowRank > rank) {
                rank = rowRank;
                status = row.status();
            }
        }
        return status;
    }

    private static int rank(String status) {
        return switch (status == null ? "" : status) {
            case "FAIL" -> 4;
            case "WARN" -> 3;
            case "UNKNOWN" -> 2;
            default -> 1;
        };
    }
}

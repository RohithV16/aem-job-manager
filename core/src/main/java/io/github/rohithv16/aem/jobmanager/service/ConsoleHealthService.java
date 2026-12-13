package io.github.rohithv16.aem.jobmanager.service;

import java.util.List;

/**
 * F6.3: tagged health checks for the console itself.
 *
 * <p>Two things this must get right:</p>
 * <ul>
 *   <li><b>Unknown is not green.</b> When a check cannot decide - the sampler has never run, no
 *       audit write has been attempted, the queue board has nothing to measure - it returns
 *       {@code UNKNOWN}. {@link #status(List)} ranks FAIL over WARN over UNKNOWN over PASS, and the
 *       two Sling health checks map UNKNOWN to WARN, never OK.</li>
 *   <li><b>Console broken vs AEM slow.</b> Rows carry a {@code scope}: {@code console} rows describe
 *       this bundle (no JobManager, audit writes failing) and can turn the console health check
 *       CRITICAL; {@code platform} rows describe AEM's own queue and can only ever be WARN on a
 *       separate check, so a slow queue is never misreported as a broken console.</li>
 * </ul>
 *
 * <p>The same report backs {@code /api/health.model.json}, so the console renders exactly the
 * status it reports to the platform.</p>
 */
public interface ConsoleHealthService {

    String CONSOLE_TAG = "aem-job-manager-console";
    String PLATFORM_TAG = "aem-job-manager-platform";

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

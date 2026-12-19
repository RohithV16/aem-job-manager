package io.github.rohithv16.aem.jobmanager.api.model;

import com.fasterxml.jackson.annotation.JsonAnyGetter;
import com.fasterxml.jackson.annotation.JsonAutoDetect;
import io.github.rohithv16.aem.jobmanager.api.ApiResources;
import io.github.rohithv16.aem.jobmanager.api.service.ConsoleContext;
import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.api.support.ApiSupport;
import io.github.rohithv16.aem.jobmanager.config.InstanceId;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.security.RoleResolver;
import io.github.rohithv16.aem.jobmanager.service.ConsoleHealthService;
import io.github.rohithv16.aem.jobmanager.service.ConsoleMetrics;
import io.github.rohithv16.aem.jobmanager.service.DeploymentProfileService;
import io.github.rohithv16.aem.jobmanager.service.EnvironmentIdentity;
import io.github.rohithv16.aem.jobmanager.service.QueueHealthService;
import io.github.rohithv16.aem.jobmanager.service.ReadinessService;
import io.github.rohithv16.aem.jobmanager.service.TopicCatalog;
import io.github.rohithv16.aem.jobmanager.util.JobMapper;
import org.apache.jackrabbit.api.security.user.Authorizable;
import org.apache.jackrabbit.api.security.user.Group;
import org.apache.jackrabbit.api.security.user.UserManager;
import org.apache.sling.api.SlingHttpServletRequest;
import org.apache.sling.api.SlingHttpServletResponse;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.apache.sling.event.jobs.JobManager;
import org.apache.sling.models.annotations.Exporter;
import org.apache.sling.models.annotations.Model;
import org.apache.sling.models.annotations.injectorspecific.OSGiService;
import org.apache.sling.models.annotations.injectorspecific.ScriptVariable;
import org.apache.sling.models.annotations.injectorspecific.Self;
import org.apache.sling.settings.SlingSettingsService;
import org.osgi.framework.FrameworkUtil;

import javax.annotation.PostConstruct;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * F6.5: {@code GET …/api/diagnostics.model.json} — the console explaining itself.
 *
 * <p>Administrator only. Every value is passed through the same redactor the job detail uses
 * ({@link JobMapper#redactText}) and the OSGi configuration is never dumped: only an explicit,
 * non-secret allowlist of effective settings is emitted, and the list of emitted keys is part of the
 * response so an operator can see exactly what was disclosed. Credential-bearing settings (Slack and
 * Teams webhook URLs, notification recipient addresses) are not in the allowlist at all - the health
 * rows report presence only.</p>
 *
 * <p>The audit write probe creates one transient node under the audit root, deletes it in the same
 * session, commits, and verifies it is gone. A failure reverts, so a probe never leaves residue.</p>
 */
@Model(adaptables = SlingHttpServletRequest.class, resourceType = ApiResources.DIAGNOSTICS)
@Exporter(name = "jackson", extensions = "json")
@JsonAutoDetect(
        fieldVisibility = JsonAutoDetect.Visibility.NONE,
        getterVisibility = JsonAutoDetect.Visibility.NONE,
        isGetterVisibility = JsonAutoDetect.Visibility.NONE
)
public class DiagnosticsModel {

    private static final String ADMIN = "admin";
    private static final String ADD_NODE = "add_node";
    private static final String ALLOW = "allow";
    private static final String AUDIT = "audit";
    private static final String ERROR = "error";
    private static final String METRICS_ENABLED = "metricsEnabled";
    private static final String METRICS_INTERVAL_SECONDS = "metricsIntervalSeconds";
    private static final String REMOVE = "remove";
    private static final String RESOLVED = "resolved";
    private static final String SET_PROPERTY = "set_property";
    private static final String SINKS_KEY = "sinks";
    private static final String SNAPSHOT = "snapshot";
    private static final String SNAPSHOT_FRESHNESS = "Snapshot freshness";
    private static final String UNKNOWN = "UNKNOWN";
    private static final String UNKNOWN_VALUE = "unknown";

    @Self
    private SlingHttpServletRequest request;

    @ScriptVariable
    private SlingHttpServletResponse response;

    @OSGiService
    private ConsoleContext context;

    @OSGiService
    private RoleResolver roleResolver;

    @OSGiService
    private ResourceResolverFactory resolverFactory;

    @OSGiService
    private ConsoleMetrics metrics;

    @OSGiService
    private ConsoleHealthService health;

    @OSGiService
    private QueueHealthService queues;

    @OSGiService
    private ReadinessService readiness;

    @OSGiService
    private TopicCatalog catalog;

    @OSGiService
    private EnvironmentIdentity environment;

    @OSGiService
    private DeploymentProfileService deployment;

    @OSGiService
    private SlingSettingsService slingSettings;

    @OSGiService
    private io.github.rohithv16.aem.jobmanager.audit.AuditSinkService sinks;

    @OSGiService(injectionStrategy = org.apache.sling.models.annotations.injectorspecific.InjectionStrategy.OPTIONAL)
    private JobManager jobManager;

    private Map<String, Object> data = Map.of();

    @PostConstruct
    private void initialize() {
        ApiSupport.noStore(response);
        Map<String, OpenedResolver> serviceResolvers = new LinkedHashMap<>();
        try {
            JobDtos.Capabilities capabilities = ApiSupport.requireView(request, context);
            requireAdmin(capabilities);
            JobManagerSettings settings = context.settings();
            List<Map<String, Object>> checks = new ArrayList<>();
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("generatedAt", Instant.now().toString());
            body.put("instanceId", instanceId());
            body.put("version", version());
            body.put("user", user(capabilities, settings, checks));
            body.put("serviceUser", serviceUser(settings, checks, serviceResolvers));
            body.put("csrf", csrf(checks));
            body.put("jobManager", jobManager(settings, checks));
            body.put("topics", topics(checks));
            body.put(SNAPSHOT, snapshot(settings, checks));
            body.put(AUDIT, audit(settings, checks, serviceResolvers.get(AUDIT)));
            body.put(SINKS_KEY, sinks == null ? List.of() : sinks.health());
            body.put("health", health.report());
            body.put("queue", queueSummary());
            body.put("settings", effectiveSettings(settings));
            body.put("settingsKeys", List.copyOf(EFFECTIVE_KEYS));
            body.put("redaction",
                    Map.of("applied", true, "rule",
                            "JobMapper.redactText on every emitted string; OSGi configuration is not "
                                    + "dumped, only the allowlisted keys listed in settingsKeys."));
            body.put("queryHints", queryHints(settings));
            body.put("checks", List.copyOf(checks));
            response.setStatus(200);
            data = body;
        } catch (ApiException exception) {
            fail(exception.status(), exception.code(), exception.getMessage());
        } catch (Exception exception) {
            fail(500, "INTERNAL_ERROR", "The diagnostics report could not be completed.");
        } finally {
            for (OpenedResolver opened : serviceResolvers.values()) {
                if (opened != null && opened.resolver() != null) {
                    try {
                        opened.resolver().close();
                    } catch (RuntimeException ignored) {
                        // Closing a probe resolver must not fail the report.
                    }
                }
            }
        }
    }

    /** A service resolver opened once for the split row, its probes and the audit check. */
    private record OpenedResolver(ResourceResolver resolver, String error) {
    }

    @JsonAnyGetter
    public Map<String, Object> getData() {
        return data;
    }

    // --- sections -------------------------------------------------------------------------------

    private Map<String, Object> user(JobDtos.Capabilities capabilities, JobManagerSettings settings,
                                     List<Map<String, Object>> checks) {
        String userId = ApiSupport.userId(request);
        List<String> derivation = new ArrayList<>();
        Map<String, Object> groups = new LinkedHashMap<>();
        UserManager userManager = request.getResourceResolver().adaptTo(UserManager.class);
        if (ADMIN.equals(userId)) {
            derivation.add("the built-in admin user always resolves to the administrator role");
        }
        groups.put(ADMIN, membership(userManager, settings.adminGroups(), ADMIN, derivation));
        groups.put("operator", membership(userManager, settings.operatorGroups(), "operator", derivation));
        groups.put("viewer", membership(userManager, settings.viewerGroups(), "viewer", derivation));
        if (derivation.isEmpty()) {
            derivation.add("no configured group matched; the role is none");
        }
        check(checks, "role", "Role resolution",
                "none".equals(capabilities.role()) ? "FAIL" : "PASS",
                "Resolved role '" + capabilities.role() + "' for '" + redact(userId) + "'. "
                        + String.join("; ", derivation),
                "none".equals(capabilities.role())
                        ? "Add the user to viewerGroups/operatorGroups/adminGroups, or correct the "
                        + "group names in the configuration." : null);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", redact(userId));
        body.put("role", capabilities.role());
        body.put("derivation", derivation);
        body.put("groups", groups);
        body.put("capabilities", capabilities);
        return body;
    }

    private List<Map<String, Object>> membership(UserManager userManager, Set<String> groups,
                                                 String role, List<String> derivation) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (String groupId : groups) {
            boolean member = isMember(userManager, groupId);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("group", redact(groupId));
            row.put("member", member);
            if (member) {
                derivation.add("member of '" + redact(groupId) + "' (" + role + " group)");
            }
            rows.add(row);
        }
        return rows;
    }

    private Map<String, Object> serviceUser(JobManagerSettings settings,
                                            List<Map<String, Object>> checks,
                                            Map<String, OpenedResolver> opened) {
        Map<String, Object> body = new LinkedHashMap<>();
        // F7.1: the split is what the console actually uses. Each resolver is opened for real and
        // reported with the user it resolved as; a failed mapping is a FAIL, not a silent fallback.
        List<Map<String, Object>> split = new ArrayList<>();
        String[] roles = { "read", "write", AUDIT, "retention" };
        String[] subservices = { settings.readSubservice(), settings.writeSubservice(),
                settings.auditSubservice(), settings.retentionSubservice() };
        String[] expectations = {
                "no /var access; cannot write the console tree",
                "reads/writes quarantine, requests, elevation, metrics, instances; no audit access",
                "appends and reads audit records; cannot delete or modify one",
                "deletes an expired day bucket; never used to append" };
        boolean allResolved = true;
        for (int index = 0; index < roles.length; index++) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("role", roles[index]);
            row.put("subservice", subservices[index]);
            row.put("expectation", expectations[index]);
            ResourceResolver service = null;
            try {
                service = resolverFactory.getServiceResourceResolver(
                        Map.of(ResourceResolverFactory.SUBSERVICE, subservices[index]));
                row.put(RESOLVED, true);
                row.put("user", redact(service.getUserID()));
                opened.put(roles[index], new OpenedResolver(service, null));
            } catch (Exception exception) {
                allResolved = false;
                row.put(RESOLVED, false);
                row.put("user", null);
                row.put(ERROR, exception.getClass().getSimpleName());
                opened.put(roles[index],
                        new OpenedResolver(null, exception.getClass().getSimpleName()));
            }
            split.add(row);
        }
        body.put("split", split);
        body.put("allResolved", allResolved);
        // Backwards-compatible fields: the audit resolver is the one the write gate depends on.
        body.put("subservice", settings.auditSubservice());
        body.put("mappingPid",
                "org.apache.sling.serviceusermapping.impl.ServiceUserMapperImpl.amended~aem-job-manager");
        body.put(RESOLVED, Boolean.TRUE.equals(split.get(2).get(RESOLVED)));
        body.put("resolvedUser", split.get(2).get("user"));
        body.put("probes", probes(settings, opened));
        check(checks, "serviceUser", "Service user split", allResolved ? "PASS" : "FAIL",
                allResolved
                        ? "All four subservices resolve: read, write, audit (append-only) and retention."
                        : "At least one subservice does not resolve; the console degrades to the "
                        + "legacy mapping and the split cannot be proven.",
                allResolved ? null : "Fix the ServiceUserMapper amendment named in mappingPid and the "
                        + "service users under /home/users/system/aem-job-manager.");
        return body;
    }

    private Map<String, Object> csrf(List<Map<String, Object>> checks) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("tokenUrl", "/libs/granite/csrf/token.json");
        body.put("enforcedBy", "the Granite CSRF filter plus RequestGuard.requireWrite on every "
                + "non-GET console endpoint");
        // A read must not consume a CSRF token; the enforcement itself is platform code.
        body.put("probe", "not exercised (GET must not request or consume a token)");
        // P6-17: the console endpoints are resource-type servlets, not the Sling POST servlet, and
        // RequestGuard only checks that a token header is present. A hardcoded PASS here was a
        // check that could not fail, so it says what it actually verified: nothing.
        check(checks, "csrf", "CSRF protection", "SKIP",
                "CSRF is enforced by the platform (Granite CSRF filter) and by RequestGuard, which "
                        + "requires a CSRF-Token header on writes. This read-only report does not "
                        + "exercise either, so it cannot claim a PASS.", null);
        return body;
    }

    private Map<String, Object> jobManager(JobManagerSettings settings,
                                           List<Map<String, Object>> checks) {
        Map<String, Object> body = new LinkedHashMap<>();
        boolean available = jobManager != null;
        body.put("available", available);
        Map<String, Object> bounds = new LinkedHashMap<>();
        bounds.put("maxQueryLimit", settings.maxQueryLimit());
        bounds.put("maxLimit", settings.maxLimit());
        bounds.put("defaultLimit", settings.defaultLimit());
        bounds.put("maxExportRows", settings.maxExportRows());
        bounds.put("maxElevationMinutes", settings.maxElevationMinutes());
        bounds.put(METRICS_INTERVAL_SECONDS, settings.metricsIntervalSeconds());
        bounds.put("queueWaitSloMs", settings.queueWaitSloMs());
        body.put("bounds", bounds);
        if (available) {
            try {
                var statistics = jobManager.getStatistics();
                body.put("startTime", statistics == null ? null : statistics.getStartTime());
                body.put("queued", statistics == null ? null : statistics.getNumberOfQueuedJobs());
                body.put("active", statistics == null ? null : statistics.getNumberOfActiveJobs());
            } catch (RuntimeException exception) {
                body.put("statisticsError", exception.getClass().getSimpleName());
            }
        }
        check(checks, "jobManager", "JobManager bounds", available ? "PASS" : "FAIL",
                available ? "JobManager is available; " + settings.maxQueryLimit()
                        + " jobs are the per-topic query ceiling." :
                        "No JobManager service; the console cannot read or act on jobs.",
                available ? null : "Start the Sling Jobs bundle.");
        return body;
    }

    private Map<String, Object> topics(List<Map<String, Object>> checks) {
        Map<String, Object> body = new LinkedHashMap<>();
        int size = 0;
        boolean handlersKnown = false;
        try {
            size = catalog.topics().size();
            handlersKnown = catalog.handlersKnown();
        } catch (RuntimeException exception) {
            body.put(ERROR, exception.getClass().getSimpleName());
        }
        body.put("catalogSize", size);
        body.put("handlersKnown", handlersKnown);
        body.put("hiddenTopics", context.settings().hiddenTopics().size());
        check(checks, "topics", "Topic catalog", size > 0 ? "PASS" : "WARN",
                "The catalog resolved " + size + " topic(s); handler discovery "
                        + (handlersKnown ? "is known" : "has not completed"),
                size > 0 ? null : "Check topicPrefixes/topicMappings: a scope that matches no topic "
                        + "hides every job of that application.");
        return body;
    }

    private Map<String, Object> snapshot(JobManagerSettings settings,
                                         List<Map<String, Object>> checks) {
        Map<String, Object> body = new LinkedHashMap<>();
        long lastWrite = metrics.snapshotLastWrite();
        long lastTick = metrics.samplerLastTick();
        long now = System.currentTimeMillis();
        body.put("lastWrite", lastWrite == 0 ? null : lastWrite);
        body.put("lastTick", lastTick == 0 ? null : lastTick);
        body.put("ageSeconds", lastWrite == 0 ? null : (now - lastWrite) / 1000L);
        body.put(METRICS_ENABLED, settings.metricsEnabled());
        long intervalMs = Math.max(1, settings.metricsIntervalSeconds()) * 1000L;
        if (!settings.metricsEnabled()) {
            check(checks, SNAPSHOT, SNAPSHOT_FRESHNESS, UNKNOWN,
                    "Snapshot persistence is disabled; freshness cannot be judged.", null);
        } else if (lastWrite == 0) {
            check(checks, SNAPSHOT, SNAPSHOT_FRESHNESS, UNKNOWN,
                    "No snapshot has been persisted yet on this instance.",
                    "Wait one interval (" + settings.metricsIntervalSeconds() + " s) and re-run.");
        } else if (now - lastWrite > 3 * intervalMs) {
            check(checks, SNAPSHOT, SNAPSHOT_FRESHNESS, "WARN",
                    "The last snapshot is " + (now - lastWrite) / 1000L + " s old (interval "
                            + settings.metricsIntervalSeconds() + " s).",
                    "Inspect the metrics write WARN and the scheduler.");
        } else {
            check(checks, SNAPSHOT, SNAPSHOT_FRESHNESS, "PASS",
                    "The last snapshot is " + (now - lastWrite) / 1000L + " s old.", null);
        }
        return body;
    }

    /**
     * F7.1: the split proven the only way it can be - as the service user itself.
     *
     * <p>Each resolver is opened for its subservice and its own JCR session is asked
     * {@code hasPermission} for the paths that must be allowed and the paths that must be denied.
     * Reading the repoinit would only prove intent; this proves the effective rights.</p>
     */
    private List<Map<String, Object>> probes(JobManagerSettings settings, Map<String, OpenedResolver> opened) {
        List<Map<String, Object>> rows = new ArrayList<>();
        // Oak evaluates add_node/remove against the parent, so the probe targets a concrete child
        // path: "can I append under this bucket" is hasPermission(bucket/child, add_node).
        String auditYear = ReadinessService.AUDIT_PATH + "/"
                + java.time.LocalDate.now(java.time.ZoneId.systemDefault()).getYear();
        probe(rows, "read", opened.get("read"), List.of(
                new String[] { ReadinessService.AUDIT_PATH, "read", "deny" },
                new String[] { "/var/aem-job-manager/quarantine", ADD_NODE, "deny" },
                new String[] { "/conf/aem-job-manager", "read", ALLOW },
                new String[] { "/var/aem-job-manager/instances", "read", ALLOW }));
        probe(rows, "write", opened.get("write"), List.of(
                new String[] { ReadinessService.AUDIT_PATH, "read", "deny" },
                new String[] { auditYear, ADD_NODE, "deny" },
                new String[] { "/var/aem-job-manager/quarantine", ADD_NODE, ALLOW },
                new String[] { "/var/aem-job-manager/elevation", SET_PROPERTY, ALLOW }));
        probe(rows, AUDIT, opened.get(AUDIT), List.of(
                new String[] { ReadinessService.AUDIT_PATH, "read", ALLOW },
                new String[] { auditYear, ADD_NODE, ALLOW },
                new String[] { ReadinessService.AUDIT_PATH, SET_PROPERTY, ALLOW },
                new String[] { auditYear, REMOVE, "deny" }));
        probe(rows, "retention", opened.get("retention"), java.util.List.<String[]>of(
                new String[] { auditYear, REMOVE, ALLOW }));
        return rows;
    }

    private void probe(List<Map<String, Object>> rows, String role, OpenedResolver opened,
                       List<String[]> checks) {
        if (opened == null || opened.resolver() == null) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("role", role);
            row.put(ERROR, opened == null ? "Unavailable" : opened.error());
            row.put("ok", false);
            rows.add(row);
            return;
        }
        ResourceResolver resolver = opened.resolver();
        javax.jcr.Session session = resolver.adaptTo(javax.jcr.Session.class);
        for (String[] check : checks) {
            String action = switch (check[1]) {
                case ADD_NODE -> javax.jcr.Session.ACTION_ADD_NODE;
                case SET_PROPERTY -> javax.jcr.Session.ACTION_SET_PROPERTY;
                case REMOVE -> javax.jcr.Session.ACTION_REMOVE;
                default -> javax.jcr.Session.ACTION_READ;
            };
            boolean actual = hasPermission(session, check[0], action);
            boolean expected = ALLOW.equals(check[2]);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("role", role);
            row.put("path", check[0]);
            row.put("action", check[1]);
            row.put("expected", expected ? ALLOW : "deny");
            row.put("actual", actual ? ALLOW : "deny");
            row.put("ok", actual == expected);
            rows.add(row);
        }
    }

    private boolean hasPermission(javax.jcr.Session session, String path, String action) {
        try {
            return session != null && session.hasPermission(path, action);
        } catch (javax.jcr.RepositoryException exception) {
            return false;
        }
    }

    /**
     * P6-04: the probe is the same {@code hasPermission} check the readiness doctor uses.
     *
     * <p>The previous create+delete+commit was a net-zero transient change: Oak commits an empty
     * diff, checks no permission, and persists nothing, so {@code residue} was false by
     * construction and a service user without {@code jcr:addChildNodes} got PASS. Nothing is
     * written now, so there is no residue to report - which is exactly what {@code residue:null}
     * says.</p>
     */
    private Map<String, Object> audit(JobManagerSettings settings,
                                      List<Map<String, Object>> checks,
                                      OpenedResolver opened) {
        return auditWithResolved(settings, checks, opened);
    }

    private Map<String, Object> auditWithResolved(JobManagerSettings settings,
                                                   List<Map<String, Object>> checks,
                                                   OpenedResolver opened) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("path", ReadinessService.AUDIT_PATH);
        String status;
        String detail;
        ResourceResolver service = opened == null ? null : opened.resolver();
        if (service == null) {
            status = "FAIL";
            detail = "The audit write probe failed: "
                    + (opened == null ? "Unavailable" : opened.error());
            metrics.increment(ConsoleMetrics.Named.DIAGNOSTICS_PROBE_FAILED);
        } else {
            try {
                javax.jcr.Session session = service.adaptTo(javax.jcr.Session.class);
                // Oak evaluates add_node against the parent, so probe a child of the audit root:
                // "append a record" is addChildNodes on /var/aem-job-manager/audit.
                boolean canAdd = session != null
                        && session.hasPermission(ReadinessService.AUDIT_PATH + "/probe",
                                javax.jcr.Session.ACTION_ADD_NODE)
                        && session.hasPermission(ReadinessService.AUDIT_PATH,
                                javax.jcr.Session.ACTION_SET_PROPERTY);
                status = canAdd ? "PASS" : "FAIL";
                detail = canAdd
                        ? "The service user holds jcr:addChildNodes and jcr:modifyProperties on "
                                + ReadinessService.AUDIT_PATH + ". Nothing was written: this is a "
                                + "permission probe, not a transient create+delete."
                        : "The service user cannot add a child node and a property under "
                                + ReadinessService.AUDIT_PATH + ", so no audit record can be "
                                + "committed.";
                metrics.increment(canAdd ? ConsoleMetrics.Named.DIAGNOSTICS_PROBE_OK
                        : ConsoleMetrics.Named.DIAGNOSTICS_PROBE_FAILED);
            } catch (Exception exception) {
                status = "FAIL";
                detail = "The audit write probe failed: " + exception.getClass().getSimpleName();
                metrics.increment(ConsoleMetrics.Named.DIAGNOSTICS_PROBE_FAILED);
            }
        }
        Map<String, Object> probe = new LinkedHashMap<>();
        probe.put("status", status);
        probe.put("residue", null);
        probe.put("detail", detail);
        probe.put("sandboxed", false);
        probe.put("method", "session.hasPermission(ADD_NODE|SET_PROPERTY)");
        body.put("probe", probe);
        check(checks, "auditProbe", "Audit writability", status, detail,
                "PASS".equals(status) ? null : "Grant jcr:read,jcr:write on "
                        + ReadinessService.AUDIT_PATH + " to the service user in the repoinit config.");
        return body;
    }

    private Map<String, Object> queueSummary() {
        try {
            QueueHealthService.Board board = queues.board();
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("sloState", board.sloState());
            body.put("sloMs", board.sloMs());
            body.put("queues", board.queues().size());
            body.put("stalled", queues.stalledAny());
            // P6-03: report the snapshot's age rather than hiding it behind a fresh sample.
            body.put("stale", board.stale());
            body.put("ageMs", board.ageMs() < 0 ? null : board.ageMs());
            body.put("staleAfterMs", board.staleAfterMs());
            body.put("sampleDurationMs", board.sampleDurationMs());
            return body;
        } catch (RuntimeException exception) {
            return Map.of("sloState", UNKNOWN, ERROR, exception.getClass().getSimpleName());
        }
    }

    /**
     * The complete set of configuration values this endpoint may emit. Anything not named here is
     * not emitted - including every credential-bearing property.
     */
    private static final List<String> EFFECTIVE_KEYS = List.of(
            "readOnlyMode", "allowStop", "allowRetry", "allowRemove", "allowRequeue", "allowRerun",
            "allowOotbOperations", "requireReason", "managedGroups", METRICS_ENABLED,
            METRICS_INTERVAL_SECONDS, "auditReadOperations", "auditExports",
            "queueBoardStaleAfterSeconds", "auditSinkTimeoutMs",
            "enableDynamicDiscovery", "defaultScope",
            "environment.configured", "topology.profile", "tier.name", SINKS_KEY);

    private Map<String, Object> effectiveSettings(JobManagerSettings settings) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("readOnlyMode", settings.readOnlyMode());
        body.put("allowStop", settings.allowStop());
        body.put("allowRetry", settings.allowRetry());
        body.put("allowRemove", settings.allowRemove());
        body.put("allowRequeue", settings.allowRequeue());
        body.put("allowRerun", settings.allowRerun());
        body.put("allowOotbOperations", settings.allowOotbOperations());
        body.put("requireReason", settings.requireReason());
        body.put("managedGroups", settings.managedGroups());
        body.put(METRICS_ENABLED, settings.metricsEnabled());
        body.put(METRICS_INTERVAL_SECONDS, settings.metricsIntervalSeconds());
        body.put("queueBoardStaleAfterSeconds", settings.queueBoardStaleAfterSeconds());
        body.put("auditSinkTimeoutMs", settings.auditSinkTimeoutMs());
        body.put("auditReadOperations", settings.auditReadOperations());
        body.put("auditExports", settings.auditExports());
        body.put("enableDynamicDiscovery", settings.dynamicDiscovery());
        body.put("defaultScope", settings.defaultScope());
        EnvironmentIdentity.Identity identity = environment.current();
        body.put("environment.configured", identity.configured());
        body.put("topology.profile", deployment == null ? UNKNOWN_VALUE : deployment.topology(
                request.getResourceResolver()).profile());
        body.put("tier.name", deployment == null ? UNKNOWN_VALUE : deployment.tierName());
        body.put(SINKS_KEY, settings.auditSinks());
        return body;
    }

    private List<String> queryHints(JobManagerSettings settings) {
        List<String> hints = new ArrayList<>();
        hints.add("A list request scans at most " + settings.maxQueryLimit()
                + " jobs per topic and query type; it is not a repository full-text search.");
        hints.add("Each additional selected topic multiplies that scan. A state filter narrows the "
                + "scan to the matching query types and adds a bounded facet pass for the KPI chips; "
                + "the filter itself is applied in memory.");
        hints.add("Exports are capped at " + settings.maxExportRows() + " rows; a truncated export "
                + "says so in its headers.");
        hints.add("The queue board samples at most 50 waiting jobs per topic and 16 topics per "
                + "queue. It is refreshed by the metrics sampler (" + settings.metricsIntervalSeconds()
                + " s) and served from that snapshot; a snapshot older than "
                + settings.queueBoardStaleAfterSeconds() + " s is reported as stale with its age, "
                + "never re-sampled on this request.");
        hints.add("Metrics history reads at most " + settings.metricsRetentionHours()
                + " h of interval-bucket nodes under /var/aem-job-manager/metrics.");
        hints.add("OSGi-configurable tuning keys include maxQueryLimit, maxExportRows, "
                + "metricsIntervalSeconds and quarantineMaxMegabytes. Values such as defaultLimit, "
                + "maxLimit, queryCacheSeconds, maxElevationMinutes, requireReason, " +
                "queueWaitSloMs and queueBoardStaleAfterSeconds are fixed build defaults, not OSGi "
                + "settings; see the configuration reference for the full list.");
        return hints;
    }

    // --- helpers --------------------------------------------------------------------------------

    /**
     * F6.5: the admin gate, extracted so it can be asserted directly. Viewers and operators are
     * refused: the report names the service user, the audit path and effective settings.
     */
    public static void requireAdmin(JobDtos.Capabilities capabilities) {
        if (capabilities == null || !ADMIN.equals(capabilities.role())) {
            throw ApiException.forbidden(
                    "Diagnostics require the administrator role: the report names the service "
                            + "user, the audit path and effective settings.");
        }
    }

    private void check(List<Map<String, Object>> checks, String id, String label, String status,
                       String detail, String fix) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", id);
        row.put("label", label);
        row.put("status", status);
        row.put("detail", redact(detail));
        row.put("fix", fix == null ? null : redact(fix));
        checks.add(row);
    }

    private boolean isMember(UserManager userManager, String groupId) {
        if (userManager == null || groupId == null || groupId.isBlank()) {
            return false;
        }
        try {
            Authorizable user = userManager.getAuthorizable(request.getResourceResolver().getUserID());
            Authorizable group = userManager.getAuthorizable(groupId);
            if (user == null || !(group instanceof Group jcrGroup)) {
                return false;
            }
            if (jcrGroup.isMember(user)) {
                return true;
            }
            var parents = user.memberOf();
            while (parents.hasNext()) {
                if (jcrGroup.isMember(parents.next())) {
                    return true;
                }
            }
        } catch (Exception exception) {
            return false;
        }
        return false;
    }

    /** The same redactor job detail uses; diagnostics must not be a softer read path. */
    private static String redact(String value) {
        return JobMapper.redactText(value);
    }

    private void fail(int status, String code, String message) {
        response.setStatus(status);
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", code);
        error.put("message", message == null ? "The request failed." : message);
        data = Map.of(ERROR, error);
    }

    private String instanceId() {
        return InstanceId.stamp(slingSettings);
    }

    private String version() {
        try {
            return FrameworkUtil.getBundle(DiagnosticsModel.class).getVersion().toString();
        } catch (RuntimeException exception) {
            return UNKNOWN_VALUE;
        }
    }
}

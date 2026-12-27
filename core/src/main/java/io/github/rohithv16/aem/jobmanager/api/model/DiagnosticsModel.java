package io.github.rohithv16.aem.jobmanager.api.model;

import com.fasterxml.jackson.annotation.JsonAnyGetter;
import com.fasterxml.jackson.annotation.JsonAutoDetect;
import io.github.rohithv16.aem.jobmanager.api.ApiResources;
import io.github.rohithv16.aem.jobmanager.api.service.ConsoleContext;
import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.api.support.ApiSupport;
import io.github.rohithv16.aem.jobmanager.audit.AuditRetentionJobExecutor;
import io.github.rohithv16.aem.jobmanager.audit.AuditWriteHealth;
import io.github.rohithv16.aem.jobmanager.audit.RetentionSchedule;
import io.github.rohithv16.aem.jobmanager.audit.RetentionStatus;
import io.github.rohithv16.aem.jobmanager.config.InstanceId;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.security.RoleResolver;
import io.github.rohithv16.aem.jobmanager.service.ConsoleHealthService;
import io.github.rohithv16.aem.jobmanager.service.DeploymentProfileService;
import io.github.rohithv16.aem.jobmanager.service.EnvironmentIdentity;
import io.github.rohithv16.aem.jobmanager.service.QueueHealthService;
import io.github.rohithv16.aem.jobmanager.service.QuarantineService;
import io.github.rohithv16.aem.jobmanager.service.ReadinessService;
import io.github.rohithv16.aem.jobmanager.service.TopicCatalog;
import io.github.rohithv16.aem.jobmanager.util.JobMapper;
import org.apache.sling.api.SlingHttpServletRequest;
import org.apache.sling.api.SlingHttpServletResponse;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.apache.sling.event.jobs.JobManager;
import org.apache.sling.event.jobs.ScheduledJobInfo;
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
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * {@code GET …/api/diagnostics.model.json} — the console explaining itself.
 *
 * <p>Administrator only. User identifiers, group identifiers and check detail/fix text are passed
 * through the same redactor the job detail uses ({@link JobMapper#redactText}) and the OSGi
 * configuration is never dumped: only an explicit, non-secret allowlist of effective settings is
 * emitted, and the list of emitted keys is part of the response so an operator can see exactly
 * what was disclosed. Credential-bearing settings (Slack and Teams webhook URLs, notification
 * recipient addresses) are not in the allowlist at all - the health rows report presence only.</p>
 *
 * <p>The audit write probe checks the resolved audit service user's JCR permissions with
 * {@code session.hasPermission} ({@code ADD_NODE} on a child of the audit root, {@code SET_PROPERTY}
 * on the root); it writes nothing and reports {@code residue: null}.</p>
 */
@Model(adaptables = SlingHttpServletRequest.class, resourceType = ApiResources.DIAGNOSTICS)
@Exporter(name = "jackson", extensions = "json")
@JsonAutoDetect(
        fieldVisibility = JsonAutoDetect.Visibility.NONE,
        getterVisibility = JsonAutoDetect.Visibility.NONE,
        isGetterVisibility = JsonAutoDetect.Visibility.NONE
)
public class DiagnosticsModel {

    private static final org.slf4j.Logger LOG =
            org.slf4j.LoggerFactory.getLogger(DiagnosticsModel.class);
    private static final String ADMIN = "admin";
    private static final String ADD_NODE = "add_node";
    private static final String ALLOW = "allow";
    private static final String AUDIT = "audit";
    private static final String ERROR = "error";
    private static final String REMOVE = "remove";
    private static final String RESOLVED = "resolved";
    private static final String RETENTION = "retention";
    private static final String SET_PROPERTY = "set_property";
    private static final String SINKS_KEY = "sinks";
    private static final String UNKNOWN = "UNKNOWN";
    private static final String UNKNOWN_VALUE = "unknown";
    private static final String WRITE = "write";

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
    private ConsoleHealthService health;

    @OSGiService
    private QueueHealthService queues;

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

    @OSGiService(injectionStrategy = org.apache.sling.models.annotations.injectorspecific.InjectionStrategy.OPTIONAL)
    private RetentionStatus retentionStatus;

    @OSGiService(injectionStrategy = org.apache.sling.models.annotations.injectorspecific.InjectionStrategy.OPTIONAL)
    private AuditWriteHealth auditWriteHealth;

    @OSGiService(injectionStrategy = org.apache.sling.models.annotations.injectorspecific.InjectionStrategy.OPTIONAL)
    private QuarantineService quarantine;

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
            body.put(AUDIT, audit(checks, serviceResolvers.get(AUDIT)));
            body.put(SINKS_KEY, sinks == null ? List.of() : sinks.health());
            body.put("health", health.report());
            body.put("queue", queueSummary());
            body.put("retention", retention(settings, checks));
            body.put("quarantine", quarantineSummary(settings));
            body.put("settings", effectiveSettings(settings));
            body.put("settingsKeys", List.copyOf(EFFECTIVE_KEYS));
            body.put("redaction",
                    Map.of("applied", true, "rule",
                            "JobMapper.redactText on every emitted string; OSGi configuration is not "
                                    + "dumped, only the allowlisted keys listed in settingsKeys."));
            body.put("queryHints", queryHints(settings));
            body.put("checks", List.copyOf(checks));
            response.setStatus(200);
            // readiness detail/fix, sink exceptions, audit.writeHealth.lastError
            // and retention.scheduleError come from external or configured strings. Redact every
            // emitted string recursively so the advertised redaction rule is actually honoured.
            @SuppressWarnings("unchecked")
            Map<String, Object> redacted = (Map<String, Object>) redactDeep(body);
            data = redacted;
        } catch (ApiException exception) {
            fail(exception.status(), exception.code(), exception.getMessage());
        } catch (Exception exception) {
            LOG.error("Diagnostics report could not be completed", exception);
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
        Set<String> memberGroups = roleResolver == null
                ? Set.of() : roleResolver.groupsOf(request.getResourceResolver(), userId);
        if (ADMIN.equals(userId)) {
            derivation.add("the built-in admin user always resolves to the administrator role");
        }
        groups.put(ADMIN, membership(memberGroups, settings.adminGroups(), ADMIN, derivation));
        groups.put("operator", membership(memberGroups, settings.operatorGroups(), "operator", derivation));
        groups.put("viewer", membership(memberGroups, settings.viewerGroups(), "viewer", derivation));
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

    private List<Map<String, Object>> membership(Set<String> memberGroups, Set<String> groups,
                                                 String role, List<String> derivation) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (String groupId : groups) {
            boolean member = groupId != null && memberGroups != null && memberGroups.contains(groupId);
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
        // The split is what the console actually uses. Each resolver is opened for real and
        // reported with the user it resolved as; a failed mapping is a FAIL, not a silent fallback.
        List<Map<String, Object>> split = new ArrayList<>();
        String[] roles = { "read", WRITE, AUDIT, RETENTION };
        String[] subservices = { settings.readSubservice(), settings.writeSubservice(),
                settings.auditSubservice(), settings.retentionSubservice() };
        String[] expectations = {
                "no /var access; cannot write the console tree",
                "reads/writes quarantine, requests, elevation and shared views; no audit access",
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
                opened.put(roles[index], new OpenedResolver(service, null));
                row.put(RESOLVED, true);
                row.put("user", redact(service.getUserID()));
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
        List<Map<String, Object>> probeRows = probes(opened);
        boolean probesOk = probeRows.stream()
                .allMatch(row -> Boolean.TRUE.equals(row.get("ok")));
        body.put("probes", probeRows);
        boolean passed = allResolved && probesOk;
        String detail;
        String fix;
        if (!allResolved) {
            detail = "At least one subservice does not resolve; the split cannot be proven.";
            fix = "Fix the ServiceUserMapper amendment and the service users under "
                    + "/home/users/system/aem-job-manager.";
        } else if (!probesOk) {
            detail = "All four subservices resolve, but at least one effective-permission probe "
                    + "failed; the split's ACLs are not proven.";
            fix = "Fix the ACLs for the failed probe rows under /var/aem-job-manager, "
                    + "/conf/aem-job-manager/ownership and the audit tree.";
        } else {
            detail = "All four subservices resolve and every effective-permission probe passed.";
            fix = null;
        }
        check(checks, "serviceUser", "Service user split", passed ? "PASS" : "FAIL", detail, fix);
        return body;
    }

    private Map<String, Object> csrf(List<Map<String, Object>> checks) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("tokenUrl", "/libs/granite/csrf/token.json");
        body.put("enforcedBy", "the Granite CSRF filter plus RequestGuard.requireWrite on every "
                + "non-GET console endpoint");
        // A read must not consume a CSRF token; the enforcement itself is platform code.
        body.put("probe", "not exercised (GET must not request or consume a token)");
        // The console endpoints are resource-type servlets, not the Sling POST servlet, and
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

    /**
     * The split proven the only way it can be - as the service user itself.
     *
     * <p>Each resolver is opened for its subservice and its own JCR session is asked
     * {@code hasPermission} for the paths that must be allowed and the paths that must be denied.
     * Reading the repoinit would only prove intent; this proves the effective rights.</p>
     */
    private List<Map<String, Object>> probes(Map<String, OpenedResolver> opened) {
        List<Map<String, Object>> rows = new ArrayList<>();
        // Oak evaluates add_node/remove against the parent, so an add_node probe on a concrete
        // path tests appending under that path's parent.
        String auditYear = ReadinessService.AUDIT_PATH + "/"
                + io.github.rohithv16.aem.jobmanager.audit.AuditDates.today().getYear();
        probe(rows, "read", opened.get("read"), List.of(
                new String[] { ReadinessService.AUDIT_PATH, "read", "deny" },
                new String[] { "/var/aem-job-manager/quarantine/probe", ADD_NODE, "deny" },
                new String[] { "/conf/aem-job-manager/ownership", "read", ALLOW }));
        probe(rows, WRITE, opened.get(WRITE), List.of(
                new String[] { ReadinessService.AUDIT_PATH, "read", "deny" },
                new String[] { auditYear, ADD_NODE, "deny" },
                new String[] { "/var/aem-job-manager/quarantine/probe", ADD_NODE, ALLOW },
                new String[] { "/var/aem-job-manager/elevation", SET_PROPERTY, ALLOW }));
        probe(rows, AUDIT, opened.get(AUDIT), List.of(
                new String[] { ReadinessService.AUDIT_PATH, "read", ALLOW },
                new String[] { auditYear, ADD_NODE, ALLOW },
                new String[] { ReadinessService.AUDIT_PATH, SET_PROPERTY, ALLOW },
                new String[] { auditYear, REMOVE, "deny" }));
        probe(rows, RETENTION, opened.get(RETENTION), java.util.List.<String[]>of(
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
     * The probe is the same {@code hasPermission} check the readiness doctor uses.
     *
     * <p>The previous create+delete+commit was a net-zero transient change: Oak commits an empty
     * diff, checks no permission, and persists nothing, so {@code residue} was false by
     * construction and a service user without {@code jcr:addChildNodes} got PASS. Nothing is
     * written now, so there is no residue to report - which is exactly what {@code residue:null}
     * says.</p>
     */
    private Map<String, Object> audit(List<Map<String, Object>> checks,
                                      OpenedResolver opened) {
        return auditWithResolved(checks, opened);
    }

    private Map<String, Object> auditWithResolved(List<Map<String, Object>> checks,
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
            } catch (Exception exception) {
                status = "FAIL";
                detail = "The audit write probe failed: " + exception.getClass().getSimpleName();
            }
        }
        Map<String, Object> probe = new LinkedHashMap<>();
        probe.put("status", status);
        probe.put("residue", null);
        probe.put("detail", redact(detail));
        probe.put("sandboxed", false);
        probe.put("method", "session.hasPermission(ADD_NODE|SET_PROPERTY)");
        body.put("probe", probe);
        check(checks, "auditProbe", "Audit writability", status, redact(detail),
                "PASS".equals(status) ? null : "Grant jcr:read,jcr:addChildNodes,jcr:modifyProperties,"
                        + "jcr:nodeTypeManagement on " + ReadinessService.AUDIT_PATH
                        + " (keeping remove denied) to the audit service user in the repoinit config.");

        AuditWriteHealth.Snapshot write = auditWriteHealth == null ? null : auditWriteHealth.snapshot();
        Map<String, Object> writeBody = new LinkedHashMap<>();
        if (write == null) {
            writeBody.put("outcome", UNKNOWN);
            writeBody.put("detail", "No durable audit write has been attempted since this instance started.");
            check(checks, "auditWrite", "Durable audit writes", UNKNOWN,
                    "No durable audit write has been attempted since this instance started.",
                    "Exercise an audited write or check the audit service user and the audit path.");
        } else {
            writeBody.put("outcome", write.outcome());
            writeBody.put("at", write.at());
            writeBody.put("consecutiveFailures", write.consecutiveFailures());
            if (write.lastError() != null) {
                writeBody.put("lastError", write.lastError());
            }
            boolean failed = "FAIL".equals(write.outcome());
            boolean passed = "PASS".equals(write.outcome());
            String writeStatus = passed ? "PASS" : failed ? "FAIL" : UNKNOWN;
            check(checks, "auditWrite", "Durable audit writes", writeStatus,
                    passed
                            ? "The last durable audit write succeeded."
                            : "The last durable audit write reported " + write.outcome() + " ("
                                    + write.consecutiveFailures() + " consecutive): "
                                    + write.lastError(),
                    passed ? null : "Check the audit service user's access to "
                            + ReadinessService.AUDIT_PATH + " and the AEM error log.");
        }
        body.put("writeHealth", writeBody);
        return body;
    }

    /** Effective quarantine retention/quota plus current usage; a broken store degrades only this block. */
    private Map<String, Object> quarantineSummary(JobManagerSettings settings) {
        Map<String, Object> body = new LinkedHashMap<>();
        int retentionDays = settings.quarantineRetentionDays();
        int maxMegabytes = settings.quarantineMaxMegabytes();
        long maxBytes = maxMegabytes * 1024L * 1024L;
        body.put("retentionDays", retentionDays);
        body.put("maxMegabytes", maxMegabytes);
        body.put("maxBytes", maxBytes);
        QuarantineService current = quarantine;
        if (current == null) {
            body.put("sizeBytes", null);
            body.put("percentUsed", null);
            body.put("error", "QuarantineService is unavailable");
            return body;
        }
        try {
            long size = current.sizeBytes();
            body.put("sizeBytes", size);
            body.put("percentUsed", maxBytes <= 0
                    ? null
                    : Math.round(size * 1000.0 / maxBytes) / 10.0);
        } catch (RuntimeException exception) {
            body.put("sizeBytes", null);
            body.put("percentUsed", null);
            body.put(ERROR, exception.getClass().getSimpleName());
        }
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
            // The board reuses its cached sample until staleAfterMs, then samples again.
            body.put("stale", board.stale());
            body.put("ageMs", board.ageMs() < 0 ? null : board.ageMs());
            body.put("staleAfterMs", board.staleAfterMs());
            body.put("sampleDurationMs", board.sampleDurationMs());
            return body;
        } catch (RuntimeException exception) {
            return Map.of("sloState", UNKNOWN, ERROR, exception.getClass().getSimpleName());
        }
    }

    private Map<String, Object> retention(JobManagerSettings settings,
                                          List<Map<String, Object>> checks) {
        Map<String, Object> body = new LinkedHashMap<>();
        String cron = settings.auditRetentionCron();
        boolean valid = settings.auditRetentionCronValid();
        body.put("cron", cron);
        body.put("cronValid", valid);
        body.put("topic", AuditRetentionJobExecutor.JOB_TOPIC);
        RetentionSchedule.State schedule =
                RetentionSchedule.inspect(jobManager, AuditRetentionJobExecutor.JOB_TOPIC);
        boolean managerMissing = jobManager == null;
        body.put("schedulePresent", schedule.present());
        if (schedule.suspended() != null) {
            body.put("scheduleSuspended", schedule.suspended());
        }
        if (schedule.cron() != null) {
            body.put("scheduledCron", schedule.cron());
        }
        if (schedule.nextExecution() != null) {
            body.put("nextScheduledExecution", schedule.nextExecution());
        }
        if (schedule.error() != null) {
            body.put("scheduleError", schedule.error());
        }
        RetentionStatus.Run last = retentionStatus == null ? null : retentionStatus.lastRun();
        if (last != null) {
            body.put("lastOutcome", last.outcome());
            body.put("lastStartedAt", last.startedAt());
            body.put("lastFinishedAt", last.finishedAt());
            // Same redaction as the checks[] text: an exception message can carry paths or ids.
            body.put("lastMessage", redact(last.message()));
        }
        String status;
        String detail;
        String fix = null;
        if (!valid) {
            status = "FAIL";
            detail = "auditRetentionCron ('" + cron + "') is not a valid 6 or 7 field cron "
                    + "expression, so the nightly retention job is not scheduled.";
            fix = "Set auditRetentionCron to a valid Quartz/Sling cron expression such as 0 30 3 * * ?.";
        } else if (managerMissing) {
            status = "SKIP";
            detail = "The JobManager is unavailable, so the retention schedule cannot be verified.";
        } else if (schedule.present() == null) {
            status = "WARN";
            detail = "The retention schedule could not be read (" + schedule.error() + ").";
            fix = "Check the Sling Jobs bundle and the AEM error log.";
        } else if (!Boolean.TRUE.equals(schedule.present())) {
            status = "FAIL";
            detail = "No scheduled job exists for topic " + AuditRetentionJobExecutor.JOB_TOPIC
                    + ", so audit purge, request cleanup, elevation expiry and quarantine eviction "
                    + "never run.";
            fix = "Check that the Sling Jobs bundle is active and auditRetentionCron is valid; the "
                    + "scheduler re-adds the job on activation.";
        } else if (Boolean.TRUE.equals(schedule.suspended())) {
            status = "FAIL";
            detail = "The scheduled retention job is suspended, so it never runs.";
            fix = "Resume it in the Sling JobManager console or re-save the configuration.";
        } else if (schedule.cron() != null && !schedule.cron().equals(cron)) {
            status = "WARN";
            detail = "The scheduled retention job runs '" + schedule.cron() + "' but "
                    + "auditRetentionCron is '" + cron + "'.";
            fix = "Re-save the configuration or restart the bundle to reschedule.";
        } else if (last == null) {
            status = "PASS";
            detail = "Scheduled with cron '" + cron + "'; no run has been recorded since this "
                    + "instance started.";
        } else if ("OK".equals(last.outcome())) {
            status = "PASS";
            detail = "Scheduled with cron '" + cron + "'; the last run finished at "
                    + last.finishedAt() + ".";
        } else if ("RUNNING".equals(last.outcome())) {
            status = "PASS";
            detail = "Scheduled with cron '" + cron + "'; a run is in progress since "
                    + last.startedAt() + ".";
        } else {
            // PARTIAL, ERROR or an outcome a future version adds: never claim success.
            status = "WARN";
            detail = "Scheduled with cron '" + cron + "' but the last run finished with "
                    + last.outcome() + ": " + redact(last.message());
            fix = "Check the AEM error log and the RETENTION audit rows; the next nightly run retries.";
        }
        check(checks, "retention", "Nightly retention", status, detail, fix);
        return body;
    }

    /**
     * The complete set of effective settings emitted in the {@code settings} map. Anything not
     * named here is not emitted there - including every credential-bearing property. Bounds that
     * are emitted elsewhere (for example {@code queueWaitSloMs} in {@code jobManager.bounds}) are
     * not part of this map.
     */
    private static final List<String> EFFECTIVE_KEYS = List.of(
            "readOnlyMode", "allowStop", "allowRetry", "allowRemove", "allowRequeue", "allowRerun",
            "allowOotbOperations", "requireReason", "auditReadOperations", "auditExports",
            "queueBoardStaleAfterSeconds", "auditSinkTimeoutMs", "auditRetentionCron",
            "quarantineRetentionDays", "quarantineMaxMegabytes",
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
        body.put("queueBoardStaleAfterSeconds", settings.queueBoardStaleAfterSeconds());
        body.put("auditSinkTimeoutMs", settings.auditSinkTimeoutMs());
        body.put("auditRetentionCron", settings.auditRetentionCron());
        body.put("quarantineRetentionDays", settings.quarantineRetentionDays());
        body.put("quarantineMaxMegabytes", settings.quarantineMaxMegabytes());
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
                + "scan to the matching query types and adds a bounded facet pass for the Status chips; "
                + "the filter itself is applied in memory.");
        hints.add("Exports are capped at " + settings.maxExportRows() + " rows; a truncated export "
                + "says so in its headers.");
        hints.add("The queue board samples at most 50 waiting jobs per topic and 16 topics per "
                + "queue. A cached sample is reused for " + settings.queueBoardStaleAfterSeconds()
                + " s; after that the next board read takes a fresh bounded sample.");
        hints.add("OSGi-configurable tuning keys include maxQueryLimit, maxExportRows, "
                + "quarantineMaxMegabytes, quarantineRetentionDays, queueWaitSloMs, "
                + "queueBoardStaleAfterSeconds and auditRetentionCron. Values such as defaultLimit, "
                + "maxLimit, queryCacheSeconds, maxElevationMinutes and requireReason are fixed "
                + "build defaults, not OSGi settings; see the configuration reference for the full list.");
        return hints;
    }

    // --- helpers --------------------------------------------------------------------------------

    /**
     * The admin gate, extracted so it can be asserted directly. Viewers and operators are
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

    /** The same redactor job detail uses; diagnostics must not be a softer read path. */
    private static String redact(String value) {
        return JobMapper.redactText(value);
    }

        /** Recursively applies {@link #redact(String)} to every string in health, sinks and status blocks. */
    static Object redactDeep(Object value) {
        if (value instanceof String text) {
            return redact(text);
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> copy = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                copy.put(String.valueOf(entry.getKey()), redactDeep(entry.getValue()));
            }
            return copy;
        }
        if (value instanceof List<?> list) {
            List<Object> copy = new ArrayList<>(list.size());
            for (Object item : list) {
                copy.add(redactDeep(item));
            }
            return copy;
        }
        if (value instanceof Set<?> set) {
            Set<Object> copy = new java.util.LinkedHashSet<>();
            for (Object item : set) {
                copy.add(redactDeep(item));
            }
            return copy;
        }
        return value;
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

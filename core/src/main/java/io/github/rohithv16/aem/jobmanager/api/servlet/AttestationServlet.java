package io.github.rohithv16.aem.jobmanager.api.servlet;

import io.github.rohithv16.aem.jobmanager.api.ApiResources;
import io.github.rohithv16.aem.jobmanager.api.service.ConsoleContext;
import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.api.support.ApiServlet;
import io.github.rohithv16.aem.jobmanager.api.support.Csv;
import io.github.rohithv16.aem.jobmanager.audit.AuditService;
import io.github.rohithv16.aem.jobmanager.audit.AuditUnavailableException;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.security.RoleResolver;
import org.apache.jackrabbit.api.security.user.Authorizable;
import org.apache.jackrabbit.api.security.user.Group;
import org.apache.jackrabbit.api.security.user.User;
import org.apache.jackrabbit.api.security.user.UserManager;
import org.apache.sling.api.SlingHttpServletRequest;
import org.apache.sling.api.SlingHttpServletResponse;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.apache.sling.servlets.annotations.SlingServletResourceTypes;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.servlet.Servlet;
import javax.servlet.ServletException;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * {@code GET …/api/attestation.model.json} (or {@code ….csv}) — who has which role, and from
 * which group, as a point-in-time snapshot.
 *
 * <p>Administrator only. The export contains, per user: id, IMS email when the profile has one, the
 * configured groups reachable and the membership path that grants each role, and last activity from
 * the audit trail (bounded to the last 30 day buckets). It also carries a {@code configHash} over the
 * effective non-secret settings, so two attestations can be compared for configuration drift.</p>
 *
 * <p><b>Point in time.</b> The timestamp and the note are part of the payload. Group membership and
 * role derivation are read live, so a later export can legitimately differ; an attestation is
 * evidence of what was true when it was generated, not a continuously enforced claim. The CSV is
 * "signed-ready" in the sense that it is deterministic and hashed - the console holds no signing key,
 * and it says so rather than pretending to sign.</p>
 */
@Component(service = Servlet.class,
        property = "sling.servlet.description=AEM Job Manager - access attestation")
@SlingServletResourceTypes(
        resourceTypes = ApiResources.ATTESTATION,
        methods = "GET",
        extensions = {"json", "csv"})
public class AttestationServlet extends ApiServlet {

    private static final Logger LOG = LoggerFactory.getLogger(AttestationServlet.class);
    private static final int LAST_ACTIVITY_DAYS = 30;
    private static final int MAX_PRINCIPALS = 10_000;

    private record Table(List<Row> rows, boolean truncated) {
    }

    @Reference
    private transient ConsoleContext context;

    @Reference
    private transient RoleResolver roleResolver;

    @Reference
    private transient AuditService auditService;

    @Reference
    private transient ResourceResolverFactory resolverFactory;

    @Override
    protected void doGet(SlingHttpServletRequest request, SlingHttpServletResponse response)
            throws ServletException, IOException {
        try {
            JobDtos.Capabilities capabilities = requireView(request, context);
            if (!io.github.rohithv16.aem.jobmanager.api.support.ApiSupport.isAdmin(capabilities)) {
                throw ApiException.forbidden("The attestation export requires the administrator role.");
            }
            JobManagerSettings settings = context.settings();
            Set<String> groups = new LinkedHashSet<>();
            groups.addAll(settings.adminGroups());
            groups.addAll(settings.operatorGroups());
            groups.addAll(settings.viewerGroups());
            Map<String, Set<String>> topicRules = settings.topicOperatorGroups();
            if (topicRules != null) {
                for (Set<String> topicGroups : topicRules.values()) {
                    if (topicGroups != null) {
                        groups.addAll(topicGroups);
                    }
                }
            }
            Set<String> canonicalGroups = groups.stream().filter(java.util.Objects::nonNull)
                    .collect(java.util.stream.Collectors.toCollection(TreeSet::new));
            long started = System.currentTimeMillis();
            Table table = rows(request, canonicalGroups);
            List<Row> rows = table.rows();
            String generatedAt = Instant.now().toString();
            String configHash = configHash(settings);
            noStore(response);
            boolean csvFormat = "csv".equalsIgnoreCase(
                    request.getRequestPathInfo() == null ? null : request.getRequestPathInfo().getExtension())
                    || "csv".equalsIgnoreCase(param(request, "format", ""));
            boolean audited = audit(new io.github.rohithv16.aem.jobmanager.api.support.ApiSupport.AuditParameters(
                    request, context, capabilities, "ATTESTATION_EXPORT", null, null, "OK",
                    "Access attestation exported.", started,
                    Map.of("rows", Integer.toString(rows.size()),
                            "truncated", Boolean.toString(table.truncated()),
                            "format", csvFormat ? "csv" : "json")));
            if (!audited) {
                throw new AuditUnavailableException(
                        "The audit trail is unavailable, so the attestation was not exported.");
            }
            if (csvFormat) {
                writeCsv(response, rows, generatedAt, configHash, table.truncated());
            } else {
                writeJson(response, 200, body(rows, generatedAt, configHash, canonicalGroups,
                        table.truncated()));
            }
        } catch (AuditUnavailableException exception) {
            writeError(response, new ApiException(503, AuditUnavailableException.CODE,
                    exception.getMessage() == null
                            ? "The audit trail is unavailable, so the attestation was not generated."
                            : exception.getMessage()));
        } catch (ApiException exception) {
            writeError(response, exception);
        } catch (Exception exception) {
            handle(response, exception);
        }
    }

    /** One attested principal. {@code principalType} distinguishes a user from a nested group. */
    record Row(String principalType, String user, String email, String role, String groups,
               String path, String lastActivity) {
    }

    private Table rows(SlingHttpServletRequest request, Set<String> groups) {
        List<Row> rows = new ArrayList<>();
        boolean truncated = false;
        ResourceResolver requestResolver = request.getResourceResolver();
        ResourceResolver service = openReadResolver();
        try {
            ResourceResolver resolver = requestResolver;
            if (service != null && service.adaptTo(UserManager.class) != null) {
                resolver = service;
            }
            UserManager userManager = resolver.adaptTo(UserManager.class);
            if (userManager == null) {
                return new Table(rows, false);
            }
            Set<String> seenUsers = new LinkedHashSet<>();
            Set<String> seenGroups = new LinkedHashSet<>(groups);
            List<String> users = new ArrayList<>();
            List<String> nested = new ArrayList<>();
            // one shared read resolver and one ancestor-path cache for the whole export.
            ResourceResolver roleResolverSource = resolver;
            Map<String, List<String>> ancestorCache = new HashMap<>();
            int[] budget = {MAX_PRINCIPALS};
            for (String groupId : groups) {
                if (budget[0] <= 0) {
                    truncated = true;
                    break;
                }
                collectMembers(userManager, groupId, seenUsers, seenGroups, users, nested, budget);
            }
            truncated = truncated || budget[0] <= 0;
            users.sort(String::compareTo);
            nested.sort(String::compareTo);
            Map<String, Long> activity = auditService.lastActivity(
                    new LinkedHashSet<>(users), LAST_ACTIVITY_DAYS);
            for (String userId : users) {
                RoleResolver.PrincipalView principal = describe(userId, roleResolverSource,
                        service, ancestorCache);
                List<RoleResolver.MembershipPath> paths = principal.paths();
                String role = principal.role().id();
                String path = paths.stream().map(RoleResolver.MembershipPath::describe)
                        .findFirst().orElse("none");
                List<String> reachable = paths.stream().map(RoleResolver.MembershipPath::group)
                        .distinct().toList();
                Long last = activity.get(userId);
                rows.add(new Row("user", userId, email(userManager, userId), role,
                        String.join(",", reachable.isEmpty() ? List.of("none") : reachable), path,
                        last == null ? null : Instant.ofEpochMilli(last).toString()));
            }
            // A nested group is itself a grant: its members inherit the role without appearing as a
            // direct member of the configured group, so an attestation that omitted it would under-report
            // real access.
            for (String groupId : nested) {
                RoleResolver.PrincipalView principal = describe(groupId, roleResolverSource,
                        service, ancestorCache);
                String path = principal.paths().stream().map(RoleResolver.MembershipPath::describe)
                        .findFirst().orElse("none");
                rows.add(new Row("group", groupId, null, principal.role().id(), "", path, null));
            }
            // sort before truncating so the exported subset is deterministic rather than
            // dependent on group traversal order.
            rows.sort(Comparator.comparing(Row::principalType).thenComparing(Row::user));
            if (rows.size() > MAX_PRINCIPALS) {
                rows = new ArrayList<>(rows.subList(0, MAX_PRINCIPALS));
                truncated = true;
            }
            return new Table(rows, truncated);
        } finally {
            if (service != null) {
                try {
                    service.close();
                } catch (RuntimeException ignored) {
                    // Closing the read resolver must not fail the export.
                }
            }
        }
    }

    /**
     * Shared-resolver, single-traversal path, with a fallback for injected/mocked resolvers that
     * only stub the two-argument API. The production RoleResolver answers the bulk overload.
     */
    private RoleResolver.PrincipalView describe(String principal, ResourceResolver resolver,
            ResourceResolver shared, Map<String, List<String>> ancestorCache) {
        RoleResolver.PrincipalView view = roleResolver.describePrincipal(
                resolver, shared, principal, ancestorCache);
        if (view != null
                && (view.role() != null || (view.paths() != null && !view.paths().isEmpty()))) {
            return view;
        }
        return new RoleResolver.PrincipalView(roleResolver.roleOf(resolver, principal),
                roleResolver.groupPaths(resolver, principal));
    }

    private ResourceResolver openReadResolver() {
        if (resolverFactory == null || context == null || context.settings() == null) {
            return null;
        }
        String subservice = context.settings().readSubservice();
        if (subservice == null || subservice.isBlank()) {
            return null;
        }
        try {
            return resolverFactory.getServiceResourceResolver(
                    Map.of(ResourceResolverFactory.SUBSERVICE, subservice));
        } catch (Exception exception) {
            LOG.debug("Attestation membership scan falling back to the request resolver", exception);
            return null;
        }
    }

    /**
     * Walks the declared members of a configured group, following nested groups. The shared
     * visited sets break cycles, so no fixed depth cap is needed.
     */
    private void collectMembers(UserManager userManager, String groupId, Set<String> seenUsers,
                                Set<String> seenGroups, List<String> users, List<String> nested,
                                int[] budget) {
        if (budget[0] <= 0) {
            return;
        }
        try {
            Authorizable group = userManager.getAuthorizable(groupId);
            if (!(group instanceof Group jcrGroup)) {
                return;
            }
            Iterator<Authorizable> members = jcrGroup.getDeclaredMembers();
            while (members.hasNext()) {
                if (budget[0] <= 0) {
                    return;
                }
                Authorizable member = members.next();
                if (member instanceof User user) {
                    if (seenUsers.add(user.getID())) {
                        users.add(user.getID());
                        budget[0]--;
                    }
                } else if (member instanceof Group child && seenGroups.add(child.getID())) {
                    nested.add(child.getID());
                    budget[0]--;
                    collectMembers(userManager, child.getID(), seenUsers, seenGroups, users, nested,
                            budget);
                }
            }
        } catch (Exception exception) {
            // One unreadable group must not lose the whole attestation, but do not hide the fault.
            LOG.warn("Unable to read members of attestation group {}; the export is partial",
                    groupId, exception);
        }
    }

    private String email(UserManager userManager, String userId) {
        try {
            Authorizable authorizable = userManager.getAuthorizable(userId);
            if (authorizable == null) {
                return null;
            }
            if (authorizable.hasProperty("profile/email")) {
                var value = authorizable.getProperty("profile/email");
                if (value != null && value.length > 0 && value[0] != null) {
                    return String.valueOf(value[0].getString());
                }
            }
            if (authorizable.hasProperty("rep:principalName")) {
                var names = authorizable.getProperty("rep:principalName");
                if (names != null && names.length > 0 && names[0] != null) {
                    return names[0].getString();
                }
            }
        } catch (Exception exception) {
            return null;
        }
        return null;
    }

    private Map<String, Object> body(List<Row> rows, String generatedAt, String configHash,
                                     Set<String> groups, boolean truncated) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("generatedAt", generatedAt);
        body.put("snapshot", true);
        body.put("truncated", truncated);
        body.put("note", "Point-in-time snapshot: group membership and effective configuration were "
                + "read at generatedAt. A later export can differ. This file is not signed - the "
                + "console holds no signing key - but it is deterministic and carries a configHash, "
                + "so a reviewer can detect configuration drift between two exports.");
        body.put("configHash", configHash);
        body.put("groups", List.copyOf(groups));
        body.put("lastActivityWindowDays", LAST_ACTIVITY_DAYS);
        List<Map<String, Object>> output = new ArrayList<>();
        for (Row row : rows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("principalType", row.principalType());
            item.put("user", row.user());
            item.put("email", row.email());
            item.put("role", row.role());
            item.put("groups", row.groups());
            item.put("path", row.path());
            item.put("lastActivity", row.lastActivity());
            output.add(item);
        }
        body.put("users", output);
        body.put("count", output.size());
        return body;
    }

    private void writeCsv(SlingHttpServletResponse response, List<Row> rows, String generatedAt,
                          String configHash, boolean truncated) throws IOException {
        response.setStatus(200);
        response.setCharacterEncoding("UTF-8");
        response.setContentType("text/csv; charset=utf-8");
        response.setHeader("Content-Disposition", "attachment; filename=\"access-attestation.csv\"");
        // Comments carry the snapshot facts; a parser that ignores them still gets the header row.
        StringBuilder builder = new StringBuilder();
        builder.append("# aem-job-manager access attestation\n");
        builder.append("# generatedAt=").append(generatedAt).append('\n');
        builder.append("# configHash=").append(configHash).append('\n');
        builder.append("# snapshot=point-in-time; not signed; lastActivityWindowDays=")
                .append(LAST_ACTIVITY_DAYS).append('\n');
        builder.append("# truncated=").append(truncated).append('\n');
        builder.append("principalType,user,email,role,groups,path,lastActivity\n");
        for (Row row : rows) {
            builder.append(csv(row.principalType())).append(',')
                    .append(csv(row.user())).append(',')
                    .append(csv(row.email())).append(',')
                    .append(csv(row.role())).append(',')
                    .append(csv(row.groups())).append(',')
                    .append(csv(row.path())).append(',')
                    .append(csv(row.lastActivity())).append('\n');
        }
        response.getWriter().write(builder.toString());
    }

    private static String csv(String value) {
        // One escaped-cell implementation for every export: a user name, a group path or an email
        // that starts with '=' is a spreadsheet formula, and this export carries all three.
        return Csv.cell(value);
    }

    /**
     * Over the effective non-secret settings that decide access and write behaviour.
     * Deterministic (sorted keys), so two attestations with the same configuration hash to the same
     * value and a drift is visible.
     */
    public static String configHash(JobManagerSettings settings) {
        Map<String, String> values = new TreeMap<>();
        values.put("readOnlyMode", Boolean.toString(settings.readOnlyMode()));
        values.put("allowStop", Boolean.toString(settings.allowStop()));
        values.put("allowRetry", Boolean.toString(settings.allowRetry()));
        values.put("allowRemove", Boolean.toString(settings.allowRemove()));
        values.put("allowRequeue", Boolean.toString(settings.allowRequeue()));
        values.put("allowRerun", Boolean.toString(settings.allowRerun()));
        values.put("maxElevationMinutes", Integer.toString(settings.maxElevationMinutes()));
        values.put("allowOotbOperations", Boolean.toString(settings.allowOotbOperations()));
        values.put("requireReason", Boolean.toString(settings.requireReason()));
        values.put("auditRetentionDays", Integer.toString(settings.auditRetentionDays()));
        values.put("adminGroups", sortedCsv(settings.adminGroups()));
        values.put("operatorGroups", sortedCsv(settings.operatorGroups()));
        values.put("viewerGroups", sortedCsv(settings.viewerGroups()));
        values.put("topicOperatorGroups", canonicalTopicRules(settings.topicOperatorGroups()));
        values.put("topicOperatorGroupsConfigured",
                Boolean.toString(settings.topicOperatorGroupsConfigured()));
        values.put("invalidTopicOperatorGroups", sortedLines(settings.invalidTopicOperatorGroups()));
        values.put("topicPrefixes", sortedCsv(settings.topicPrefixes()));
        values.put("topicMappings", sortedLines(settings.topicMappings()));
        values.put("hiddenTopics", sortedCsv(settings.hiddenTopics()));
        values.put("dynamicDiscovery", Boolean.toString(settings.dynamicDiscovery()));
        StringBuilder canonical = new StringBuilder();
        values.forEach((key, value) -> canonical.append(key).append('=')
                .append(value == null ? "" : value).append('\n'));
        return sha256(canonical.toString());
    }

    private static String sortedCsv(Set<String> values) {
        if (values == null || values.isEmpty()) {
            return "";
        }
        return values.stream().filter(java.util.Objects::nonNull).sorted()
                .collect(java.util.stream.Collectors.joining(","));
    }

    private static String sortedLines(List<String> values) {
        if (values == null || values.isEmpty()) {
            return "";
        }
        return values.stream().filter(java.util.Objects::nonNull).sorted()
                .collect(java.util.stream.Collectors.joining("\n"));
    }

    private static String sortedLines(String[] values) {
        if (values == null || values.length == 0) {
            return "";
        }
        return sortedLines(java.util.Arrays.asList(values));
    }

    private static String canonicalTopicRules(Map<String, Set<String>> rules) {
        if (rules == null || rules.isEmpty()) {
            return "";
        }
        return rules.entrySet().stream()
                .sorted(Comparator.comparing(entry -> entry.getKey() == null ? "" : entry.getKey()))
                .map(entry -> (entry.getKey() == null ? "" : entry.getKey()) + "="
                        + sortedCsv(entry.getValue()))
                .collect(java.util.stream.Collectors.joining(";"));
    }

    /** Full lowercase hex, so a reviewer can recompute the digest from the CSV. */
    private static String sha256(String value) {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16));
                hex.append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is not available", exception);
        }
    }
}

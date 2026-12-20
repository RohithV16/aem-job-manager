package io.github.rohithv16.aem.jobmanager.api.model;

import io.github.rohithv16.aem.jobmanager.api.ApiResources;
import io.github.rohithv16.aem.jobmanager.api.service.ConsoleContext;
import io.github.rohithv16.aem.jobmanager.api.support.JobActionPolicy;
import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.api.support.ApiSupport;
import io.github.rohithv16.aem.jobmanager.api.support.ChatOpsRelay;
import io.github.rohithv16.aem.jobmanager.config.InstanceId;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.security.ElevationService;
import io.github.rohithv16.aem.jobmanager.security.RoleResolver;
import io.github.rohithv16.aem.jobmanager.security.TopicPolicy;
import io.github.rohithv16.aem.jobmanager.service.DeploymentProfileService;
import io.github.rohithv16.aem.jobmanager.service.EnvironmentIdentity;
import io.github.rohithv16.aem.jobmanager.service.TopicCatalog;

import com.fasterxml.jackson.annotation.JsonAnyGetter;
import com.fasterxml.jackson.annotation.JsonAutoDetect;
import org.apache.jackrabbit.api.security.user.Authorizable;
import org.apache.jackrabbit.api.security.user.UserManager;
import org.apache.sling.api.SlingHttpServletRequest;
import org.apache.sling.api.SlingHttpServletResponse;
import org.apache.sling.models.annotations.Exporter;
import org.apache.sling.models.annotations.Model;
import org.apache.sling.models.annotations.injectorspecific.InjectionStrategy;
import org.apache.sling.models.annotations.injectorspecific.OSGiService;
import org.apache.sling.models.annotations.injectorspecific.ScriptVariable;
import org.apache.sling.models.annotations.injectorspecific.Self;
import org.apache.sling.settings.SlingSettingsService;
import org.osgi.framework.FrameworkUtil;

import javax.annotation.PostConstruct;
import javax.jcr.Value;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code GET …/api/meta.model.json} — everything the React shell needs before its first query.
 */
@Model(adaptables = SlingHttpServletRequest.class, resourceType = ApiResources.META)
@Exporter(name = "jackson", extensions = "json")
@JsonAutoDetect(
        fieldVisibility = JsonAutoDetect.Visibility.NONE,
        getterVisibility = JsonAutoDetect.Visibility.NONE,
        isGetterVisibility = JsonAutoDetect.Visibility.NONE
)
public class MetaModel {

    private static final org.slf4j.Logger LOG =
            org.slf4j.LoggerFactory.getLogger(MetaModel.class);
    private static final String EMAIL_KEY = "email";

    @Self
    private SlingHttpServletRequest request;

    @ScriptVariable
    private SlingHttpServletResponse response;

    @OSGiService
    private ConsoleContext context;

    @OSGiService
    private RoleResolver roleResolver;

    @OSGiService
    private TopicCatalog catalog;

    @OSGiService
    private ElevationService elevation;

    @OSGiService
    private SlingSettingsService slingSettings;

    @OSGiService
    private EnvironmentIdentity environment;

    @OSGiService
    private DeploymentProfileService deployment;

    /** Optional so the console still starts when the relay bundle is absent. */
    @OSGiService(injectionStrategy = InjectionStrategy.OPTIONAL)
    private ChatOpsRelay relay;

    private Map<String, Object> data = Map.of();

    @PostConstruct
    private void initialize() {
        JobManagerSettings settings = context.settings();
        ApiSupport.noStore(response);
        try {
            JobDtos.Capabilities capabilities = ApiSupport.requireView(request, context);
            int defaultLimit = settings.defaultLimit();
            int maxLimit = settings.maxLimit();
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("title", settings.consoleTitle());
            body.put("version", version());
            body.put("instanceId", instanceId());
            body.put("generatedAt", java.time.Instant.now().toString());
            body.put("csrfTokenUrl", "/libs/granite/csrf/token.json");
            String userId = ApiSupport.userId(request);
            body.put("user", user(userId, capabilities));
            body.put("capabilities", capabilities);
            // The configured catalogue is shared, but a topic-scoped caller must not be told about
            // topics outside its prefix scope (the same predicate the list query applies).
            body.put("topics", topicList(capabilities));
            body.put("defaults", Map.of("scope", settings.defaultScope(), "limit", defaultLimit));
            body.put("limits", Map.of("maxLimit", maxLimit,
                    "maxExportRows", settings.maxExportRows(),
                    // The two numbers the dialogs used to hardcode. One rule, one source.
                    "minReasonLength", settings.minReasonLength(),
                    "auditRetentionDays", settings.auditRetentionDays()));
            // Derived from the same matrix every job row uses. A viewer must not be told it may
            // stop, retry or remove a job while the matrix (and every job's allowedActions) says
            // ROLE_TOO_LOW - recomputing the conjunction here was that exact bug.
            body.put("features", featureMap(settings, capabilities));
            body.put("readOnlyMode", settings.readOnlyMode());
            body.put("elevation", elevationMap(settings, capabilities, userId));
            // The console can render the impersonation banner for the whole session from this
            // block.
            io.github.rohithv16.aem.jobmanager.security.Identity requestIdentity =
                    io.github.rohithv16.aem.jobmanager.security.Identity.resolve(request, settings);
            body.put("impersonation", requestIdentity.describe());
            body.put("runModes", runModes());
            body.put("environment", environmentMap());
            body.put("topology", deployment.topology(request.getResourceResolver()));
            body.put("relay", relayMap(settings));
            response.setStatus(200);
            data = body;
        } catch (ApiException exception) {
            fail(exception.status(), exception.code(), exception.getMessage());
        } catch (Exception exception) {
            LOG.error("Console metadata could not be read", exception);
            fail(500, "INTERNAL_ERROR", "The console metadata could not be read.");
        }
    }

    private List<?> topicList(JobDtos.Capabilities capabilities) {
        return catalog.topics().stream()
                .filter(topic -> topic != null
                        && TopicPolicy.allows(capabilities.topicPrefixes(), topic.topic()))
                .toList();
    }

    private static Map<String, Object> featureMap(JobManagerSettings settings,
                                                  JobDtos.Capabilities capabilities) {
        Map<String, Object> features = new LinkedHashMap<>();
        for (JobActionPolicy.Action action : JobActionPolicy.Action.values()) {
            features.put(action.name().toLowerCase(java.util.Locale.ROOT),
                    JobActionPolicy.gate(action, capabilities, settings).allowed());
        }
        features.put("rerun", settings.allowRerun());
        features.put("quarantine", "admin".equals(capabilities.role()));
        features.put("audit", capabilities.canViewAudit());
        features.put("metrics", settings.metricsEnabled());
        features.put("requireReason", settings.requireReason());
        return features;
    }

    private Map<String, Object> elevationMap(JobManagerSettings settings,
                                             JobDtos.Capabilities capabilities, String caller) {
        boolean admin = capabilities != null && "admin".equals(capabilities.role());
        ElevationService.State elevationState = elevation == null || caller == null || !admin
                ? null : elevation.active(caller);
        Map<String, Object> elevationBody = new LinkedHashMap<>();
        elevationBody.put("allowElevation", settings.allowElevation());
        elevationBody.put("maxMinutes", settings.maxElevationMinutes());
        elevationBody.put("active", elevationState != null);
        elevationBody.put("id", elevationState == null ? null : elevationState.id());
        elevationBody.put("userId", elevationState == null ? null : elevationState.userId());
        elevationBody.put("reason", elevationState == null ? null : elevationState.reason());
        elevationBody.put("ticket", elevationState == null ? null : elevationState.ticket());
        elevationBody.put("expiresAt", elevationState == null || elevationState.expiresAt() == null
                ? null : elevationState.expiresAt().toString());
        java.util.regex.Pattern ticketPattern = settings.elevationTicketPattern();
        elevationBody.put("ticketPattern", ticketPattern == null ? null : ticketPattern.pattern());
        return elevationBody;
    }

    private Map<String, Object> environmentMap() {
        EnvironmentIdentity.Identity identity = environment.current();
        Map<String, Object> environmentBody = new LinkedHashMap<>();
        environmentBody.put("label", identity.label());
        environmentBody.put("configured", identity.configured());
        environmentBody.put("unresolved", identity.unresolved());
        environmentBody.put("detail", identity.detail());
        return environmentBody;
    }

    private Map<String, Object> relayMap(JobManagerSettings settings) {
        Map<String, Object> relayStatus = relay == null ? Map.of() : relay.status();
        Map<String, Object> relayBody = new LinkedHashMap<>();
        relayBody.put("enabled", settings.relayEnabled());
        relayBody.put("slack", Boolean.TRUE.equals(relayStatus.get("slackConfigured")));
        relayBody.put("teams", Boolean.TRUE.equals(relayStatus.get("teamsConfigured")));
        relayBody.put(EMAIL_KEY, Boolean.TRUE.equals(relayStatus.get("emailConfigured")));
        relayBody.put("emailDefault", Boolean.TRUE.equals(relayStatus.get("emailDefault")));
        relayBody.put("notifyFailures", settings.relayNotifyFailures());
        relayBody.put("notifyOperations", settings.relayNotifyOperations());
        relayBody.put("notifySuccesses", settings.relayNotifySuccesses());
        relayBody.put("successCron", settings.relaySuccessCron());
        relayBody.put("successCronValid", settings.relaySuccessCronValid());
        if (relay != null) {
            for (String key : List.of("posted", "refused", "failed", "sentSlack", "sentTeams",
                    "sentEmail", "queued", "cap", "remaining", "failureRemaining",
                    "lastOutcome", "lastError", "lastErrorAt")) {
                if (relayStatus.containsKey(key)) {
                    relayBody.put(key, relayStatus.get(key));
                }
            }
        }
        return relayBody;
    }


    /**
     * The account block for the signed-in user. Identity fields come from the user's Authorizable
     * profile and the caller's group memberships are read through the RoleResolver fallback, so
     * the shell can show a name, an email and the caller's groups without a separate repository
     * read from the browser.
     */
    private Map<String, Object> user(String userId, JobDtos.Capabilities capabilities) {
        Map<String, Object> user = new LinkedHashMap<>();
        user.put("id", userId);
        user.put("role", capabilities == null ? null : capabilities.role());
        Authorizable authorizable = authorizable(userId);
        user.put("displayName", displayName(authorizable, userId));
        user.put(EMAIL_KEY, resolvedEmail(authorizable));
        user.put("groups", resolvedGroups(userId));
        return user;
    }

    private static String displayName(Authorizable authorizable, String userId) {
        return firstNonBlank(
                property(authorizable, "profile/displayName"),
                joinNames(property(authorizable, "profile/givenName"),
                        property(authorizable, "profile/familyName")),
                property(authorizable, "profile/name"),
                property(authorizable, "displayName"),
                property(authorizable, "rep:displayName"),
                userId);
    }

    private static String resolvedEmail(Authorizable authorizable) {
        String email = firstNonBlank(property(authorizable, "profile/email"),
                property(authorizable, EMAIL_KEY));
        if (email != null) {
            return email;
        }
        String principal = property(authorizable, "rep:principalName");
        return principal != null && principal.contains("@") ? principal : null;
    }

    private List<String> resolvedGroups(String userId) {
        List<String> groups = new ArrayList<>();
        try {
            if (roleResolver != null && request.getResourceResolver() != null && userId != null) {
                java.util.Set<String> resolved =
                        roleResolver.groupsOf(request.getResourceResolver(), userId);
                if (resolved != null) {
                    for (String group : resolved) {
                        if (group != null && !group.isBlank()) {
                            groups.add(group);
                        }
                    }
                }
            }
        } catch (RuntimeException exception) {
            // A group lookup failure must not take the shell metadata down.
            LOG.warn("Unable to resolve groups for {}", userId, exception);
        }
        groups.sort(String.CASE_INSENSITIVE_ORDER);
        return List.copyOf(groups);
    }

    private Authorizable authorizable(String userId) {
        if (userId == null || userId.isBlank() || request == null
                || request.getResourceResolver() == null) {
            return null;
        }
        try {
            UserManager userManager = request.getResourceResolver().adaptTo(UserManager.class);
            return userManager == null ? null : userManager.getAuthorizable(userId);
        } catch (Exception exception) {
            LOG.debug("Unable to resolve authorizable {}", userId, exception);
            return null;
        }
    }

    private static String property(Authorizable authorizable, String name) {
        if (authorizable == null || name == null) {
            return null;
        }
        try {
            Value[] values = authorizable.getProperty(name);
            if (values == null || values.length == 0 || values[0] == null) {
                return null;
            }
            String value = values[0].getString();
            return value == null || value.isBlank() ? null : value.trim();
        } catch (Exception exception) {
            LOG.debug("Unable to read profile property {}", name, exception);
            return null;
        }
    }

    private static String joinNames(String givenName, String familyName) {
        if (givenName == null && familyName == null) {
            return null;
        }
        if (givenName == null) {
            return familyName;
        }
        if (familyName == null) {
            return givenName;
        }
        return givenName + " " + familyName;
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }

    @JsonAnyGetter
    public Map<String, Object> getData() {
        return data;
    }

    private void fail(int status, String code, String message) {
        response.setStatus(status);
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", code);
        error.put("message", message == null ? "The request failed." : message);
        data = Map.of("error", error);
    }

    private String version() {
        try {
            return FrameworkUtil.getBundle(MetaModel.class).getVersion().toString();
        } catch (RuntimeException exception) {
            return "unknown";
        }
    }

    private String instanceId() {
        return InstanceId.stamp(slingSettings);
    }

    private String runModes() {
        try {
            java.util.Set<String> modes = slingSettings == null ? null : slingSettings.getRunModes();
            if (modes != null) {
                return String.join(",", modes);
            }
        } catch (RuntimeException exception) {
            LOG.debug("Unable to read Sling run modes from SlingSettingsService", exception);
        }
        try {
            var bundleContext = FrameworkUtil.getBundle(MetaModel.class).getBundleContext();
            Object value = bundleContext == null ? null : bundleContext.getProperty("sling.run.modes");
            if (value instanceof String text) {
                return text;
            }
            if (value instanceof String[] array) {
                return String.join(",", array);
            }
        } catch (RuntimeException exception) {
            LOG.debug("Unable to read Sling run modes from the bundle context", exception);
        }
        return "";
    }
}

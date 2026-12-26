package io.github.rohithv16.aem.jobmanager.api.servlet;

import io.github.rohithv16.aem.jobmanager.api.ApiResources;
import io.github.rohithv16.aem.jobmanager.api.service.ConsoleContext;
import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.api.support.ApiServlet;
import io.github.rohithv16.aem.jobmanager.api.support.ApiSupport;
import io.github.rohithv16.aem.jobmanager.api.support.ChatOpsRelay;
import io.github.rohithv16.aem.jobmanager.api.support.RequestGuard;
import io.github.rohithv16.aem.jobmanager.security.ElevationService;

import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import org.apache.sling.api.SlingHttpServletRequest;
import org.apache.sling.api.SlingHttpServletResponse;
import org.apache.sling.servlets.annotations.SlingServletResourceTypes;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.servlet.Servlet;
import javax.servlet.ServletException;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code POST …/api/elevation} grants (administrator only), {@code DELETE …/api/elevation} revokes
 * the caller's own grant or, for an administrator, another user's — bound to the {@code elevation}
 * resource type.
 *
 * <p>This is the one write endpoint that must work <em>while read-only mode is on</em>, because
 * turning read-only mode off is exactly what it replaces. It is therefore gated by role and CSRF,
 * and it is audited before and after like every other write. Any resolved administrator — the
 * built-in {@code admin} or a member of a configured administrator group — may enable their own
 * time-boxed writes and cancel their own grant.</p>
 *
 * <p>Grant and revoke are registered as <em>one</em> component on the {@code elevation} resource type
 * with one {@code @SlingServletResourceTypes} method entry per verb: one class per resource type is
 * the deliberate form, and a single registration cannot drift from the pair of methods it answers.
 * The methods are separate array entries rather than one comma-joined string because Sling reads
 * them as a {@code String[]} and never splits a value — {@code "POST,DELETE"} is one verb named
 * "POST,DELETE", which matches neither POST nor DELETE, so the request fell through to Sling's
 * default POST servlet and the grant never ran.</p>
 */
@Component(service = Servlet.class,
        property = "sling.servlet.description=AEM Job Manager - break-glass elevation grant and revoke")
@SlingServletResourceTypes(
        resourceTypes = ApiResources.ELEVATION,
        methods = {"POST", "DELETE"})
public class ElevationServlet extends ApiServlet {

    private static final Logger LOG = LoggerFactory.getLogger(ElevationServlet.class);
    private static final String ACTION_ELEVATION = "ELEVATION";
    private static final String KEY_TICKET = "ticket";

    @Reference
    private transient ElevationService elevation;

    @Reference
    private transient ConsoleContext context;

    @Reference(cardinality = ReferenceCardinality.OPTIONAL)
    private transient ChatOpsRelay relay;

    @Override
    protected void doPost(SlingHttpServletRequest request, SlingHttpServletResponse response)
            throws ServletException, IOException {
        long started = System.currentTimeMillis();
        try {
            JobDtos.Capabilities capabilities = requireView(request, context);
            context.requireWriteTier();
            if (!ApiSupport.isAdmin(capabilities)) {
                // Only an administrator may change the write mode of a production console.
                throw ApiException.forbidden("Enabling writes requires the administrator role.");
            }
            RequestGuard.requirePost(request);
            Map<String, Object> payload = ApiSupport.readPayload(request);
            String reason = string(payload.get("reason"));
            String ticket = string(payload.get(KEY_TICKET));
            int minutes = number(payload.get("minutes"), 30);
            if (settings(context).requireReason()
                    && (reason == null || reason.trim().length() < settings(context).minReasonLength())) {
                throw ApiException.badRequest("A reason of at least "
                        + settings(context).minReasonLength() + " characters is required to enable writes.");
            }
            String actor = ApiSupport.userId(request);
            Map<String, String> metadata = new LinkedHashMap<>();
            // INTENT records what the caller asked for; the OK row records the clamped
            // effective window from State so neither row misstates the actual grant.
            metadata.put("requestedMinutes", Integer.toString(minutes));
            if (ticket != null) {
                metadata.put(KEY_TICKET, ticket);
            }
            boolean audited = audit(new ApiSupport.AuditParameters(request, context, capabilities,
                    ACTION_ELEVATION, null, null, "INTENT",
                    "Write mode elevation requested for " + minutes + " minutes.", started, metadata));
            if (!audited) {
                throw new ApiException(503, "AUDIT_UNAVAILABLE",
                        "The audit trail is unavailable, so write mode was not enabled.");
            }
            // A previous grant that already lapsed is still on record until the nightly sweep.
            // Audit that lapse before the new grant overwrites it, otherwise the EXPIRED row would
            // never be written. If the audit cannot be recorded, refuse to overwrite the record.
            ElevationService.State state;
            try {
                ElevationService.State lapsed = elevation.lapsedFor(actor);
                if (lapsed != null) {
                    boolean lapseAudited = audit(new ApiSupport.AuditParameters(request, context,
                            capabilities, ACTION_ELEVATION, lapsed.userId(), null, "EXPIRED",
                            "Write mode elevation lapsed at " + lapsed.expiresAt() + ".", started,
                            java.util.Map.of()));
                    if (!lapseAudited) {
                        throw new ApiException(503, "AUDIT_UNAVAILABLE",
                                "The lapse of the previous write mode elevation could not be "
                                        + "recorded, so write mode was not re-enabled.");
                    }
                }
                // The grant is written for the caller only: elevation is per user, so this request
                // can never lift the read-only switch for anybody else.
                state = grant(actor, reason, ticket, minutes);
            } catch (RuntimeException exception) {
                auditFailure(request, context, capabilities, ACTION_ELEVATION, null, null,
                        "Write mode elevation failed: " + exception.getMessage(), started, metadata,
                        exception);
                throw exception;
            }
            Map<String, String> okMetadata = new LinkedHashMap<>(metadata);
            okMetadata.put("minutes", Integer.toString(effectiveMinutes(state, minutes)));
            audit(new ApiSupport.AuditParameters(request, context, capabilities,
                    ACTION_ELEVATION, null, null, "OK",
                    "Write mode enabled for " + actor + " until " + state.expiresAt() + ".", started,
                    okMetadata));
            if (relay != null) {
                long grantedMinutes = state.grantedAt() != null && state.expiresAt() != null
                        ? Math.max(0L, java.time.Duration.between(state.grantedAt(), state.expiresAt())
                        .toMinutes())
                        : minutes;
                relay.afterOperation(new ChatOpsRelay.OperationParameters(ACTION_ELEVATION,
                        actor, capabilities.role(), reason,
                        "Write mode enabled for " + actor + " for " + grantedMinutes
                                + " minutes, until " + state.expiresAt() + ".", List.of(),
                        ApiSupport.consoleUrl(context),
                        io.github.rohithv16.aem.jobmanager.api.support.RequestCorrelation.id(request)));
            }
            noStore(response);
            writeJson(response, 200, body(request, state, true));
        } catch (ApiException exception) {
            writeError(response, exception);
        } catch (Exception exception) {
            LOG.warn("Elevation grant request failed", exception);
            writeError(response, exception instanceof ApiException api ? api
                    : new ApiException(500, "INTERNAL_ERROR", "The request failed."));
        }
    }

    private Map<String, Object> body(SlingHttpServletRequest request, ElevationService.State state,
                                     boolean changed) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("changed", changed);
        body.put("elevation", state == null ? null : Map.of(
                "id", text(state.id()),
                // The holder of the grant. Elevation is per user, so the client can assert that the
                // grant it just received is its own and not a colleague's.
                "userId", text(state.userId()),
                "reason", text(state.reason()),
                KEY_TICKET, text(state.ticket()),
                "grantedAt", text(state.grantedAt()),
                "expiresAt", text(state.expiresAt()),
                "active", state.active()));
        body.put("capabilities", context.capabilities(request.getResourceResolver()));
        body.put("readOnlyMode", settings(context).readOnlyMode());
        return body;
    }

    private static int effectiveMinutes(ElevationService.State state, int requested) {
        if (state == null || state.grantedAt() == null || state.expiresAt() == null) {
            return requested;
        }
        return (int) Math.max(ElevationService.MIN_MINUTES,
                java.time.Duration.between(state.grantedAt(), state.expiresAt()).toMinutes());
    }

    private ElevationService.State grant(String actor, String reason, String ticket, int minutes) {
        try {
            return elevation.grant(actor, reason, ticket, minutes);
        } catch (IllegalArgumentException exception) {
            throw refused(exception);
        } catch (IllegalStateException exception) {
            throw new ApiException(503, "ELEVATION_UNAVAILABLE",
                    "The elevation could not be recorded, so writes stay disabled.");
        }
    }

    private boolean revoke(String target) {
        try {
            return elevation.revoke(target);
        } catch (IllegalStateException exception) {
            throw new ApiException(503, "ELEVATION_UNAVAILABLE",
                    "The elevation could not be revoked, so writes remain as they were.");
        }
    }

    private static String text(Object value) {
        return value == null ? "" : value.toString();
    }

    /** Maps the service's reason codes to the endpoint's stable error codes. */
    private static ApiException refused(IllegalArgumentException exception) {
        if ("TICKET_INVALID".equals(exception.getMessage())) {
            return new ApiException(400, "TICKET_INVALID",
                    "The ticket does not match the configured elevation ticket pattern, so writes "
                            + "stay disabled.");
        }
        return new ApiException(400, "ELEVATION_INVALID",
                "The elevation request is not valid, so writes stay disabled.");
    }

    private static String string(Object value) {
        return value instanceof String text && !text.isBlank() ? text.trim() : null;
    }

    private static int number(Object value, int fallback) {
        if (value == null) {
            return fallback;
        }
        if (!(value instanceof Number number)) {
            throw ApiException.badRequest("minutes must be an integer.");
        }
        try {
            return new java.math.BigDecimal(number.toString()).intValueExact();
        } catch (NumberFormatException | ArithmeticException exception) {
            throw ApiException.badRequest("minutes must be an integer.");
        }
    }

    @Override
    protected void doDelete(SlingHttpServletRequest request, SlingHttpServletResponse response)
            throws ServletException, IOException {
        long started = System.currentTimeMillis();
        try {
            JobDtos.Capabilities capabilities = requireView(request, context);
            // The tier gate is an invariant for every write endpoint, including one whose
            // direction is benign (it ends a write window). Match doPost: tier before role checks.
            context.requireWriteTier();
            String actor = ApiSupport.userId(request);
            String target = ApiSupport.param(request, "user", actor);
            // A user may always end their own grant, even if they were demoted after it was issued;
            // revoking another user's grant remains an administrator operation.
            if (!target.equals(actor) && !ApiSupport.isAdmin(capabilities)) {
                throw ApiException.forbidden("Only an administrator may revoke another user's elevation.");
            }
            RequestGuard.requireWrite(request);
            boolean audited = audit(new ApiSupport.AuditParameters(request, context, capabilities,
                    ACTION_ELEVATION, null, null, "INTENT",
                    target.equals(actor) ? "Write mode disable requested."
                            : "Write mode disable requested for " + target + ".", started, Map.of()));
            if (!audited) {
                throw new ApiException(503, "AUDIT_UNAVAILABLE",
                        "The audit trail is unavailable, so write mode was not disabled.");
            }
            boolean revoked;
            try {
                revoked = revoke(target);
            } catch (RuntimeException exception) {
                auditFailure(request, context, capabilities, ACTION_ELEVATION, null, null,
                        "Write mode disable failed: " + exception.getMessage(), started,
                        java.util.Map.of(), exception);
                throw exception;
            }
            audit(new ApiSupport.AuditParameters(request, context, capabilities,
                    ACTION_ELEVATION, null, null, "OK",
                    revoked ? "Write mode disabled early for " + target + " by " + actor + "."
                            : "No elevation to disable for " + target + ".", started, Map.of()));
            if (relay != null && revoked) {
                relay.afterOperation(new ChatOpsRelay.OperationParameters("ELEVATION_REVOKE",
                        actor, capabilities.role(), null,
                        "Write mode disabled early for " + target + ".", List.of(),
                        ApiSupport.consoleUrl(context),
                        io.github.rohithv16.aem.jobmanager.api.support.RequestCorrelation.id(request)));
            }
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("changed", revoked);
            body.put("elevation", null);
            body.put("capabilities", context.capabilities(request.getResourceResolver()));
            body.put("readOnlyMode", settings(context).readOnlyMode());
            noStore(response);
            writeJson(response, 200, body);
        } catch (ApiException exception) {
            writeError(response, exception);
        } catch (Exception exception) {
            LOG.warn("Elevation revoke request failed", exception);
            writeError(response, exception instanceof ApiException api ? api
                    : new ApiException(500, "INTERNAL_ERROR", "The request failed."));
        }
    }
}

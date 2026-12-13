package io.github.rohithv16.aem.jobmanager.api.servlet;

import io.github.rohithv16.aem.jobmanager.api.ApiResources;
import io.github.rohithv16.aem.jobmanager.api.service.ConsoleContext;
import io.github.rohithv16.aem.jobmanager.api.support.JobActionPolicy;
import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.api.support.ApiServlet;
import io.github.rohithv16.aem.jobmanager.api.support.ApiSupport;
import io.github.rohithv16.aem.jobmanager.api.support.ChatOpsRelay;
import io.github.rohithv16.aem.jobmanager.api.support.RequestGuard;
import io.github.rohithv16.aem.jobmanager.audit.LegalHold;
import io.github.rohithv16.aem.jobmanager.audit.LegalHoldService;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.util.Json;
import io.github.rohithv16.aem.jobmanager.audit.AuditDates;
import org.apache.sling.api.SlingHttpServletRequest;
import org.apache.sling.api.SlingHttpServletResponse;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;

import javax.servlet.Servlet;
import javax.servlet.ServletException;
import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code …/api/hold} — F7.3 legal holds.
 *
 * <ul>
 *   <li>{@code GET}: the effective holds plus whether today is blocked.</li>
 *   <li>{@code POST} {@code {"scope":"environment|day","from":"yyyy-MM-dd","to":"…","reason":"…",
 *       "days":N}}: create a hold. An environment hold blocks every purge path; a day hold blocks
 *       the buckets in its range. {@code days} sets an expiry; omit it for an indefinite hold.</li>
 *   <li>{@code DELETE ?id=…}: release early. The node is kept with {@code releasedAt/By} so the
 *       hold having existed is still visible.</li>
 * </ul>
 *
 * <p>Both directions are audited ({@code HOLD_CREATED}, {@code HOLD_RELEASED}) and the INTENT row is
 * written first. Administrator only: a hold can stop retention, so creating one is as consequential
 * as purging.</p>
 */
@Component(service = Servlet.class, property = {
        "sling.servlet.resourceTypes=" + ApiResources.HOLD,
        "sling.servlet.methods=GET",
        "sling.servlet.methods=POST",
        "sling.servlet.methods=DELETE",
        "sling.servlet.description=AEM Job Manager - legal holds"
})
public class HoldServlet extends ApiServlet {

    @Reference
    private LegalHoldService holds;

    @Reference
    private ConsoleContext context;

    @Reference(cardinality = ReferenceCardinality.OPTIONAL)
    private ChatOpsRelay relay;

    @Override
    protected void doGet(SlingHttpServletRequest request, SlingHttpServletResponse response)
            throws ServletException, IOException {
        try {
            JobDtos.Capabilities capabilities = requireView(request, context);
            requireAdmin(capabilities);
            LocalDate today = AuditDates.today();
            List<JobDtos.LegalHoldView> views = new ArrayList<>();
            for (LegalHold hold : holds.holds()) {
                views.add(view(hold, today));
            }
            noStore(response);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("holds", views);
            body.put("blockedToday", holds.blockFor(today) != null);
            body.put("environmentHold", holds.anyEnvironmentHold());
            body.put("generatedAt", Instant.now().toString());
            writeJson(response, 200, body);
        } catch (ApiException exception) {
            writeError(response, exception);
        } catch (Exception exception) {
            handle(response, exception);
        }
    }

    @Override
    protected void doPost(SlingHttpServletRequest request, SlingHttpServletResponse response)
            throws ServletException, IOException {
        long started = System.currentTimeMillis();
        try {
            JobDtos.Capabilities capabilities = requireView(request, context);
            context.requireWriteTier();
            requireWritable(capabilities);
            requireAdmin(capabilities);
            RequestGuard.requirePost(request);
            Map<String, Object> payload;
            try {
                String raw = RequestGuard.readBody(request);
                payload = raw == null || raw.isBlank() ? Map.of()
                        : Json.MAPPER.readValue(raw, new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() { });
            } catch (IOException exception) {
                throw ApiException.badRequest("The hold payload is not valid JSON.");
            }
            String scope = string(payload.get("scope"));
            String reason = string(payload.get("reason"));
            if (reason == null || reason.trim().length() < settings(context).minReasonLength()) {
                throw ApiException.badRequest("A reason of at least "
                        + settings(context).minReasonLength() + " characters is required.");
            }
            LocalDate from = date(payload.get("from"));
            LocalDate to = date(payload.get("to"));
            Integer days = integer(payload.get("days"));
            Instant until = days == null ? null : Instant.now().plusSeconds(days * 86400L);
            boolean intent = record(request, context, capabilities, "HOLD_CREATED", null, null,
                    "INTENT", "Legal hold requested (" + (scope == null ? "day" : scope) + ").",
                    started, Map.of("scope", scope == null ? "day" : scope,
                            "reason", reason));
            if (!intent) {
                throw new ApiException(503, "AUDIT_UNAVAILABLE",
                        "The audit trail is unavailable, so the hold was not created.");
            }
            LegalHold hold = holds.hold(scope, from, to, reason, userId(request), until);
            String message = "Legal hold " + hold.id() + " created (" + hold.scope() + " "
                    + (hold.from() == null ? "all days" : hold.from() + ".." + hold.to())
                    + ", " + (hold.indefinite() ? "indefinite" : "until " + hold.until()) + ").";
            record(request, context, capabilities, "HOLD_CREATED", null, null, "OK", message,
                    started, Map.of("holdId", hold.id(), "scope", hold.scope(),
                            "reason", reason));
            if (relay != null) {
                relay.afterOperation("HOLD_CREATED", ApiSupport.userId(request), capabilities.role(),
                        reason, message, List.of(new ChatOpsRelay.Item(hold.id(), null, "CREATED",
                        "Scope " + hold.scope())), ApiSupport.consoleUrl(request, context));
            }
            noStore(response);
            writeJson(response, 200, Map.of("hold", view(hold, AuditDates.today()),
                    "auditRecorded", true));
        } catch (ApiException exception) {
            writeError(response, exception);
        } catch (IllegalArgumentException exception) {
            writeError(response, ApiException.badRequest(exception.getMessage()));
        } catch (Exception exception) {
            handle(response, exception);
        }
    }

    @Override
    protected void doDelete(SlingHttpServletRequest request, SlingHttpServletResponse response)
            throws ServletException, IOException {
        long started = System.currentTimeMillis();
        try {
            JobDtos.Capabilities capabilities = requireView(request, context);
            context.requireWriteTier();
            requireWritable(capabilities);
            requireAdmin(capabilities);
            // A body-less write: the CSRF header and same-origin check, not a JSON content type.
            RequestGuard.requireWrite(request);
            String id = param(request, "id", null);
            if (id == null) {
                throw ApiException.badRequest("A hold id is required.");
            }
            boolean intent = record(request, context, capabilities, "HOLD_RELEASED", null, null,
                    "INTENT", "Release requested for legal hold " + id + ".", started,
                    Map.of("holdId", id));
            if (!intent) {
                throw new ApiException(503, "AUDIT_UNAVAILABLE",
                        "The audit trail is unavailable, so the hold was not released.");
            }
            boolean released = holds.release(id, userId(request));
            if (!released) {
                throw ApiException.notFound("The legal hold does not exist.");
            }
            record(request, context, capabilities, "HOLD_RELEASED", null, null, "OK",
                    "Legal hold " + id + " released.", started, Map.of("holdId", id));
            if (relay != null) {
                relay.afterOperation("HOLD_RELEASED", ApiSupport.userId(request), capabilities.role(),
                        null, "Legal hold " + id + " released.",
                        List.of(new ChatOpsRelay.Item(id, null, "RELEASED", "Legal hold released")),
                        ApiSupport.consoleUrl(request, context));
            }
            noStore(response);
            writeJson(response, 200, Map.of("released", true, "holdId", id));
        } catch (ApiException exception) {
            writeError(response, exception);
        } catch (Exception exception) {
            handle(response, exception);
        }
    }

    private JobDtos.LegalHoldView view(LegalHold hold, LocalDate today) {
        return new JobDtos.LegalHoldView(hold.id(), hold.scope(),
                hold.from() == null ? null : hold.from().toString(),
                hold.to() == null ? null : hold.to().toString(),
                hold.reason(), hold.actor(),
                hold.createdAt() == null ? null : hold.createdAt().toString(),
                hold.until() == null ? null : hold.until().toString(),
                hold.active(), hold.indefinite(), hold.blocks(today));
    }

    private void requireAdmin(JobDtos.Capabilities capabilities) {
        if (!capabilities.canViewAudit()) {
            throw ApiException.forbidden("Legal holds require the administrator role.");
        }
    }

    private void requireWritable(JobDtos.Capabilities capabilities) {
        if (!capabilities.writable()) {
            throw new ApiException(403, JobActionPolicy.READ_ONLY,
                    "The console is in read-only mode. Legal holds cannot be changed.");
        }
    }

    private static String string(Object value) {
        return value instanceof String text && !text.isBlank() ? text.trim() : null;
    }

    private static LocalDate date(Object value) {
        String text = string(value);
        if (text == null) {
            return null;
        }
        try {
            return LocalDate.parse(text);
        } catch (DateTimeParseException exception) {
            throw ApiException.badRequest("Dates must be yyyy-MM-dd.");
        }
    }

    private static Integer integer(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value instanceof String text && !text.isBlank()) {
            try {
                return Integer.parseInt(text.trim());
            } catch (NumberFormatException exception) {
                return null;
            }
        }
        return null;
    }
}

package io.github.rohithv16.aem.jobmanager.audit;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.apache.jackrabbit.JcrConstants;
import org.apache.sling.api.resource.ModifiableValueMap;
import org.apache.sling.api.resource.Resource;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.apache.sling.api.resource.ValueMap;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * JCR-backed legal holds under {@code /var/aem-job-manager/holds/<id>}.
 *
 * <p>A release is a property update ({@code releasedAt}/{@code releasedBy}), never a node delete:
 * the hold having existed is itself evidence, and an auditor reading the tree later must see the
 * hold and its release rather than an unexplained gap. Both directions are also recorded in the
 * audit trail by the endpoint that performs them.</p>
 *
 * <p>The store is opened with the retention subservice. Holds are audit metadata, so they live on
 * the audit side of the split; the append-only record writer cannot modify them and no console read
 * path reaches them with a request resolver.</p>
 */
@Component(service = LegalHoldService.class, immediate = true)
public class LegalHoldServiceImpl implements LegalHoldService {

    private static final Logger LOG = LoggerFactory.getLogger(LegalHoldServiceImpl.class);

    @Reference
    private ResourceResolverFactory resolverFactory;

    @Reference
    private JobManagerSettings settings;

    @Override
    public List<LegalHold> holds() {
        ResourceResolver resolver = resolver();
        if (resolver == null) {
            return List.of();
        }
        try {
            Resource base = resolver.getResource(BASE_PATH);
            if (base == null) {
                return List.of();
            }
            List<LegalHold> holds = new ArrayList<>();
            for (Resource child : base.getChildren()) {
                LegalHold hold = map(child);
                if (hold != null) {
                    holds.add(hold);
                }
            }
            holds.sort(Comparator.comparing(LegalHold::createdAt,
                    Comparator.nullsFirst(Comparator.naturalOrder())));
            return List.copyOf(holds);
        } catch (RuntimeException exception) {
            LOG.warn("Unable to read legal holds", exception);
            return List.of();
        } finally {
            resolver.close();
        }
    }

    @Override
    public LegalHold hold(String scope, LocalDate from, LocalDate to, String reason, String actor,
                          Instant until) {
        String normalizedScope = LegalHold.SCOPE_ENVIRONMENT.equalsIgnoreCase(scope)
                ? LegalHold.SCOPE_ENVIRONMENT : LegalHold.SCOPE_DAY;
        if (LegalHold.SCOPE_DAY.equals(normalizedScope) && from == null) {
            throw new IllegalArgumentException("A day-scoped hold needs a start date.");
        }
        LocalDate end = to == null ? from : to;
        if (end != null && from != null && end.isBefore(from)) {
            throw new IllegalArgumentException("The hold range ends before it starts.");
        }
        String id = String.format("%013d-%s", System.currentTimeMillis(),
                UUID.randomUUID().toString().substring(0, 8));
        Instant created = Instant.now();
        ResourceResolver resolver = resolver();
        if (resolver == null) {
            throw new IllegalStateException("The legal hold store is not available.");
        }
        try {
            Resource parent = ensureBase(resolver);
            Map<String, Object> properties = new LinkedHashMap<>();
            properties.put(JcrConstants.JCR_PRIMARYTYPE, JcrConstants.NT_UNSTRUCTURED);
            properties.put("schemaVersion", 1L);
            properties.put("scope", normalizedScope);
            if (from != null) {
                properties.put("from", from.toString());
            }
            if (end != null) {
                properties.put("to", end.toString());
            }
            properties.put("reason", reason);
            properties.put("actor", actor == null ? "unknown" : actor);
            properties.put("createdAt", Date.from(created));
            if (until != null) {
                properties.put("until", Date.from(until));
            }
            resolver.create(parent, id, properties);
            resolver.commit();
            return new LegalHold(id, normalizedScope, from, end, reason, actor, created, until);
        } catch (Exception exception) {
            LOG.warn("Unable to create a legal hold", exception);
            resolver.revert();
            throw new IllegalStateException("The legal hold could not be written.");
        } finally {
            resolver.close();
        }
    }

    @Override
    public boolean release(String id, String actor) {
        if (id == null || id.isBlank() || id.contains("..") || id.contains("/")) {
            return false;
        }
        ResourceResolver resolver = resolver();
        if (resolver == null) {
            return false;
        }
        try {
            Resource node = resolver.getResource(BASE_PATH + "/" + id);
            if (node == null) {
                return false;
            }
            ModifiableValueMap values = node.adaptTo(ModifiableValueMap.class);
            if (values == null) {
                return false;
            }
            values.put("releasedAt", Date.from(Instant.now()));
            values.put("releasedBy", actor == null ? "unknown" : actor);
            resolver.commit();
            return true;
        } catch (Exception exception) {
            LOG.warn("Unable to release legal hold {}", id, exception);
            resolver.revert();
            return false;
        } finally {
            resolver.close();
        }
    }

    @Override
    public LegalHold blockFor(LocalDate day) {
        for (LegalHold hold : holds()) {
            if (hold.blocks(day)) {
                return hold;
            }
        }
        return null;
    }

    @Override
    public boolean anyEnvironmentHold() {
        for (LegalHold hold : holds()) {
            if (LegalHold.SCOPE_ENVIRONMENT.equals(hold.scope()) && hold.active()) {
                return true;
            }
        }
        return false;
    }

    private LegalHold map(Resource resource) {
        ValueMap values = resource.getValueMap();
        if (values.get("releasedAt", Date.class) != null) {
            // A released hold is history, not a block. Still returned by holds() for the record?
            // holds() is the *effective* list, so a released hold is omitted here.
            return null;
        }
        String scope = values.get("scope", LegalHold.SCOPE_ENVIRONMENT);
        LocalDate from = date(values.get("from", String.class));
        LocalDate to = date(values.get("to", String.class));
        Date created = values.get("createdAt", Date.class);
        Date until = values.get("until", Date.class);
        return new LegalHold(resource.getName(), scope, from, to,
                values.get("reason", ""), values.get("actor", "unknown"),
                created == null ? null : created.toInstant(),
                until == null ? null : until.toInstant());
    }

    private static LocalDate date(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(value);
        } catch (DateTimeParseException exception) {
            return null;
        }
    }

    private Resource ensureBase(ResourceResolver resolver) throws Exception {
        Resource existing = resolver.getResource(BASE_PATH);
        if (existing != null) {
            return existing;
        }
        Resource var = resolver.getResource("/var/aem-job-manager");
        if (var == null) {
            throw new IllegalStateException("/var/aem-job-manager is missing");
        }
        return resolver.create(var, "holds",
                Map.of(JcrConstants.JCR_PRIMARYTYPE, JcrConstants.NT_UNSTRUCTURED));
    }

    private ResourceResolver resolver() {
        try {
            return resolverFactory.getServiceResourceResolver(
                    Map.of(ResourceResolverFactory.SUBSERVICE, settings.retentionSubservice()));
        } catch (Exception exception) {
            LOG.warn("The legal hold store has no service resolver", exception);
            return null;
        }
    }
}

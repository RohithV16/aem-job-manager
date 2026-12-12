package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.util.TopicLabels;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

import java.util.ArrayList;
import java.util.List;

/**
 * Resolves the single vendor configured in {@code JobManagerConfig}.
 *
 * <p>A deployment fronts one vendor, so the vendor is part of the main configuration rather than a
 * factory configuration. It only maps topics to an owner, a contact and an SLA: there is no separate
 * vendor console and no gateway probing. The definition is rebuilt whenever the configuration
 * revision changes.</p>
 */
@Component(service = VendorRegistry.class, immediate = true)
public class VendorRegistry {

    @Reference
    private JobManagerSettings settings;

    private volatile VendorDef definition;
    private volatile long definitionRevision = -1L;

    public List<JobDtos.Vendor> list() {
        VendorDef def = definition();
        return def == null ? List.of() : List.of(toDto(def));
    }

    /**
     * @return the configured vendor, or {@code null} when no vendor id is set or the vendor is
     *         disabled with {@code vendorEnabled}
     */
    public VendorDef definition() {
        long revision = settings.revision();
        VendorDef current = definition;
        if (current == null || revision != definitionRevision) {
            current = buildDefinition();
            definition = current;
            definitionRevision = revision;
        }
        return current;
    }

    public VendorDef forTopic(String topic) {
        if (topic == null) {
            return null;
        }
        VendorDef def = definition();
        if (def == null) {
            return null;
        }
        for (String pattern : def.topicPatterns()) {
            if (TopicLabels.matches(pattern, topic)) {
                return def;
            }
        }
        return null;
    }

    private VendorDef buildDefinition() {
        String id = trim(settings.vendorId());
        if (!settings.vendorEnabled() || id.isEmpty()) {
            return null;
        }
        return new VendorDef(
                id,
                defaultIfBlank(settings.vendorName(), TopicLabels.format(id)),
                java.util.List.of(patterns(settings.vendorTopicPatterns())),
                trim(settings.vendorOwner()),
                trim(settings.vendorContact()),
                Math.max(0, settings.vendorSlaMinutes()));
    }

    private JobDtos.Vendor toDto(VendorDef definition) {
        return new JobDtos.Vendor(
                definition.id(),
                definition.name(),
                definition.owner(),
                definition.contact(),
                definition.slaMinutes(),
                definition.topicPatterns());
    }

    private static String[] patterns(String[] configured) {
        if (configured == null) {
            return new String[0];
        }
        List<String> kept = new ArrayList<>();
        for (String pattern : configured) {
            if (pattern != null && !pattern.isBlank()) {
                kept.add(pattern.trim());
            }
        }
        return kept.toArray(new String[0]);
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }

    private static String defaultIfBlank(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim();
    }

        /**
     * A record's generated equals/hashCode compare an array by identity, so two vendors loaded with
     * the same patterns would compare unequal - and a test that compares definitions would pass or
     * fail for the wrong reason. Patterns are a list: order preserved, value equality.
     */
    public record VendorDef(String id, String name, List<String> topicPatterns, String owner,
                            String contact, int slaMinutes) {
    }
}

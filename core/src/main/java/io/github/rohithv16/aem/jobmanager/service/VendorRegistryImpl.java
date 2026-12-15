package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.util.TopicLabels;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

import java.util.ArrayList;
import java.util.List;

/**
 * OSGi implementation of {@link VendorRegistry}: builds the one configured vendor on demand and
 * rebuilds it whenever the configuration revision changes.
 */
@Component(service = VendorRegistry.class, immediate = true)
public class VendorRegistryImpl implements VendorRegistry {

    @Reference
    private JobManagerSettings settings;

    private final java.util.concurrent.atomic.AtomicReference<VendorDef> definition =
            new java.util.concurrent.atomic.AtomicReference<>();
    private volatile long definitionRevision = -1L;

    @Override
    public List<JobDtos.Vendor> list() {
        VendorDef def = definition();
        return def == null ? List.of() : List.of(toDto(def));
    }

    @Override
    public VendorDef definition() {
        long revision = settings.revision();
        VendorDef current = definition.get();
        if (current == null || revision != definitionRevision) {
            current = buildDefinition();
            definition.set(current);
            definitionRevision = revision;
        }
        return current;
    }

    @Override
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
}

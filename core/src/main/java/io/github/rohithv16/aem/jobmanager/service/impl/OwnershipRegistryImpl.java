package io.github.rohithv16.aem.jobmanager.service.impl;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.service.OwnershipRegistry;
import org.apache.sling.api.resource.Resource;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.apache.sling.api.resource.ValueMap;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * OSGi implementation of {@link OwnershipRegistry}: annotation-only ownership rules loaded from
 * {@code /conf/aem-job-manager/ownership}, cached for {@value #SNAPSHOT_MS} ms.
 */
@Component(service = OwnershipRegistry.class, immediate = true)
public class OwnershipRegistryImpl implements OwnershipRegistry {

    private static final Logger LOG = LoggerFactory.getLogger(OwnershipRegistryImpl.class);

    private static final long SNAPSHOT_MS = 30_000L;

    @Reference
    private JobManagerSettings settings;

    @Reference
    private ResourceResolverFactory resolverFactory;

    private volatile List<Rule> snapshot = List.of();
    private volatile long snapshotAt;

    @Override
    public List<Rule> rules() {
        long now = System.currentTimeMillis();
        if (snapshotAt != 0 && now - snapshotAt < SNAPSHOT_MS) {
            return snapshot;
        }
        List<Rule> loaded = List.of();
        try (ResourceResolver resolver = ServiceResolvers.open(resolverFactory, settings.readSubservice())) {
            if (resolver != null) {
                loaded = load(resolver);
            }
        } catch (RuntimeException exception) {
            LOG.debug("Unable to read ownership rules", exception);
        }
        snapshot = loaded;
        snapshotAt = now;
        return loaded;
    }

    @Override
    public Ownership forTopic(String topic, boolean custom) {
        return OwnershipRegistry.orPlatform(OwnershipRegistry.resolve(rules(), topic), custom);
    }

    @Override
    public List<String> conflicts() {
        return OwnershipRegistry.conflicts(rules());
    }

    @Override
    public List<String> unsupportedPatterns() {
        return OwnershipRegistry.unsupportedPatterns(rules());
    }

    private List<Rule> load(ResourceResolver resolver) {
        Resource root = resolver.getResource(ROOT);
        if (root == null) {
            return List.of();
        }
        List<Rule> rules = new ArrayList<>();
        for (Resource child : root.getChildren()) {
            if (child.getName().startsWith("sling:") || child.getName().startsWith("rep:")) {
                continue;
            }
            ValueMap values = child.getValueMap();
            List<String> patterns = patterns(values.get("topicPatterns"));
            if (patterns.isEmpty()) {
                continue;
            }
            rules.add(new Rule(child.getName(),
                    text(values.get("owner"), child.getName()),
                    text(values.get("supportContact"), ""),
                    text(values.get("businessUnit"), ""),
                    text(values.get("costCenter"), ""),
                    number(values.get("slaMinutes")),
                    patterns));
        }
        rules.sort(Comparator.comparing(Rule::site, String.CASE_INSENSITIVE_ORDER));
        return List.copyOf(rules);
    }

    private static List<String> patterns(Object raw) {
        List<String> values = new ArrayList<>();
        if (raw instanceof String[] array) {
            for (String value : array) {
                if (value != null && !value.isBlank()) {
                    values.add(value.trim());
                }
            }
        } else if (raw instanceof String text) {
            for (String value : text.split(",")) {
                if (!value.isBlank()) {
                    values.add(value.trim());
                }
            }
        }
        return List.copyOf(values);
    }

    private static int number(Object raw) {
        return raw instanceof Number number ? number.intValue() : 0;
    }

    private static String text(Object raw, String fallback) {
        return raw instanceof String text && !text.isBlank() ? text.trim() : fallback;
    }
}

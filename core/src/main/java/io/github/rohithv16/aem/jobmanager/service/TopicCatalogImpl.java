package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.util.TopicLabels;
import org.apache.sling.event.jobs.consumer.JobConsumer;
import org.apache.sling.event.jobs.consumer.JobExecutor;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceReference;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * OSGi implementation of {@link TopicCatalog}: configuration mappings plus one OSGi discovery pass
 * per configuration revision, cached until the revision changes.
 */
@Component(service = TopicCatalog.class, immediate = true)
public class TopicCatalogImpl implements TopicCatalog {

    private static final Logger LOG = LoggerFactory.getLogger(TopicCatalogImpl.class);

    @Reference
    private JobManagerSettings settings;

    @Reference
    private VendorRegistry vendorRegistry;

    private BundleContext bundleContext;
    private final java.util.concurrent.atomic.AtomicReference<Map<String, TopicEntry>> entries =
            new java.util.concurrent.atomic.AtomicReference<>(Map.of());
    private volatile long builtRevision = -1;
    private volatile boolean primed;

    @Activate
    void activate(BundleContext context) {
        this.bundleContext = context;
    }

    @Override
    public List<JobDtos.Topic> topics() {
        refresh();
        return entries.get().values().stream()
                .sorted(Comparator.comparing(TopicEntry::label, String.CASE_INSENSITIVE_ORDER))
                .map(entry -> new JobDtos.Topic(entry.topic(), entry.label(), entry.vendorId()))
                .toList();
    }

    @Override
    public Map<String, String> labels() {
        refresh();
        Map<String, String> labels = new LinkedHashMap<>();
        entries.get().forEach((topic, entry) -> labels.put(topic, entry.label()));
        return labels;
    }

    @Override
    public Map<String, String> customTopicMap() {
        refresh();
        Map<String, String> labels = new LinkedHashMap<>();
        entries.get().values().stream()
                .sorted(Comparator.comparing(TopicEntry::label, String.CASE_INSENSITIVE_ORDER))
                .forEach(entry -> labels.put(entry.topic(), entry.label()));
        return labels;
    }

    @Override
    public String label(String topic) {
        refresh();
        TopicEntry entry = entries.get().get(topic);
        return entry == null ? TopicLabels.format(topic) : entry.label();
    }

    @Override
    public String vendorId(String topic) {
        refresh();
        TopicEntry entry = entries.get().get(topic);
        if (entry != null && entry.vendorId() != null) {
            return entry.vendorId();
        }
        VendorRegistry.VendorDef vendor = vendorRegistry.forTopic(topic);
        return vendor == null ? null : vendor.id();
    }

    @Override
    public boolean isCustom(String topic) {
        if (topic == null) {
            return false;
        }
        refresh();
        if (entries.get().containsKey(topic)) {
            return true;
        }
        for (String prefix : settings.topicPrefixes()) {
            if (topic.startsWith(prefix)) {
                return true;
            }
        }
        return vendorRegistry.forTopic(topic) != null;
    }

    @Override
    public boolean isOperable(String topic) {
        return isCustom(topic) || settings.allowOotbOperations();
    }

    @Override
    public boolean isHidden(String topic) {
        return topic != null && settings.hiddenTopics().contains(topic);
    }

    @Override
    public List<String> allCustomTopics() {
        refresh();
        return new ArrayList<>(entries.get().keySet());
    }

    @Override
    public Set<String> topicsForVendor(String vendorId) {
        refresh();
        Set<String> topics = new LinkedHashSet<>();
        for (String topic : entries.get().keySet()) {
            VendorRegistry.VendorDef vendor = vendorRegistry.forTopic(topic);
            if (vendor != null && vendor.id().equals(vendorId)) {
                topics.add(topic);
            }
        }
        return topics;
    }

    @Override
    public List<String> resolveTopics(String scope, Set<String> requested, String vendorId) {
        if (requested != null && !requested.isEmpty()) {
            return new ArrayList<>(requested);
        }
        if (vendorId != null && !vendorId.isBlank()) {
            return new ArrayList<>(topicsForVendor(vendorId));
        }
        if ("ootb".equalsIgnoreCase(scope) || "all_system".equalsIgnoreCase(scope) || "all".equalsIgnoreCase(scope)) {
            return List.of();
        }
        return allCustomTopics();
    }

    private void refresh() {
        long revision = settings.revision();
        if (revision == builtRevision && primed) {
            return;
        }
        synchronized (this) {
            if (revision == builtRevision && primed) {
                return;
            }
            entries.set(build());
            builtRevision = revision;
            // An empty catalog is a valid result (no mapping or discovered topic matched the
            // configured prefixes). Without this flag every accessor re-runs the OSGi discovery.
            primed = true;
        }
    }

    private Map<String, TopicEntry> build() {
        Map<String, TopicEntry> discovered = new LinkedHashMap<>();
        for (String mapping : settings.topicMappings()) {
            addMapping(mapping, discovered);
        }
        if (settings.dynamicDiscovery() && bundleContext != null) {
            discover(JobConsumer.class, discovered);
            discover(JobExecutor.class, discovered);
        }
        return Map.copyOf(discovered);
    }

    private void addMapping(String mapping, Map<String, TopicEntry> target) {
        if (mapping == null || mapping.isBlank()) {
            return;
        }
        String[] parts = mapping.split("\\|", -1);
        String topic = parts[0].trim();
        if (topic.isBlank() || settings.hiddenTopics().contains(topic)) {
            return;
        }
        String label = parts.length > 1 && !parts[1].isBlank() ? parts[1].trim() : TopicLabels.format(topic);
        String vendorId = parts.length > 2 && !parts[2].isBlank() ? parts[2].trim() : null;
        target.put(topic, new TopicEntry(topic, label, vendorId, true));
    }

    private <T> void discover(Class<T> serviceType, Map<String, TopicEntry> target) {
        try {
            Collection<ServiceReference<T>> references = bundleContext.getServiceReferences(serviceType, null);
            if (references == null) {
                return;
            }
            for (ServiceReference<T> reference : references) {
                for (String topic : readTopics(reference)) {
                    addDiscovered(topic, target);
                }
            }
        } catch (org.osgi.framework.InvalidSyntaxException | RuntimeException exception) {
            LOG.warn("Unable to discover {} topics", serviceType.getSimpleName(), exception);
        }
    }

    private void addDiscovered(String topic, Map<String, TopicEntry> target) {
        if (topic == null || topic.isBlank() || target.containsKey(topic) || settings.hiddenTopics().contains(topic)) {
            return;
        }
        // A discovered handler is this console's topic only when the configuration claims it: a
        // matching prefix, or a vendor pattern. An empty prefix set used to admit every discovered
        // handler - which is how a caller asking for "Application jobs" was shown Sling's whole
        // queue. Both the absent key and the explicit empty list now mean "nothing by prefix".
        VendorRegistry.VendorDef vendor = vendorRegistry.forTopic(topic);
        boolean prefixMatch = settings.topicPrefixes().stream().anyMatch(topic::startsWith);
        if (!prefixMatch && vendor == null) {
            return;
        }
        target.put(topic, new TopicEntry(topic, TopicLabels.format(topic), vendor == null ? null : vendor.id(), false));
    }

    private List<String> readTopics(ServiceReference<?> reference) {
        Object value = reference.getProperty(JobConsumer.PROPERTY_TOPICS);
        if (value == null) {
            value = reference.getProperty(JobExecutor.PROPERTY_TOPICS);
        }
        if (value instanceof String[] array) {
            return Arrays.asList(array);
        }
        if (value instanceof String text) {
            return List.of(text.split(","));
        }
        return List.of();
    }

    @Override
    public Set<String> handlerTopics() {
        Set<String> topics = new LinkedHashSet<>();
        if (bundleContext == null) {
            return topics;
        }
        collectTopics(JobConsumer.class, topics);
        collectTopics(JobExecutor.class, topics);
        return topics;
    }

    @Override
    public boolean handlersKnown() {
        return settings.dynamicDiscovery() && bundleContext != null;
    }

    private <T> void collectTopics(Class<T> serviceType, Set<String> target) {
        try {
            Collection<ServiceReference<T>> references = bundleContext.getServiceReferences(serviceType, null);
            if (references == null) {
                return;
            }
            for (ServiceReference<T> reference : references) {
                for (String topic : readTopics(reference)) {
                    if (topic != null && !topic.isBlank()) {
                        target.add(topic.trim());
                    }
                }
            }
        } catch (org.osgi.framework.InvalidSyntaxException | RuntimeException exception) {
            LOG.debug("Unable to read {} handler topics", serviceType.getSimpleName(), exception);
        }
    }

    @Override
    public Map<String, TopicEntry> snapshot() {
        refresh();
        return Map.copyOf(entries.get());
    }

    @Override
    public void overrideForTests(Map<String, TopicEntry> values) {
        entries.set(Map.copyOf(values));
        this.builtRevision = settings.revision();
        this.primed = true;
    }
}

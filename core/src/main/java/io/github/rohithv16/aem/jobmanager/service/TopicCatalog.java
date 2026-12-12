package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.util.TopicLabels;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.event.jobs.JobManager;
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
 * Catalog of topics the console knows about: explicit mappings, vendor patterns and
 * runtime-discovered JobConsumer/JobExecutor registrations.
 */
@Component(service = TopicCatalog.class, immediate = true)
public class TopicCatalog {

    private static final Logger LOG = LoggerFactory.getLogger(TopicCatalog.class);

    @Reference
    private JobManagerSettings settings;

    @Reference
    private VendorRegistry vendorRegistry;

    private BundleContext bundleContext;
    private volatile Map<String, TopicEntry> entries = Map.of();
    private volatile long builtRevision = -1;
    private volatile boolean primed;

    @Activate
    void activate(BundleContext context) {
        this.bundleContext = context;
    }

    public record TopicEntry(String topic, String label, String vendorId, boolean configured) {
    }

    public List<JobDtos.Topic> topics() {
        refresh();
        return entries.values().stream()
                .sorted(Comparator.comparing(TopicEntry::label, String.CASE_INSENSITIVE_ORDER))
                .map(entry -> new JobDtos.Topic(entry.topic(), entry.label(), entry.vendorId()))
                .toList();
    }

    public Map<String, String> labels() {
        refresh();
        Map<String, String> labels = new LinkedHashMap<>();
        entries.forEach((topic, entry) -> labels.put(topic, entry.label()));
        return labels;
    }

    public Map<String, String> customTopicMap() {
        refresh();
        Map<String, String> labels = new LinkedHashMap<>();
        entries.values().stream()
                .sorted(Comparator.comparing(TopicEntry::label, String.CASE_INSENSITIVE_ORDER))
                .forEach(entry -> labels.put(entry.topic(), entry.label()));
        return labels;
    }

    public String label(String topic) {
        TopicEntry entry = entries.get(topic);
        return entry == null ? TopicLabels.format(topic) : entry.label();
    }

    public String vendorId(String topic) {
        TopicEntry entry = entries.get(topic);
        if (entry != null && entry.vendorId() != null) {
            return entry.vendorId();
        }
        VendorRegistry.VendorDef vendor = vendorRegistry.forTopic(topic);
        return vendor == null ? null : vendor.id();
    }

    public boolean isCustom(String topic) {
        if (topic == null) {
            return false;
        }
        refresh();
        if (entries.containsKey(topic)) {
            return true;
        }
        for (String prefix : settings.topicPrefixes()) {
            if (topic.startsWith(prefix)) {
                return true;
            }
        }
        return vendorRegistry.forTopic(topic) != null;
    }

    /**
     * Whether this console is responsible for the topic at all: one of its own topics, or any topic
     * when OOTB operations are allowed. Scheduled jobs and quarantined failures for platform topics
     * belong to AEM, not to this console, and listing them made a vendor console look like it owned
     * Sling's own housekeeping.
     */
    public boolean isOperable(String topic) {
        return isCustom(topic) || settings.allowOotbOperations();
    }

    public boolean isHidden(String topic) {
        return topic != null && settings.hiddenTopics().contains(topic);
    }

    public List<String> allCustomTopics() {
        refresh();
        return new ArrayList<>(entries.keySet());
    }

    public Set<String> topicsForVendor(String vendorId) {
        refresh();
        Set<String> topics = new LinkedHashSet<>();
        for (String topic : entries.keySet()) {
            VendorRegistry.VendorDef vendor = vendorRegistry.forTopic(topic);
            if (vendor != null && vendor.id().equals(vendorId)) {
                topics.add(topic);
            }
        }
        return topics;
    }

    /**
     * Resolves the concrete topics a query should scan. With no filters this is every
     * configured/discovered custom topic; an empty result means "ask JobManager for all topics".
     */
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
            entries = build();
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

    /**
     * F2.2: every topic a registered {@link JobConsumer} / {@link JobExecutor} claims to handle,
     * with no topic-prefix filter. The console catalog deliberately narrows discovery to configured
     * application prefixes; this set must not, or "no handler for this topic" would be reported for
     * a platform topic that does have one.
     */
    public Set<String> handlerTopics() {
        Set<String> topics = new LinkedHashSet<>();
        if (bundleContext == null) {
            return topics;
        }
        collectTopics(JobConsumer.class, topics);
        collectTopics(JobExecutor.class, topics);
        return topics;
    }

    /** True when handler discovery can be trusted to say something about a topic. */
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

    /**
     * Exposed for tests: the current catalog without triggering discovery.
     */
    Map<String, TopicEntry> snapshot() {
        return Map.copyOf(entries);
    }

    /**
     * Exposed for tests.
     */
    void overrideForTests(Map<String, TopicEntry> values) {
        this.entries = Map.copyOf(values);
        this.builtRevision = settings.revision();
        this.primed = true;
    }
}

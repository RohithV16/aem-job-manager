package io.github.rohithv16.aem.jobmanager.service.impl;

import io.github.rohithv16.aem.jobmanager.service.TopicCatalog;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.util.TopicLabels;
import org.apache.sling.event.jobs.consumer.JobConsumer;
import org.apache.sling.event.jobs.consumer.JobExecutor;
import org.osgi.framework.BundleContext;
import org.osgi.framework.Constants;
import org.osgi.framework.ServiceEvent;
import org.osgi.framework.ServiceListener;
import org.osgi.framework.ServiceReference;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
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

    private BundleContext bundleContext;
    private final java.util.concurrent.atomic.AtomicReference<Map<String, TopicEntry>> entries =
            new java.util.concurrent.atomic.AtomicReference<>(Map.of());
    private final java.util.concurrent.atomic.AtomicReference<HandlerCache> handlerCache =
            new java.util.concurrent.atomic.AtomicReference<>();
    private volatile ServiceListener serviceListener;
    private volatile long builtRevision = -1;
    private volatile boolean primed;

    private record HandlerCache(long revision, Set<String> topics) {
    }

    @Activate
    public void activate(BundleContext context) {
        this.bundleContext = context;
        if (context != null) {
            ServiceListener listener = event -> {
                // Registration and unregistration of any JobConsumer / JobExecutor changes the set
                        // of handled topics; the listener filter already narrows the events.
                if (event.getType() == ServiceEvent.REGISTERED
                        || event.getType() == ServiceEvent.UNREGISTERING
                        || event.getType() == ServiceEvent.MODIFIED) {
                    handlerCache.set(null);
                }
            };
            String filter = "(|(" + Constants.OBJECTCLASS + "=" + JobConsumer.class.getName()
                    + ")(" + Constants.OBJECTCLASS + "=" + JobExecutor.class.getName() + "))";
            try {
                context.addServiceListener(listener, filter);
                serviceListener = listener;
            } catch (org.osgi.framework.InvalidSyntaxException exception) {
                LOG.warn("Unable to listen for job handler service changes", exception);
            }
        }
    }

    @Deactivate
    public void deactivate(BundleContext context) {
        ServiceListener listener = serviceListener;
        serviceListener = null;
        handlerCache.set(null);
        if (listener != null && context != null) {
            context.removeServiceListener(listener);
        }
    }

    @Override
    public List<JobDtos.Topic> topics() {
        refresh();
        return entries.get().values().stream()
                .sorted(Comparator.comparing(TopicEntry::label, String.CASE_INSENSITIVE_ORDER))
                .map(entry -> new JobDtos.Topic(entry.topic(), entry.label()))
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
        return false;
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
    public List<String> resolveTopics(String scope, Set<String> requested) {
        if (requested != null && !requested.isEmpty()) {
            return new ArrayList<>(requested);
        }
        String normalized = scope == null ? "" : scope.trim().toLowerCase(java.util.Locale.ROOT);
        if ("ootb".equals(normalized) || "all_system".equals(normalized)
                || "all".equals(normalized) || normalized.startsWith("site:")) {
            // A site scope is resolved per job by the ownership registry, not by the console's
            // catalog: platform topics owned by the site must be scanned too.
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
        if (parts.length > 2) {
            return;
        }
        String topic = parts[0].trim();
        if (topic.isBlank() || settings.hiddenTopics().contains(topic)) {
            return;
        }
        String label = parts.length > 1 && !parts[1].isBlank() ? parts[1].trim() : TopicLabels.format(topic);
        target.put(topic, new TopicEntry(topic, label, true));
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
        // A discovered handler is this console's topic only when the configuration claims it with a
        // matching prefix. An empty prefix set used to admit every discovered handler - which is
        // how a caller asking for "Application jobs" was shown Sling's whole queue. Both the absent
        // key and the explicit empty list now mean "nothing by prefix".
        boolean prefixMatch = settings.topicPrefixes().stream().anyMatch(topic::startsWith);
        if (!prefixMatch) {
            return;
        }
        target.put(topic, new TopicEntry(topic, TopicLabels.format(topic), false));
    }

    private List<String> readTopics(ServiceReference<?> reference) {
        Object value = reference.getProperty(JobConsumer.PROPERTY_TOPICS);
        if (value == null) {
            value = reference.getProperty(JobExecutor.PROPERTY_TOPICS);
        }
        if (value instanceof String[] array) {
            return trimTopics(Arrays.asList(array));
        }
        if (value instanceof String text) {
            return trimTopics(List.of(text.split(",")));
        }
        return List.of();
    }

        /** Comma-separated properties commonly contain spaces ("a, b"), which used to drop topics. */
    private static List<String> trimTopics(List<String> values) {
        List<String> trimmed = new ArrayList<>(values.size());
        for (String value : values) {
            if (value != null) {
                String candidate = value.trim();
                if (!candidate.isEmpty()) {
                    trimmed.add(candidate);
                }
            }
        }
        return trimmed;
    }

    @Override
    public Set<String> handlerTopics() {
        long revision = settings == null ? -1L : settings.revision();
        HandlerCache cached = handlerCache.get();
        if (cached != null && cached.revision() == revision) {
            return cached.topics();
        }
        Set<String> topics = new LinkedHashSet<>();
        if (bundleContext != null) {
        collectTopics(JobConsumer.class, topics);
        collectTopics(JobExecutor.class, topics);
        }
        Set<String> snapshot = Set.copyOf(topics);
        HandlerCache fresh = new HandlerCache(revision, snapshot);
        handlerCache.compareAndSet(null, fresh);
        HandlerCache current = handlerCache.get();
        return current != null && current.revision() == revision ? current.topics() : snapshot;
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

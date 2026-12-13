package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.model.JobDtos;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Catalog of topics the console knows about: explicit mappings, vendor patterns and
 * runtime-discovered JobConsumer/JobExecutor registrations.
 */
public interface TopicCatalog {

    public record TopicEntry(String topic, String label, String vendorId, boolean configured) {
    }

    List<JobDtos.Topic> topics();

    Map<String, String> labels();

    Map<String, String> customTopicMap();

    String label(String topic);

    String vendorId(String topic);

    boolean isCustom(String topic);

    /**
     * Whether this console is responsible for the topic at all: one of its own topics, or any topic
     * when OOTB operations are allowed. Scheduled jobs and quarantined failures for platform topics
     * belong to AEM, not to this console, and listing them made a vendor console look like it owned
     * Sling's own housekeeping.
     */
    boolean isOperable(String topic);

    boolean isHidden(String topic);

    List<String> allCustomTopics();

    Set<String> topicsForVendor(String vendorId);

    /**
     * Resolves the concrete topics a query should scan. With no filters this is every
     * configured/discovered custom topic; an empty result means "ask JobManager for all topics".
     */
    List<String> resolveTopics(String scope, Set<String> requested, String vendorId);

    /**
     * F2.2: every topic a registered {@code JobConsumer} / {@code JobExecutor} claims to handle,
     * with no topic-prefix filter. The console catalog deliberately narrows discovery to configured
     * application prefixes; this set must not, or "no handler for this topic" would be reported for
     * a platform topic that does have one.
     */
    Set<String> handlerTopics();

    /** True when handler discovery can be trusted to say something about a topic. */
    boolean handlersKnown();

    /**
     * Exposed for tests: the current catalog without triggering discovery.
     */
    Map<String, TopicEntry> snapshot();

    /**
     * Exposed for tests.
     */
    void overrideForTests(Map<String, TopicEntry> values);
}

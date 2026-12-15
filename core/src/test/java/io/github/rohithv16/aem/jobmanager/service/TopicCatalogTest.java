package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.util.TopicLabels;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import org.apache.sling.event.jobs.consumer.JobConsumer;
import org.apache.sling.event.jobs.consumer.JobExecutor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.osgi.framework.BundleContext;
import org.osgi.framework.InvalidSyntaxException;
import org.osgi.framework.ServiceReference;

import java.lang.reflect.Field;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The catalogue decides which topics this console claims to own, so its edges are behaviour:
 * an absent prefix set must not admit every discovered handler, an empty result must stay empty,
 * and a broken discovery must degrade to the configured mappings instead of failing the page.
 */
class TopicCatalogTest {

    private TopicCatalog catalog;
    private JobManagerSettings settings;
    private VendorRegistry vendors;
    private BundleContext bundleContext;

    @BeforeEach
    void setUp() throws Exception {
        catalog = new TopicCatalogImpl();
        settings = mock(JobManagerSettings.class);
        vendors = mock(VendorRegistry.class);
        bundleContext = mock(BundleContext.class);

        when(settings.revision()).thenReturn(1L);
        when(settings.topicMappings()).thenReturn(new String[0]);
        when(settings.topicPrefixes()).thenReturn(Set.of());
        when(settings.hiddenTopics()).thenReturn(Set.of());
        when(settings.dynamicDiscovery()).thenReturn(false);
        when(settings.allowOotbOperations()).thenReturn(false);
        when(vendors.forTopic(any())).thenReturn(null);

        set("settings", settings);
        set("vendorRegistry", vendors);
        set("bundleContext", bundleContext);
    }

    @Test
    void mappingsAreParsedWithTheirLabelVendorAndDefaultsAndSortedByLabel() {
        when(settings.topicMappings()).thenReturn(new String[] {
                "com/acme/zeta|Zeta import|acme",
                "com/acme/alpha",
                "   ",
                "|only a label",
                "com/acme/hidden|Hidden|acme",
                "com/acme/nolabel||"});
        when(settings.hiddenTopics()).thenReturn(Set.of("com/acme/hidden"));

        List<JobDtos.Topic> topics = catalog.topics();

        assertEquals(List.of("com/acme/alpha", "com/acme/nolabel", "com/acme/zeta"),
                topics.stream().map(JobDtos.Topic::topic).toList(),
                "a blank mapping is skipped, a hidden one is not listed, and the list is by label");
        JobDtos.Topic zeta = topics.stream().filter(t -> "com/acme/zeta".equals(t.topic()))
                .findFirst().orElseThrow();
        assertEquals("Zeta import", zeta.label());
        assertEquals("acme", zeta.vendorId());
        JobDtos.Topic alpha = topics.get(0);
        assertEquals(generatedLabel("com/acme/alpha"), alpha.label(),
                "a mapping without a label gets the generated one");
        assertNull(alpha.vendorId());
    }

    @Test
    void aLabelIsGeneratedForAnUnknownTopicAndTakenFromTheEntryWhenKnown() {
        when(settings.topicMappings()).thenReturn(new String[] {"com/acme/import|Acme import"});
        catalog.topics();

        assertEquals("Acme import", catalog.label("com/acme/import"));
        assertEquals(generatedLabel("org/apache/sling/x"), catalog.label("org/apache/sling/x"));
    }

    @Test
    void aVendorIdComesFromTheEntryThenFromTheRegistry() {
        when(settings.topicMappings()).thenReturn(new String[] {"com/acme/import|Import|acme"});
        VendorRegistry.VendorDef other = new VendorRegistry.VendorDef("beta", "Beta",
                List.of("com/other/*"), "", "", 0);
        when(vendors.forTopic("com/other/job")).thenReturn(other);
        catalog.topics();

        assertEquals("acme", catalog.vendorId("com/acme/import"));
        assertEquals("beta", catalog.vendorId("com/other/job"));
        assertNull(catalog.vendorId("com/unknown/job"));
    }

    @Test
    void isCustomAnswersNullEntriesPrefixesAndVendorPatterns() {
        when(settings.topicMappings()).thenReturn(new String[] {"com/acme/import"});
        when(settings.topicPrefixes()).thenReturn(Set.of("com/acme/"));
        VendorRegistry.VendorDef vendor = new VendorRegistry.VendorDef("beta", "Beta",
                List.of("com/other/*"), "", "", 0);
        when(vendors.forTopic("com/other/job")).thenReturn(vendor);

        assertFalse(catalog.isCustom(null), "a null topic belongs to nobody");
        assertTrue(catalog.isCustom("com/acme/import"), "a mapping is a custom topic");
        assertTrue(catalog.isCustom("com/acme/anything"), "a configured prefix is enough");
        assertTrue(catalog.isCustom("com/other/job"), "a vendor pattern is enough");
        assertFalse(catalog.isCustom("org/apache/sling/housekeeping"));
    }

    @Test
    void operabilityRequiresAConsoleTopicOrTheOotbSwitch() {
        when(settings.topicPrefixes()).thenReturn(Set.of("com/acme/"));

        assertFalse(catalog.isOperable("org/apache/sling/x"));
        assertTrue(catalog.isOperable("com/acme/x"));
        when(settings.allowOotbOperations()).thenReturn(true);
        assertTrue(catalog.isOperable("org/apache/sling/x"));
    }

    @Test
    void hiddenTopicsAreExactMatchesAndANullTopicIsNeverHidden() {
        when(settings.hiddenTopics()).thenReturn(Set.of("com/acme/hidden"));

        assertTrue(catalog.isHidden("com/acme/hidden"));
        assertFalse(catalog.isHidden("com/acme/hidden/child"));
        assertFalse(catalog.isHidden(null));
    }

    @Test
    void resolveTopicsHonoursExplicitTopicsThenVendorThenScope() {
        when(settings.topicMappings()).thenReturn(new String[] {"com/acme/import|Import|acme"});
        VendorRegistry.VendorDef vendor = new VendorRegistry.VendorDef("acme", "Acme",
                List.of("com/acme/*"), "", "", 0);
        when(vendors.forTopic("com/acme/import")).thenReturn(vendor);

        assertEquals(List.of("requested/topic"),
                catalog.resolveTopics("all", Set.of("requested/topic"), "acme"),
                "an explicit topic list wins over the scope and the vendor");
        assertEquals(List.of("com/acme/import"),
                catalog.resolveTopics("all", Set.of(), "acme"),
                "a vendor scope scans only that vendor's topics");
        assertEquals(List.of(), catalog.resolveTopics("ootb", Set.of(), null));
        assertEquals(List.of(), catalog.resolveTopics("all_system", Set.of(), null));
        assertEquals(List.of(), catalog.resolveTopics("all", Set.of(), null));
        assertEquals(List.of("com/acme/import"), catalog.resolveTopics("custom", Set.of(), null));
        assertEquals(List.of("com/acme/import"), catalog.resolveTopics("", Set.of(), "  "),
                "a blank vendor id is not a vendor scope, so the custom topics still apply");
    }

    @Test
    void labelVendorIdAndSnapshotRefreshAfterAConfigurationChange() {
        when(settings.topicMappings()).thenReturn(new String[] { "com/acme/one|One|acme" });
        assertEquals("One", catalog.label("com/acme/one"));
        assertEquals("acme", catalog.vendorId("com/acme/one"));
        assertEquals(1, catalog.snapshot().size());

        when(settings.revision()).thenReturn(2L);
        when(settings.topicMappings()).thenReturn(new String[] { "com/acme/two|Two|beta" });

        assertEquals("Two", catalog.label("com/acme/two"),
                "label() must refresh the cached catalogue");
        assertEquals("beta", catalog.vendorId("com/acme/two"),
                "vendorId() must refresh the cached catalogue");
        assertEquals(1, catalog.snapshot().size());
        assertTrue(catalog.snapshot().containsKey("com/acme/two"),
                "snapshot() must refresh the cached catalogue");
    }

    @Test
    void theCatalogueIsRebuiltOnlyWhenTheConfigurationRevisionChanges() {
        when(settings.topicMappings()).thenReturn(new String[] {"com/acme/one"});
        assertEquals(1, catalog.topics().size());

        when(settings.revision()).thenReturn(2L);
        when(settings.topicMappings()).thenReturn(new String[] {"com/acme/one", "com/acme/two"});

        assertEquals(2, catalog.topics().size(), "a configuration change must be picked up");
    }

    @Test
    void discoveryAddsOnlyTopicsTheConfigurationClaims() throws Exception {
        when(settings.dynamicDiscovery()).thenReturn(true);
        when(settings.topicPrefixes()).thenReturn(Set.of("com/acme/"));
        stubDiscovery(List.of(reference(new String[] {"com/acme/import", "org/apache/sling/x"})));

        List<String> topics = catalog.topics().stream().map(JobDtos.Topic::topic).toList();

        assertEquals(List.of("com/acme/import"), topics,
                "a discovered handler is not this console's topic without a prefix or a vendor match");
        assertFalse(catalog.isCustom("org/apache/sling/x"));
    }

    @Test
    void anEmptyPrefixSetAdmitsNoDiscoveredHandler() throws Exception {
        when(settings.dynamicDiscovery()).thenReturn(true);
        stubDiscovery(List.of(reference(new String[] {"com/acme/import"})));

        assertTrue(catalog.topics().isEmpty(),
                "an empty prefix set used to admit every discovered handler; it must not");
    }

    @Test
    void discoveryAcceptsACommaSeparatedPropertyAndSkipsBlankAndDuplicateTopics() throws Exception {
        when(settings.dynamicDiscovery()).thenReturn(true);
        when(settings.topicPrefixes()).thenReturn(Set.of("com/acme/"));
        stubDiscovery(List.of(
                reference("com/acme/one, com/acme/two ,"),
                reference(new String[] {"com/acme/two", "com/acme/three"}),
                reference(new String[] {" ", null}),
                reference(42)));

        List<String> topics = catalog.topics().stream().map(JobDtos.Topic::topic).toList();

        assertEquals(List.of("com/acme/one", "com/acme/three", "com/acme/two"), topics);
    }

    @Test
    void aDiscoveryThatThrowsLeavesTheConfiguredMappingsIntact() throws Exception {
        when(settings.dynamicDiscovery()).thenReturn(true);
        when(settings.topicMappings()).thenReturn(new String[] {"com/acme/import"});
        when(bundleContext.getServiceReferences(org.mockito.ArgumentMatchers.<Class<Object>>any(),
                (String) isNull())).thenThrow(new InvalidSyntaxException("bad filter", "("));

        List<JobDtos.Topic> topics = catalog.topics();

        assertEquals(1, topics.size(), "a broken discovery may not empty the catalogue");
        assertEquals("com/acme/import", topics.get(0).topic());
    }

    @Test
    void aNullReferenceCollectionIsNotADiscoveryResult() throws Exception {
        when(settings.dynamicDiscovery()).thenReturn(true);
        when(settings.topicMappings()).thenReturn(new String[] {"com/acme/import"});
        when(bundleContext.getServiceReferences(org.mockito.ArgumentMatchers.<Class<Object>>any(),
                (String) isNull())).thenReturn(null);

        assertEquals(1, catalog.topics().size());
    }

    @Test
    void handlerTopicsCollectsEveryClaimedTopicWithoutThePrefixFilter() throws Exception {
        when(settings.dynamicDiscovery()).thenReturn(true);
        ServiceReference<?> consumer = reference("com/acme/import, org/apache/sling/x");
        ServiceReference<?> executor = reference(new String[] {"com/acme/scheduled", " "});
        when(bundleContext.getServiceReferences(org.mockito.ArgumentMatchers.<Class<Object>>any(),
                (String) isNull())).thenAnswer(invocation -> {
            Class<?> type = invocation.getArgument(0);
            if (JobConsumer.class.equals(type)) {
                return List.of(consumer);
            }
            if (JobExecutor.class.equals(type)) {
                return List.of(executor);
            }
            return List.of();
        });

        assertEquals(Set.of("com/acme/import", "org/apache/sling/x", "com/acme/scheduled"),
                catalog.handlerTopics(),
                "the handler set must not be narrowed by the console's prefixes");
        assertTrue(catalog.handlersKnown());
    }

    @Test
    void handlersAreUnknownWithoutABundleContextOrDynamicDiscovery() throws Exception {
        assertTrue(catalog.handlerTopics().isEmpty());

        set("bundleContext", null);
        when(settings.dynamicDiscovery()).thenReturn(true);
        assertFalse(catalog.handlersKnown());
        assertTrue(catalog.handlerTopics().isEmpty(), "no context, no handler claim");
    }

    @Test
    void aFailingHandlerLookupIsAnEmptySetNotAnException() throws Exception {
        when(settings.dynamicDiscovery()).thenReturn(true);
        when(bundleContext.getServiceReferences(org.mockito.ArgumentMatchers.<Class<Object>>any(),
                (String) isNull())).thenThrow(new IllegalStateException("bundle stopping"));

        assertTrue(catalog.handlerTopics().isEmpty());
        assertTrue(catalog.handlersKnown(), "discovery is configured even when it just failed");
    }

    @Test
    void theTopicMapAndCustomTopicListExposeTheSameEntries() {
        when(settings.topicMappings()).thenReturn(new String[] {"com/acme/b|B", "com/acme/a|A"});

        assertEquals(Map.of("com/acme/a", "A", "com/acme/b", "B"), catalog.labels());
        assertEquals(List.of("com/acme/a", "com/acme/b"),
                List.copyOf(catalog.customTopicMap().keySet()),
                "the custom map is ordered by label so two requests agree");
        assertTrue(catalog.allCustomTopics().containsAll(Set.of("com/acme/a", "com/acme/b")));
    }

    @Test
    void topicsForVendorReturnsOnlyThatVendorsEntries() {
        when(settings.topicMappings()).thenReturn(new String[] {
                "com/acme/a|A|acme", "com/other/b|B|beta", "com/plain/c|C"});
        VendorRegistry.VendorDef acme = new VendorRegistry.VendorDef("acme", "Acme",
                List.of("com/acme/*"), "", "", 0);
        VendorRegistry.VendorDef beta = new VendorRegistry.VendorDef("beta", "Beta",
                List.of("com/other/*"), "", "", 0);
        when(vendors.forTopic("com/acme/a")).thenReturn(acme);
        when(vendors.forTopic("com/other/b")).thenReturn(beta);

        assertEquals(Set.of("com/acme/a"), catalog.topicsForVendor("acme"));
        assertEquals(Set.of("com/other/b"), catalog.topicsForVendor("beta"));
        assertTrue(catalog.topicsForVendor("nobody").isEmpty());
    }

    @Test
    void theTestOverridesReplaceTheBuiltCatalogueWithoutDiscovery() {
        catalog.overrideForTests(Map.of("com/acme/forced",
                new TopicCatalog.TopicEntry("com/acme/forced", "Forced", null, true)));

        assertEquals(1, catalog.snapshot().size());
        assertEquals("Forced", catalog.label("com/acme/forced"));
        assertEquals(List.of("com/acme/forced"),
                catalog.topics().stream().map(JobDtos.Topic::topic).toList());
    }

    // --- fixtures -------------------------------------------------------------------------------

    private static ServiceReference<?> reference(Object topics) {
        ServiceReference<?> reference = mock(ServiceReference.class);
        when(reference.getProperty(JobConsumer.PROPERTY_TOPICS)).thenReturn(topics);
        return reference;
    }

    /** Stubs discovery for both service types; the raw cast is the OSGi generic signature. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private void stubDiscovery(List<ServiceReference<?>> references) throws Exception {
        when(bundleContext.getServiceReferences(org.mockito.ArgumentMatchers.<Class<Object>>any(),
                (String) isNull())).thenReturn((Collection) references);
    }

    private void set(String field, Object value) throws Exception {
        Field declared = TopicCatalogImpl.class.getDeclaredField(field);
        declared.setAccessible(true);
        declared.set(catalog, value);
    }

    /** The label the catalogue generates, asked of the production formatter so they cannot drift. */
    private static String generatedLabel(String topic) {
        return io.github.rohithv16.aem.jobmanager.util.TopicLabels.format(topic);
    }
}

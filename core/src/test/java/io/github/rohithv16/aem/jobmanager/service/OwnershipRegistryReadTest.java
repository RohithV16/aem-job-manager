package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.service.impl.OwnershipRegistryImpl;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.apache.sling.api.resource.LoginException;
import org.apache.sling.api.resource.Resource;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.apache.sling.api.resource.ValueMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Ownership is an annotation, never a gate, but the readiness doctor's conflict and pattern rows
 * depend on this reader: a rule that cannot be parsed must be reported, not silently dropped.
 */
class OwnershipRegistryReadTest {

    private OwnershipRegistry registry;
    private JobManagerSettings settings;
    private ResourceResolverFactory factory;
    private ResourceResolver resolver;

    @BeforeEach
    void setUp() throws Exception {
        settings = mock(JobManagerSettings.class);
        factory = mock(ResourceResolverFactory.class);
        resolver = mock(ResourceResolver.class);
        when(settings.readSubservice()).thenReturn("read");
        when(factory.getServiceResourceResolver(any())).thenReturn(resolver);

        registry = new OwnershipRegistryImpl();
        set("settings", settings);
        set("resolverFactory", factory);
    }

    @Test
    void rulesAreReadFromTheConfTreeAndSortedBySite() {
        Resource beta = rule("beta", new String[] {"com/beta/*"}, "Beta team", 15);
        Resource alpha = rule("alpha", new String[] {"com/acme/*", " "}, "Acme team", 5);
        Resource draft = noPatterns("draft");
        Resource sling = systemNode("sling:configs");
        Resource rep = systemNode("rep:policy");
        Resource root = mock(Resource.class);
        when(resolver.getResource(OwnershipRegistry.ROOT)).thenReturn(root);
        when(root.getChildren()).thenReturn(Arrays.asList(sling, rep, beta, alpha, draft));

        List<OwnershipRegistry.Rule> rules = registry.rules();

        assertEquals(List.of("alpha", "beta"), rules.stream().map(OwnershipRegistry.Rule::site).toList());
        assertEquals(List.of("com/acme/*"), rules.get(0).patterns(),
                "a blank pattern is dropped, not kept as an empty match");
        assertEquals("Acme team", rules.get(0).owner());
        assertEquals(5, rules.get(0).slaMinutes());
    }

    @Test
    void aRuleWithoutAPatternsPropertyIsSkipped() {
        Resource draft = noPatterns("a");
        Resource root = mock(Resource.class);
        when(resolver.getResource(OwnershipRegistry.ROOT)).thenReturn(root);
        when(root.getChildren()).thenReturn(List.of(draft));

        assertTrue(registry.rules().isEmpty(),
                "a rule that matches nothing is not a rule, and is not a conflict either");
    }

    @Test
    void aCommaSeparatedPatternListIsAccepted() {
        Resource alpha = rule("alpha", "com/acme/*, com/acme/payroll/*", null, 0);
        Resource root = mock(Resource.class);
        when(resolver.getResource(OwnershipRegistry.ROOT)).thenReturn(root);
        when(root.getChildren()).thenReturn(List.of(alpha));

        assertEquals(List.of("com/acme/*", "com/acme/payroll/*"),
                registry.rules().get(0).patterns());
    }

    @Test
    void anUnreadableOrMissingTreeIsNoRulesRatherThanAnException() throws Exception {
        assertTrue(registry.rules().isEmpty());

        when(resolver.getResource(OwnershipRegistry.ROOT)).thenThrow(new IllegalStateException("down"));
        assertTrue(registry.rules().isEmpty());

        when(factory.getServiceResourceResolver(any())).thenThrow(new LoginException("no mapping"));
        assertTrue(registry.rules().isEmpty());
    }

    @Test
    void theSnapshotIsReusedInsideTheCacheWindow() {
        Resource alpha = rule("alpha", new String[] {"com/acme/*"}, null, 0);
        Resource root = mock(Resource.class);
        when(resolver.getResource(OwnershipRegistry.ROOT)).thenReturn(root);
        when(root.getChildren()).thenReturn(List.of(alpha));

        assertEquals(1, registry.rules().size());
        assertEquals(1, registry.rules().size());
    }

    @Test
    void aTransientReadFailureKeepsThePreviouslyLoadedRules() throws Exception {
        Resource alpha = rule("alpha", new String[] {"com/acme/*"}, null, 0);
        Resource root = mock(Resource.class);
        when(resolver.getResource(OwnershipRegistry.ROOT)).thenReturn(root);
        when(root.getChildren()).thenReturn(List.of(alpha));
        assertEquals(1, registry.rules().size());

        // Expire the cache window, then make the next repository read fail.
        java.lang.reflect.Field at = OwnershipRegistryImpl.class.getDeclaredField("snapshotAt");
        at.setAccessible(true);
        at.setLong(registry, 0L);
        when(resolver.getResource(OwnershipRegistry.ROOT))
                .thenThrow(new IllegalStateException("repository down"));

        assertEquals(1, registry.rules().size(),
                "a transient failure must not wipe the loaded rules for the cache window");
    }

    @Test
    void anUnownedCustomTopicBelongsToNobodyButAnUnownedPlatformTopicBelongsToPlatform() {
        when(settings.readSubservice()).thenReturn("read");

        assertNull(registry.forTopic("com/acme/job", true));
        assertEquals("platform", registry.forTopic("org/apache/sling/x", false).site());
        assertTrue(registry.forTopic("org/apache/sling/x", false).platform());
    }

    @Test
    void aMatchedRuleCarriesTheMostSpecificPattern() {
        Resource alpha = rule("alpha", new String[] {"com/acme/*", "com/acme/payroll/*"}, "Acme", 30);
        Resource root = mock(Resource.class);
        when(resolver.getResource(OwnershipRegistry.ROOT)).thenReturn(root);
        when(root.getChildren()).thenReturn(List.of(alpha));

        OwnershipRegistry.Ownership ownership = registry.forTopic("com/acme/payroll/run", true);

        assertEquals("alpha", ownership.site());
        assertEquals("com/acme/payroll/*", ownership.matchedPattern());
        assertEquals(30, ownership.slaMinutes());
        assertFalse(ownership.platform());
    }

    @Test
    void conflictsAndUnsupportedPatternsComeFromTheLoadedRules() {
        Resource alpha = rule("alpha", new String[] {"com/acme/*"}, null, 0);
        Resource beta = rule("beta", new String[] {"com/acme/*"}, null, 0);
        Resource gamma = rule("gamma", new String[] {"com/gamma/*/job"}, null, 0);
        Resource root = mock(Resource.class);
        when(resolver.getResource(OwnershipRegistry.ROOT)).thenReturn(root);
        when(root.getChildren()).thenReturn(List.of(alpha, beta, gamma));

        assertEquals(1, registry.conflicts().size());
        assertTrue(registry.conflicts().get(0).contains("com/acme/*"), registry.conflicts().get(0));
        assertEquals(1, registry.unsupportedPatterns().size());
        assertTrue(registry.unsupportedPatterns().get(0).contains("com/gamma/*/job"));
    }

    // --- fixtures -------------------------------------------------------------------------------

    private static Resource systemNode(String name) {
        Resource node = mock(Resource.class);
        when(node.getName()).thenReturn(name);
        return node;
    }

    private static Resource noPatterns(String name) {
        return rule(name, null, null, 0);
    }

    private static Resource rule(String site, Object patterns, String owner, int slaMinutes) {
        Resource node = mock(Resource.class);
        ValueMap values = mock(ValueMap.class);
        when(node.getName()).thenReturn(site);
        when(node.getValueMap()).thenReturn(values);
        when(values.get("topicPatterns")).thenReturn(patterns);
        when(values.get("owner")).thenReturn(owner);
        when(values.get("supportContact")).thenReturn("support@example.com");
        when(values.get("businessUnit")).thenReturn("Digital");
        when(values.get("costCenter")).thenReturn("CC-1");
        when(values.get("slaMinutes")).thenReturn(slaMinutes);
        return node;
    }

    private void set(String field, Object value) throws Exception {
        Field declared = OwnershipRegistryImpl.class.getDeclaredField(field);
        declared.setAccessible(true);
        declared.set(registry, value);
    }
}

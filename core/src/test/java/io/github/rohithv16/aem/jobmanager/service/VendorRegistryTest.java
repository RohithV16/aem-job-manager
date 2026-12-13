package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.service.impl.VendorRegistryImpl;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The vendor is read from {@link JobManagerSettings} and only maps topics to an owner, a contact
 * and an SLA.
 */
class VendorRegistryTest {

    private static VendorRegistry registry(JobManagerSettings settings) throws Exception {
        VendorRegistry registry = new VendorRegistryImpl();
        Field field = VendorRegistryImpl.class.getDeclaredField("settings");
        field.setAccessible(true);
        field.set(registry, settings);
        return registry;
    }

    private static JobManagerSettings configuredVendor() {
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.vendorEnabled()).thenReturn(true);
        when(settings.vendorId()).thenReturn("oag");
        when(settings.vendorName()).thenReturn("OAG");
        when(settings.vendorTopicPatterns()).thenReturn(new String[] { "com/mandg/oag/*", "  ", "com/mandg/oag/import" });
        when(settings.vendorOwner()).thenReturn("Data Engineering");
        when(settings.vendorContact()).thenReturn("data@example.com");
        when(settings.vendorSlaMinutes()).thenReturn(120);
        return settings;
    }

    @Test
    void returnsNoVendorWhenTheFeatureIsOff() throws Exception {
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.vendorEnabled()).thenReturn(false);
        when(settings.vendorId()).thenReturn("oag");
        VendorRegistry registry = registry(settings);

        assertNull(registry.definition());
        assertTrue(registry.list().isEmpty());
        assertNull(registry.forTopic("com/mandg/oag/import"));
    }

    @Test
    void returnsNoVendorWhenTheIdIsBlank() throws Exception {
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.vendorEnabled()).thenReturn(true);
        when(settings.vendorId()).thenReturn("   ");
        VendorRegistry registry = registry(settings);

        assertNull(registry.definition());
        assertTrue(registry.list().isEmpty());
    }

    @Test
    void mapsTheConfiguredVendorToTheDto() throws Exception {
        VendorRegistry registry = registry(configuredVendor());

        List<JobDtos.Vendor> vendors = registry.list();

        assertEquals(1, vendors.size());
        JobDtos.Vendor vendor = vendors.get(0);
        assertEquals("oag", vendor.id());
        assertEquals("OAG", vendor.name());
        assertEquals("Data Engineering", vendor.owner());
        assertEquals("data@example.com", vendor.contact());
        assertEquals(120, vendor.slaMinutes());
        assertEquals(List.of("com/mandg/oag/*", "com/mandg/oag/import"), vendor.topicPatterns());
    }

    @Test
    void fallsBackToAFormattedName() throws Exception {
        JobManagerSettings settings = configuredVendor();
        when(settings.vendorName()).thenReturn("");
        VendorRegistry registry = registry(settings);

        assertEquals("Oag", registry.definition().name());
    }

    @Test
    void matchesTopicsByPattern() throws Exception {
        VendorRegistry registry = registry(configuredVendor());

        assertEquals("oag", registry.forTopic("com/mandg/oag/import").id());
        assertEquals("oag", registry.forTopic("com/mandg/oag/anything/else").id());
        assertNull(registry.forTopic("com/mandg/dwp/import"));
        assertNull(registry.forTopic(null));
    }

    @Test
    void rebuildsTheDefinitionWhenTheConfigurationRevisionChanges() throws Exception {
        JobManagerSettings settings = configuredVendor();
        when(settings.revision()).thenReturn(1L);
        VendorRegistry registry = registry(settings);
        assertEquals("OAG", registry.definition().name());

        when(settings.vendorName()).thenReturn("OAG Gateway");
        when(settings.revision()).thenReturn(2L);

        assertEquals("OAG Gateway", registry.definition().name());
    }
}

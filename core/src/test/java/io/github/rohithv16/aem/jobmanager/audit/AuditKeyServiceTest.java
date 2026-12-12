package io.github.rohithv16.aem.jobmanager.audit;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.apache.sling.settings.SlingSettingsService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The seal key decides whether a closed audit day can be verified at all, so every source is
 * asserted: the configured secret, a deployment-variable placeholder, the development derivation,
 * and the answer when there is nothing to derive from.
 */
class AuditKeyServiceTest {

    private AuditKeyService service;
    private JobManagerSettings settings;
    private SlingSettingsService slingSettings;

    @BeforeEach
    void setUp() throws Exception {
        settings = mock(JobManagerSettings.class);
        slingSettings = mock(SlingSettingsService.class);
        when(slingSettings.getSlingId()).thenReturn("instance-1");
        service = new AuditKeyService();
        set("settings", settings);
        set("slingSettings", slingSettings);
        System.clearProperty("ajm.audit.key");
        System.clearProperty("JM_AUDIT_KEY");
    }

    @AfterEach
    void tearDown() {
        System.clearProperty("ajm.audit.key");
        System.clearProperty("JM_AUDIT_KEY");
    }

    @Test
    void aConfiguredLiteralSecretIsAProductionKey() {
        when(settings.auditKeySecret()).thenReturn("  a-real-secret  ");

        service.activate();

        assertArrayEquals("a-real-secret".getBytes(StandardCharsets.UTF_8), service.key());
        assertTrue(service.production());
        assertEquals("secret", service.source());
        assertTrue(service.keyId().startsWith("k-"), service.keyId());
        assertFalse(service.keyId().contains("a-real-secret"),
                "the key id must never carry the key");
    }

    @Test
    void aResolvedPlaceholderIsAProductionKey() {
        System.setProperty("JM_AUDIT_KEY", "from-the-platform");
        when(settings.auditKeySecret()).thenReturn("$[secret:JM_AUDIT_KEY]");

        service.activate();

        assertArrayEquals("from-the-platform".getBytes(StandardCharsets.UTF_8), service.key());
        assertTrue(service.production());
    }

    @Test
    void anUnsubstitutedPlaceholderDerivesADevelopmentKey() {
        when(settings.auditKeySecret()).thenReturn("$[secret:JM_AUDIT_KEY]");

        service.activate();

        assertNotNull(service.key());
        assertFalse(service.production());
        assertEquals("dev-derived", service.source());
        assertTrue(service.keyId().startsWith("dev-"), service.keyId());
        assertArrayEquals(AuditKeyService.derive("instance-1"), service.key(),
                "the derived key must be stable across restarts, or a sealed day becomes a false alarm");
    }

    @Test
    void anEmptyConfigurationAlsoDerivesADevelopmentKey() {
        when(settings.auditKeySecret()).thenReturn("   ");

        service.activate();

        assertFalse(service.production());
        assertEquals("dev-derived", service.source());
    }

    @Test
    void aMissingSettingsServiceStillProducesAKey() throws Exception {
        set("settings", null);

        service.activate();

        assertEquals("dev-derived", service.source());
        assertNotNull(service.key());
    }

    @Test
    void aComponentUsedBeforeActivationStillHasAKey() {
        assertNotNull(service.key());
        assertFalse(service.production());
        assertEquals("dev-derived", service.source());
        assertEquals(1, service.status().get("resolved") == Boolean.TRUE ? 1 : 0);
    }

    @Test
    void anUnreadableInstanceIdFallsBackToTheStableSalt() {
        when(slingSettings.getSlingId()).thenThrow(new IllegalStateException("settings gone"));
        when(settings.auditKeySecret()).thenReturn(null);

        service.activate();

        assertArrayEquals(AuditKeyService.derive(null), service.key());
    }

    @Test
    void theDerivationIsDeterministicAndDependsOnTheInstance() {
        byte[] first = AuditKeyService.derive("instance-1");
        byte[] second = AuditKeyService.derive("instance-1");
        byte[] other = AuditKeyService.derive("instance-2");

        assertArrayEquals(first, second);
        assertFalse(Arrays.equals(first, other),
                "two instances must not share a seal key");
        assertEquals(32, first.length, "SHA-256");
    }

    @Test
    void theStatusNeverCarriesTheKey() {
        when(settings.auditKeySecret()).thenReturn("top-secret");
        service.activate();

        Map<String, Object> status = service.status();

        assertEquals(Boolean.TRUE, status.get("configured"));
        assertEquals(Boolean.TRUE, status.get("resolved"));
        assertEquals(Boolean.TRUE, status.get("production"));
        assertEquals("secret", status.get("source"));
        assertTrue(status.containsKey("keyId"));
        assertFalse(status.toString().contains("top-secret"),
                "the key must never appear in a diagnostic body");
    }

    @Test
    void secretNameRecognisesOnlyThePlatformPlaceholder() {
        assertEquals("JM_AUDIT_KEY", AuditKeyService.secretName("$[secret:JM_AUDIT_KEY]"));
        assertEquals("JM_KEY", AuditKeyService.secretName("$[secret: JM_KEY ]"));
        assertNull(AuditKeyService.secretName("plain-secret"));
        assertNull(AuditKeyService.secretName("$[env:JM_KEY]"));
        assertNull(AuditKeyService.secretName("$[secret:JM_KEY"));
        assertNull(AuditKeyService.secretName(null));
    }

    @Test
    void aLocalSystemPropertyCanStandInForTheMissingSecret() {
        when(settings.auditKeySecret()).thenReturn("$[secret:JM_AUDIT_KEY]");
        System.setProperty("ajm.audit.key", "local-override");

        service.activate();

        assertArrayEquals("local-override".getBytes(StandardCharsets.UTF_8), service.key());
        assertTrue(service.production());
    }

    @Test
    void aLocalSystemPropertyOverridesTheConfiguredValueForLocalRuns() {
        when(settings.auditKeySecret()).thenReturn("configured");
        System.setProperty("ajm.audit.key", "local-override");

        service.activate();

        assertArrayEquals("local-override".getBytes(StandardCharsets.UTF_8), service.key(),
                "the documented seam: a local run sets the key without editing OSGi configuration");
    }

    @Test
    void resolveIgnoresABlankConfiguration() {
        assertNull(service.resolve(null));
        assertNull(service.resolve("   "));
        assertArrayEquals("x".getBytes(StandardCharsets.UTF_8), service.resolve("x"));
    }

    private void set(String field, Object value) throws Exception {
        Field declared = AuditKeyService.class.getDeclaredField(field);
        declared.setAccessible(true);
        declared.set(service, value);
    }
}

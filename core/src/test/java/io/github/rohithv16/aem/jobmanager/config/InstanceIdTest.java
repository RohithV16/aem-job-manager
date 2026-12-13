package io.github.rohithv16.aem.jobmanager.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.apache.sling.settings.SlingSettingsService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The two outcomes are deliberately different and both are load-bearing: a payload must show
 * {@code "unknown"} rather than null, while a stored value must not persist a placeholder.
 *
 * <p>The framework fallback is injected, so its success path is covered here instead of being
 * unreachable behind a static {@code FrameworkUtil} call.
 */
class InstanceIdTest {

    private static SlingSettingsService settingsReturning(String id) {
        SlingSettingsService settings = mock(SlingSettingsService.class);
        when(settings.getSlingId()).thenReturn(id);
        return settings;
    }

    @Test
    @DisplayName("a real id is returned unchanged by both outcomes")
    void returnsTheSlingId() {
        SlingSettingsService settings = settingsReturning("f66ffee0-18fb-4e47-b840-28fc643a4c58");
        assertEquals("f66ffee0-18fb-4e47-b840-28fc643a4c58", InstanceId.orNull(settings));
        assertEquals("f66ffee0-18fb-4e47-b840-28fc643a4c58", InstanceId.stamp(settings));
    }

    @Test
    @DisplayName("a blank id is treated as no id, not as a value")
    void blankIsAbsent() {
        assertNull(InstanceId.orNull(settingsReturning("   ")));
        assertEquals(InstanceId.UNKNOWN, InstanceId.stamp(settingsReturning("")));
    }

    @Test
    @DisplayName("a missing service is an absent id, not a failure")
    void nullService() {
        assertNull(InstanceId.orNull(null));
        assertEquals(InstanceId.UNKNOWN, InstanceId.stamp(null));
    }

    @Test
    @DisplayName("a failing settings service must not take the endpoint down")
    void failingService() {
        SlingSettingsService settings = mock(SlingSettingsService.class);
        when(settings.getSlingId()).thenThrow(new IllegalStateException("settings gone"));
        assertNull(InstanceId.orNull(settings));
        assertEquals(InstanceId.UNKNOWN, InstanceId.stamp(settings));
    }

    @Test
    @DisplayName("an unbound settings service still resolves from the framework property")
    void fallsBackToTheFrameworkProperty() {
        assertEquals("from-framework", InstanceId.orNull(null, () -> "from-framework"));
    }

    @Test
    @DisplayName("a settings service that returns nothing defers to the framework property")
    void blankServiceDefersToTheFallback() {
        assertEquals("from-framework", InstanceId.orNull(settingsReturning(""), () -> "from-framework"));
    }

    @Test
    @DisplayName("a blank or absent framework property yields no id, never a blank string")
    void fallbackEdgeCases() {
        assertNull(InstanceId.orNull(null, () -> "  "));
        assertNull(InstanceId.orNull(null, () -> null));
        assertNull(InstanceId.orNull(null, null));
    }

    @Test
    @DisplayName("a failing fallback is swallowed like a failing service")
    void failingFallback() {
        assertNull(InstanceId.orNull(null, () -> {
            throw new IllegalStateException("no bundle context");
        }));
    }

    @Test
    @DisplayName("outside OSGi the real framework lookup degrades to no id")
    void noOsgiContext() {
        // Exercises the real frameworkProperty(): there is no bundle context under surefire, so
        // this is the path that made every endpoint say "unknown" without a settings service.
        assertNull(InstanceId.orNull(null));
    }
}

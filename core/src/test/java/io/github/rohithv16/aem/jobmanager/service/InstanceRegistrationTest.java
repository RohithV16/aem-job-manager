package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.apache.sling.api.resource.ModifiableValueMap;
import org.apache.sling.api.resource.PersistenceException;
import org.apache.sling.api.resource.Resource;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.apache.sling.commons.scheduler.ScheduleOptions;
import org.apache.sling.commons.scheduler.Scheduler;
import org.apache.sling.settings.SlingSettingsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Instance registration is what lets the readiness doctor notice a publish instance running an older
 * bundle. It must write the version and tier, be idempotent, and stay silent on a fresh install
 * where the path does not exist yet.
 */
class InstanceRegistrationTest {

    private InstanceRegistration registration;
    private JobManagerSettings settings;
    private ResourceResolverFactory factory;
    private DeploymentProfileService deployment;
    private Scheduler scheduler;
    private SlingSettingsService slingSettings;
    private ResourceResolver resolver;

    @BeforeEach
    void setUp() throws Exception {
        settings = mock(JobManagerSettings.class);
        factory = mock(ResourceResolverFactory.class);
        deployment = mock(DeploymentProfileService.class);
        scheduler = mock(Scheduler.class);
        slingSettings = mock(SlingSettingsService.class);
        resolver = mock(ResourceResolver.class);

        when(settings.writeSubservice()).thenReturn("write");
        when(deployment.tierName()).thenReturn("author");
        when(slingSettings.getSlingId()).thenReturn("instance-1");
        when(factory.getServiceResourceResolver(any())).thenReturn(resolver);

        registration = new InstanceRegistrationImpl();
        set("settings", settings);
        set("resolverFactory", factory);
        set("deployment", deployment);
        set("scheduler", scheduler);
        set("slingSettings", slingSettings);
    }

    @Test
    void activationRegistersAndSchedulesTheRepeat() throws Exception {
        stubExistingInstance();
        ScheduleOptions options = mock(ScheduleOptions.class);
        when(options.name(InstanceRegistration.JOB_NAME)).thenReturn(options);
        when(options.canRunConcurrently(false)).thenReturn(options);
        when(scheduler.NOW(-1, 900)).thenReturn(options);
        when(scheduler.schedule(eq(registration), eq(options))).thenReturn(true);

        registration.activate();

        verify(resolver).commit();
        verify(scheduler).schedule(eq(registration), eq(options));
    }

    @Test
    void aSchedulerThatRefusesDoesNotStopTheRegistration() throws Exception {
        stubExistingInstance();
        when(scheduler.NOW(-1, 900)).thenThrow(new IllegalStateException("scheduler gone"));

        registration.activate();

        verify(resolver).commit();
    }

    @Test
    void deactivationUnschedulesAndSwallowsAFailure() {
        registration.deactivate();
        verify(scheduler).unschedule(InstanceRegistration.JOB_NAME);

        doThrow(new IllegalStateException("gone")).when(scheduler).unschedule(anyString());
        registration.deactivate();
    }

    @Test
    void runRegistersTheInstanceAgain() throws Exception {
        stubExistingInstance();

        registration.run();

        verify(resolver).commit();
    }

    @Test
    void theRecordCarriesTheVersionTierAndTimestamp() throws Exception {
        Resource instance = stubExistingInstance();

        registration.run();

        ModifiableValueMap values = instance.adaptTo(ModifiableValueMap.class);
        ArgumentCaptor<Object> version = ArgumentCaptor.forClass(Object.class);
        verify(values).put(eq("version"), version.capture());
        assertEquals("unknown", version.getValue(),
                "outside OSGi the bundle version cannot be read, and the record says so");
        verify(values).put(eq("tier"), eq("author"));
        verify(values).put(eq("lastSeen"), any(Long.class));
    }

    @Test
    void aMissingInstanceRootIsCreatedUnderTheConsoleVarFolder() throws Exception {
        Resource var = mock(Resource.class);
        Resource instances = mock(Resource.class);
        Resource instance = mock(Resource.class);
        when(resolver.getResource(ReadinessService.INSTANCES_PATH)).thenReturn(null);
        when(resolver.getResource("/var/aem-job-manager")).thenReturn(var);
        when(resolver.create(eq(var), eq("instances"), any())).thenReturn(instances);
        when(instances.getChild("instance-1")).thenReturn(instance);
        when(instance.adaptTo(ModifiableValueMap.class)).thenReturn(mock(ModifiableValueMap.class));

        registration.run();

        verify(resolver).create(eq(var), eq("instances"), any());
        verify(resolver).commit();
    }

    @Test
    void aMissingInstanceNodeIsCreatedUnderTheRoot() throws Exception {
        Resource root = mock(Resource.class);
        Resource instance = mock(Resource.class);
        when(resolver.getResource(ReadinessService.INSTANCES_PATH)).thenReturn(root);
        when(root.getChild("instance-1")).thenReturn(null);
        when(resolver.create(eq(root), eq("instance-1"), any())).thenReturn(instance);
        when(instance.adaptTo(ModifiableValueMap.class)).thenReturn(mock(ModifiableValueMap.class));

        registration.run();

        verify(resolver).create(eq(root), eq("instance-1"), any());
    }

    @Test
    void aRegistryEntryWithNoHeartbeatForAMonthIsEvicted() throws Exception {
        Resource root = mock(Resource.class);
        Resource mine = mock(Resource.class);
        Resource dead = mock(Resource.class);
        Resource recent = mock(Resource.class);
        org.apache.sling.api.resource.ValueMap deadValues =
                mock(org.apache.sling.api.resource.ValueMap.class);
        org.apache.sling.api.resource.ValueMap recentValues =
                mock(org.apache.sling.api.resource.ValueMap.class);
        when(resolver.getResource(ReadinessService.INSTANCES_PATH)).thenReturn(root);
        when(root.getChild("instance-1")).thenReturn(mine);
        when(mine.adaptTo(ModifiableValueMap.class)).thenReturn(mock(ModifiableValueMap.class));
        when(mine.getName()).thenReturn("instance-1");
        when(dead.getName()).thenReturn("dead-pod");
        when(dead.getValueMap()).thenReturn(deadValues);
        when(deadValues.get("lastSeen", Long.class)).thenReturn(1L);
        when(recent.getName()).thenReturn("recent-pod");
        when(recent.getValueMap()).thenReturn(recentValues);
        when(recentValues.get("lastSeen", Long.class)).thenReturn(System.currentTimeMillis());
        when(root.getChildren()).thenReturn(java.util.List.of(mine, dead, recent));

        registration.run();

        verify(resolver).delete(dead);
        verify(resolver, never()).delete(recent);
        verify(resolver, never()).delete(mine);
    }

    @Test
    void afreshInstallWithNoVarPathIsSilentlySkipped() throws Exception {
        when(resolver.getResource(ReadinessService.INSTANCES_PATH)).thenReturn(null);
        when(resolver.getResource("/var/aem-job-manager")).thenReturn(null);

        registration.run();

        verify(resolver, never()).commit();
    }

    @Test
    void anUnmodifiableInstanceNodeWritesNothing() throws Exception {
        Resource root = mock(Resource.class);
        Resource instance = mock(Resource.class);
        when(resolver.getResource(ReadinessService.INSTANCES_PATH)).thenReturn(root);
        when(root.getChild("instance-1")).thenReturn(instance);
        when(instance.adaptTo(ModifiableValueMap.class)).thenReturn(null);

        registration.run();

        verify(resolver, never()).commit();
    }

    @Test
    void aCommitFailureIsExpectedAndSwallowed() throws Exception {
        stubExistingInstance();
        doThrow(new PersistenceException("denied")).when(resolver).commit();

        registration.run();

        verify(resolver).commit();
    }

    @Test
    void aMissingResolverOrSlingIdStopsTheRegistration() throws Exception {
        when(factory.getServiceResourceResolver(any())).thenReturn(null);
        registration.run();
        verify(resolver, never()).commit();

        when(slingSettings.getSlingId()).thenReturn("  ");
        registration.run();
        verify(resolver, never()).commit();
    }

    @Test
    void anUnreadableSlingSettingsFallsBackToTheFrameworkProperty() throws Exception {
        when(slingSettings.getSlingId()).thenThrow(new IllegalStateException("settings gone"));

        registration.run();

        verify(resolver, never()).commit();
    }

    // --- fixtures -------------------------------------------------------------------------------

    private Resource stubExistingInstance() {
        Resource root = mock(Resource.class);
        Resource instance = mock(Resource.class);
        when(resolver.getResource(ReadinessService.INSTANCES_PATH)).thenReturn(root);
        when(root.getChild("instance-1")).thenReturn(instance);
        when(instance.adaptTo(ModifiableValueMap.class)).thenReturn(mock(ModifiableValueMap.class));
        return instance;
    }

    private void set(String field, Object value) throws Exception {
        Field declared = InstanceRegistrationImpl.class.getDeclaredField(field);
        declared.setAccessible(true);
        declared.set(registration, value);
    }
}

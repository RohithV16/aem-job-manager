package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.wcm.testing.mock.aem.junit5.AemContext;
import io.wcm.testing.mock.aem.junit5.AemContextExtension;
import org.apache.sling.api.resource.LoginException;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.AdditionalAnswers;

import java.lang.reflect.Field;
import java.util.Date;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * T8.1: the heartbeat registry as a set of live instance ids.
 *
 * <p>The distinction the whole orphan feature rests on: a <em>missing</em> registry is {@code null}
 * ("unknown, flag nothing"), an <em>empty</em> registry is an empty set ("nothing is alive"). A test
 * that only covered the happy path would let those two collapse into one and paint every active job
 * as orphaned on the first bad read.</p>
 */
@ExtendWith(AemContextExtension.class)
class ReadinessServiceInstancesTest {

    private static final long WINDOW = ReadinessService.ORPHAN_WINDOW_MS;

    private final AemContext context = new AemContext();

    private ReadinessServiceImpl service;

    @BeforeEach
    void setUp() {
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.readSubservice()).thenReturn("read");
        service = new ReadinessServiceImpl();
        set(service, "settings", settings);
        set(service, "resolverFactory", factory(context.resourceResolver()));
    }

    private static void instance(AemContext context, String slingId, Object lastSeen) {
        context.create().resource(ReadinessService.INSTANCES_PATH + "/" + slingId,
                "jcr:primaryType", "nt:unstructured",
                "version", "1.0.0",
                "lastSeen", lastSeen);
    }

    @Test
    void onlyFreshHeartbeatsAreReported() {
        context.create().resource("/var", "jcr:primaryType", "sling:Folder");
        context.create().resource("/var/aem-job-manager", "jcr:primaryType", "sling:Folder");
        context.create().resource(ReadinessService.INSTANCES_PATH, "jcr:primaryType", "sling:Folder");
        long now = System.currentTimeMillis();
        instance(context, "live-1", now - 60_000L);
        instance(context, "stale-1", now - 2 * WINDOW);

        Set<String> active = service.activeInstances(WINDOW);

        assertEquals(Set.of("live-1"), active);
    }

    @Test
    void anEmptyRegistryIsAnAnswerNotAnUnknown() {
        context.create().resource("/var", "jcr:primaryType", "sling:Folder");
        context.create().resource("/var/aem-job-manager", "jcr:primaryType", "sling:Folder");
        context.create().resource(ReadinessService.INSTANCES_PATH, "jcr:primaryType", "sling:Folder");

        Set<String> active = service.activeInstances(WINDOW);

        assertEquals(Set.of(), active, "a readable registry with nothing in it is not 'unknown'");
    }

    @Test
    void aMissingRegistryIsUnknown() {
        // /var/aem-job-manager/instances does not exist on a fresh install.
        assertNull(service.activeInstances(WINDOW),
                "no registry means no snapshot, so no job may be flagged from it");
    }

    @Test
    void aResolverThatCannotBeOpenedIsUnknown() throws Exception {
        set(service, "resolverFactory", failingFactory());

        assertNull(service.activeInstances(WINDOW));
    }

    @Test
    void aHeartbeatWithNoUsableStampIsNotAlive() {
        context.create().resource("/var", "jcr:primaryType", "sling:Folder");
        context.create().resource("/var/aem-job-manager", "jcr:primaryType", "sling:Folder");
        context.create().resource(ReadinessService.INSTANCES_PATH, "jcr:primaryType", "sling:Folder");
        instance(context, "no-stamp", "not a date");
        instance(context, "tracked", new Date(System.currentTimeMillis() - 1_000L));

        assertEquals(Set.of("tracked"), service.activeInstances(WINDOW));
    }

    @Test
    void aHeartbeatOlderThanTheClockIsStale() {
        long now = System.currentTimeMillis();
        assertTrue(ReadinessServiceImpl.seenWithin(now - 60_000L, now, WINDOW));
        assertTrue(ReadinessServiceImpl.seenWithin(new Date(now - 60_000L), now, WINDOW));
        assertTrue(ReadinessServiceImpl.seenWithin(java.util.Calendar.getInstance(), now, WINDOW));
        assertFalse(ReadinessServiceImpl.seenWithin(now - 2 * WINDOW, now, WINDOW));
        assertFalse(ReadinessServiceImpl.seenWithin(null, now, WINDOW));
        assertFalse(ReadinessServiceImpl.seenWithin("yesterday", now, WINDOW));
    }

    private static ResourceResolverFactory factory(ResourceResolver resolver) {
        ResourceResolverFactory factory = mock(ResourceResolverFactory.class);
        try {
            // A delegating wrapper whose close() is a no-op: the test owns the context resolver.
            ResourceResolver wrapper = mock(ResourceResolver.class,
                    AdditionalAnswers.delegatesTo(resolver));
            org.mockito.Mockito.doNothing().when(wrapper).close();
            when(factory.getServiceResourceResolver(any())).thenReturn(wrapper);
        } catch (LoginException exception) {
            throw new IllegalStateException(exception);
        }
        return factory;
    }

    private static ResourceResolverFactory failingFactory() {
        ResourceResolverFactory factory = mock(ResourceResolverFactory.class);
        try {
            when(factory.getServiceResourceResolver(any())).thenThrow(new LoginException("no mapping"));
        } catch (LoginException exception) {
            throw new IllegalStateException(exception);
        }
        return factory;
    }

    private static void set(Object target, String field, Object value) {
        try {
            Field declared = target.getClass().getDeclaredField(field);
            declared.setAccessible(true);
            declared.set(target, value);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException(exception);
        }
    }
}

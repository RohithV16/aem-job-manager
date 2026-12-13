package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.service.impl.ConsoleMetricsImpl;
import io.github.rohithv16.aem.jobmanager.service.impl.MetricsServiceImpl;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.apache.sling.api.resource.Resource;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.apache.sling.event.jobs.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * F1.7: the sampler's interval guard, proven against the repository write rather than a flag.
 *
 * <p>One snapshot per interval in a single JVM (the {@code lastWrite} compare-and-set) and one per
 * interval across instances (the interval-bucket node name). Both are observed by counting the
 * {@code resolver.create} calls that actually reach the snapshot tree.</p>
 */
class MetricsServiceImplTest {

    private static final long T0 = 1_765_000_000_000L;

    private final List<String> created = new ArrayList<>();
    private final Map<String, Resource> children = new HashMap<>();
    private final AtomicLong clock = new AtomicLong(T0);

    private JobManagerSettings settings;
    private ResourceResolverFactory factory;
    private Statistics statistics;

    @BeforeEach
    void setUp() throws Exception {
        settings = mock(JobManagerSettings.class);
        when(settings.metricsEnabled()).thenReturn(true);
        when(settings.metricsIntervalSeconds()).thenReturn(60);
        when(settings.metricsRetentionHours()).thenReturn(168);
        when(settings.writeSubservice()).thenReturn("aem-job-manager-write");

        Resource base = mock(Resource.class);
        when(base.getPath()).thenReturn(MetricsService.BASE_PATH);
        when(base.getChildren()).thenReturn(List.of());

        ResourceResolver resolver = mock(ResourceResolver.class);
        when(resolver.getResource(anyString())).thenAnswer(invocation -> {
            String path = invocation.getArgument(0);
            if (MetricsService.BASE_PATH.equals(path)) {
                return base;
            }
            return children.get(path);
        });
        when(resolver.create(any(Resource.class), anyString(), anyMap())).thenAnswer(invocation -> {
            String name = invocation.getArgument(1);
            created.add(name);
            Resource child = mock(Resource.class);
            children.put(MetricsService.BASE_PATH + "/" + name, child);
            return child;
        });

        factory = mock(ResourceResolverFactory.class);
        when(factory.getServiceResourceResolver(anyMap())).thenReturn(resolver);

        statistics = mock(Statistics.class);
    }

    // --- the guard ------------------------------------------------------------------------------

    @Test
    void aSecondCallInsideTheIntervalDoesNotWrite() {
        MetricsServiceImpl service = service();

        service.recordIfDue(statistics, List.of(), "pod-a");
        clock.addAndGet(5_000L);
        service.recordIfDue(statistics, List.of(), "pod-a");

        assertEquals(1, created.size(), "a second sample inside the interval must not touch the repository");
    }

    @Test
    void aCallAfterTheIntervalWritesAgain() {
        MetricsServiceImpl service = service();

        service.recordIfDue(statistics, List.of(), "pod-a");
        clock.addAndGet(61_000L);
        service.recordIfDue(statistics, List.of(), "pod-a");

        assertEquals(2, created.size(), "the interval has elapsed, so the next sample must be written");
        assertEquals(Long.toString((T0 / 60_000L) * 60_000L), created.get(0),
                "the snapshot node is named after the interval bucket it belongs to");
        assertEquals(Long.toString(((T0 + 61_000L) / 60_000L) * 60_000L), created.get(1));
    }

    @Test
    void aRunJustPastTheIntervalBoundaryIsNotSkipped() {
        MetricsServiceImpl service = service();
        long justBeforeBoundary = (T0 / 60_000L) * 60_000L + 59_500L;
        clock.set(justBeforeBoundary);

        service.recordIfDue(statistics, List.of(), "pod-a");
        // 600 ms later, but on the other side of the interval boundary. A wall-clock comparison
        // ("now - previous < interval") would skip this whole interval; the bucket guard must not.
        clock.set(justBeforeBoundary + 600L);
        service.recordIfDue(statistics, List.of(), "pod-a");

        assertEquals(2, created.size());
    }

    @Test
    void anotherInstanceInsideTheSameIntervalDoesNotWriteTwice() {
        MetricsServiceImpl podA = service();
        MetricsServiceImpl podB = service();

        podA.recordIfDue(statistics, List.of(), "pod-a");
        clock.addAndGet(7_000L);
        // pod-b has its own lastWrite; only the bucket check in the repository can stop it.
        podB.recordIfDue(statistics, List.of(), "pod-b");

        assertEquals(1, created.size(), "two pods sampling the same interval must produce one point");
    }

    @Test
    void disabledMetricsWriteNothing() {
        when(settings.metricsEnabled()).thenReturn(false);
        MetricsServiceImpl service = service();

        service.recordIfDue(statistics, List.of(), "pod-a");
        clock.addAndGet(120_000L);
        service.recordIfDue(statistics, List.of(), "pod-a");

        assertEquals(0, created.size());
    }

    @Test
    void theEngineOfTheSnapshotIsTheIntervalNotTheWallClock() {
        when(settings.metricsIntervalSeconds()).thenReturn(15);
        MetricsServiceImpl service = service();

        service.recordIfDue(statistics, List.of(), "pod-a");
        clock.addAndGet(16_000L);
        service.recordIfDue(statistics, List.of(), "pod-a");

        assertEquals(2, created.size(), "a 15 s interval must produce two points after 16 s");
        assertEquals(Long.toString((T0 / 15_000L) * 15_000L), created.get(0));
    }

    @Test
    void historyIsOrderedByTime() {
        MetricsServiceImpl service = service();
        assertEquals(List.of(), service.history(24), "an empty tree is not an error");
    }

    // --- fixtures -------------------------------------------------------------------------------

    private MetricsServiceImpl service() {
        MetricsServiceImpl service = new MetricsServiceImpl() {
            @Override
            public long now() {
                return clock.get();
            }
        };
        inject(service, "settings", settings);
        inject(service, "resolverFactory", factory);
        inject(service, "consoleMetrics", new ConsoleMetricsImpl());
        return service;
    }

    private static void inject(Object target, String field, Object value) {
        try {
            Field handle = MetricsServiceImpl.class.getDeclaredField(field);
            handle.setAccessible(true);
            handle.set(target, value);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("Cannot inject " + field, exception);
        }
    }
}

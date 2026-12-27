package io.github.rohithv16.aem.jobmanager.service.impl;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Set;
import java.util.concurrent.ExecutorService;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JobQueryServiceLifecycleTest {

    @Test
    void activateAndDeactivateManageSharedExecutor() throws Exception {
        JobQueryServiceImpl service = new JobQueryServiceImpl();
        service.activate();
        Field field = JobQueryServiceImpl.class.getDeclaredField("scanExecutor");
        field.setAccessible(true);
        ExecutorService executor = (ExecutorService) field.get(service);
        assertFalse(executor.isShutdown());

        service.deactivate();
        assertTrue(executor.isShutdown());
        assertNull(field.get(service));
    }

    @Test
    void sortedCopyHandlesNullEmptyAndUnsortedSets() throws Exception {
        Method sortedCopy = JobQueryServiceImpl.class.getDeclaredMethod("sortedCopy", Set.class);
        sortedCopy.setAccessible(true);

        assertEquals(Set.of(), sortedCopy.invoke(null, new Object[] { null }));
        assertEquals(Set.of(), sortedCopy.invoke(null, Set.of()));
        assertEquals(Set.of("a", "b", "c"), sortedCopy.invoke(null, Set.of("c", "a", "b")));
    }

    @Test
    void facetCachedRecordStoresTimestampAndCounts() throws Exception {
        Class<?> recordType = Class.forName(
                JobQueryServiceImpl.class.getName() + "$FacetCached");
        var ctor = recordType.getDeclaredConstructor(long.class, java.util.Map.class);
        ctor.setAccessible(true);
        Object cached = ctor.newInstance(123L, java.util.Map.of("failed", 2));
        var at = recordType.getDeclaredMethod("at");
        var counts = recordType.getDeclaredMethod("counts");
        at.setAccessible(true);
        counts.setAccessible(true);
        assertEquals(123L, at.invoke(cached));
        assertEquals(java.util.Map.of("failed", 2), counts.invoke(cached));
    }

    @Test
    void epochHandlesNullAndPresentCalendars() throws Exception {
        Method epoch = JobQueryServiceImpl.class.getDeclaredMethod("epoch", java.util.Calendar.class);
        epoch.setAccessible(true);

        java.util.Calendar cal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"));
        cal.setTimeInMillis(1_700_000_000_000L);
        assertNull(epoch.invoke(null, new Object[] { null }));
        assertEquals("1700000000000", epoch.invoke(null, cal));
    }

}

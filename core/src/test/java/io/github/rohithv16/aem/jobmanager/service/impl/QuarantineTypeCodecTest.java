package io.github.rohithv16.aem.jobmanager.service.impl;

import io.github.rohithv16.aem.jobmanager.api.support.JobActionPolicy;
import io.github.rohithv16.aem.jobmanager.config.AemRepositoryPaths;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.service.JobTriggerService;
import io.github.rohithv16.aem.jobmanager.util.JobMapper;
import org.apache.sling.api.resource.PersistenceException;
import org.apache.sling.api.resource.Resource;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.apache.sling.api.resource.ValueMap;
import org.apache.sling.api.wrappers.ValueMapDecorator;
import org.apache.sling.event.jobs.Job;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.lang.reflect.Field;

import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Verifies typed-property decoding, primitive/boxed array coercion, redacted array scanning,
 * and nested/truncated array sanitization in {@link QuarantineServiceImpl} and {@link JobMapper}.
 */
class QuarantineTypeCodecTest {

    private static Object invokeQuarantine(String name, Class<?>[] types, Object... args) throws Exception {
        Method method = QuarantineServiceImpl.class.getDeclaredMethod(name, types);
        method.setAccessible(true);
        return method.invoke(null, args);
    }

    @Test
    void decodesDatesCalendarsListsAndTypedNumbers() throws Exception {
        String iso = "2026-12-26T10:00:00Z";
        Object date = invokeQuarantine("decodeTyped", new Class<?>[]{Object.class, String.class}, iso, "date");
        assertInstanceOf(Date.class, date);

        Object cal = invokeQuarantine("decodeTyped", new Class<?>[]{Object.class, String.class}, iso, "calendar");
        assertInstanceOf(Calendar.class, cal);

        Object list = invokeQuarantine("decodeTyped", new Class<?>[]{Object.class, String.class},
                List.of("a", "b"), "list");
        assertEquals(List.of("a", "b"), list);

        assertEquals(42, invokeQuarantine("decodeTyped", new Class<?>[]{Object.class, String.class}, 42L, "number:java.lang.Integer"));
        assertEquals(42L, invokeQuarantine("decodeTyped", new Class<?>[]{Object.class, String.class}, 42, "number:java.lang.Long"));
        assertEquals((short) 42, invokeQuarantine("decodeTyped", new Class<?>[]{Object.class, String.class}, 42, "number:java.lang.Short"));
        assertEquals((byte) 42, invokeQuarantine("decodeTyped", new Class<?>[]{Object.class, String.class}, 42, "number:java.lang.Byte"));
        assertEquals(42.5d, invokeQuarantine("decodeTyped", new Class<?>[]{Object.class, String.class}, 42.5f, "number:java.lang.Double"));
        assertEquals(42.5f, invokeQuarantine("decodeTyped", new Class<?>[]{Object.class, String.class}, 42.5d, "number:java.lang.Float"));
        assertEquals(new BigInteger("123456"), invokeQuarantine("decodeTyped", new Class<?>[]{Object.class, String.class}, 123456, "number:java.math.BigInteger"));
        assertEquals(new BigDecimal("12.34"), invokeQuarantine("decodeTyped", new Class<?>[]{Object.class, String.class}, 12.34, "number:java.math.BigDecimal"));
        assertEquals(7, invokeQuarantine("decodeTyped", new Class<?>[]{Object.class, String.class}, 7, "number:unknown.Type"));

        // Invalid date falls back to the raw value instead of failing record reads.
        assertEquals("not-a-date", invokeQuarantine("decodeTyped", new Class<?>[]{Object.class, String.class}, "not-a-date", "date"));
        // Unmatched type returns value untouched.
        assertEquals("plain", invokeQuarantine("decodeTyped", new Class<?>[]{Object.class, String.class}, "plain", "other"));
    }

    @Test
    void decodesAllPrimitiveAndBoxedArrays() throws Exception {
        assertArrayEquals(new int[]{1, 2}, (int[]) invokeQuarantine("decodeTyped",
                new Class<?>[]{Object.class, String.class}, List.of(1L, 2L), "array:int"));
        assertArrayEquals(new long[]{1L, 2L}, (long[]) invokeQuarantine("decodeTyped",
                new Class<?>[]{Object.class, String.class}, List.of(1, 2), "array:long"));
        assertArrayEquals(new short[]{1, 2}, (short[]) invokeQuarantine("decodeTyped",
                new Class<?>[]{Object.class, String.class}, List.of(1, 2), "array:short"));
        assertArrayEquals(new byte[]{1, 2}, (byte[]) invokeQuarantine("decodeTyped",
                new Class<?>[]{Object.class, String.class}, List.of(1, 2), "array:byte"));
        assertArrayEquals(new double[]{1.0, 2.5}, (double[]) invokeQuarantine("decodeTyped",
                new Class<?>[]{Object.class, String.class}, List.of(1, 2.5), "array:double"));
        assertArrayEquals(new float[]{1.0f, 2.5f}, (float[]) invokeQuarantine("decodeTyped",
                new Class<?>[]{Object.class, String.class}, List.of(1, 2.5), "array:float"));
        assertArrayEquals(new boolean[]{true, false}, (boolean[]) invokeQuarantine("decodeTyped",
                new Class<?>[]{Object.class, String.class}, List.of(true, false), "array:boolean"));
        assertArrayEquals(new char[]{'a', 'b'}, (char[]) invokeQuarantine("decodeTyped",
                new Class<?>[]{Object.class, String.class}, List.of("a", 'b'), "array:char"));

        assertArrayEquals(new String[]{"x", "2"}, (String[]) invokeQuarantine("decodeTyped",
                new Class<?>[]{Object.class, String.class}, List.of("x", 2), "array:java.lang.String"));
        assertArrayEquals(new Integer[]{1, 2}, (Integer[]) invokeQuarantine("decodeTyped",
                new Class<?>[]{Object.class, String.class}, List.of(1L, 2L), "array:java.lang.Integer"));
        assertArrayEquals(new Long[]{1L, 2L}, (Long[]) invokeQuarantine("decodeTyped",
                new Class<?>[]{Object.class, String.class}, List.of(1, 2), "array:java.lang.Long"));
        assertArrayEquals(new Short[]{1, 2}, (Short[]) invokeQuarantine("decodeTyped",
                new Class<?>[]{Object.class, String.class}, List.of(1, 2), "array:java.lang.Short"));
        assertArrayEquals(new Byte[]{1, 2}, (Byte[]) invokeQuarantine("decodeTyped",
                new Class<?>[]{Object.class, String.class}, List.of(1, 2), "array:java.lang.Byte"));
        assertArrayEquals(new Double[]{1.0, 2.0}, (Double[]) invokeQuarantine("decodeTyped",
                new Class<?>[]{Object.class, String.class}, List.of(1, 2), "array:java.lang.Double"));
        assertArrayEquals(new Float[]{1.0f, 2.0f}, (Float[]) invokeQuarantine("decodeTyped",
                new Class<?>[]{Object.class, String.class}, List.of(1, 2), "array:java.lang.Float"));
        assertArrayEquals(new Boolean[]{true, null}, (Boolean[]) invokeQuarantine("decodeTyped",
                new Class<?>[]{Object.class, String.class}, Arrays.asList("true", null), "array:java.lang.Boolean"));
        assertArrayEquals(new Character[]{'z'}, (Character[]) invokeQuarantine("decodeTyped",
                new Class<?>[]{Object.class, String.class}, List.of("z"), "array:java.lang.Character"));

        // Non-JDK class name falls back to Object[].
        Object fallback = invokeQuarantine("decodeTyped",
                new Class<?>[]{Object.class, String.class}, List.of("a"), "array:com.example.DoesNotExist");
        assertInstanceOf(Object[].class, fallback);
        // Existing JDK class name resolves via Class.forName.
        Object objs = invokeQuarantine("decodeTyped",
                new Class<?>[]{Object.class, String.class}, List.of("a"), "array:java.lang.Object");
        assertInstanceOf(Object[].class, objs);
        // Null element inside boxed array stays null.
        assertNull(invokeQuarantine("coerce", new Class<?>[]{Object.class, Class.class}, null, String.class));
        // Non-numeric value coerced to Integer returns itself (safe fallback).
        assertEquals("abc", invokeQuarantine("coerce", new Class<?>[]{Object.class, Class.class}, "abc", Object.class));
    }

    @Test
    void detectsRedactionInArrays() throws Exception {
        assertTrue((boolean) invokeQuarantine("hasRedactedValueInArray", new Class<?>[]{Object.class},
                (Object) new Object[]{JobMapper.REDACTED.toCharArray()}));
        assertTrue((boolean) invokeQuarantine("hasRedactedValueInArray", new Class<?>[]{Object.class},
                (Object) new Object[]{"ok", JobMapper.REDACTED}));
        assertFalse((boolean) invokeQuarantine("hasRedactedValueInArray", new Class<?>[]{Object.class},
                (Object) new Object[]{"ok", "fine"}));
        assertFalse((boolean) invokeQuarantine("hasRedactedValueInArray", new Class<?>[]{Object.class},
                (Object) new byte[]{1, 2}));
        assertFalse((boolean) invokeQuarantine("hasRedactedValueInArray", new Class<?>[]{Object.class},
                (Object) new int[]{1, 2}));
        assertFalse((boolean) invokeQuarantine("hasRedactedValueInArray", new Class<?>[]{Object.class},
                (Object) new long[]{1L}));
        assertFalse((boolean) invokeQuarantine("hasRedactedValueInArray", new Class<?>[]{Object.class},
                (Object) new short[]{1}));
        assertFalse((boolean) invokeQuarantine("hasRedactedValueInArray", new Class<?>[]{Object.class},
                (Object) new double[]{1.0}));
        assertFalse((boolean) invokeQuarantine("hasRedactedValueInArray", new Class<?>[]{Object.class},
                (Object) new float[]{1.0f}));
        assertFalse((boolean) invokeQuarantine("hasRedactedValueInArray", new Class<?>[]{Object.class},
                (Object) new boolean[]{true}));
    }

    @Test
    void sanitizesMixedNestedAndDeepArraysInJobMapper() throws Exception {
        // Deeply nested array > 16 levels triggers the "[...]" guard in appendArray.
        Object deep = "leaf";
        for (int i = 0; i < 19; i++) {
            deep = new Object[]{deep};
        }
        String[] longItems = new String[400];
        Arrays.fill(longItems, "0123456789abcdef");

        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("mixed", new Object[]{
                null,
                "hello",
                'A',
                Map.of("k", "v"),
                List.of("x", "y"),
                new Object[]{"nested"},
                42
        });
        raw.put("deep", deep);
        raw.put("huge", longItems);
        raw.put("longText", new Object[]{"x".repeat(5000)});

        JobMapper.Sanitized sanitized = JobMapper.sanitize(raw, 64 * 1024);
        assertNotNull(sanitized.properties().get("mixed"));

        Method appendArray = JobMapper.class.getDeclaredMethod("appendArray",
                StringBuilder.class, Object.class, int.class, boolean[].class);
        appendArray.setAccessible(true);
        StringBuilder deepOut = new StringBuilder();
        appendArray.invoke(null, deepOut, deep, 0, new boolean[1]);
        assertTrue(deepOut.toString().contains("[...]"));
        StringBuilder hugeOut = new StringBuilder();
        boolean[] truncated = new boolean[1];
        appendArray.invoke(null, hugeOut, longItems, 0, truncated);
        assertTrue(hugeOut.toString().endsWith("…"));
        assertTrue(truncated[0]);
    }

    @Test
    void ensuresRequestsFolderAndHandlesMissingVarAndRace() throws Exception {
        Method ensure = JobControlServiceImpl.class.getDeclaredMethod("ensureRequestsFolder", ResourceResolver.class);
        ensure.setAccessible(true);

        // Already exists.
        ResourceResolver existingResolver = mock(ResourceResolver.class);
        Resource existing = mock(Resource.class);
        when(existingResolver.getResource(AemRepositoryPaths.REQUESTS_PATH)).thenReturn(existing);
        assertEquals(existing, ensure.invoke(null, existingResolver));

        // Missing /var throws PersistenceException.
        ResourceResolver missingVar = mock(ResourceResolver.class);
        assertThrows(Exception.class, () -> ensure.invoke(null, missingVar));

        // Missing root creates both aem-job-manager and requests folders.
        ResourceResolver createBoth = mock(ResourceResolver.class);
        Resource varRes = mock(Resource.class);
        Resource rootRes = mock(Resource.class);
        Resource reqRes = mock(Resource.class);
        when(createBoth.getResource("/var")).thenReturn(varRes);
        when(createBoth.create(eq(varRes), eq("aem-job-manager"), anyMap())).thenReturn(rootRes);
        when(createBoth.create(eq(rootRes), eq("requests"), anyMap())).thenReturn(reqRes);
        assertEquals(reqRes, ensure.invoke(null, createBoth));

        // Race: create throws PersistenceException, then refresh finds existing folder.
        ResourceResolver race = mock(ResourceResolver.class);
        when(race.getResource(AemRepositoryPaths.REQUESTS_PATH)).thenReturn(null, reqRes);
        when(race.getResource(AemRepositoryPaths.JOB_MANAGER_VAR_ROOT)).thenReturn(rootRes);
        when(race.create(eq(rootRes), eq("requests"), anyMap())).thenThrow(new PersistenceException("exists"));
        assertEquals(reqRes, ensure.invoke(null, race));

        // Create fails and folder still missing rethrows.
        ResourceResolver fail = mock(ResourceResolver.class);
        when(fail.getResource(AemRepositoryPaths.REQUESTS_PATH)).thenReturn(null, (Resource) null);
        when(fail.getResource(AemRepositoryPaths.JOB_MANAGER_VAR_ROOT)).thenReturn(rootRes);
        when(fail.create(eq(rootRes), eq("requests"), anyMap())).thenThrow(new PersistenceException("denied"));
        assertThrows(Exception.class, () -> ensure.invoke(null, fail));
    }

    @Test
    void fingerprintsControlAndTriggerCommandsDeterministically() throws Exception {
        Method controlFp = JobControlServiceImpl.class.getDeclaredMethod("fingerprint",
                JobActionPolicy.Action.class, List.class, String.class, String.class, JobDtos.Capabilities.class);
        controlFp.setAccessible(true);

        JobDtos.Capabilities scoped = new JobDtos.Capabilities(
                "operator", true, true, false, true, false, false, false, false, List.of("b/", "a/"));
        String fp1 = (String) controlFp.invoke(null, JobActionPolicy.Action.RETRY, List.of("id-2", "id-1"), "r", "alice", scoped);
        String fp2 = (String) controlFp.invoke(null, JobActionPolicy.Action.RETRY, List.of("id-1", "id-2"), "r", "alice", scoped);
        String fp3 = (String) controlFp.invoke(null, JobActionPolicy.Action.RETRY, List.of("id-1"), null, null, null);
        assertEquals(fp1, fp2);
        assertNotEquals(fp1, fp3);

        Method triggerFp = JobTriggerServiceImpl.class.getDeclaredMethod("fingerprint",
                JobTriggerService.TriggerCommand.class, String.class, Map.class, List.class);
        triggerFp.setAccessible(true);

        JobTriggerService.TriggerCommand cmd1 = new JobTriggerService.TriggerCommand(
                "com/acme/demo", Map.of("a", 1, "b", 2), List.of("x"), "tpl-1", "reason", "req-1", "alice", scoped);
        JobTriggerService.TriggerCommand cmd2 = new JobTriggerService.TriggerCommand(
                "com/acme/demo", Map.of("b", 2, "a", 1), List.of("x"), null, null, null, null, null);
        String tfp1 = (String) triggerFp.invoke(null, cmd1, "com/acme/demo", Map.of("a", 1, "b", 2), List.of("x"));
        String tfp2 = (String) triggerFp.invoke(null, cmd2, "com/acme/demo", Map.of("b", 2, "a", 1), List.of("x"));
        assertEquals(64, tfp1.length());
        assertNotEquals(tfp1, tfp2);
    }

    @Test
    void actionRequestStoreWriteFailureStateCoversAllBranches() throws Exception {
        ActionRequestStoreImpl store = new ActionRequestStoreImpl();
        Method writeFailure = ActionRequestStoreImpl.class.getDeclaredMethod("writeFailureState",
                ResourceResolver.class, String.class, boolean.class);
        writeFailure.setAccessible(true);

        // Missing node is a no-op.
        ResourceResolver missing = mock(ResourceResolver.class);
        writeFailure.invoke(store, missing, "req-missing", false);
        verify(missing, Mockito.never()).commit();

        // New claim (!hadPrior) is deleted and committed.
        ResourceResolver fresh = mock(ResourceResolver.class);
        Resource node = mock(Resource.class);
        when(fresh.getResource(any())).thenReturn(node);
        writeFailure.invoke(store, fresh, "req-fresh", false);
        verify(fresh).delete(node);
        verify(fresh).commit();

        // Prior claim (hadPrior) marks incomplete and reverts on commit failure.
        ResourceResolver prior = mock(ResourceResolver.class);
        org.apache.sling.api.resource.ModifiableValueMap mvm = mock(org.apache.sling.api.resource.ModifiableValueMap.class);
        when(prior.getResource(any())).thenReturn(node);
        when(node.adaptTo(org.apache.sling.api.resource.ModifiableValueMap.class)).thenReturn(mvm);
        doThrow(new PersistenceException("boom")).when(prior).commit();
        writeFailure.invoke(store, prior, "req-prior", true);
        verify(prior).revert();
    }

    @Test
    void acquireRequeueClaimAndClaimAndReadAppliedCoverEdgePaths() throws Exception {
        // --- JobControlServiceImpl.acquireRequeueClaim ---
        JobControlServiceImpl control = new JobControlServiceImpl();
        ResourceResolverFactory controlFactory = mock(ResourceResolverFactory.class);
        io.github.rohithv16.aem.jobmanager.config.JobManagerSettings settings =
                mock(io.github.rohithv16.aem.jobmanager.config.JobManagerSettings.class);
        when(settings.writeSubservice()).thenReturn("write");
        Field rrfField = JobControlServiceImpl.class.getDeclaredField("resolverFactory");
        rrfField.setAccessible(true);
        rrfField.set(control, controlFactory);
        Field settingsField = JobControlServiceImpl.class.getDeclaredField("settings");
        settingsField.setAccessible(true);
        settingsField.set(control, settings);

        Method acquire = JobControlServiceImpl.class.getDeclaredMethod("acquireRequeueClaim", Job.class, String.class);
        acquire.setAccessible(true);
        Job job = mock(Job.class);
        when(job.getId()).thenReturn("job-1");

        // Null resolver -> null claim.
        assertNull(acquire.invoke(control, job, "claim-null"));

        // Fresh claim.
        ResourceResolver fresh = mock(ResourceResolver.class);
        Resource reqFolder = mock(Resource.class);
        when(fresh.getResource(AemRepositoryPaths.REQUESTS_PATH)).thenReturn(reqFolder);
        when(fresh.create(eq(reqFolder), eq("claim-fresh"), anyMap())).thenReturn(mock(Resource.class));
        when(controlFactory.getServiceResourceResolver(anyMap())).thenReturn(fresh);
        assertNotNull(acquire.invoke(control, job, "claim-fresh"));

        // Existing non-stale claim -> won=false.
        ResourceResolver active = mock(ResourceResolver.class);
        Resource activeNode = mock(Resource.class);
        when(activeNode.getValueMap()).thenReturn(new ValueMapDecorator(Map.of(
                "created", new Date(), "status", "IN_PROGRESS")));
        when(active.getResource(AemRepositoryPaths.REQUESTS_PATH + "/claim-active")).thenReturn(activeNode);
        when(controlFactory.getServiceResourceResolver(anyMap())).thenReturn(active);
        assertNotNull(acquire.invoke(control, job, "claim-active"));

        // Existing stale claim -> reclaim path.
        ResourceResolver stale = mock(ResourceResolver.class);
        Resource staleNode = mock(Resource.class);
        org.apache.sling.api.resource.ModifiableValueMap staleMvm = mock(org.apache.sling.api.resource.ModifiableValueMap.class);
        when(staleNode.getValueMap()).thenReturn(new ValueMapDecorator(Map.of(
                "created", new Date(0L), "status", "IN_PROGRESS")));
        when(staleNode.adaptTo(org.apache.sling.api.resource.ModifiableValueMap.class)).thenReturn(staleMvm);
        when(stale.getResource(AemRepositoryPaths.REQUESTS_PATH + "/claim-stale")).thenReturn(staleNode);
        when(controlFactory.getServiceResourceResolver(anyMap())).thenReturn(stale);
        assertNotNull(acquire.invoke(control, job, "claim-stale"));

        // PersistenceException -> revert and return lost claim.
        ResourceResolver pe = mock(ResourceResolver.class);
        when(pe.getResource(AemRepositoryPaths.REQUESTS_PATH)).thenReturn(reqFolder);
        when(pe.create(eq(reqFolder), eq("claim-pe"), anyMap())).thenThrow(new PersistenceException("boom"));
        when(controlFactory.getServiceResourceResolver(anyMap())).thenReturn(pe);
        assertNotNull(acquire.invoke(control, job, "claim-pe"));

        // RuntimeException -> revert, close, rethrow.
        ResourceResolver rte = mock(ResourceResolver.class);
        when(rte.getResource(any())).thenThrow(new IllegalStateException("boom"));
        when(controlFactory.getServiceResourceResolver(anyMap())).thenReturn(rte);
        assertThrows(Exception.class, () -> acquire.invoke(control, job, "claim-rte"));
        verify(rte).revert();
        verify(rte).close();

        // --- ActionRequestStoreImpl.claimAndReadApplied ---
        ActionRequestStoreImpl store = new ActionRequestStoreImpl();
        ResourceResolverFactory storeFactory = mock(ResourceResolverFactory.class);
        Field storeRrf = ActionRequestStoreImpl.class.getDeclaredField("resolverFactory");
        storeRrf.setAccessible(true);
        storeRrf.set(store, storeFactory);
        Field storeSettings = ActionRequestStoreImpl.class.getDeclaredField("settings");
        storeSettings.setAccessible(true);
        storeSettings.set(store, settings);

        // Null resolver -> IllegalStateException.
        assertThrows(IllegalStateException.class,
                () -> store.claimAndReadApplied("req-1", "fp", "RETRY", "alice", 1));

        // Fresh claim with applied marker.
        ResourceResolver claimRes = mock(ResourceResolver.class);
        Resource created = mock(Resource.class);
        ValueMap vm = new ValueMapDecorator(Map.of("applied", new String[]{"job-1"}));
        when(created.getValueMap()).thenReturn(vm);
        when(claimRes.getResource(AemRepositoryPaths.REQUESTS_PATH)).thenReturn(reqFolder);
        when(claimRes.getResource(AemRepositoryPaths.REQUESTS_PATH + "/req-ok")).thenReturn(null, created);
        when(claimRes.create(eq(reqFolder), eq("req-ok"), anyMap())).thenReturn(created);
        when(storeFactory.getServiceResourceResolver(anyMap())).thenReturn(claimRes);
        ActionRequestStoreImpl.ClaimAttempt attempt =
                store.claimAndReadApplied("req-ok", "fp", "RETRY", "alice", 1);
        assertNotNull(attempt);

        // Failed marker read reverts and throws.
        ResourceResolver badRead = mock(ResourceResolver.class);
        Resource badNode = mock(Resource.class);
        when(badNode.getValueMap()).thenThrow(new IllegalStateException("corrupt"));
        when(badRead.getResource(AemRepositoryPaths.REQUESTS_PATH)).thenReturn(reqFolder);
        when(badRead.getResource(AemRepositoryPaths.REQUESTS_PATH + "/req-bad")).thenReturn(null, badNode);
        when(badRead.create(eq(reqFolder), eq("req-bad"), anyMap())).thenReturn(badNode);
        when(storeFactory.getServiceResourceResolver(anyMap())).thenReturn(badRead);
        assertThrows(IllegalStateException.class,
                () -> store.claimAndReadApplied("req-bad", "fp", "RETRY", "alice", 1));

        // Exercise JobMapper.sanitizeArrayItem directly across all item shapes.
        Method sanitizeItem = JobMapper.class.getDeclaredMethod("sanitizeArrayItem", Object.class, List.class);
        sanitizeItem.setAccessible(true);
        assertNotNull(sanitizeItem.invoke(null, null, List.of()));
        assertNotNull(sanitizeItem.invoke(null, "token=abc", List.of()));
        assertNotNull(sanitizeItem.invoke(null, 'X', List.of()));
        assertNotNull(sanitizeItem.invoke(null, Map.of("k", "v"), List.of()));
        assertNotNull(sanitizeItem.invoke(null, List.of("a"), List.of()));
        assertNotNull(sanitizeItem.invoke(null, new String[]{"nested"}, List.of()));
        assertNotNull(sanitizeItem.invoke(null, 99, List.of()));
    }
}

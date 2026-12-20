package io.github.rohithv16.aem.jobmanager.audit;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.service.ConsoleMetrics;
import io.github.rohithv16.aem.jobmanager.service.EnvironmentIdentity;
import io.wcm.testing.mock.aem.junit5.AemContext;
import io.wcm.testing.mock.aem.junit5.AemContextExtension;
import org.apache.sling.api.resource.PersistenceException;
import org.apache.sling.api.resource.Resource;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.AdditionalAnswers;

import java.lang.reflect.Field;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.doReturn;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The audit store's degraded answers. The store is the gate every write waits on, so "unavailable"
 * must be an explicit refusal, not an exception: no resolver, no base node, a purge that fails
 * mid-way and a query that cannot read the store. Every one of them is asserted through the public
 * API.
 */
@ExtendWith(AemContextExtension.class)
@SuppressWarnings("java:S5778")
class AuditServiceImplErrorPathsTest {

    private final AemContext context = new AemContext();

    private AuditServiceImpl service;
    private JobManagerSettings settings;
    private EnvironmentIdentity environment;
    private ResourceResolver realResolver;
    private ResourceResolverFactory factory;

    @BeforeEach
    void setUp() throws Exception {
        settings = mock(JobManagerSettings.class);
        when(settings.auditSubservice()).thenReturn("audit");
        when(settings.retentionSubservice()).thenReturn("retention");
        when(settings.auditRetentionDays()).thenReturn(30);
        when(settings.auditSinks()).thenReturn(Set.of("jcr"));

        environment = mock(EnvironmentIdentity.class);
        when(environment.current()).thenReturn(EnvironmentIdentity.of("Production"));

        context.create().resource("/var", "jcr:primaryType", "sling:Folder");
        context.create().resource("/var/aem-job-manager", "jcr:primaryType", "sling:Folder");
        context.create().resource(AuditService.BASE_PATH, "jcr:primaryType", "sling:Folder");

        realResolver = delegatingResolver();
        factory = mock(ResourceResolverFactory.class);
        when(factory.getServiceResourceResolver(any())).thenReturn(realResolver);

        service = new AuditServiceImpl();
        inject("resolverFactory", factory);
        inject("settings", settings);
        inject("environment", environment);
        inject("metrics", mock(ConsoleMetrics.class));
    }

    // --- no resolver ------------------------------------------------------------------------------

    @Test
    void withoutAServiceResolverEveryEntryPointRefusesInsteadOfThrowing() throws Exception {
        when(factory.getServiceResourceResolver(any()))
                .thenThrow(new IllegalStateException("no service user mapping"));

        assertFalse(service.append(event("STOP")), "no durable row means the write must be refused");
        AuditUnavailableException unavailable =
                assertThrows(AuditUnavailableException.class, () -> service.query(null));
        assertTrue(unavailable.getMessage().contains("unavailable"),
                "an unavailable audit store is fail-closed: " + unavailable.getMessage());
        assertEquals("AUDIT_UNAVAILABLE", AuditUnavailableException.CODE);
        assertThrows(AuditUnavailableException.class, () -> service.count());
        assertThrows(AuditUnavailableException.class,
                () -> service.lastActivity(Set.of("admin"), 7));
        assertThrows(AuditUnavailableException.class, () -> service.purge(30, "admin"));
    }

    @Test
    void aConcurrentBucketCreationIsAdoptedInsteadOfFailingTheAuditWrite() throws Exception {
        ResourceResolver wrapper = mock(ResourceResolver.class, AdditionalAnswers.delegatesTo(realResolver));
        org.mockito.Mockito.doNothing().when(wrapper).close();
        org.mockito.Mockito.doAnswer(invocation -> {
            Resource parent = invocation.getArgument(0);
            String name = invocation.getArgument(1);
            Map<String, Object> props = invocation.getArgument(2);
            Resource created = realResolver.create(parent, name, props);
            if (created != null && created.getPath().contains("/audit/") && !name.contains("-")) {
                // Simulate another request winning the race after we read "missing" but before we
                // committed: the node now exists and the create call reports a conflict.
                throw new PersistenceException("node already exists");
            }
            return created;
        }).when(wrapper).create(any(Resource.class), anyString(), any());
        when(factory.getServiceResourceResolver(any())).thenReturn(wrapper);

        assertTrue(service.append(event("STOP")),
                "losing a bucket-creation race must not refuse the audit write");
    }

    @Test
    void aBlankSubserviceIsNotReplacedByTheBroadBundleUser() throws Exception {
        // The old fallback opened aem-job-manager-service, which holds read/write on every store and
        // undid the four-way split. A blank name is a configuration fault and must fail closed.
        when(settings.auditSubservice()).thenReturn(null);

        assertFalse(service.append(event("STOP")), "no resolver, no record");
        verify(factory, never()).getServiceResourceResolver(any());
    }

    @Test
    void anEnvironmentThatCannotBeReadIsNotAReasonToDropTheRecord() throws Exception {
        when(environment.current()).thenThrow(new IllegalStateException("env is unset"));
        when(factory.getServiceResourceResolver(any()))
                .thenThrow(new IllegalStateException("no service user mapping"));

        assertFalse(service.append(event("STOP")), "the write still fails, but for the real reason");
    }

    @Test
    void anUnconfiguredEnvironmentStampIsNotWrittenIntoTheRow() {
        when(environment.current()).thenReturn(EnvironmentIdentity.of(""));

        assertTrue(service.append(event("STOP")));

        Resource bucket = context.resourceResolver().getResource(bucket(LocalDate.now()));
        assertNotNull(bucket);
        String metadata = null;
        for (Resource child : bucket.getChildren()) {
            if (!child.getName().startsWith("_")) {
                metadata = child.getValueMap().get("metadata", String.class);
            }
        }
        assertTrue(metadata == null || !metadata.contains("environment"),
                "an unconfigured stamp is not a value the row can carry: " + metadata);
    }

    // --- purge ------------------------------------------------------------------------------------

    @Test
    void aPurgeWithNoAuditBaseFailsClosed() {
        Resource base = context.resourceResolver().getResource(AuditService.BASE_PATH);
        try {
            context.resourceResolver().delete(base);
            context.resourceResolver().commit();
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }

        AuditUnavailableException unavailable = assertThrows(AuditUnavailableException.class,
                () -> service.purge(30, "admin"));
        assertTrue(unavailable.getMessage().contains("unavailable"), unavailable.getMessage());
    }

    @Test
    void aDayBucketThatVanishesBetweenCollectionAndDeleteIsSkipped() throws Exception {
        context.create().resource(bucket(2020, 1, 1), "jcr:primaryType", "sling:Folder");
        context.create().resource(bucket(2020, 1, 1) + "/0000000000001-abcd",
                "jcr:primaryType", "nt:unstructured");
        ResourceResolver wrapper = mock(ResourceResolver.class, AdditionalAnswers.delegatesTo(realResolver));
        doReturn(null).when(wrapper).getResource(bucket(2020, 1, 1));
        org.mockito.Mockito.doNothing().when(wrapper).close();
        when(factory.getServiceResourceResolver(any())).thenReturn(wrapper);

        JobDtos.PurgeOutcome outcome = service.purge(30, "admin");

        assertEquals(0, outcome.buckets(), "a bucket that is already gone is not a deletion");
    }

    @Test
    void aPurgeThatCannotDeleteABucketCountsItAsFailed() throws Exception {
        context.create().resource(bucket(2020, 1, 1), "jcr:primaryType", "sling:Folder");
        ResourceResolver wrapper = mock(ResourceResolver.class, AdditionalAnswers.delegatesTo(realResolver));
        doThrow(new PersistenceException("delete refused"))
                .when(wrapper).delete(any(Resource.class));
        org.mockito.Mockito.doNothing().when(wrapper).close();
        when(factory.getServiceResourceResolver(any())).thenReturn(wrapper);

        JobDtos.PurgeOutcome outcome = service.purge(30, "admin");

        assertEquals(0, outcome.buckets());
        assertEquals(1, outcome.failed(), "the bucket that could not be deleted is counted");
    }

    @Test
    void anUnparseableDayNameIsNotTreatedAsAnExpiredBucket() {
        context.create().resource(AuditService.BASE_PATH + "/not-a-year/01/01",
                "jcr:primaryType", "sling:Folder");

        JobDtos.PurgeOutcome outcome = service.purge(30, "admin");

        assertEquals(0, outcome.buckets(), "a malformed name is skipped, not guessed");
        assertNotNull(context.resourceResolver()
                .getResource(AuditService.BASE_PATH + "/not-a-year/01/01"));
    }

    @Test
    void aQueryThatCannotReadTheStoreFailsClosedWith503() throws Exception {
        ResourceResolver broken = mock(ResourceResolver.class);
        when(broken.getResource(org.mockito.ArgumentMatchers.anyString()))
                .thenThrow(new IllegalStateException("repository down"));
        when(factory.getServiceResourceResolver(any())).thenReturn(broken);

        AuditUnavailableException unavailable =
                assertThrows(AuditUnavailableException.class, () -> service.query(null));

        assertTrue(unavailable.getMessage().contains("could not be read"),
                unavailable.getMessage());
        verify(broken).close();
    }

    @Test
    void lastActivityThatCannotReadTheStoreFailsClosed() throws Exception {
        ResourceResolver broken = mock(ResourceResolver.class);
        when(broken.getResource(org.mockito.ArgumentMatchers.anyString()))
                .thenThrow(new IllegalStateException("repository down"));
        when(factory.getServiceResourceResolver(any())).thenReturn(broken);

        assertThrows(AuditUnavailableException.class,
                () -> service.lastActivity(Set.of("admin"), 7));
        verify(broken).close();
    }

    // --- reading rows -----------------------------------------------------------------------------

    @Test
    void aRowWithUnparseableMetadataAndNoTimestampIsStillRead() {
        String today = bucket(LocalDate.now());
        context.create().resource(today, "jcr:primaryType", "sling:Folder");
        context.create().resource(today + "/garbage-name",
                "jcr:primaryType", "nt:unstructured", "action", "STOP", "metadata", "{not json",
                "actor", "admin");

        JobDtos.AuditPage page = service.query(null);

        assertEquals(1, page.total());
        JobDtos.AuditRecord stored = page.records().get(0);
        assertTrue(stored.metadata().isEmpty(), "unreadable metadata is absent, never a parse error");
        assertEquals(0L, stored.created(), "a name with no timestamp is not guessed");
    }

    @Test
    void theStoredRequestIdIsTruncatedToItsColumn() {
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("requestId", "r".repeat(1_500));

        assertTrue(service.append(new AuditEvent("STOP", "admin", "admin", "job-1", "com/acme/import",
                "INTENT", "message", null, null, 0, metadata, System.currentTimeMillis())));

        Resource bucket = context.resourceResolver().getResource(bucket(LocalDate.now()));
        assertNotNull(bucket);
        String stored = null;
        for (Resource child : bucket.getChildren()) {
            if (!child.getName().startsWith("_")) {
                stored = child.getValueMap().get("requestId", String.class);
            }
        }
        assertEquals(1_000, stored.length(), "the column is capped, not unbounded");
    }

    // --- fixtures ---------------------------------------------------------------------------------

    private ResourceResolver delegatingResolver() {
        ResourceResolver delegate = context.resourceResolver();
        ResourceResolver wrapper = mock(ResourceResolver.class, AdditionalAnswers.delegatesTo(delegate));
        doReturn("service").when(wrapper).getUserID();
        org.mockito.Mockito.doNothing().when(wrapper).close();
        return wrapper;
    }

    private static String bucket(LocalDate day) {
        return AuditService.BASE_PATH + "/" + day.getYear() + "/"
                + String.format("%02d", day.getMonthValue()) + "/"
                + String.format("%02d", day.getDayOfMonth());
    }

    private static String bucket(int year, int month, int day) {
        return AuditService.BASE_PATH + "/" + year + "/" + String.format("%02d", month) + "/"
                + String.format("%02d", day);
    }

    private static AuditEvent event(String action) {
        return AuditEvent.of(action, "admin", "admin", "job-1", "com/acme/import", "INTENT",
                "Action accepted for execution.");
    }

    private void inject(String field, Object value) throws Exception {
        Field handle = AuditServiceImpl.class.getDeclaredField(field);
        handle.setAccessible(true);
        handle.set(service, value);
    }
}

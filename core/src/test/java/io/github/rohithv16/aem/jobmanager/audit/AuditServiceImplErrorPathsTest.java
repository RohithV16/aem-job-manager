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
import org.apache.sling.api.resource.ModifiableValueMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.AdditionalAnswers;
import org.mockito.ArgumentCaptor;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The audit store's degraded answers. The store is the gate every write waits on, so "unavailable"
 * must be an explicit refusal, not an exception: no resolver, no base node, a chain conflict that
 * never clears, a purge that fails mid-way, a receipt that cannot be written, and a seal that cannot
 * be computed. Every one of them is asserted through the public API.
 */
@ExtendWith(AemContextExtension.class)
class AuditServiceImplErrorPathsTest {

    private final AemContext context = new AemContext();

    private AuditServiceImpl service;
    private JobManagerSettings settings;
    private AuditKeyService keys;
    private EnvironmentIdentity environment;
    private ResourceResolver realResolver;
    private ResourceResolverFactory factory;

    @BeforeEach
    void setUp() throws Exception {
        settings = mock(JobManagerSettings.class);
        when(settings.auditSubservice()).thenReturn("audit");
        when(settings.retentionSubservice()).thenReturn("retention");
        when(settings.serviceSubservice()).thenReturn("service");
        when(settings.auditRetentionDays()).thenReturn(30);
        when(settings.auditSeal()).thenReturn(true);
        when(settings.regionId()).thenReturn("eu");

        keys = mock(AuditKeyService.class);
        when(keys.keyId()).thenReturn("key-1");
        when(keys.production()).thenReturn(true);
        when(keys.key()).thenReturn("0123456789abcdef".getBytes(StandardCharsets.UTF_8));

        environment = mock(EnvironmentIdentity.class);
        when(environment.current()).thenReturn(EnvironmentIdentity.of("prod", "eu", "Production"));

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
        inject("keys", keys);
        inject("metrics", mock(ConsoleMetrics.class));
    }

    // --- no resolver ------------------------------------------------------------------------------

    @Test
    void withoutAServiceResolverEveryEntryPointRefusesInsteadOfThrowing() throws Exception {
        when(factory.getServiceResourceResolver(any()))
                .thenThrow(new IllegalStateException("no service user mapping"));

        assertFalse(service.record(event("STOP")), "no durable row means the write must be refused");
        assertEquals(0, service.query(null).total());
        assertEquals(0, service.count());
        assertNull(service.headHash());
        assertNull(service.seal(LocalDate.now()));
        assertNull(service.sealOf(LocalDate.now()));
        assertNull(service.sealOf(null));
        assertTrue(service.lastActivity(Set.of("admin"), 7).isEmpty());
        assertTrue(service.receipts(10).isEmpty());

        JobDtos.PurgeOutcome purge = service.purge(30, "admin");
        assertEquals(0, purge.buckets());
        assertNull(purge.receiptId());

        JobDtos.AuditVerify verify = service.verify(null, null);
        assertEquals("EMPTY", verify.status());
        assertTrue(verify.notes().stream().anyMatch(note -> note.contains("unavailable")),
                String.valueOf(verify.notes()));
    }

    @Test
    void aSubserviceNameThatIsNotConfiguredFallsBackToTheBundleServiceUser() throws Exception {
        when(settings.auditSubservice()).thenReturn(null);
        when(settings.serviceSubservice()).thenReturn(null);

        service.record(event("STOP"));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        verify(factory, atLeastOnce()).getServiceResourceResolver(captor.capture());
        assertEquals("aem-job-manager-service", captor.getValue().get(ResourceResolverFactory.SUBSERVICE));
    }

    @Test
    void anEnvironmentThatCannotBeReadIsNotAReasonToDropTheRecord() throws Exception {
        when(environment.current()).thenThrow(new IllegalStateException("env is unset"));
        when(factory.getServiceResourceResolver(any()))
                .thenThrow(new IllegalStateException("no service user mapping"));

        assertFalse(service.record(event("STOP")), "the write still fails, but for the real reason");
    }

    @Test
    void anUnconfiguredEnvironmentStampIsNotWrittenIntoTheRow() throws Exception {
        when(environment.current()).thenReturn(EnvironmentIdentity.of("", "", ""));

        assertTrue(service.record(event("STOP")));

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

    // --- chain conflicts --------------------------------------------------------------------------

    @Test
    void aChainConflictIsRetriedAndSucceedsOnTheSecondAttempt() throws Exception {
        ResourceResolver resolver = conflictThenSuccess();
        when(factory.getServiceResourceResolver(any())).thenReturn(resolver);

        assertTrue(service.record(event("STOP")));

        verify(resolver, org.mockito.Mockito.times(2)).commit();
        verify(resolver, org.mockito.Mockito.times(1)).revert();
    }

    @Test
    void aChainThatKeepsConflictingRefusesTheWriteAfterTheRetryBudget() throws Exception {
        ResourceResolver resolver = alwaysConflicting();
        when(factory.getServiceResourceResolver(any())).thenReturn(resolver);

        assertFalse(service.record(event("STOP")),
                "a fork in the chain is worse than a refused write");

        verify(resolver, org.mockito.Mockito.times(3)).commit();
        verify(resolver, org.mockito.Mockito.times(3)).revert();
    }

    // --- purge ------------------------------------------------------------------------------------

    @Test
    void aPurgeWithNoAuditBaseIsAZeroOutcome() {
        Resource base = context.resourceResolver().getResource(AuditService.BASE_PATH);
        try {
            context.resourceResolver().delete(base);
            context.resourceResolver().commit();
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }

        JobDtos.PurgeOutcome outcome = service.purge(30, "admin");

        assertEquals(0, outcome.buckets());
        assertEquals(0, outcome.records());
        assertNull(outcome.receiptId());
    }

    @Test
    void aDayBucketThatVanishesBetweenCollectionAndDeleteIsSkipped() throws Exception {
        context.create().resource(bucket(2020, 1, 1), "jcr:primaryType", "sling:Folder");
        context.create().resource(bucket(2020, 1, 1) + "/0000000000001-000000-abcd",
                "jcr:primaryType", "nt:unstructured", "recordHash", "abc");
        ResourceResolver wrapper = mock(ResourceResolver.class, AdditionalAnswers.delegatesTo(realResolver));
        org.mockito.Mockito.doReturn(null).when(wrapper).getResource(bucket(2020, 1, 1));
        org.mockito.Mockito.doNothing().when(wrapper).close();
        when(factory.getServiceResourceResolver(any())).thenReturn(wrapper);

        JobDtos.PurgeOutcome outcome = service.purge(30, "admin");

        assertEquals(0, outcome.buckets(), "a bucket that is already gone is not a deletion");
        assertNotNull(outcome.receiptId(), "the purge still leaves its receipt");
    }

    @Test
    void aPurgeThatFailsWhileDeletingIsRevertedAndReportsNothingRemoved() throws Exception {
        context.create().resource(bucket(2020, 1, 1), "jcr:primaryType", "sling:Folder");
        ResourceResolver wrapper = mock(ResourceResolver.class, AdditionalAnswers.delegatesTo(realResolver));
        org.mockito.Mockito.doThrow(new PersistenceException("delete refused"))
                .when(wrapper).delete(any(Resource.class));
        org.mockito.Mockito.doNothing().when(wrapper).close();
        when(factory.getServiceResourceResolver(any())).thenReturn(wrapper);

        JobDtos.PurgeOutcome outcome = service.purge(30, "admin");

        assertEquals(0, outcome.buckets());
        verify(wrapper).revert();
        assertNull(outcome.receiptId(), "no deletion, no receipt");
    }

    @Test
    void aReceiptThatCannotBeWrittenLeavesThePurgeWithoutAReceipt() throws Exception {
        context.create().resource(bucket(2020, 1, 1), "jcr:primaryType", "sling:Folder");
        ResourceResolver failing = mock(ResourceResolver.class, AdditionalAnswers.delegatesTo(realResolver));
        org.mockito.Mockito.doThrow(new PersistenceException("commit refused")).when(failing).commit();
        org.mockito.Mockito.doNothing().when(failing).close();
        ResourceResolver good = delegatingResolver();
        when(factory.getServiceResourceResolver(any())).thenReturn(good, good, failing);

        JobDtos.PurgeOutcome outcome = service.purge(30, "admin");

        assertEquals(1, outcome.buckets(), "the deletion itself succeeded");
        assertNull(outcome.receiptId(), "an unrecorded purge is reported as unrecorded");
        assertFalse(outcome.receiptWritten());
        verify(failing).revert();
    }

    @Test
    void anUnparseableDayNameIsNotTreatedAsAnExpiredBucket() throws Exception {
        context.create().resource(AuditService.BASE_PATH + "/not-a-year/01/01",
                "jcr:primaryType", "sling:Folder");

        JobDtos.PurgeOutcome outcome = service.purge(30, "admin");

        assertEquals(0, outcome.buckets(), "a malformed name is skipped, not guessed");
        assertTrue(context.resourceResolver()
                .getResource(AuditService.BASE_PATH + "/not-a-year/01/01") != null);
    }

    // --- receipts ---------------------------------------------------------------------------------

    @Test
    void receiptsOnAStoreWithNoReceiptNodeIsEmpty() {
        assertTrue(service.receipts(10).isEmpty());
    }

    @Test
    void aPurgeWritesAReceiptThatTheReceiptListCanReadBack() throws Exception {
        context.create().resource(bucket(2020, 1, 1), "jcr:primaryType", "sling:Folder");
        context.create().resource(bucket(2020, 1, 1) + "/0000000000001-000000-abcd",
                "jcr:primaryType", "nt:unstructured");

        JobDtos.PurgeOutcome outcome = service.purge(30, "admin");

        assertEquals(1, outcome.buckets());
        List<JobDtos.PurgeReceipt> receipts = service.receipts(10);
        assertEquals(1, receipts.size());
        JobDtos.PurgeReceipt receipt = receipts.get(0);
        assertEquals("admin", receipt.actor());
        assertEquals(1, receipt.buckets());
        assertEquals(1L, receipt.records(), "the bucket's record node was counted");
        assertNotNull(receipt.receiptHash());
        assertEquals(LocalDate.now().minusDays(30).toString(), receipt.requestedFrom(),
                "requestedFrom is the retention boundary the purge used");
        assertEquals(1, service.receipts(0).size(), "no limit means every receipt");
    }

    @Test
    void aReceiptLimitTrimsTheNewestFirst() throws Exception {
        writeReceipt("2026010100000000-aaaa1111");
        writeReceipt("2026010200000000-bbbb2222");

        List<JobDtos.PurgeReceipt> receipts = service.receipts(1);

        assertEquals(1, receipts.size());
        assertEquals("2026010200000000-bbbb2222", receipts.get(0).id());
    }

    // --- seal -------------------------------------------------------------------------------------

    @Test
    void sealingADayThatHasNoBucketOrNoChainedRowReturnsNull() {
        assertNull(service.seal(LocalDate.of(2019, 1, 1)), "no bucket, no seal");
        assertNull(service.seal(null), "no day, no seal");

        context.create().resource(bucket(2020, 1, 1), "jcr:primaryType", "sling:Folder");
        context.create().resource(bucket(2020, 1, 1) + "/_chain", "jcr:primaryType", "nt:unstructured",
                "head", "abc", "count", 1L);

        assertNull(service.seal(LocalDate.of(2020, 1, 1)), "no chained rows, nothing to seal");
    }

    @Test
    void sealingWithoutAKeyRefusesAndSaysSo() {
        writeChainedRecord(LocalDate.of(2020, 1, 1), "abc");
        when(keys.key()).thenReturn(null);

        assertNull(service.seal(LocalDate.of(2020, 1, 1)),
                "a seal that cannot be computed must not be written");
    }

    @Test
    void sealingIsIdempotentForAnUnchangedBucket() {
        writeChainedRecord(LocalDate.of(2020, 1, 1), "abc");

        AuditChain.Seal first = service.seal(LocalDate.of(2020, 1, 1));
        AuditChain.Seal second = service.seal(LocalDate.of(2020, 1, 1));

        assertNotNull(first);
        assertEquals(first.hmac(), second.hmac(), "a second seal of the same head is the same seal");
        assertEquals(first.count(), second.count());
    }

    @Test
    void aSealOnADayWithoutASealNodeIsNullAndABlankHmacIsNotASeal() {
        assertNull(service.sealOf(LocalDate.of(2019, 1, 1)));

        context.create().resource(bucket(2020, 1, 1), "jcr:primaryType", "sling:Folder");
        context.create().resource(bucket(2020, 1, 1) + "/sealed", "jcr:primaryType", "nt:unstructured",
                "hmac", "   ");

        assertNull(service.sealOf(LocalDate.of(2020, 1, 1)),
                "a blank hmac is not a seal an auditor can check");
    }

    @Test
    void aSealNodeThatCannotBeUpdatedIsLeftAlone() throws Exception {
        Resource bucket = mock(Resource.class);
        Resource chain = mock(Resource.class);
        Resource sealNode = mock(Resource.class);
        Resource record = mock(Resource.class);
        org.apache.sling.api.resource.ValueMap recordValues =
                new org.apache.sling.api.wrappers.ValueMapDecorator(new LinkedHashMap<>(
                        Map.of("recordHash", "abc", "created", new Date(),
                                "action", "STOP", "actor", "admin")));
        when(record.getValueMap()).thenReturn(recordValues);
        when(record.getName()).thenReturn("0000000000001-000000-abcd");
        when(bucket.getChild("_chain")).thenReturn(chain);
        when(bucket.getChild("sealed")).thenReturn(sealNode);
        when(bucket.getChildren()).thenReturn(List.of(record));
        when(bucket.getPath()).thenReturn(bucket(LocalDate.of(2020, 1, 1)));
        when(sealNode.adaptTo(ModifiableValueMap.class)).thenReturn(null);
        when(sealNode.getValueMap()).thenReturn(
                new org.apache.sling.api.wrappers.ValueMapDecorator(new LinkedHashMap<>(Map.of())));
        ResourceResolver resolver = mock(ResourceResolver.class);
        when(resolver.getResource(bucket(LocalDate.of(2020, 1, 1)))).thenReturn(bucket);
        when(factory.getServiceResourceResolver(any())).thenReturn(resolver);

        assertNull(service.seal(LocalDate.of(2020, 1, 1)),
                "an unmodifiable seal node is not overwritten by a create");
    }

    @Test
    void aSealWhoseCommitFailsIsReverted() throws Exception {
        writeChainedRecord(LocalDate.of(2020, 1, 1), "abc");
        ResourceResolver failing = mock(ResourceResolver.class, AdditionalAnswers.delegatesTo(realResolver));
        org.mockito.Mockito.doThrow(new PersistenceException("commit refused")).when(failing).commit();
        org.mockito.Mockito.doNothing().when(failing).close();
        when(factory.getServiceResourceResolver(any())).thenReturn(failing);

        assertNull(service.seal(LocalDate.of(2020, 1, 1)));
        verify(failing).revert();
    }

    @Test
    void aQueryThatCannotReadTheStoreReturnsAnEmptyPage() throws Exception {
        ResourceResolver broken = mock(ResourceResolver.class);
        when(broken.getResource(anyString())).thenThrow(new IllegalStateException("repository down"));
        when(factory.getServiceResourceResolver(any())).thenReturn(broken);

        JobDtos.AuditPage page = service.query(null);

        assertEquals(0, page.total());
        assertTrue(page.records().isEmpty());
        verify(broken).close();
    }

    @Test
    void aPurgeWhoseReceiptResolverIsUnavailableStillReportsTheDeletion() throws Exception {
        context.create().resource(bucket(2020, 1, 1), "jcr:primaryType", "sling:Folder");
        ResourceResolver good = delegatingResolver();
        when(factory.getServiceResourceResolver(any())).thenReturn(good, good, null);

        JobDtos.PurgeOutcome outcome = service.purge(30, "admin");

        assertEquals(1, outcome.buckets());
        assertNull(outcome.receiptId(), "no resolver, no receipt");
        assertFalse(outcome.receiptWritten());
    }

    @Test
    void aReceiptTreeThatCannotBeWalkedYieldsAnEmptyList() throws Exception {
        Resource receipts = mock(Resource.class);
        when(receipts.getChildren()).thenThrow(new IllegalStateException("corrupt receipt tree"));
        ResourceResolver resolver = mock(ResourceResolver.class);
        when(resolver.getResource(AuditService.RECEIPT_PATH)).thenReturn(receipts);
        when(factory.getServiceResourceResolver(any())).thenReturn(resolver);

        assertTrue(service.receipts(10).isEmpty());
        verify(resolver).close();
    }

    // --- verify -----------------------------------------------------------------------------------

    @Test
    void aReversedRangeIsSwappedAndReportedInOrder() {
        JobDtos.AuditVerify verify = service.verify(LocalDate.of(2026, 1, 10), LocalDate.of(2026, 1, 1));

        assertEquals("2026-01-01", verify.from());
        assertEquals("2026-01-10", verify.to());
        assertEquals("EMPTY", verify.status());
    }

    @Test
    void aBucketOfLegacyRowsIsUNCHAINED_ONLYNotBroken() {
        context.create().resource(bucket(2020, 1, 1), "jcr:primaryType", "sling:Folder");
        context.create().resource(bucket(2020, 1, 1) + "/0000000000001-000000-abcd",
                "jcr:primaryType", "nt:unstructured", "action", "STOP", "actor", "admin");

        JobDtos.AuditVerify verify = service.verify(LocalDate.of(2020, 1, 1), LocalDate.of(2020, 1, 1));

        assertEquals("UNCHAINED_ONLY", verify.status());
        assertEquals(1, verify.unchained());
        assertEquals(0, verify.chained());
        assertNull(verify.firstBreakDay());
    }

    @Test
    void aSealedBucketWithoutAKeyIsUNVERIFIABLE() {
        assertTrue(service.record(event("STOP")));
        String day = LocalDate.now().toString();
        context.create().resource(bucket(LocalDate.now()) + "/sealed",
                "jcr:primaryType", "nt:unstructured", "day", day, "count", 1L,
                "head", "whatever", "hmac", "not-checkable");
        when(keys.key()).thenReturn(null);

        JobDtos.AuditVerify verify = service.verify(LocalDate.now(), LocalDate.now());

        assertEquals("UNVERIFIABLE", verify.status(),
                "a seal this build cannot check is never reported as OK");
    }

    @Test
    void aVerificationThatCannotReadAStoreStopsEarlyWithANote() throws Exception {
        ResourceResolver broken = mock(ResourceResolver.class);
        when(broken.getResource(anyString())).thenThrow(new IllegalStateException("repository down"));
        when(factory.getServiceResourceResolver(any())).thenReturn(broken);

        JobDtos.AuditVerify verify = service.verify(LocalDate.of(2020, 1, 1), LocalDate.of(2020, 1, 2));

        assertTrue(verify.notes().stream()
                        .anyMatch(note -> note.contains("Verification stopped early")),
                String.valueOf(verify.notes()));
        verify(broken).close();
    }

    // --- reading rows -----------------------------------------------------------------------------

    @Test
    void aRowWithUnparseableMetadataAndNoTimestampIsStillRead() throws Exception {
        String today = bucket(LocalDate.now());
        context.create().resource(today, "jcr:primaryType", "sling:Folder");
        context.create().resource(today + "/garbage-name",
                "jcr:primaryType", "nt:unstructured", "action", "STOP", "metadata", "{not json",
                "actor", "admin");

        JobDtos.AuditPage page = service.query(null);

        assertEquals(1, page.total());
        JobDtos.AuditRecord record = page.records().get(0);
        assertTrue(record.metadata().isEmpty(), "unreadable metadata is absent, never a parse error");
        assertEquals(0L, record.created(), "a name with no timestamp is not guessed");
        assertEquals(AuditChain.UNCHAINED, record.chainStatus());
    }

    @Test
    void theStoredRequestIdIsTruncatedToItsColumn() throws Exception {
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("requestId", "r".repeat(1_500));

        assertTrue(service.record(new AuditEvent("STOP", "admin", "admin", "job-1", "com/acme/import",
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
        org.mockito.Mockito.doReturn("service").when(wrapper).getUserID();
        org.mockito.Mockito.doNothing().when(wrapper).close();
        return wrapper;
    }

    private ResourceResolver conflictThenSuccess() throws Exception {
        ResourceResolver resolver = mock(ResourceResolver.class);
        Resource bucket = mock(Resource.class);
        org.apache.sling.api.resource.ValueMap chainValues =
                new org.apache.sling.api.wrappers.ValueMapDecorator(
                        new LinkedHashMap<>(Map.of("head", "", "count", 0L)));
        Resource chain = mock(Resource.class);
        when(chain.getValueMap()).thenReturn(chainValues);
        when(chain.adaptTo(ModifiableValueMap.class)).thenReturn(mock(ModifiableValueMap.class));
        when(bucket.getChild("_chain")).thenReturn(chain);
        when(bucket.getPath()).thenReturn(bucket(LocalDate.now()));
        when(resolver.getResource(anyString())).thenReturn(bucket);
        when(resolver.create(any(), anyString(), anyMap())).thenReturn(mock(Resource.class));
        org.mockito.Mockito.doThrow(new PersistenceException("failed to merge"))
                .doNothing().when(resolver).commit();
        return resolver;
    }

    private ResourceResolver alwaysConflicting() throws Exception {
        ResourceResolver resolver = mock(ResourceResolver.class);
        Resource bucket = mock(Resource.class);
        org.apache.sling.api.resource.ValueMap chainValues =
                new org.apache.sling.api.wrappers.ValueMapDecorator(
                        new LinkedHashMap<>(Map.of("head", "", "count", 0L)));
        Resource chain = mock(Resource.class);
        when(chain.getValueMap()).thenReturn(chainValues);
        when(chain.adaptTo(ModifiableValueMap.class)).thenReturn(mock(ModifiableValueMap.class));
        when(bucket.getChild("_chain")).thenReturn(chain);
        when(bucket.getPath()).thenReturn(bucket(LocalDate.now()));
        when(resolver.getResource(anyString())).thenReturn(bucket);
        when(resolver.create(any(), anyString(), anyMap())).thenReturn(mock(Resource.class));
        org.mockito.Mockito.doThrow(new PersistenceException("OakConstraint conflict"))
                .when(resolver).commit();
        return resolver;
    }

    private void writeChainedRecord(LocalDate day, String hash) {
        context.create().resource(bucket(day), "jcr:primaryType", "sling:Folder");
        context.create().resource(bucket(day) + "/0000000000001-000000-abcd",
                "jcr:primaryType", "nt:unstructured", "recordHash", hash,
                "prevHash", "", "action", "STOP", "actor", "admin", "created", new Date());
    }

    private void writeReceipt(String id) {
        if (context.resourceResolver().getResource(AuditService.RECEIPT_PATH) == null) {
            context.create().resource(AuditService.RECEIPT_PATH, "jcr:primaryType", "sling:Folder");
        }
        context.create().resource(AuditService.RECEIPT_PATH + "/" + id,
                "jcr:primaryType", "nt:unstructured", "requestedFrom", "2026-01-01",
                "buckets", 1L, "records", 2L, "actor", "admin", "blocked", 0L,
                "createdAt", "2026-01-01T00:00:00Z", "receiptHash", "hash-" + id);
    }

    private List<String> dayChildren(LocalDate day) {
        Resource bucket = context.resourceResolver().getResource(bucket(day));
        List<String> names = new java.util.ArrayList<>();
        if (bucket != null) {
            for (Resource child : bucket.getChildren()) {
                names.add(child.getName());
            }
        }
        return names;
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

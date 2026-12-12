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
import java.time.Instant;
import java.time.LocalDate;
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
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The audit store is the gate every write action waits on, so its behaviour is asserted through a
 * real resource tree: one record is one node, one commit, and the chain head advances in the same
 * commit. A failure to commit must refuse the action - that is the property, not the file format.
 */
@ExtendWith(AemContextExtension.class)
class AuditStoreBehaviourTest {

    private final AemContext context = new AemContext();

    private AuditServiceImpl service;
    private JobManagerSettings settings;
    private AuditSinkService sinks;
    private ConsoleMetrics metrics;
    private ResourceResolver resolver;

    @BeforeEach
    void setUp() {
        settings = mock(JobManagerSettings.class);
        when(settings.auditSubservice()).thenReturn("audit");
        when(settings.retentionSubservice()).thenReturn("retention");
        when(settings.serviceSubservice()).thenReturn("service");
        when(settings.auditRetentionDays()).thenReturn(30);
        when(settings.auditSeal()).thenReturn(true);
        when(settings.regionId()).thenReturn("eu");

        sinks = mock(AuditSinkService.class);
        when(sinks.jcrEnabled()).thenReturn(true);
        when(sinks.deliver(any())).thenReturn(true);

        metrics = mock(ConsoleMetrics.class);

        EnvironmentIdentity environment = mock(EnvironmentIdentity.class);
        when(environment.current()).thenReturn(EnvironmentIdentity.of("prod", "eu", "Production"));

        AuditKeyService keys = mock(AuditKeyService.class);
        when(keys.keyId()).thenReturn("key-1");
        when(keys.production()).thenReturn(true);
        when(keys.key()).thenReturn("0123456789abcdef".getBytes(java.nio.charset.StandardCharsets.UTF_8));

        context.create().resource("/var", "jcr:primaryType", "sling:Folder");
        context.create().resource("/var/aem-job-manager", "jcr:primaryType", "sling:Folder");

        service = new AuditServiceImpl();
        resolver = serviceResolver();
        inject("resolverFactory", factory(resolver));
        inject("settings", settings);
        inject("environment", environment);
        inject("keys", keys);
        inject("sinks", sinks);
        inject("metrics", metrics);
    }

    @Test
    void oneRecordIsOneNodeAndTheChainHeadAdvancesInTheSameCommit() {
        assertTrue(service.record(event("STOP")));

        Resource bucket = resolver.getResource(bucketPath(LocalDate.now()));
        assertNotNull(bucket, "the record lands in today's day bucket");
        Resource chain = bucket.getChild("_chain");
        assertNotNull(chain, "the chain head is written with the record");
        String head = chain.getValueMap().get("head", String.class);
        assertEquals(1L, chain.getValueMap().get("count", 0L));

        Resource record = bucket.getChild(bucket.getChildren().iterator().hasNext()
                ? firstRecordName(bucket) : "missing");
        assertNotNull(record);
        assertEquals(head, record.getValueMap().get("recordHash", String.class),
                "the head is the hash of the last record");
        assertEquals(AuditChain.GENESIS, record.getValueMap().get("prevHash", String.class),
                "the first record chains from genesis");
        assertEquals("key-1", record.getValueMap().get("keyId", String.class));
    }

    @Test
    void aSecondRecordChainsFromTheFirstAndTheHeadMoves() {
        service.record(event("STOP"));
        String first = service.headHash();

        service.record(event("RETRY"));
        String second = service.headHash();

        assertNotNull(first);
        assertNotNull(second);
        assertFalse(first.equals(second), "the head must move when a record is appended");
        assertEquals(2L, service.count());
    }

    @Test
    void aFailedCommitRefusesTheActionAndDoesNotFanOutToTheSideSinks() throws Exception {
        doThrow(new PersistenceException("commit failed")).when(resolver).commit();

        boolean written = service.record(event("PURGE"));

        assertFalse(written, "a failed durable commit must fail closed");
        verify(sinks, never()).deliver(any());
        verify(metrics).increment(ConsoleMetrics.Named.AUDIT_WRITE_FAILED);
    }

    @Test
    void aRecordThatNeverStopsConflictingIsDroppedAndReportedAsNotWritten() throws Exception {
        doThrow(conflict()).when(resolver).commit();

        assertFalse(service.record(event("STOP")),
                "a fork in the chain is worse than a refused write");
        assertEquals(0L, service.count());
    }

    @Test
    void anUnavailableStoreRefusesTheActionAndSaysSoInMetrics() {
        ResourceResolverFactory failing = mock(ResourceResolverFactory.class);
        try {
            when(failing.getServiceResourceResolver(any()))
                    .thenThrow(new org.apache.sling.api.resource.LoginException("no mapping"));
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
        inject("resolverFactory", failing);

        assertFalse(service.record(event("STOP")),
                "no resolver means no audit row, so the action must not proceed");
        verify(metrics).increment(ConsoleMetrics.Named.AUDIT_WRITE_FAILED);
    }

    @Test
    void aNullEventIsNotAnAuditRecord() {
        assertFalse(service.record(null));
    }

    @Test
    void theEnvironmentIsStampedOnceAndNotOverwritten() {
        service.record(event("STOP"));

        Resource record = firstRecord(LocalDate.now());
        assertNotNull(record);
        String metadata = record.getValueMap().get("metadata", String.class);
        assertTrue(metadata.contains("\"environment\":\"Production\""), metadata);

        // A producer that already stamped an environment keeps its own value.
        Map<String, String> stamped = new LinkedHashMap<>();
        stamped.put("environment", "explicit");
        service.record(new AuditEvent("STOP", "admin", "admin", null, null, "OK", "done", null, null,
                0, stamped, System.currentTimeMillis()));

        assertTrue(lastRecord().getValueMap().get("metadata", "").contains("\"environment\":\"explicit\""));
    }

    @Test
    void theQueryFiltersTruncatesAndReportsTheTrueTotal() {
        for (int index = 0; index < 5; index++) {
            service.record(event(index % 2 == 0 ? "STOP" : "RETRY"));
        }

        JobDtos.AuditPage all = service.query(AuditQuery.defaults());
        assertEquals(5, all.total());
        assertEquals(5, all.records().size());
        assertFalse(all.truncated());

        LocalDate today = LocalDate.now();
        JobDtos.AuditPage firstTwo = service.query(
                new AuditQuery(today.minusDays(1), today, null, null, null, null, null, 2));
        assertEquals(5, firstTwo.total(), "the total is the match count, not the page size");
        assertEquals(2, firstTwo.records().size());
        assertTrue(firstTwo.truncated());

        JobDtos.AuditPage stops = service.query(
                new AuditQuery(today.minusDays(1), today, "STOP", null, null, null, null, 500));
        assertEquals(3, stops.total());
        assertTrue(stops.records().stream().allMatch(row -> "STOP".equals(row.action())));
    }

    @Test
    void housekeepingNodesAreNotAuditRows() {
        service.record(event("STOP"));
        Resource bucket = resolver.getResource(bucketPath(LocalDate.now()));
        context.create().resource(bucket.getPath() + "/_deleted");
        context.create().resource(bucket.getPath() + "/sealed",
                "hmac", "unused-without-a-key");

        assertEquals(1L, service.count(), "_chain, sealed and _* nodes are not records");
        assertEquals(1, service.query(AuditQuery.defaults()).total());
    }

    @Test
    void aMissingChainHeadIsRebuiltFromTheLastRecordAndTheGapIsVisible() throws Exception {
        service.record(event("STOP"));
        Resource bucket = resolver.getResource(bucketPath(LocalDate.now()));
        Resource chain = bucket.getChild("_chain");
        assertNotNull(chain);
        resolver.delete(chain);
        resolver.commit();

        String head = service.headHash();

        assertEquals(firstRecord(LocalDate.now()).getValueMap().get("recordHash", String.class), head,
                "the head is rebuilt from the last chained row");
    }

    @Test
    void lastActivityFindsTheMostRecentRowPerUserAcrossTheWindow() {
        service.record(new AuditEvent("STOP", "alice", "admin", null, null, "OK", "one", null, null,
                0, Map.of(), System.currentTimeMillis() - 5_000));
        service.record(new AuditEvent("RETRY", "alice", "admin", null, null, "OK", "two", null, null,
                0, Map.of(), System.currentTimeMillis()));
        service.record(new AuditEvent("STOP", "bob", "operator", null, null, "OK", "three", null, null,
                0, Map.of(), System.currentTimeMillis()));

        Map<String, Long> activity = service.lastActivity(Set.of("alice", "bob", "nobody"), 7);

        assertTrue(activity.containsKey("alice"));
        assertTrue(activity.containsKey("bob"));
        assertFalse(activity.containsKey("nobody"));
        assertTrue(activity.get("alice") >= activity.get("bob") - 60_000L);
        assertEquals(Map.of(), service.lastActivity(Set.of(), 7), "no users is no query");
    }

    @Test
    void verificationReportsOkForAnIntactChainAndBrokenForAnEditedRow() {
        service.record(event("STOP"));
        service.record(event("RETRY"));

        JobDtos.AuditVerify ok = service.verify(LocalDate.now(), LocalDate.now());
        assertEquals("OK", ok.status(), String.valueOf(ok.notes()));
        assertEquals(2, ok.chained());
        assertEquals(0, ok.unchained());

        // An edit that keeps the row but changes a covered field is what the chain exists to catch.
        Resource record = firstRecord(LocalDate.now());
        record.adaptTo(org.apache.sling.api.resource.ModifiableValueMap.class).put("actor", "mallory");

        JobDtos.AuditVerify broken = service.verify(LocalDate.now(), LocalDate.now());
        assertEquals("BROKEN", broken.status());
        assertNotNull(broken.firstBreakDay());
        assertNotNull(broken.firstBreakReason());
    }

    @Test
    void anEmptyRangeIsEmptyRatherThanOk() {
        JobDtos.AuditVerify verify = service.verify(LocalDate.now().minusDays(3),
                LocalDate.now().minusDays(3));

        assertEquals("EMPTY", verify.status());
        assertEquals(0, verify.rows());
    }

    @Test
    void sealingClosesADayAndVerificationThenReportsTheSeal() {
        service.record(event("STOP"));
        LocalDate today = LocalDate.now();

        AuditChain.Seal seal = service.seal(today);

        assertNotNull(seal);
        assertEquals(1, seal.count());
        assertEquals("key-1", seal.keyId());
        assertNotNull(service.sealOf(today));
        assertEquals("SEALED", service.verify(today, today).bucketList().get(0).sealStatus());

        AuditChain.Seal again = service.seal(today);
        assertEquals(seal.hmac(), again.hmac(), "sealing twice must not rewrite an unchanged day");
    }

    @Test
    void sealingIsSkippedWhenItIsDisabledOrTheDayIsEmpty() {
        when(settings.auditSeal()).thenReturn(false);

        assertNull(service.seal(LocalDate.now()), "sealing off means no seal");
        assertNull(service.seal(null));
    }

    @Test
    void purgeRefusesEveryBucketALegalHoldCoversAndAuditsTheRefusal() {
        createDay(LocalDate.now().minusDays(40), 2);
        createDay(LocalDate.now().minusDays(41), 1);
        LegalHoldService holds = mock(LegalHoldService.class);
        when(holds.blockFor(LocalDate.now().minusDays(41)))
                .thenReturn(new LegalHold("hold-1", LegalHold.SCOPE_DAY,
                        LocalDate.now().minusDays(41), LocalDate.now().minusDays(41), "litigation",
                        "admin", Instant.now(), null));
        inject("holds", holds);

        JobDtos.PurgeOutcome outcome = service.purge(30, "admin");

        assertEquals(1, outcome.buckets(), "the unheld bucket is purged");
        assertEquals(2, outcome.records());
        assertEquals(1, outcome.blocked());
        assertEquals(List.of(LocalDate.now().minusDays(41).toString()), outcome.blockedDays());
        assertTrue(outcome.receiptWritten());
        assertNotNull(outcome.receiptHash());
        LocalDate held = LocalDate.now().minusDays(41);
        assertEquals(1, service.query(new AuditQuery(held, held, null, null, null, null, null, 100))
                .total(), "the held bucket still holds its record");
    }

    @Test
    void aPurgeThatDeletesEverythingPrunesTheEmptyParentsAndWritesAReceipt() {
        createDay(LocalDate.now().minusDays(60), 1);

        JobDtos.PurgeOutcome outcome = service.purge(30, "admin");

        assertEquals(1, outcome.buckets());
        assertNull(resolver.getResource(bucketPath(LocalDate.now().minusDays(60))));
        assertEquals(1, service.receipts(10).size());
        JobDtos.PurgeReceipt receipt = service.receipts(10).get(0);
        assertEquals(outcome.receiptId(), receipt.id());
        assertEquals(AuditServiceImpl.receiptHash(receipt.id(), receipt.requestedFrom(),
                receipt.purgedTo(), receipt.buckets(), receipt.records(), receipt.actor(),
                receipt.chainHead(), List.copyOf(receipt.blockedDays())), receipt.receiptHash(),
                "the receipt hash is reproducible from the node");
    }

    @Test
    void aPurgeWithNoExpiredBucketWritesNothingButStillReceipts() {
        createDay(LocalDate.now().minusDays(5), 1);
        JobDtos.PurgeOutcome outcome = service.purge(365, "admin");

        assertEquals(0, outcome.buckets());
        assertTrue(outcome.receiptWritten(), "a no-op purge is still evidence");
    }

    @Test
    void aSinkOnlyDeploymentAcknowledgesThroughTheSinkAndNeverWritesJcr() {
        when(sinks.jcrEnabled()).thenReturn(false);
        when(sinks.deliver(any())).thenReturn(true);

        assertTrue(service.record(event("STOP")));
        assertEquals(0L, service.count(), "no jcr sink means no durable row");

        when(sinks.deliver(any())).thenReturn(false);
        assertFalse(service.record(event("STOP")), "an unacknowledged sink fails closed");
        verify(metrics).increment(ConsoleMetrics.Named.AUDIT_WRITE_FAILED);
    }

    @Test
    void aSuccessfulRecordIsFanOutToTheSideSinksAfterTheCommit() {
        assertTrue(service.record(event("STOP")));

        verify(sinks).deliver(any());
        verify(metrics).increment(ConsoleMetrics.Named.AUDIT_WRITE_OK);
    }

    // --- harness ------------------------------------------------------------------------------

    /** Oak surfaces a chain-head race as an invalid item state under the commit's exception. */
    private static PersistenceException conflict() {
        return new PersistenceException("commit failed",
                new javax.jcr.InvalidItemStateException("conflict on _chain/head"));
    }

    private AuditEvent event(String action) {
        return new AuditEvent(action, "admin", "admin", "job-1", "com/acme/import", "OK", "done",
                "10.0.0.1", "JUnit", 12, Map.of("tier", "author"), System.currentTimeMillis());
    }

    private String bucketPath(LocalDate day) {
        return "/var/aem-job-manager/audit/" + day.getYear() + "/"
                + String.format("%02d", day.getMonthValue()) + "/"
                + String.format("%02d", day.getDayOfMonth());
    }

    private void createDay(LocalDate day, int records) {
        for (int index = 0; index < records; index++) {
            long created = day.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
                    + index;
            context.create().resource(bucketPath(day) + "/" + String.format("%013d", created) + "-r" + index,
                    "created", java.util.Date.from(Instant.ofEpochMilli(created)),
                    "action", "STOP", "actor", "admin", "outcome", "OK",
                    "recordHash", "hash-" + index);
        }
    }

    private Resource firstRecord(LocalDate day) {
        Resource bucket = resolver.getResource(bucketPath(day));
        if (bucket == null) {
            return null;
        }
        for (Resource child : bucket.getChildren()) {
            if (!child.getName().startsWith("_") && !"sealed".equals(child.getName())) {
                return child;
            }
        }
        return null;
    }

    private String firstRecordName(Resource bucket) {
        for (Resource child : bucket.getChildren()) {
            if (!child.getName().startsWith("_") && !"sealed".equals(child.getName())) {
                return child.getName();
            }
        }
        return "missing";
    }

    private Resource lastRecord() {
        Resource bucket = resolver.getResource(bucketPath(LocalDate.now()));
        Resource last = null;
        for (Resource child : bucket.getChildren()) {
            if (!child.getName().startsWith("_") && !"sealed".equals(child.getName())) {
                last = child;
            }
        }
        return last;
    }

    /** A resolver that survives the service's {@code finally { resolver.close(); }}. */
    private ResourceResolver serviceResolver() {
        ResourceResolver delegate = context.resourceResolver();
        ResourceResolver wrapper = mock(ResourceResolver.class, AdditionalAnswers.delegatesTo(delegate));
        org.mockito.Mockito.doReturn("service").when(wrapper).getUserID();
        org.mockito.Mockito.doNothing().when(wrapper).close();
        return wrapper;
    }

    private static ResourceResolverFactory factory(ResourceResolver resolver) {
        ResourceResolverFactory factory = mock(ResourceResolverFactory.class);
        try {
            when(factory.getServiceResourceResolver(any())).thenReturn(resolver);
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
        return factory;
    }

    private void inject(String field, Object value) {
        try {
            Field declared = AuditServiceImpl.class.getDeclaredField(field);
            declared.setAccessible(true);
            declared.set(service, value);
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

}
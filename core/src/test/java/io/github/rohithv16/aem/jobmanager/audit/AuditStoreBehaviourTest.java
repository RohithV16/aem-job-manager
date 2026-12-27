package io.github.rohithv16.aem.jobmanager.audit;

import io.github.rohithv16.aem.jobmanager.api.support.AuditRequest;
import io.github.rohithv16.aem.jobmanager.audit.impl.AuditServiceImpl;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.service.EnvironmentIdentity;
import io.wcm.testing.mock.aem.junit5.AemContext;
import io.wcm.testing.mock.aem.junit5.AemContextExtension;
import org.apache.sling.api.SlingHttpServletResponse;
import org.apache.sling.api.resource.ModifiableValueMap;
import org.apache.sling.api.resource.PersistenceException;
import org.apache.sling.api.resource.Resource;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.apache.sling.api.resource.ValueMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.AdditionalAnswers;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Field;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static org.mockito.Mockito.doReturn;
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
 * real resource tree: one record is one node, one commit, with no chain state around it. A failure
 * to commit must refuse the action - that is the property, not the file format.
 */
@ExtendWith(AemContextExtension.class)
class AuditStoreBehaviourTest {

    private final AemContext context = new AemContext();

    private AuditServiceImpl service;
    private JobManagerSettings settings;
    private AuditSinkService sinks;
    private ResourceResolver resolver;

    @BeforeEach
    void setUp() {
        settings = mock(JobManagerSettings.class);
        when(settings.auditSubservice()).thenReturn("audit");
        when(settings.retentionSubservice()).thenReturn("retention");
        when(settings.auditRetentionDays()).thenReturn(30);

        sinks = mock(AuditSinkService.class);
        when(sinks.jcrEnabled()).thenReturn(true);
        when(sinks.deliver(any())).thenReturn(true);

        EnvironmentIdentity environment = mock(EnvironmentIdentity.class);
        when(environment.current()).thenReturn(EnvironmentIdentity.of("Production"));

        context.create().resource("/var", "jcr:primaryType", "sling:Folder");
        context.create().resource("/var/aem-job-manager", "jcr:primaryType", "sling:Folder");

        service = new AuditServiceImpl();
        resolver = serviceResolver();
        inject("resolverFactory", factory(resolver));
        inject("settings", settings);
        inject("environment", environment);
        inject("sinks", sinks);
        inject("writeHealth", new AuditWriteHealth());
    }

    @Test
    void oneRecordIsOneNodeAndTheCommitIsTheWholeWrite() {
        assertTrue(service.append(event("STOP")));

        Resource bucket = resolver.getResource(bucketPath(LocalDate.now()));
        assertNotNull(bucket, "the record lands in today's day bucket");
        assertEquals(1L, service.count(), "exactly one record node, no housekeeping node beside it");
        Resource stored = firstRecord(LocalDate.now());
        assertNotNull(stored);
        ValueMap written = stored.getValueMap();
        assertEquals("STOP", written.get("action", String.class));
        assertEquals("admin", written.get("user", String.class), "new rows store the user key");
        assertFalse(written.containsKey("actor"), "new rows never write the legacy actor key");
    }

    @Test
    void aSecondRecordAppendsBesideTheFirstAndTheCountMoves() {
        service.append(event("STOP"));
        service.append(event("RETRY"));

        assertEquals(2L, service.count());
        assertEquals(2, service.query(AuditQuery.defaults()).total());
    }

    @Test
    void aFailedCommitRefusesTheActionAndDoesNotFanOutToTheSideSinks() throws Exception {
        doThrow(new PersistenceException("commit failed")).when(resolver).commit();

        boolean written = service.append(event("PURGE"));

        assertFalse(written, "a failed durable commit must fail closed");
        verify(sinks, never()).deliver(any());
    }

    @Test
    void anUnavailableStoreRefusesTheAction() {
        ResourceResolverFactory failing = mock(ResourceResolverFactory.class);
        try {
            when(failing.getServiceResourceResolver(any()))
                    .thenThrow(new org.apache.sling.api.resource.LoginException("no mapping"));
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
        inject("resolverFactory", failing);

        assertFalse(service.append(event("STOP")),
                "no resolver means no audit row, so the action must not proceed");
    }

    @Test
    void aNullEventIsNotAnAuditRecord() {
        assertFalse(service.append(null));
    }

    @Test
    void theEnvironmentIsStampedOnceAndNotOverwritten() {
        service.append(event("STOP"));

        Resource stored = firstRecord(LocalDate.now());
        assertNotNull(stored);
        String metadata = stored.getValueMap().get("metadata", String.class);
        assertTrue(metadata.contains("\"environment\":\"Production\""), metadata);

        // A producer that already stamped an environment keeps its own value.
        Map<String, String> stamped = new LinkedHashMap<>();
        stamped.put("environment", "explicit");
        service.append(new AuditEvent("STOP", "admin", "admin", null, null, "OK", "done", null, null,
                0, stamped, System.currentTimeMillis()));

        assertTrue(lastRecord().getValueMap().get("metadata", "").contains("\"environment\":\"explicit\""));
    }

    @Test
    void theQueryFiltersTruncatesAndReportsTheTrueTotal() {
        for (int index = 0; index < 5; index++) {
            service.append(event(index % 2 == 0 ? "STOP" : "RETRY"));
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
    void aPreUpgradeRowWithOnlyMetadataRequestIdStillMatchesTheFilter() throws Exception {
        service.append(new AuditEvent("STOP", "admin", "admin", null, null, "OK", "done", null, null,
                0, Map.of("requestId", "legacy-req"), System.currentTimeMillis()));
        Resource stored = firstRecord(LocalDate.now());
        assertNotNull(stored);
        ModifiableValueMap values = stored.adaptTo(ModifiableValueMap.class);
        assertNotNull(values);
        values.remove("requestId");
        resolver.commit();

        LocalDate today = LocalDate.now();
        JobDtos.AuditPage page = service.query(new AuditQuery(today.minusDays(1), today,
                null, null, null, null, "legacy-req", 50));

        assertEquals(1, page.total());
        assertEquals("legacy-req", page.records().get(0).metadata().get("requestId"));
    }

    @Test
    void aLegacyRowWithOnlyActorIsExposedAsUserAndMatchedByUserFilterAndLastActivity()
            throws Exception {
        long created = System.currentTimeMillis();
        LocalDate today = AuditDates.today();
        context.create().resource(bucketPath(today) + "/" + String.format("%013d-legacy", created),
                "jcr:primaryType", "nt:unstructured",
                "created", new java.util.Date(created),
                "action", "STOP", "actor", "legacy-admin", "role", "admin", "outcome", "OK",
                "message", "legacy row", "metadata", "{\"elevationActor\":\"legacy-admin\"}");

        JobDtos.AuditPage page = service.query(new AuditQuery(today.minusDays(1), today,
                null, "legacy", null, null, null, 50));

        assertEquals(1, page.total());
        JobDtos.AuditRecord record = page.records().get(0);
        assertEquals("legacy-admin", record.user());
        assertEquals("legacy-admin", record.authenticatedAs());
        assertEquals("legacy-admin", record.effectiveUser());
        assertEquals("legacy-admin", record.metadata().get("elevationUser"));
        assertFalse(record.metadata().containsKey("elevationActor"),
                "legacy metadata key must not leak through the API");
        assertEquals(created, service.lastActivity(Set.of("legacy-admin"), 7).get("legacy-admin"));

        SlingHttpServletResponse response = mock(SlingHttpServletResponse.class);
        StringWriter csv = new StringWriter();
        when(response.getWriter()).thenReturn(new PrintWriter(csv));
        AuditRequest.writeCsv(response, page, "Production");

        String line = csv.toString().split("\n")[1];
        assertTrue(line.startsWith(created + ",STOP,legacy-admin,"), line);
    }

    @Test
    void aBlankStoredUserFallsBackToTheLegacyActor() {
        long created = System.currentTimeMillis();
        LocalDate today = AuditDates.today();
        context.create().resource(bucketPath(today) + "/" + String.format("%013d-blankuser", created),
                "jcr:primaryType", "nt:unstructured",
                "created", new java.util.Date(created),
                "action", "STOP", "user", "   ", "actor", "blank-user", "role", "admin",
                "outcome", "OK", "message", "blank user row");

        JobDtos.AuditPage page = service.query(new AuditQuery(today.minusDays(1), today,
                null, "blank-user", null, null, null, 50));

        assertEquals(1, page.total());
        assertEquals("blank-user", page.records().get(0).user());
        assertEquals(created, service.lastActivity(Set.of("blank-user"), 7).get("blank-user"));
    }

    @Test
    void lastActivityFindsTheMostRecentRowPerUserAcrossTheWindow() {
        service.append(new AuditEvent("STOP", "alice", "admin", null, null, "OK", "one", null, null,
                0, Map.of(), System.currentTimeMillis() - 5_000));
        service.append(new AuditEvent("RETRY", "alice", "admin", null, null, "OK", "two", null, null,
                0, Map.of(), System.currentTimeMillis()));
        service.append(new AuditEvent("STOP", "bob", "operator", null, null, "OK", "three", null, null,
                0, Map.of(), System.currentTimeMillis()));

        Map<String, Long> activity = service.lastActivity(Set.of("alice", "bob", "nobody"), 7);

        assertTrue(activity.containsKey("alice"));
        assertTrue(activity.containsKey("bob"));
        assertFalse(activity.containsKey("nobody"));
        assertTrue(activity.get("alice") >= activity.get("bob") - 60_000L);
        assertEquals(Map.of(), service.lastActivity(Set.of(), 7), "no users is no query");
    }

    @Test
    void lastActivityMatchesTheImpersonatorPrefixWhenTheUserItselfContainsAs() {
        long created = System.currentTimeMillis();
        service.append(new AuditEvent("STOP", "a as b as c", "admin", null, null, "OK", "one",
                null, null, 0, Map.of("authenticatedAs", "a as b", "effectiveUser", "c"),
                created));

        Map<String, Long> activity = service.lastActivity(Set.of("a", "a as b", "c"), 7);

        assertEquals(created, activity.get("a"));
        assertEquals(created, activity.get("a as b"));
        assertEquals(created, activity.get("c"));
    }

    @Test
    void lastActivityCountsBothTheAuthenticatedAndEffectiveUserOfAnImpersonatedRow() {
        long created = System.currentTimeMillis();
        service.append(new AuditEvent("STOP", "support as bob", "admin", null, null, "OK", "one",
                null, null, 0, Map.of("authenticatedAs", "support", "effectiveUser", "bob"),
                created));

        Map<String, Long> activity = service.lastActivity(
                Set.of("support", "bob", "alice"), 7);

        assertEquals(created, activity.get("support"),
                "the impersonator's own activity is still attributed");
        assertEquals(created, activity.get("bob"),
                "the effective user's activity must be found");
        assertFalse(activity.containsKey("alice"));
    }

    @Test
    void purgeDeletesEveryBucketOlderThanTheCutoffAndKeepsTheRest() {
        createDay(LocalDate.now().minusDays(40), 2);
        createDay(LocalDate.now().minusDays(41), 1);

        JobDtos.PurgeOutcome outcome = service.purge(30);

        assertEquals(2, outcome.buckets());
        assertEquals(3, outcome.records());
        assertEquals(0, outcome.failed());
        LocalDate recent = LocalDate.now().minusDays(40);
        assertNull(resolver.getResource(bucketPath(recent)), "no hold can keep an expired bucket");
    }

    @Test
    void aPurgeThatDeletesEverythingPrunesTheEmptyParents() {
        createDay(LocalDate.now().minusDays(60), 1);

        JobDtos.PurgeOutcome outcome = service.purge(30);

        assertEquals(1, outcome.buckets());
        assertNull(resolver.getResource(bucketPath(LocalDate.now().minusDays(60))));
        assertEquals(0, outcome.failed());
    }

    @Test
    void aPurgeWithNoExpiredBucketRemovesNothing() {
        createDay(LocalDate.now().minusDays(5), 1);
        JobDtos.PurgeOutcome outcome = service.purge(365);

        assertEquals(0, outcome.buckets());
        assertNotNull(resolver.getResource(bucketPath(LocalDate.now().minusDays(5))));
    }

    @Test
    void aSinkOnlyDeploymentAcknowledgesThroughTheSinkAndNeverWritesJcr() {
        when(sinks.jcrEnabled()).thenReturn(false);
        when(sinks.anyEnabledSideSink()).thenReturn(true);
        when(sinks.deliver(any())).thenReturn(true);

        assertTrue(service.append(event("STOP")));
        assertEquals(0L, service.count(), "no jcr sink means no durable row");

        when(sinks.deliver(any())).thenReturn(false);
        assertFalse(service.append(event("STOP")), "an unacknowledged sink fails closed");
    }

    @Test
    void aSinkOnlyDeploymentWithNoEnabledSideSinkFailsClosedAndReportsFail() {
        when(sinks.jcrEnabled()).thenReturn(false);
        when(sinks.anyEnabledSideSink()).thenReturn(false);

        assertFalse(service.append(event("STOP")));
    }

    @Test
    void aSuccessfulRecordIsFanOutToTheSideSinksAfterTheCommit() {
        when(sinks.anyEnabledSideSink()).thenReturn(true);
        assertTrue(service.append(event("STOP")));

        verify(sinks).deliver(any());
    }

    @Test
    void recordsCarryNoChainProperties() {
        AuditEvent event = new AuditEvent("ACTION", "alice", "admin", "job-1", "com/acme/x",
                "OK", "done", null, null, 0, Map.of(), System.currentTimeMillis());
        assertTrue(service.append(event));

        LocalDate day = Instant.ofEpochMilli(event.created()).atZone(AuditDates.zone()).toLocalDate();
        String path = AuditService.BASE_PATH + "/" + day.getYear()
                + "/" + String.format("%02d", day.getMonthValue())
                + "/" + String.format("%02d", day.getDayOfMonth());
        Resource bucket = resolver.getResource(path);
        assertNotNull(bucket, "the day bucket must exist");
        int rows = 0;
        for (Resource child : bucket.getChildren()) {
            ValueMap values = child.getValueMap();
            assertFalse(values.containsKey("prevHash"), "no chain predecessor");
            assertFalse(values.containsKey("recordHash"), "no chain hash");
            assertFalse(values.containsKey("keyId"), "no chain key");
            rows++;
        }
        assertEquals(1, rows, "one append is one node");
    }

    // --- harness ------------------------------------------------------------------------------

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
                    "action", "STOP", "user", "admin", "outcome", "OK");
        }
    }

    private Resource firstRecord(LocalDate day) {
        Resource bucket = resolver.getResource(bucketPath(day));
        if (bucket == null) {
            return null;
        }
        java.util.Iterator<Resource> children = bucket.getChildren().iterator();
        return children.hasNext() ? children.next() : null;
    }

    private Resource lastRecord() {
        Resource bucket = resolver.getResource(bucketPath(LocalDate.now()));
        Resource last = null;
        for (Resource child : bucket.getChildren()) {
            last = child;
        }
        return last;
    }

    /** A resolver that survives the service's {@code finally { resolver.close(); }}. */
    private ResourceResolver serviceResolver() {
        ResourceResolver delegate = context.resourceResolver();
        ResourceResolver wrapper = mock(ResourceResolver.class, AdditionalAnswers.delegatesTo(delegate));
        doReturn("service").when(wrapper).getUserID();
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

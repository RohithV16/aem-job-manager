package io.github.rohithv16.aem.jobmanager.audit;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.apache.sling.api.resource.LoginException;
import org.apache.sling.api.resource.ModifiableValueMap;
import org.apache.sling.api.resource.PersistenceException;
import org.apache.sling.api.resource.Resource;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.apache.sling.api.resource.ValueMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.lang.reflect.Field;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Date;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Legal holds are the one thing a purge may not override under any configuration, so the store's
 * refusals matter as much as its writes: an invalid id, an impossible range and an unreadable
 * record must all answer "no hold written" without ever looking like a hold.
 */
class LegalHoldServiceImplTest {

    private LegalHoldServiceImpl service;
    private ResourceResolverFactory factory;
    private ResourceResolver resolver;
    private static final String BASE = LegalHoldService.BASE_PATH;

    @BeforeEach
    void setUp() throws Exception {
        resolver = mock(ResourceResolver.class);
        factory = mock(ResourceResolverFactory.class);
        when(factory.getServiceResourceResolver(any())).thenReturn(resolver);
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.retentionSubservice()).thenReturn("retention");

        service = new LegalHoldServiceImpl();
        set("resolverFactory", factory);
        set("settings", settings);
    }

    @Test
    void holdsAreReadSortedAndReleasedOnesAreNotEffective() {
        Resource base = mock(Resource.class);
        when(resolver.getResource(BASE)).thenReturn(base);
        Resource later = holdNode("hold-2", "day", "2026-12-11", "2026-12-11",
                Date.from(Instant.parse("2026-12-11T12:00:00Z")), null);
        Resource earlier = holdNode("hold-1", "environment", null, null,
                Date.from(Instant.parse("2026-12-10T12:00:00Z")), null);
        Resource released = holdNode("hold-3", "environment", null, null,
                Date.from(Instant.parse("2026-12-09T12:00:00Z")),
                Date.from(Instant.parse("2026-12-09T13:00:00Z")));
        Resource noCreated = holdNode("hold-4", "day", "2026-12-01", null, null, null);
        when(base.getChildren()).thenReturn(List.of(later, earlier, released, noCreated));

        List<LegalHold> holds = service.holds();

        assertEquals(List.of("hold-4", "hold-1", "hold-2"),
                holds.stream().map(LegalHold::id).toList(),
                "a released hold is history, not a block, and an undated one sorts first");
        assertEquals(LegalHold.SCOPE_DAY, holds.get(0).scope());
        assertEquals(LocalDate.of(2026, 12, 1), holds.get(0).from());
        assertTrue(holds.get(0).blocks(LocalDate.of(2026, 12, 1)),
                "a single-day hold covers the day it starts");
        assertFalse(holds.get(0).blocks(LocalDate.of(2026, 12, 2)));
    }

    @Test
    void holdsAnswersEmptyWhenThereIsNoStoreOrNoRoot() throws Exception {
        assertEquals(List.of(), service.holds());

        when(factory.getServiceResourceResolver(any())).thenThrow(new LoginException("no mapping"));
        assertEquals(List.of(), service.holds());
    }

    @Test
    void aBrokenReadYieldsNoHoldsRatherThanAnException() {
        when(resolver.getResource(BASE)).thenThrow(new IllegalStateException("repo down"));

        assertEquals(List.of(), service.holds());
    }

    @Test
    void anUnparseableDateIsTreatedAsNoDate() {
        Resource base = mock(Resource.class);
        when(resolver.getResource(BASE)).thenReturn(base);
        Resource node = holdNode("hold-1", "day", "not-a-date", "also-not", null, null);
        when(base.getChildren()).thenReturn(List.of(node));

        LegalHold hold = service.holds().get(0);

        assertNull(hold.from());
        assertNull(hold.to());
        assertFalse(hold.blocks(LocalDate.now()), "a hold with no parsed range blocks nothing");
    }

    @Test
    void aDayHoldNeedsAStartDateAndAnOrderedRange() {
        assertThrows(IllegalArgumentException.class,
                () -> service.hold(LegalHold.SCOPE_DAY, null, null, "reason", "admin", null));
        assertThrows(IllegalArgumentException.class,
                () -> service.hold(LegalHold.SCOPE_DAY, LocalDate.of(2026, 12, 11),
                        LocalDate.of(2026, 12, 1), "reason", "admin", null));
        assertThrows(IllegalArgumentException.class,
                () -> service.hold(null, null, null, "reason", "admin", null),
                "an unknown scope is a day scope, and a day scope needs a date");
    }

    @Test
    void anEnvironmentHoldIgnoresTheRangeAndWritesEveryField() throws Exception {
        Resource base = mock(Resource.class);
        when(resolver.getResource(BASE)).thenReturn(base);

        LegalHold hold = service.hold(LegalHold.SCOPE_ENVIRONMENT, null, null, "regulator", "admin",
                Instant.now().plusSeconds(3_600));

        ArgumentCaptor<Map<String, Object>> written = ArgumentCaptor.forClass(Map.class);
        verify(resolver).create(eq(base), anyString(), written.capture());
        assertEquals(LegalHold.SCOPE_ENVIRONMENT, written.getValue().get("scope"));
        assertEquals("regulator", written.getValue().get("reason"));
        assertEquals("admin", written.getValue().get("actor"));
        assertTrue(written.getValue().containsKey("until"));
        assertFalse(written.getValue().containsKey("from"));
        assertTrue(hold.active());
        assertNotNull(hold.id());
    }

    @Test
    void aDayHoldWritesItsRangeAndDefaultsTheActor() throws Exception {
        Resource base = mock(Resource.class);
        when(resolver.getResource(BASE)).thenReturn(base);

        LegalHold hold = service.hold(LegalHold.SCOPE_DAY, LocalDate.of(2026, 11, 3),
                LocalDate.of(2026, 11, 5), "investigation", null, null);

        ArgumentCaptor<Map<String, Object>> written = ArgumentCaptor.forClass(Map.class);
        verify(resolver).create(eq(base), anyString(), written.capture());
        assertEquals("2026-11-03", written.getValue().get("from"));
        assertEquals("2026-11-05", written.getValue().get("to"));
        assertEquals("unknown", written.getValue().get("actor"));
        assertTrue(hold.indefinite());
        assertTrue(hold.blocks(LocalDate.of(2026, 11, 4)));
        assertFalse(hold.blocks(LocalDate.of(2026, 11, 6)));
    }

    @Test
    void theHoldRootIsCreatedWhenItIsMissing() throws Exception {
        Resource var = mock(Resource.class);
        when(resolver.getResource(BASE)).thenReturn(null);
        when(resolver.getResource("/var/aem-job-manager")).thenReturn(var);

        service.hold(LegalHold.SCOPE_ENVIRONMENT, null, null, "regulator", "admin", null);

        verify(resolver).create(eq(var), eq("holds"), any());
    }

    @Test
    void aMissingVarFolderIsAnOutageThatIsNotSilentlySwallowed() {
        when(resolver.getResource(BASE)).thenReturn(null);
        when(resolver.getResource("/var/aem-job-manager")).thenReturn(null);

        assertThrows(IllegalStateException.class,
                () -> service.hold(LegalHold.SCOPE_ENVIRONMENT, null, null, "r", "admin", null));
        verify(resolver).revert();
    }

    @Test
    void aHoldThatCannotBeWrittenIsReportedAsNotWritten() throws Exception {
        when(factory.getServiceResourceResolver(any())).thenThrow(new LoginException("no mapping"));

        assertThrows(IllegalStateException.class,
                () -> service.hold(LegalHold.SCOPE_ENVIRONMENT, null, null, "r", "admin", null),
                "a hold that cannot be recorded must not look recorded");
    }

    @Test
    void aCommitFailureRevertsAndRefusesTheHold() throws Exception {
        Resource base = mock(Resource.class);
        when(resolver.getResource(BASE)).thenReturn(base);
        org.mockito.Mockito.doThrow(new PersistenceException("commit failed"))
                .when(resolver).commit();

        assertThrows(IllegalStateException.class,
                () -> service.hold(LegalHold.SCOPE_ENVIRONMENT, null, null, "r", "admin", null));
        verify(resolver).revert();
    }

    @Test
    void releaseRefusesIdsThatWouldEscapeTheHoldRoot() {
        assertFalse(service.release(null, "admin"));
        assertFalse(service.release("   ", "admin"));
        assertFalse(service.release("../audit", "admin"), "a traversal is not a hold id");
        assertFalse(service.release("2026/12/11", "admin"), "a path is not a hold id");
    }

    @Test
    void releaseMarksTheHoldInsteadOfDeletingIt() throws Exception {
        Resource node = mock(Resource.class);
        ModifiableValueMap values = mock(ModifiableValueMap.class);
        when(resolver.getResource(BASE + "/hold-1")).thenReturn(node);
        when(node.adaptTo(ModifiableValueMap.class)).thenReturn(values);

        assertTrue(service.release("hold-1", "auditor"));

        verify(values).put(eq("releasedBy"), eq("auditor"));
        verify(values).put(eq("releasedAt"), any(Date.class));
        verify(resolver, never()).delete(any());
        verify(resolver).commit();
    }

    @Test
    void releaseDefaultsTheActorAndRefusesAnUnmodifiableNode() {
        Resource node = mock(Resource.class);
        ModifiableValueMap values = mock(ModifiableValueMap.class);
        when(resolver.getResource(BASE + "/hold-1")).thenReturn(node);
        when(node.adaptTo(ModifiableValueMap.class)).thenReturn(values);

        assertTrue(service.release("hold-1", null));
        verify(values).put("releasedBy", "unknown");

        when(node.adaptTo(ModifiableValueMap.class)).thenReturn(null);
        assertFalse(service.release("hold-1", "admin"));
    }

    @Test
    void releaseAnswersFalseWhenTheHoldIsGoneTheWriteFailsOrTheStoreIsGone() throws Exception {
        assertFalse(service.release("missing", "admin"));

        Resource node = mock(Resource.class);
        when(resolver.getResource(BASE + "/hold-1")).thenReturn(node);
        when(node.adaptTo(ModifiableValueMap.class)).thenReturn(mock(ModifiableValueMap.class));
        org.mockito.Mockito.doThrow(new PersistenceException("locked")).when(resolver).commit();
        assertFalse(service.release("hold-1", "admin"));
        verify(resolver).revert();

        when(factory.getServiceResourceResolver(any())).thenThrow(new LoginException("no mapping"));
        assertFalse(service.release("hold-1", "admin"));
    }

    @Test
    void blockForReturnsTheFirstHoldThatCoversTheDay() {
        Resource base = mock(Resource.class);
        when(resolver.getResource(BASE)).thenReturn(base);
        Resource dayHold = holdNode("hold-1", "day", "2026-12-10", "2026-12-12",
                Date.from(Instant.parse("2026-12-10T00:00:00Z")), null);
        when(base.getChildren()).thenReturn(List.of(dayHold));

        LegalHold blocking = service.blockFor(LocalDate.of(2026, 12, 11));
        assertNotNull(blocking);
        assertEquals("hold-1", blocking.id());

        assertNull(service.blockFor(LocalDate.of(2026, 12, 20)));
    }

    @Test
    void onlyAnActiveEnvironmentHoldCountsAsAnEnvironmentHold() {
        Resource base = mock(Resource.class);
        when(resolver.getResource(BASE)).thenReturn(base);
        Resource lapsed = holdNode("hold-1", "environment", null, null,
                Date.from(Instant.parse("2026-12-01T00:00:00Z")),
                null, Date.from(Instant.parse("2026-12-02T00:00:00Z")));
        Resource dayScope = holdNode("hold-2", "day", "2026-12-01", "2026-12-31",
                Date.from(Instant.parse("2026-12-01T00:00:00Z")), null);
        when(base.getChildren()).thenReturn(List.of(lapsed, dayScope));

        assertFalse(service.anyEnvironmentHold(),
                "a lapsed environment hold and a day hold are both not an environment hold");

        Resource active = holdNode("hold-3", "environment", null, null,
                Date.from(Instant.parse("2026-12-01T00:00:00Z")), null);
        when(base.getChildren()).thenReturn(List.of(active));
        assertTrue(service.anyEnvironmentHold());
    }

    // --- fixtures -------------------------------------------------------------------------------

    private static Resource holdNode(String name, String scope, String from, String to,
                                     Date created, Date releasedAt) {
        return holdNode(name, scope, from, to, created, releasedAt, null);
    }

    private static Resource holdNode(String name, String scope, String from, String to,
                                     Date created, Date releasedAt, Date until) {
        Resource node = mock(Resource.class);
        ValueMap values = mock(ValueMap.class);
        when(node.getName()).thenReturn(name);
        when(node.getValueMap()).thenReturn(values);
        when(values.get("releasedAt", Date.class)).thenReturn(releasedAt);
        when(values.get("scope", LegalHold.SCOPE_ENVIRONMENT)).thenReturn(scope);
        when(values.get("from", String.class)).thenReturn(from);
        when(values.get("to", String.class)).thenReturn(to);
        when(values.get("createdAt", Date.class)).thenReturn(created);
        when(values.get("until", Date.class)).thenReturn(until);
        return node;
    }

    private void set(String field, Object value) throws Exception {
        Field declared = LegalHoldServiceImpl.class.getDeclaredField(field);
        declared.setAccessible(true);
        declared.set(service, value);
    }
}

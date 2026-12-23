package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.service.impl.SharedViewStoreImpl;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.apache.sling.api.resource.LoginException;
import org.apache.sling.api.resource.ModifiableValueMap;
import org.apache.sling.api.resource.PersistenceException;
import org.apache.sling.api.resource.Resource;
import org.apache.sling.api.resource.ResourceResolver;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.lang.reflect.Field;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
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
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The shared view store: what is written where, and what is refused.
 *
 * <p>The record is team-visible content under {@code /conf}, so the interesting cases are the
 * refusals — an id a link cannot carry, a name the bar cannot show, a filter blob past the endpoint's
 * cap — and the one rule that protects a view from being taken over: an update never transfers
 * ownership.</p>
 *
 * <p>The resolver is a small in-memory fake, so a save is read back by the same code the list uses.</p>
 */
@SuppressWarnings({"java:S5778", "unchecked"})
class SharedViewStoreImplTest {

    private static final String STORE = SharedViewStore.BASE_PATH;

    private SharedViewStoreImpl store;
    private ResourceResolverFactory factory;
    private ResourceResolver resolver;
    private JobManagerSettings settings;

    /** Path to node, and the mutable properties behind that node. */
    private final Map<String, Resource> nodes = new LinkedHashMap<>();
    private final Map<String, Map<String, Object>> data = new LinkedHashMap<>();

    @BeforeEach
    void setUp() throws Exception {
        nodes.clear();
        data.clear();
        resolver = mock(ResourceResolver.class);
        factory = mock(ResourceResolverFactory.class);
        when(factory.getServiceResourceResolver(any())).thenReturn(resolver);
        when(resolver.getResource(anyString()))
                .thenAnswer(invocation -> nodes.get((String) invocation.getArgument(0)));
        when(resolver.create(any(Resource.class), anyString(), any()))
                .thenAnswer(invocation -> {
                    Resource parent = invocation.getArgument(0);
                    String name = invocation.getArgument(1);
                    return node(parent.getPath() + "/" + name, invocation.getArgument(2));
                });
        doAnswer(invocation -> {
            Resource removed = invocation.getArgument(0);
            nodes.remove(removed.getPath());
            data.remove(removed.getPath());
            return null;
        }).when(resolver).delete(any(Resource.class));
        settings = mock(JobManagerSettings.class);
        when(settings.writeSubservice()).thenReturn("write");

        store = new SharedViewStoreImpl();
        set("resolverFactory", factory);
        set("settings", settings);
    }

    // --- what a save writes ---------------------------------------------------------------------

    @Test
    void aSaveCreatesOneNodeUnderTheStoreWithEveryField() throws Exception {
        Resource folder = folder();

        SharedViewStore.View view = store.save("commerce-failures", "Commerce failures",
                "{\"state\":\"FAILED\"}", "alice");

        ArgumentCaptor<Map<String, Object>> properties = ArgumentCaptor.captor();
        verify(resolver).create(eq(folder), eq("commerce-failures"), properties.capture());
        verify(resolver).commit();
        assertEquals("nt:unstructured", properties.getValue().get("jcr:primaryType"));
        assertEquals("Commerce failures", properties.getValue().get("name"));
        assertEquals("{\"state\":\"FAILED\"}", properties.getValue().get("filters"));
        assertEquals("alice", properties.getValue().get("createdBy"));
        assertTrue(properties.getValue().get("savedAt") instanceof Long);
        assertEquals("commerce-failures", view.id());
        assertEquals("alice", view.createdBy());
        assertTrue(view.savedAt() > 0);
    }

    @Test
    void aSavedViewIsListedBack() {
        folder();

        store.save("commerce-failures", "Commerce failures", "{}", "alice");

        List<SharedViewStore.View> views = store.list();
        assertEquals(1, views.size());
        assertEquals("commerce-failures", views.get(0).id());
        assertEquals("Commerce failures", views.get(0).name());
        assertEquals("alice", views.get(0).createdBy());
    }

    @Test
    void savingTheSameIdUpdatesInPlaceAndKeepsTheOriginalCreator() throws Exception {
        folder();
        storedView("commerce-failures", "Commerce failures", "{}", "alice", 1L);

        SharedViewStore.View view = store.save("commerce-failures", "Commerce failures v2",
                "{\"q\":\"import\"}", "bob");

        // The servlet refuses a save by another operator; the store must not hand the view over
        // even if a caller gets past it.
        assertEquals("alice", view.createdBy());
        assertEquals("Commerce failures v2", view.name());
        assertEquals("{\"q\":\"import\"}", view.filtersJson());
        Map<String, Object> written = data.get(STORE + "/commerce-failures");
        assertEquals("alice", written.get("createdBy"));
        verify(resolver, never()).create(any(), anyString(), any());
        verify(resolver).commit();
    }

    @Test
    void theListIsNewestFirst() {
        folder();
        storedView("older", "Older", "{}", "alice", 100L);
        storedView("newer", "Newer", "{}", "bob", 200L);

        assertEquals(List.of("newer", "older"),
                store.list().stream().map(SharedViewStore.View::id).toList());
    }

    @Test
    void theIdIsNormalisedToLowercaseAndTheNameIsTrimmed() {
        folder();

        SharedViewStore.View view = store.save("Commerce-Failures", "  Commerce   failures ",
                "{}", " alice ");

        assertEquals("commerce-failures", view.id());
        assertEquals("Commerce failures", view.name());
        assertEquals("alice", view.createdBy());
    }

    // --- refusals -------------------------------------------------------------------------------

    @Test
    void anIdThatIsNotLinkSafeIsRefused() throws Exception {
        folder();

        for (String id : List.of("Commerce Failures", "commerce/failures", "-leading", "under_score",
                "", " ", "x".repeat(33))) {
            IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                    () -> store.save(id, "Name", "{}", "alice"));
            assertEquals("VIEW_ID_INVALID", failure.getMessage(), "id: " + id);
        }
        verify(resolver, never()).create(any(), anyString(), any());
    }

    @Test
    void aBlankOrTooLongNameIsRefused() {
        folder();

        for (String name : List.of("", "   ", "x".repeat(SharedViewStore.MAX_NAME_LENGTH + 1))) {
            IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                    () -> store.save("view-id", name, "{}", "alice"));
            assertEquals("VIEW_NAME_INVALID", failure.getMessage());
        }
        // The limit itself is allowed: an off-by-one here would reject a name the bar can show.
        assertNotNull(store.save("view-id", "x".repeat(SharedViewStore.MAX_NAME_LENGTH), "{}", "alice"));
    }

    @Test
    void aFilterPayloadPastTheCapIsRefused() throws Exception {
        folder();

        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> store.save("view-id", "Name",
                        "x".repeat(SharedViewStore.MAX_FILTERS_LENGTH + 1), "alice"));

        assertEquals("VIEW_TOO_LARGE", failure.getMessage());
        verify(resolver, never()).create(any(), anyString(), any());
    }

    @Test
    void anEmptyFilterPayloadIsRefused() {
        folder();

        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> store.save("view-id", "Name", "  ", "alice"));

        assertEquals("VIEW_FILTERS_INVALID", failure.getMessage());
    }

    @Test
    void malformedOrNonObjectFilterPayloadsAreRefusedBeforeAnyWrite() throws Exception {
        folder();

        for (String filters : List.of("not-json", "[]", "\"text\"", "null", "42",
                "{\"a\":1} trailing", "{}{}", "{} 42")) {
            IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                    () -> store.save("view-" + filters.hashCode(), "Name", filters, "alice"),
                    filters);
            assertEquals("VIEW_FILTERS_INVALID", failure.getMessage(), filters);
        }
        verify(resolver, never()).create(any(), anyString(), any());
        verify(resolver, never()).commit();
    }

    @Test
    void aValidFilterObjectStillRoundTripsVerbatim() {
        folder();

        SharedViewStore.View view = store.save("view-id", "Name",
                "{ \"state\": \"FAILED\" }", "alice");

        assertEquals("{ \"state\": \"FAILED\" }", view.filtersJson());
    }

    @Test
    void aNewViewCannotReuseAnotherViewsNameIgnoringCaseAndWhitespace() throws Exception {
        folder();
        storedView("commerce-failures", "Commerce failures", "{}", "alice", 1L);

        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> store.save("commerce-failures-2", "  commerce   FAILURES ",
                        "{}", "bob"));

        assertEquals("VIEW_NAME_CONFLICT", failure.getMessage());
        verify(resolver, never()).create(any(), anyString(), any());
        verify(resolver, never()).commit();
    }

    @Test
    void renamingAViewToAnotherViewsNameIsRefusedWithoutTouchingEitherRecord() throws Exception {
        folder();
        storedView("first", "First name", "{\"a\":1}", "alice", 1L);
        storedView("second", "Second name", "{\"b\":2}", "bob", 2L);

        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> store.save("second", "  first   NAME ", "{\"changed\":true}", "bob"));

        assertEquals("VIEW_NAME_CONFLICT", failure.getMessage());
        assertEquals("Second name", data.get(STORE + "/second").get("name"));
        assertEquals("{\"b\":2}", data.get(STORE + "/second").get("filters"));
        verify(resolver, never()).commit();
    }

    @Test
    void sameIdUpdatesAndFiltersChangesKeepWorkingForLegacyDuplicateNames() throws Exception {
        folder();
        storedView("first", "Shared name", "{\"a\":1}", "alice", 1L);
        storedView("second", "shared   NAME", "{\"b\":2}", "bob", 2L);
        assertEquals(2, store.list().size(), "legacy duplicates remain readable");

        // Updating a legacy duplicate while keeping its own normalised name is not a conflict,
        // even though another record shares that name.
        SharedViewStore.View updated = store.save("second", " shared name ", "{\"b\":3}", "bob");
        assertEquals("shared name", updated.name());
        assertEquals("{\"b\":3}", updated.filtersJson());
        assertEquals("{\"b\":3}", data.get(STORE + "/second").get("filters"));

        SharedViewStore.View sameName = store.save("first", "Shared name", "{\"a\":2}", "alice");
        assertEquals("Shared name", sameName.name());
        assertEquals("{\"a\":2}", data.get(STORE + "/first").get("filters"));
    }

    // --- reads that must not throw --------------------------------------------------------------

    @Test
    void anAbsentStoreListsNothingRatherThanFailing() {
        assertEquals(List.of(), store.list());
        assertNull(store.owner("commerce-failures"));
    }

    @Test
    void aNodeTheConsoleDidNotWriteIsNotAView() {
        folder();
        storedView("no-filters", "No filters", null, "alice", 1L);
        storedView("Not An Id", "Bad id", "{}", "alice", 2L);

        assertEquals(List.of(), store.list());
    }

    @Test
    void anUnreadableStoreFailsClosedInsteadOfLookingEmpty() {
        when(resolver.getResource(anyString())).thenThrow(new IllegalStateException("repo down"));

        assertThrows(IllegalStateException.class, () -> store.list());
        assertThrows(IllegalStateException.class, () -> store.owner("commerce-failures"));
    }

    @Test
    void withoutAServiceResolverNothingIsReadAndNothingIsWritten() throws Exception {
        when(factory.getServiceResourceResolver(any())).thenThrow(new LoginException("no mapping"));

        assertThrows(IllegalStateException.class, () -> store.list());
        assertThrows(IllegalStateException.class, () -> store.owner("commerce-failures"));
        assertThrows(IllegalStateException.class,
                () -> store.save("view-id", "Name", "{}", "alice"));
        assertThrows(IllegalStateException.class, () -> store.delete("view-id"));
    }

    @Test
    void aStoreThatWasNeverCreatedIsALoudSaveFailure() {
        // No repoinit folder: the service user cannot create it, so the save must not look applied.
        assertThrows(IllegalStateException.class, () -> store.save("view-id", "Name", "{}", "alice"));
    }

    @Test
    void aCommitFailureRevertsAndRefusesTheSave() throws Exception {
        folder();
        doThrow(new PersistenceException("commit failed")).when(resolver).commit();

        assertThrows(IllegalStateException.class, () -> store.save("view-id", "Name", "{}", "alice"));
        verify(resolver).revert();
    }

    // --- ownership and delete -------------------------------------------------------------------

    @Test
    void ownerReportsTheCreatorAndNullForAnAbsentView() {
        folder();
        storedView("commerce-failures", "Commerce failures", "{}", "alice", 1L);

        assertEquals("alice", store.owner("commerce-failures"));
        assertNull(store.owner("nobody"));
        // An id the route would refuse cannot name a view either.
        assertNull(store.owner("Not An Id"));
    }

    @Test
    void deleteRemovesTheNode() throws Exception {
        folder();
        Resource view = storedView("commerce-failures", "Commerce failures", "{}", "alice", 1L);

        assertTrue(store.delete("commerce-failures"));

        verify(resolver).delete(view);
        verify(resolver).commit();
        assertFalse(store.list().stream().anyMatch(candidate -> candidate.id().equals("commerce-failures")));
    }

    @Test
    void deleteOfAnAbsentViewIsFalse() throws Exception {
        folder();

        assertFalse(store.delete("nobody"));
        verify(resolver, never()).delete(any());
    }

    @Test
    void aDeleteThatCannotBeCommittedIsLoudRatherThanSilent() throws Exception {
        folder();
        storedView("commerce-failures", "Commerce failures", "{}", "alice", 1L);
        doThrow(new PersistenceException("locked")).when(resolver).commit();

        assertThrows(IllegalStateException.class, () -> store.delete("commerce-failures"));
        verify(resolver).revert();
    }

    // --- fixtures -------------------------------------------------------------------------------

    /** Creates the container node repoinit owns. */
    private Resource folder() {
        Resource folder = node(STORE, Map.of("jcr:primaryType", "sling:Folder"));
        when(folder.getChildren()).thenAnswer(invocation -> childrenOf());
        return folder;
    }

    /** Writes one record where the implementation would find it. */
    private Resource storedView(String id, String name, String filters, String createdBy, long savedAt) {
        if (!nodes.containsKey(STORE)) {
            folder();
        }
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("jcr:primaryType", "nt:unstructured");
        if (name != null) {
            properties.put("name", name);
        }
        if (filters != null) {
            properties.put("filters", filters);
        }
        properties.put("createdBy", createdBy);
        properties.put("savedAt", savedAt);
        return node(STORE + "/" + id, properties);
    }

    private List<Resource> childrenOf() {
        String prefix = STORE + "/";
        return nodes.entrySet().stream()
                .filter(entry -> entry.getKey().startsWith(prefix))
                .map(Map.Entry::getValue)
                .toList();
    }

    /** A resource backed by a real property map, so a read sees what a write just wrote. */
    private Resource node(String path, Map<String, Object> properties) {
        Map<String, Object> backing = new LinkedHashMap<>(properties);
        data.put(path, backing);
        ModifiableValueMap values = mock(ModifiableValueMap.class);
        when(values.get(anyString(), any(Class.class))).thenAnswer(invocation -> {
            Object value = backing.get((String) invocation.getArgument(0));
            Class<?> type = invocation.getArgument(1);
            return type.isInstance(value) ? value : null;
        });
        when(values.get(anyString())).thenAnswer(invocation -> backing.get((String) invocation.getArgument(0)));
        when(values.keySet()).thenAnswer(invocation -> new LinkedHashSet<>(backing.keySet()));
        when(values.put(anyString(), any()))
                .thenAnswer(invocation -> backing.put(invocation.getArgument(0), invocation.getArgument(1)));
        doAnswer(invocation -> {
            Map<String, Object> written = invocation.getArgument(0);
            backing.putAll(written);
            return null;
        }).when(values).putAll(any());
        when(values.remove(anyString()))
                .thenAnswer(invocation -> backing.remove((String) invocation.getArgument(0)));
        Resource node = mock(Resource.class);
        when(node.getPath()).thenReturn(path);
        when(node.getName()).thenReturn(path.substring(path.lastIndexOf('/') + 1));
        when(node.getValueMap()).thenReturn(values);
        when(node.adaptTo(ModifiableValueMap.class)).thenReturn(values);
        nodes.put(path, node);
        return node;
    }

    private void set(String field, Object value) throws Exception {
        Field declared = SharedViewStoreImpl.class.getDeclaredField(field);
        declared.setAccessible(true);
        declared.set(store, value);
    }
}

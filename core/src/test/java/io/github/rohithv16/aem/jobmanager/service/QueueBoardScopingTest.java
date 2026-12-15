package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** A sampled board is narrowed to the topics and prefixes the caller may see. */
class QueueBoardScopingTest {

    private static QueueHealthService.QueueRow row(String name, List<String> topics) {
        return new QueueHealthService.QueueRow(name, 1, 0, topics, false, null, null, null, null,
                null, 0, null, false, false, null, null, null, true);
    }

    private static QueueHealthService.Board board(List<QueueHealthService.QueueRow> rows) {
        return new QueueHealthService.Board("now", "OK", 1000L, 10, false, rows, List.of(),
                false, 0L, 300_000L, 1L);
    }

    private static JobDtos.Capabilities caps(List<String> prefixes) {
        return new JobDtos.Capabilities("operator", true, true, true, true, true, false, false,
                false, true, prefixes);
    }

    @Test
    void aNullBoardStaysNull() {
        assertNull(QueueBoardScoping.scope(null, caps(null), null));
    }

    @Test
    void nullRowsAndRowsWithoutTopicsAreDropped() {
        QueueHealthService.Board board = board(Arrays.asList(null, row("empty", null),
                row("kept", List.of("com/acme/import"))));

        QueueHealthService.Board scoped = QueueBoardScoping.scope(board, caps(null), null);

        assertEquals(1, scoped.queues().size());
        assertEquals("kept", scoped.queues().get(0).name());
    }

    @Test
    void wildcardQueuesAreHiddenFromScopedCallersButKeptForUnrestrictedOnes() {
        QueueHealthService.Board board = board(List.of(row("wild", List.of("*"))));

        assertTrue(QueueBoardScoping.scope(board, caps(List.of("com/acme")), null)
                .queues().isEmpty());
        assertEquals(1, QueueBoardScoping.scope(board, caps(null), null).queues().size());
    }

    @Test
    void hiddenOutOfScopeAndNullTopicsAreFilteredOut() {
        TopicCatalog catalog = mock(TopicCatalog.class);
        when(catalog.isHidden("com/acme/hidden")).thenReturn(true);
        QueueHealthService.Board board = board(List.of(
                row("q1", Arrays.asList(null, "com/acme/import", "com/acme/hidden", "com/other/x"))));

        QueueHealthService.Board scoped = QueueBoardScoping.scope(board, caps(List.of("com/acme")),
                catalog);

        assertEquals(1, scoped.queues().size());
        assertEquals(List.of("com/acme/import"), scoped.queues().get(0).topics());
    }

    @Test
    void aQueueWhoseTopicsAreAllFilteredOutIsDropped() {
        TopicCatalog catalog = mock(TopicCatalog.class);
        when(catalog.isHidden(anyString())).thenReturn(true);
        QueueHealthService.Board board = board(List.of(row("q1", List.of("com/acme/import"))));

        assertTrue(QueueBoardScoping.scope(board, caps(null), catalog).queues().isEmpty());
    }

    @Test
    void aNullCatalogKeepsVisibleTopics() {
        QueueHealthService.Board board = board(List.of(row("q1", List.of("com/acme/import"))));

        QueueHealthService.Board scoped = QueueBoardScoping.scope(board, caps(null), null);

        assertEquals(List.of("com/acme/import"), scoped.queues().get(0).topics());
    }
}

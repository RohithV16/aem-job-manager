package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.security.TopicPolicy;

import java.util.ArrayList;
import java.util.List;

/**
 * Narrows a sampled queue board to the topics a caller may see.
 *
 * <p>A queue row reports queue-wide counters and the topics its configuration subscribes to. A
 * topic-scoped caller must not learn about hidden or out-of-scope topics, and must not see a
 * wildcard ("*") queue whose counters aggregate the whole instance.</p>
 */
public final class QueueBoardScoping {

    private QueueBoardScoping() {
    }

    public static QueueHealthService.Board scope(QueueHealthService.Board board,
                                                 JobDtos.Capabilities capabilities,
                                                 TopicCatalog catalog) {
        if (board == null) {
            return null;
        }
        List<String> prefixes = capabilities == null ? null : capabilities.topicPrefixes();
        List<QueueHealthService.QueueRow> rows = new ArrayList<>();
        for (QueueHealthService.QueueRow row : board.queues()) {
            if (row != null) {
                List<String> permitted = permittedTopics(row.topics(), prefixes, catalog);
                if (!permitted.isEmpty()) {
                    rows.add(copy(row, permitted));
                }
            }
        }
        return new QueueHealthService.Board(board.generatedAt(), board.sloState(), board.sloMs(),
                board.sampleLimitPerTopic(), board.truncated(), List.copyOf(rows), board.notes(),
                board.stale(), board.ageMs(), board.staleAfterMs(), board.sampleDurationMs());
    }

    private static List<String> permittedTopics(List<String> topics, List<String> prefixes,
            TopicCatalog catalog) {
        if (topics == null || (prefixes != null && topics.contains("*"))) {
            return List.of();
        }
        List<String> permitted = new ArrayList<>();
        for (String topic : topics) {
            if (topic != null && (catalog == null || !catalog.isHidden(topic))
                    && TopicPolicy.allows(prefixes, topic)) {
                permitted.add(topic);
            }
        }
        return permitted;
    }

    private static QueueHealthService.QueueRow copy(QueueHealthService.QueueRow row,
            List<String> permitted) {
        return new QueueHealthService.QueueRow(row.name(), row.depth(), row.active(),
                List.copyOf(permitted), row.suspended(), row.arrivalPerMin(),
                row.completionPerMin(), row.waitP50Ms(), row.waitP95Ms(), row.oldestWaitMs(),
                row.serviceAvgMs(), row.drainEtaSeconds(), row.drainEtaCapped(), row.stalled(),
                row.stallDetail(), row.maxParallel(), row.slo(), row.sampled());
    }
}

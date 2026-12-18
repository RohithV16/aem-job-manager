package io.github.rohithv16.aem.jobmanager.api.support;

import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The interface defaults keep older relay implementations source-compatible: the
 * request-correlation overloads delegate to the six/seven-argument forms, and the short
 * Notification constructor fills in neutral category/details/attachments.
 */
class ChatOpsRelayTest {

    @Test
    void legacyNotificationConstructorFillsDefaults() {
        ChatOpsRelay.Notification notification = new ChatOpsRelay.Notification(
                "STOP", "ana", "operator", "reason", "summary", List.of(), null);

        assertEquals(ChatOpsRelay.Category.OPERATION, notification.category());
        assertTrue(notification.details().isEmpty());
        assertTrue(notification.attachments().isEmpty());
        assertTrue(notification.items().isEmpty());
        assertNull(notification.consoleUrl());
    }

    @Test
    void canonicalNotificationConstructorHandlesNullCollections() {
        ChatOpsRelay.Notification notification = new ChatOpsRelay.Notification(
                "STOP", "ana", "operator", "reason", "summary", null, null, null, null, null);

        assertTrue(notification.items().isEmpty());
        assertEquals(ChatOpsRelay.Category.OPERATION, notification.category());
        assertTrue(notification.details().isEmpty());
        assertTrue(notification.attachments().isEmpty());
    }

    @Test
    void canonicalNotificationConstructorCopiesCollectionsDefensively() {
        Map<String, String> details = new java.util.LinkedHashMap<>();
        details.put("Job id", "job-1");
        ChatOpsRelay.Notification notification = new ChatOpsRelay.Notification(
                "STOP", "ana", "operator", "reason", "summary",
                List.of(new ChatOpsRelay.Item("job-1", "t", "OK", "m")), null,
                ChatOpsRelay.Category.FAILURE, details,
                List.of(new ChatOpsRelay.LogAttachment("job-1.txt", "log")));

        assertEquals(ChatOpsRelay.Category.FAILURE, notification.category());
        assertEquals("job-1", notification.details().get("Job id"));
        assertEquals(1, notification.attachments().size());
        try {
            notification.details().put("other", "value");
        } catch (UnsupportedOperationException expected) {
            // expected: details are unmodifiable
        }
    }

    @Test
    void defaultRequestIdOverloadsDelegateToTheLegacyMethods() {
        AtomicInteger actions = new AtomicInteger();
        AtomicInteger operations = new AtomicInteger();
        ChatOpsRelay legacy = new ChatOpsRelay() {
            @Override
            public Delivery afterAction(String action, String actor, String role, String reason,
                                        JobDtos.ActionResponse response, String consoleUrl) {
                actions.incrementAndGet();
                return new Delivery(Outcome.QUEUED, "ok", 1);
            }

            @Override
            public Delivery afterOperation(String action, String actor, String role, String reason,
                                           String summary, List<Item> items, String consoleUrl) {
                operations.incrementAndGet();
                return new Delivery(Outcome.QUEUED, "ok", 1);
            }

            @Override
            public Delivery afterJobFailure(JobDtos.QuarantineRecord failure, String consoleUrl) {
                return new Delivery(Outcome.NOT_CONFIGURED, "none", 0);
            }

            @Override
            public Delivery afterSuccessDigest(List<Item> items, String consoleUrl) {
                return new Delivery(Outcome.NOT_CONFIGURED, "none", 0);
            }

            @Override
            public Map<String, Object> status() {
                return Map.of();
            }
        };

        assertEquals(ChatOpsRelay.Outcome.QUEUED,
                legacy.afterAction("STOP", "ana", "operator", "r", null, null, "req-1").outcome());
        assertEquals(ChatOpsRelay.Outcome.QUEUED,
                legacy.afterOperation(new ChatOpsRelay.OperationParameters(
                        "PURGE", "ana", "admin", "r", "s", List.of(), null, "req-2"))
                        .outcome());
        assertEquals(1, actions.get());
        assertEquals(1, operations.get());
    }
}

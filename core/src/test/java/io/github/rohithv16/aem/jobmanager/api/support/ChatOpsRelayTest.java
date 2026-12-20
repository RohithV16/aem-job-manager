package io.github.rohithv16.aem.jobmanager.api.support;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Notification record invariants: null collections become empty and details are immutable. */
class ChatOpsRelayTest {

    @Test
    void canonicalNotificationConstructorHandlesNullCollections() {
        ChatOpsRelay.Notification notification = new ChatOpsRelay.Notification(
                "STOP", "ana", "operator", "reason", "summary", null, null, null, null, null);

        assertTrue(notification.items().isEmpty());
        assertEquals(ChatOpsRelay.Category.OPERATION, notification.category());
        assertTrue(notification.details().isEmpty());
        assertTrue(notification.attachments().isEmpty());
        assertNull(notification.consoleUrl());
    }

    @Test
    void canonicalNotificationConstructorCopiesCollectionsDefensibly() {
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
}

package io.github.rohithv16.aem.jobmanager.relay;

import com.day.cq.mailer.MessageGateway;
import com.day.cq.mailer.MessageGatewayService;
import com.sun.net.httpserver.HttpServer;
import io.github.rohithv16.aem.jobmanager.audit.AuditEvent;
import io.github.rohithv16.aem.jobmanager.api.support.ChatOpsRelay;
import io.github.rohithv16.aem.jobmanager.audit.AuditService;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.apache.commons.mail.MultiPartEmail;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;


/**
 * / / / /: pinned DNS for webhooks, IANA documentation
 * blocklist, SMTP timeout isolation, rate-slot refund, enqueue timestamp and DNS status caching.
 */
class ChatOpsRelayHardeningTest {

    private final List<String> bodies = Collections.synchronizedList(new ArrayList<>());
    private final List<AuditEvent> audited = Collections.synchronizedList(new ArrayList<>());
    private final AtomicInteger dnsCalls = new AtomicInteger();
    private HttpServer server;
    private ChatOpsRelayImpl relay;
    private JobManagerSettings settings;
    private CountDownLatch webhookLatch;
    private long serverDelayMs;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() throws Exception {
        serverDelayMs = 0;
        webhookLatch = new CountDownLatch(1);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/hook", exchange -> {
            try (InputStream in = exchange.getRequestBody()) {
                bodies.add(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            }
            if (serverDelayMs > 0) {
                try {
                    Thread.sleep(serverDelayMs);
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                }
            }
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
            webhookLatch.countDown();
        });
        server.start();

        settings = mock(JobManagerSettings.class);
        when(settings.relayEnabled()).thenReturn(true);
        when(settings.relayTimeoutMs()).thenReturn(200);
        when(settings.relayMaxPerInterval()).thenReturn(10);
        when(settings.relayIntervalSeconds()).thenReturn(3600);
        when(settings.relayQueueSize()).thenReturn(10);
        when(settings.relayNotifyOperations()).thenReturn(true);
        when(settings.relayNotifyFailures()).thenReturn(true);
        when(settings.relayNotifySuccesses()).thenReturn(true);
        when(settings.relayEmailRecipients()).thenReturn(List.of());

        AuditService audit = mock(AuditService.class);
        when(audit.append(any())).thenAnswer(invocation -> {
            audited.add(invocation.getArgument(0));
            return true;
        });

        relay = new ChatOpsRelayImpl();
        set("settings", settings);
        set("audit", audit);
    }

    @AfterEach
    void tearDown() {
        relay.deactivate();
        server.stop(0);
    }

    @Test
    void ianaDocumentationRangesAreBlocked() throws Exception {
        Method blocked = ChatOpsRelayImpl.class.getDeclaredMethod("isBlockedAddress", InetAddress.class);
        blocked.setAccessible(true);
        for (String address : List.of("192.0.2.1", "198.51.100.1", "203.0.113.1",
                "192.88.99.1", "2001:db8::1")) {
            assertTrue((Boolean) blocked.invoke(null, InetAddress.getByName(address)),
                    address + " must be blocked");
        }
        assertFalse((Boolean) blocked.invoke(null, InetAddress.getByName("8.8.8.8")));
    }

    @Test
    void aResolvedDocumentationAddressIsRejectedBeforeAnySocketIsOpened() throws Exception {
        relay.allowPrivateHostsForTests(false);
        relay.dnsResolver(host -> new InetAddress[] { InetAddress.getByName("192.0.2.10") });
        Method post = ChatOpsRelayImpl.class.getDeclaredMethod("post", String.class, String.class);
        post.setAccessible(true);

        Exception thrown = assertThrows(Exception.class,
                () -> post.invoke(relay, "https://webhook.example.test/hook", "{}"));
        assertTrue(thrown.getCause().getMessage().contains("blocked"),
                String.valueOf(thrown.getCause()));
    }

    @Test
    void aWebhookIsPinnedToTheValidatedInjectedDnsAddress() throws Exception {
        relay.allowPrivateHostsForTests(true);
        String host = "hook.injected.test";
        relay.dnsResolver(requested -> new InetAddress[] { InetAddress.getByName("127.0.0.1") });
        String url = "http://" + host + ":" + server.getAddress().getPort() + "/hook";
        when(settings.relaySlackWebhookUrl()).thenReturn(url);

        ChatOpsRelay.Delivery delivery = relay.afterOperation(new ChatOpsRelay.OperationParameters(
                "STOP", "ana", "operator", "r", "One job stopped.", List.of(), null, null));

        assertEquals(ChatOpsRelay.Outcome.QUEUED, delivery.outcome());
        assertTrue(webhookLatch.await(3, TimeUnit.SECONDS));
        assertEquals(1, bodies.size());
    }

    @Test
    void statusCachesValidatedWebhookDnsForAShortTtl() {
        relay.dnsResolver(host -> {
            dnsCalls.incrementAndGet();
            try {
                return new InetAddress[] { InetAddress.getByName("8.8.8.8") };
            } catch (Exception exception) {
                throw new IllegalStateException(exception);
            }
        });
        when(settings.relaySlackWebhookUrl()).thenReturn(
                "https://hook.injected.test/hook");

        assertTrue((Boolean) relay.status().get("slackConfigured"));
        assertTrue((Boolean) relay.status().get("slackConfigured"));
        assertEquals(1, dnsCalls.get(), "/meta must not perform blocking DNS on every read");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aStalledSmtpGatewayTimesOutWithoutStarvingWebhooks() throws Exception {
        relay.activate();
        MessageGatewayService mailer = mock(MessageGatewayService.class);
        MessageGateway<MultiPartEmail> gateway = mock(MessageGateway.class);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(invocation -> {
            release.await(5, TimeUnit.SECONDS);
            return null;
        }).when(gateway).send(any());
        when(mailer.getGateway(MultiPartEmail.class)).thenReturn(gateway);
        set("mailer", mailer);
        relay.allowPrivateHostsForTests(true);
        when(settings.relayEmailRecipients()).thenReturn(List.of("ops@example.com"));
        when(settings.relaySlackWebhookUrl()).thenReturn(
                "http://127.0.0.1:" + server.getAddress().getPort() + "/hook");

        relay.afterOperation(operation("first"));
        relay.afterOperation(operation("second"));
        assertTrue(webhookLatch.await(3, TimeUnit.SECONDS), "webhooks must still be delivered");

        long deadline = System.currentTimeMillis() + 3_000L;
        while (System.currentTimeMillis() < deadline
                && audited.stream().noneMatch(event -> event.message().contains("timed out"))) {
            Thread.sleep(25);
        }
        release.countDown();
        assertTrue(audited.stream().anyMatch(event -> event.message().contains("timed out")),
                "SMTP must be bounded by relayTimeoutMs");
        long bodiesDeadline = System.currentTimeMillis() + 3_000L;
        while (System.currentTimeMillis() < bodiesDeadline && bodies.size() < 2) {
            Thread.sleep(25);
        }
        assertEquals(2, bodies.size(), "both webhooks must still be delivered while SMTP is stalled");
    }

    @Test
    void aQueueFullDropRefundsTheReservedRateSlot() throws Exception {
        relay.allowPrivateHostsForTests(true);
        serverDelayMs = 600;
        when(settings.relayMaxPerInterval()).thenReturn(3);
        when(settings.relayTimeoutMs()).thenReturn(5000);
        when(settings.relayQueueSize()).thenReturn(1);
        when(settings.relaySlackWebhookUrl()).thenReturn(
                "http://127.0.0.1:" + server.getAddress().getPort() + "/hook");
        relay.activate();

        assertEquals(ChatOpsRelay.Outcome.QUEUED,
                relay.afterOperation(operation("a")).outcome());
        assertEquals(ChatOpsRelay.Outcome.QUEUED,
                relay.afterOperation(operation("b")).outcome());
        assertEquals(ChatOpsRelay.Outcome.QUEUE_FULL,
                relay.afterOperation(operation("c")).outcome());

        assertEquals(1, relay.status().get("remaining"),
                "the QUEUE_FULL drop must refund its slot (cap 3, 2 active deliveries)");
    }

    @Test
    void relayAuditRowsCarryTheOriginalEnqueueTimestamp() throws Exception {
        relay.allowPrivateHostsForTests(true);
        serverDelayMs = 250;
        when(settings.relayTimeoutMs()).thenReturn(1500);
        when(settings.relaySlackWebhookUrl()).thenReturn(
                "http://127.0.0.1:" + server.getAddress().getPort() + "/hook");

        long before = System.currentTimeMillis();
        relay.afterOperation(operation("timestamped"));
        long afterEnqueue = System.currentTimeMillis();
        assertTrue(webhookLatch.await(3, TimeUnit.SECONDS));

        List<AuditEvent> sent = audited.stream()
                .filter(event -> "RELAY_SENT".equals(event.outcome())).toList();
        assertEquals(1, sent.size(), "audited=" + audited.stream()
                .map(event -> event.action() + ":" + event.outcome()).toList()
                + " bodies=" + bodies.size());
        assertTrue(sent.get(0).created() >= before && sent.get(0).created() <= afterEnqueue + 50,
                "RELAY created must be the enqueue time, not the delivery time: "
                        + sent.get(0).created() + " vs [" + before + "," + afterEnqueue + "]");
    }

    private static ChatOpsRelay.OperationParameters operation(String action) {
        return new ChatOpsRelay.OperationParameters(action, "ana", "operator", "r",
                "One job stopped.", List.of(), null, null);
    }

    private void set(String field, Object value) throws Exception {
        Field target = ChatOpsRelayImpl.class.getDeclaredField(field);
        target.setAccessible(true);
        target.set(relay, value);
    }
}

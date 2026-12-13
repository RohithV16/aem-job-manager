package io.github.rohithv16.aem.jobmanager.audit;

import io.github.rohithv16.aem.jobmanager.service.impl.ConsoleMetricsImpl;

import com.sun.net.httpserver.HttpServer;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.service.ConsoleMetrics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.osgi.framework.BundleContext;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The webhook sink's failure arms: disabled configuration, a missing or unreadable secret, a sink
 * that was never activated, a bounded queue that is full, an unreachable endpoint, a refusing
 * endpoint, a timeout, and the health row's URL redaction. None of these may throw into the caller
 * that produced the audit record.
 */
class WebhookAuditSinkBranchesTest {

    private static final String SECRET = "branch-test-secret";

    private HttpServer server;
    private WebhookAuditSink sink;

    @AfterEach
    void tearDown() {
        System.clearProperty("ajm.webhook.secret");
        if (sink != null) {
            sink.deactivate();
        }
        if (server != null) {
            server.stop(0);
        }
    }

    // --- configuration arms ---------------------------------------------------------------------

    @Test
    void aSinkThatIsNotInAuditSinksIsDisabledAndPostsNothing() {
        sink = sink("http://127.0.0.1:9/hook", 10, 1, 2_000, Set.of("jcr"), null);

        assertFalse(sink.accept(record("req-1")));
        assertEquals(0, ((Number) sink.health().get("queued")).intValue());
    }

    @Test
    void aBlankUrlIsDisabledRatherThanAPostToNowhere() {
        sink = sink("   ", 10, 1, 2_000, Set.of("webhook"), null);

        assertFalse(sink.accept(record("req-1")));
    }

    @Test
    void anUnreadableConfigurationDisablesTheSinkInsteadOfThrowing() {
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.auditSinks()).thenThrow(new IllegalStateException("config gone"));
        WebhookAuditSink webhook = new WebhookAuditSink();
        inject(webhook, "settings", settings);
        inject(webhook, "metrics", new ConsoleMetricsImpl());
        sink = webhook;

        assertFalse(webhook.enabled());
        assertFalse(webhook.accept(record("req-1")));
    }

    @Test
    void aSinkThatWasNeverActivatedRefusesWithoutThrowing() {
        System.setProperty("ajm.webhook.secret", SECRET);
        WebhookAuditSink webhook = new WebhookAuditSink();
        inject(webhook, "settings", settings("http://127.0.0.1:9/hook", 10, 0, 2_000, Set.of("webhook")));
        inject(webhook, "metrics", new ConsoleMetricsImpl());
        sink = webhook;

        assertFalse(webhook.accept(record("req-1")));
        assertEquals(0, ((Number) webhook.health().get("pending")).intValue());
        assertTrue(String.valueOf(webhook.health().get("lastError")).contains("not active"));
    }

    @Test
    void aFullQueueDropsTheRecordAndReportsIt() throws Exception {
        System.setProperty("ajm.webhook.secret", SECRET);
        WebhookAuditSink webhook = sink("http://127.0.0.1:9/hook", 10, 0, 2_000,
                Set.of("webhook"), null);
        sink = webhook;
        // A started sink with a one-slot queue and no drainer: the second record cannot be accepted.
        inject(webhook, "queue", new ArrayBlockingQueue<SinkRecord>(1));
        inject(webhook, "running", true);

        assertTrue(webhook.accept(record("req-1")));
        assertFalse(webhook.accept(record("req-2")));

        assertEquals(1, ((Number) webhook.health().get("dropped")).intValue());
        assertTrue(String.valueOf(webhook.health().get("lastError")).contains("queue is full"));
    }

    @Test
    void aSecretThatCannotBeReadRefusesTheRecordRatherThanPostingUnsigned() {
        JobManagerSettings settings = settings("http://127.0.0.1:9/hook", 10, 0, 2_000,
                Set.of("webhook"));
        BundleContext context = mock(BundleContext.class);
        when(context.getProperty("ajm.webhook.secret"))
                .thenThrow(new IllegalStateException("framework is shutting down"));
        WebhookAuditSink webhook = new WebhookAuditSink();
        inject(webhook, "settings", settings);
        inject(webhook, "metrics", new ConsoleMetricsImpl());
        webhook.activate(context);
        sink = webhook;

        assertFalse(webhook.accept(record("req-1")));
        assertTrue(String.valueOf(webhook.health().get("lastError")).contains("HMAC secret"));
    }

    // --- delivery arms --------------------------------------------------------------------------

    @Test
    void theFrameworkPropertyIsTheFirstSecretSourceAndSignsTheBody() throws Exception {
        AtomicReference<String> signature = new AtomicReference<>();
        AtomicReference<String> body = new AtomicReference<>();
        server = start(204, 0, body, signature, new AtomicReference<>());
        BundleContext context = mock(BundleContext.class);
        when(context.getProperty("ajm.webhook.secret")).thenReturn("  " + SECRET + "  ");
        WebhookAuditSink webhook = new WebhookAuditSink();
        inject(webhook, "settings", settings(url(), 10, 0, 3_000, Set.of("webhook")));
        inject(webhook, "metrics", new ConsoleMetricsImpl());
        webhook.activate(context);
        sink = webhook;

        assertTrue(webhook.accept(record("req-1")));
        waitFor(() -> ((Number) webhook.health().get("sent")).intValue() == 1);

        assertEquals("sha256=" + hmac(body.get()), signature.get(),
                "the signature is computed over the exact bytes sent, with the trimmed secret");
        assertTrue(webhook.health().get("secretConfigured").equals(Boolean.TRUE));
    }

    @Test
    void anUnreachableEndpointIsCountedAsAFailureAndTheCallerIsUnaffected() throws Exception {
        System.setProperty("ajm.webhook.secret", SECRET);
        sink = sink("http://127.0.0.1:" + deadPort() + "/hook", 10, 0, 500, Set.of("webhook"), null);

        assertTrue(sink.accept(record("req-1")));
        waitFor(() -> ((Number) sink.health().get("failed")).intValue() == 1);

        assertTrue(String.valueOf(sink.health().get("lastError")).contains("failed"));
        assertNotNull(sink.health().get("lastErrorAt"));
    }

    @Test
    void aRefusingEndpointIsRetriedAndCountedOnceNotOncePerAttempt() throws Exception {
        System.setProperty("ajm.webhook.secret", SECRET);
        server = start(500, 0, null, new AtomicReference<>(), new AtomicReference<>());
        sink = sink(url(), 10, 2, 1_000, Set.of("webhook"), null);

        assertTrue(sink.accept(record("req-1")));
        waitFor(() -> ((Number) sink.health().get("failed")).intValue() == 1);

        assertEquals(1, ((Number) sink.health().get("failed")).intValue());
        assertEquals(0, ((Number) sink.health().get("sent")).intValue());
        assertTrue(String.valueOf(sink.health().get("lastError")).contains("HTTP 500"));
    }

    @Test
    void aTimeoutIsAFailureNotABlockedCaller() throws Exception {
        System.setProperty("ajm.webhook.secret", SECRET);
        server = start(204, 700, null, new AtomicReference<>(), new AtomicReference<>());
        sink = sink(url(), 10, 0, 200, Set.of("webhook"), null);

        long started = System.currentTimeMillis();
        assertTrue(sink.accept(record("req-1")));
        assertTrue(System.currentTimeMillis() - started < 500L, "accept never waits for the endpoint");
        waitFor(() -> ((Number) sink.health().get("failed")).intValue() == 1);
        assertTrue(String.valueOf(sink.health().get("lastError")).contains("failed"));
    }

    @Test
    void anIdleSinkKeepsPollingWithoutSpinningUpErrors() throws Exception {
        System.setProperty("ajm.webhook.secret", SECRET);
        server = start(204, 0, null, new AtomicReference<>(), new AtomicReference<>());
        sink = sink(url(), 10, 0, 1_000, Set.of("webhook"), null);

        assertTrue(sink.accept(record("req-1")));
        waitFor(() -> ((Number) sink.health().get("sent")).intValue() == 1);
        Thread.sleep(650L);

        assertEquals(1, ((Number) sink.health().get("sent")).intValue());
        assertNull(sink.health().get("lastError"), "an idle queue is not an error");
        assertEquals(0, ((Number) sink.health().get("pending")).intValue());
    }

    @Test
    void aRecordWithoutARequestIdIsPostedWithoutThatHeader() throws Exception {
        System.setProperty("ajm.webhook.secret", SECRET);
        AtomicReference<String> requestId = new AtomicReference<>("unset");
        server = start(204, 0, null, new AtomicReference<>(), requestId);
        sink = sink(url(), 10, 0, 1_000, Set.of("webhook"), null);

        assertTrue(sink.accept(record(null)));
        waitFor(() -> ((Number) sink.health().get("sent")).intValue() == 1);
        assertNull(requestId.get());
    }

    @Test
    void aSecretThatDisappearsBeforeDeliveryIsAFailureNotAnUnsignedPost() throws Exception {
        System.setProperty("ajm.webhook.secret", SECRET);
        server = start(204, 400, null, new AtomicReference<>(), new AtomicReference<>());
        sink = sink(url(), 10, 0, 1_000, Set.of("webhook"), null);

        assertTrue(sink.accept(record("req-1")));
        assertTrue(sink.accept(record("req-2")));
        // Both records are accepted (the secret was present), then it is gone before the second
        // delivery computes its signature.
        System.clearProperty("ajm.webhook.secret");

        waitFor(() -> ((Number) sink.health().get("failed")).intValue() >= 1);
        assertTrue(String.valueOf(sink.health().get("lastError")).contains("IllegalStateException"),
                String.valueOf(sink.health().get("lastError")));
    }

    @Test
    void deactivateRestoresTheInterruptFlagWhenTheWaitIsInterrupted() {
        System.setProperty("ajm.webhook.secret", SECRET);
        sink = sink("http://127.0.0.1:9/hook", 10, 0, 500, Set.of("webhook"), null);

        Thread.currentThread().interrupt();
        try {
            sink.deactivate();
            assertTrue(Thread.currentThread().isInterrupted(), "the interrupt is not swallowed");
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void aRedirectIsNotAnAcknowledgement() throws Exception {
        System.setProperty("ajm.webhook.secret", SECRET);
        server = start(302, 0, null, new AtomicReference<>(), new AtomicReference<>());
        sink = sink(url(), 10, 0, 1_000, Set.of("webhook"), null);

        assertTrue(sink.accept(record("req-1")));
        waitFor(() -> ((Number) sink.health().get("failed")).intValue() == 1);

        assertTrue(String.valueOf(sink.health().get("lastError")).contains("HTTP 302"),
                String.valueOf(sink.health().get("lastError")));
        assertEquals(0, ((Number) sink.health().get("sent")).intValue());
    }

    @Test
    void aBlankRequestIdIsNotSentAsAHeader() throws Exception {
        System.setProperty("ajm.webhook.secret", SECRET);
        AtomicReference<String> requestId = new AtomicReference<>("unset");
        server = start(204, 0, null, new AtomicReference<>(), requestId);
        sink = sink(url(), 10, 0, 1_000, Set.of("webhook"), null);

        assertTrue(sink.accept(record("   ")));
        waitFor(() -> ((Number) sink.health().get("sent")).intValue() == 1);
        assertNull(requestId.get());
    }

    @Test
    void aBlankFrameworkPropertyIsNotASecretAndTheNextSourceIsUsed() throws Exception {
        System.setProperty("ajm.webhook.secret", SECRET);
        server = start(204, 0, null, new AtomicReference<>(), new AtomicReference<>());
        BundleContext context = mock(BundleContext.class);
        when(context.getProperty("ajm.webhook.secret")).thenReturn("   ");
        WebhookAuditSink webhook = new WebhookAuditSink();
        inject(webhook, "settings", settings(url(), 10, 0, 1_000, Set.of("webhook")));
        inject(webhook, "metrics", new ConsoleMetricsImpl());
        webhook.activate(context);
        sink = webhook;

        assertTrue(webhook.accept(record("req-1")));
        waitFor(() -> ((Number) webhook.health().get("sent")).intValue() == 1);
        assertEquals(Boolean.TRUE, webhook.health().get("secretConfigured"));
    }

    // --- redaction ------------------------------------------------------------------------------

    @Test
    void theHealthUrlKeepsOnlyTheOriginAndReportsWhyItWasElided() {
        assertEquals("", WebhookAuditSink.redactUrl(null));
        assertEquals("", WebhookAuditSink.redactUrl("   "));
        assertEquals("https://hooks.example.com", WebhookAuditSink.redactUrl("https://hooks.example.com"));
        assertEquals("https://hooks.example.com:8443/…",
                WebhookAuditSink.redactUrl("https://hooks.example.com:8443/services/x"));
        assertEquals("/…", WebhookAuditSink.redactUrl("/relative/path"));
        assertEquals("https://hooks.example.com/…",
                WebhookAuditSink.redactUrl("https://hooks.example.com?token=leaked"));
        assertEquals("[unparseable url]", WebhookAuditSink.redactUrl("http://bad host/with space"));
    }

    // --- fixtures -------------------------------------------------------------------------------

    private HttpServer start(int status, long delayMs, AtomicReference<String> body,
                             AtomicReference<String> signature, AtomicReference<String> requestId)
            throws Exception {
        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext("/hook", exchange -> {
            try (InputStream in = exchange.getRequestBody()) {
                if (body != null) {
                    body.set(new String(in.readAllBytes(), StandardCharsets.UTF_8));
                }
            }
            if (signature != null) {
                signature.set(exchange.getRequestHeaders().getFirst("X-AJM-Signature"));
            }
            if (requestId != null) {
                requestId.set(exchange.getRequestHeaders().getFirst("X-AJM-Request-Id"));
            }
            if (delayMs > 0) {
                try {
                    Thread.sleep(delayMs);
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                }
            }
            exchange.sendResponseHeaders(status, -1);
            exchange.close();
        });
        http.start();
        return http;
    }

    private String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/hook";
    }

    private WebhookAuditSink sink(String url, int queueSize, int retries, int timeout,
                                  Set<String> configured, BundleContext context) {
        JobManagerSettings settings = settings(url, queueSize, retries, timeout, configured);
        WebhookAuditSink webhook = new WebhookAuditSink();
        inject(webhook, "settings", settings);
        inject(webhook, "metrics", new ConsoleMetricsImpl());
        if (context == null) {
            context = mock(BundleContext.class);
            when(context.getProperty("ajm.webhook.secret")).thenReturn(null);
        }
        webhook.activate(context);
        return webhook;
    }

    private static JobManagerSettings settings(String url, int queueSize, int retries, int timeout,
                                               Set<String> configured) {
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.auditSinks()).thenReturn(configured);
        when(settings.webhookUrl()).thenReturn(url);
        when(settings.webhookQueueSize()).thenReturn(queueSize);
        when(settings.webhookRetries()).thenReturn(retries);
        when(settings.webhookTimeoutMs()).thenReturn(timeout);
        return settings;
    }

    private static int deadPort() throws Exception {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private static SinkRecord record(String requestId) {
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("tier", "author");
        if (requestId != null) {
            metadata.put("requestId", requestId);
        }
        return new SinkRecord("STOP", "admin", "admin", "job-1", "com/acme/import", "OK",
                "Stopped.", "10.0.0.1", "curl", 12, metadata, 1_700_000_000_000L, requestId,
                "author", "eu-west");
    }

    private static String hmac(String body) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        StringBuilder hex = new StringBuilder();
        for (byte value : mac.doFinal(body.getBytes(StandardCharsets.UTF_8))) {
            hex.append(String.format(java.util.Locale.ROOT, "%02x", value));
        }
        return hex.toString();
    }

    private static void waitFor(java.util.function.BooleanSupplier condition) throws Exception {
        long deadline = System.currentTimeMillis() + 5_000L;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(25L);
        }
        throw new AssertionError("condition not met within 5 s");
    }

    private static void inject(Object target, String field, Object value) {
        try {
            Field handle = WebhookAuditSink.class.getDeclaredField(field);
            handle.setAccessible(true);
            handle.set(target, value);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("Cannot inject " + field, exception);
        }
    }
}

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
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * F6.6: a real local HTTP endpoint verifies delivery and the HMAC signature; a 500 response and a
 * missing secret degrade to counters and health, never to an exception in the caller.
 */
class WebhookAuditSinkTest {

    private static final String SECRET = "test-secret-not-a-production-value";

    private HttpServer server;

    @AfterEach
    void tearDown() {
        System.clearProperty("ajm.webhook.secret");
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void deliversTheSignedBodyAndEchoesTheCorrelationId() throws Exception {
        AtomicReference<String> body = new AtomicReference<>();
        AtomicReference<String> signature = new AtomicReference<>();
        AtomicReference<String> requestId = new AtomicReference<>();
        AtomicReference<String> event = new AtomicReference<>();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/hook", exchange -> {
            try (InputStream in = exchange.getRequestBody()) {
                body.set(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            }
            signature.set(exchange.getRequestHeaders().getFirst("X-AJM-Signature"));
            requestId.set(exchange.getRequestHeaders().getFirst("X-AJM-Request-Id"));
            event.set(exchange.getRequestHeaders().getFirst("X-AJM-Event"));
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        server.start();
        System.setProperty("ajm.webhook.secret", SECRET);

        WebhookAuditSink sink = sink(port());
        try {
            assertTrue(sink.accept(record()));
            waitFor(() -> ((Number) sink.health().get("sent")).intValue() == 1);
            assertEquals("audit", event.get());
            assertEquals("req-42", requestId.get());
            assertTrue(signature.get().startsWith("sha256="));
            assertEquals("sha256=" + hmac(body.get()), signature.get());
            assertTrue(body.get().contains("\"requestId\":\"req-42\""));
            assertTrue(body.get().contains("\"tier\":\"author\""));
        } finally {
            sink.deactivate();
        }
    }

    @Test
    void aFailedDeliveryIsCountedAndTheCallerStillGetsAnAcknowledgement() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/hook", exchange -> {
            exchange.sendResponseHeaders(500, -1);
            exchange.close();
        });
        server.start();
        System.setProperty("ajm.webhook.secret", SECRET);

        WebhookAuditSink sink = sink(port());
        try {
            // Queued, so the action is not blocked by the endpoint; the failure shows up later.
            assertTrue(sink.accept(record()));
            waitFor(() -> ((Number) sink.health().get("failed")).intValue() >= 1);
            assertNotNull(sink.health().get("lastError"));
        } finally {
            sink.deactivate();
        }
    }

    @Test
    void withoutASecretNothingIsPosted() {
        WebhookAuditSink sink = sink(9);
        try {
            assertFalse(sink.accept(record()), "a record is never posted unsigned");
            assertEquals(Boolean.FALSE, sink.health().get("secretConfigured"));
            assertEquals(0, ((Number) sink.health().get("sent")).intValue());
        } finally {
            sink.deactivate();
        }
    }

    private WebhookAuditSink sink(int port) {
        JobManagerSettings settings = mock(JobManagerSettings.class);
        when(settings.auditSinks()).thenReturn(Set.of("webhook", "jcr"));
        when(settings.webhookUrl()).thenReturn("http://127.0.0.1:" + port + "/hook?token=ignored");
        when(settings.webhookTimeoutMs()).thenReturn(2_000);
        when(settings.webhookQueueSize()).thenReturn(10);
        when(settings.webhookRetries()).thenReturn(1);
        WebhookAuditSink sink = new WebhookAuditSink();
        inject(sink, "settings", settings);
        inject(sink, "metrics", new ConsoleMetricsImpl());
        BundleContext context = mock(BundleContext.class);
        when(context.getProperty("ajm.webhook.secret")).thenReturn(null);
        sink.activate(context);
        return sink;
    }

    private int port() {
        return server.getAddress().getPort();
    }

    private static SinkRecord record() {
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("requestId", "req-42");
        metadata.put("tier", "author");
        return new SinkRecord("STOP", "admin", "admin", "job-1", "com/acme/import", "OK",
                "Stopped.", "10.0.0.1", "curl", 12, metadata, 1_700_000_000_000L, "req-42",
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

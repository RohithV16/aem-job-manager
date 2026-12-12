package io.github.rohithv16.aem.jobmanager.audit;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.service.ConsoleMetrics;
import org.osgi.framework.BundleContext;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * F6.6: the HMAC-signed HTTP webhook sink.
 *
 * <p><b>Fail soft.</b> {@link #accept(SinkRecord)} only offers the record to a bounded queue and
 * returns; delivery happens on a single daemon thread with a short timeout and a small retry count.
 * A full queue (or a dead endpoint) increments the dropped/failed counters and returns false - it
 * never blocks the console action that produced the record.</p>
 *
 * <p><b>The secret is never in configuration.</b> It is read from the {@code ajm.webhook.secret}
 * framework property, then the {@code AJM_WEBHOOK_SECRET} deployment variable, then the
 * {@code ajm.webhook.secret} system property. No secret means the sink refuses to send at all
 * (records are never posted unsigned) and reports WARN in diagnostics.</p>
 *
 * <p><b>Signature.</b> {@code X-AJM-Signature: sha256=<hex(HMAC-SHA256(body))>} over the exact
 * bytes sent, with {@code X-AJM-Event: audit} and the record's correlation id echoed in
 * {@code X-AJM-Request-Id}.</p>
 */
@Component(service = AuditSink.class, immediate = true)
public class WebhookAuditSink implements AuditSink {

    private static final Logger LOG = LoggerFactory.getLogger(WebhookAuditSink.class);
    private static final long SHUTDOWN_WAIT_MS = 2000L;
    private static final long RETRY_BACKOFF_MS = 150L;

    @Reference
    private JobManagerSettings settings;

    @Reference
    private ConsoleMetrics metrics;

    private volatile BundleContext bundleContext;

    private BlockingQueue<SinkRecord> queue;
    private ExecutorService worker;
    private volatile boolean running;

    private final AtomicLong queued = new AtomicLong();
    private final AtomicLong sent = new AtomicLong();
    private final AtomicLong failed = new AtomicLong();
    private final AtomicLong dropped = new AtomicLong();
    private volatile String lastError;
    private volatile long lastErrorAt;

    @Activate
    protected void activate(BundleContext context) {
        this.bundleContext = context;
        int capacity = Math.max(10, settings.webhookQueueSize());
        this.queue = new ArrayBlockingQueue<>(capacity);
    }

    @Deactivate
    protected void deactivate() {
        running = false;
        ExecutorService current = worker;
        if (current != null) {
            current.shutdownNow();
            try {
                current.awaitTermination(SHUTDOWN_WAIT_MS, TimeUnit.MILLISECONDS);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
        }
        worker = null;
        bundleContext = null;
    }

    @Override
    public String id() {
        return "webhook";
    }

    @Override
    public boolean enabled() {
        try {
            return settings.auditSinks().contains("webhook") && !settings.webhookUrl().isBlank();
        } catch (RuntimeException exception) {
            return false;
        }
    }

    @Override
    public boolean accept(SinkRecord record) {
        if (!enabled()) {
            return false;
        }
        if (secret() == null) {
            metrics.sink("webhook", "failed");
            error("No HMAC secret is configured; set AJM_WEBHOOK_SECRET. The record was not posted.");
            return false;
        }
        BlockingQueue<SinkRecord> current = queue;
        if (current == null) {
            metrics.sink("webhook", "failed");
            error("The webhook sink is not active.");
            return false;
        }
        ensureStarted();
        if (!current.offer(record)) {
            dropped.incrementAndGet();
            metrics.increment(ConsoleMetrics.Named.SINK_QUEUE_REJECTED);
            metrics.sink("webhook", "dropped");
            error("The bounded webhook queue is full; the record was dropped.");
            return false;
        }
        queued.incrementAndGet();
        return true;
    }

    @Override
    public Map<String, Object> health() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("url", redactUrl(settings.webhookUrl()));
        row.put("secretConfigured", secret() != null);
        row.put("queued", queued.get());
        row.put("pending", queue == null ? 0 : queue.size());
        row.put("sent", sent.get());
        row.put("failed", failed.get());
        row.put("dropped", dropped.get());
        row.put("lastError", lastError);
        row.put("lastErrorAt", lastErrorAt == 0 ? null : lastErrorAt);
        return row;
    }

    // --- delivery -------------------------------------------------------------------------------

    private synchronized void ensureStarted() {
        if (running) {
            return;
        }
        running = true;
        worker = Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, "aem-job-manager-webhook-sink");
            thread.setDaemon(true);
            return thread;
        });
        worker.execute(this::drain);
    }

    private void drain() {
        while (running) {
            SinkRecord record;
            try {
                record = queue.poll(500, TimeUnit.MILLISECONDS);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                return;
            }
            if (record == null) {
                continue;
            }
            deliver(record);
        }
    }

    private void deliver(SinkRecord record) {
        String body = record.json();
        int attempts = 1 + Math.max(0, settings.webhookRetries());
        String error = "The webhook endpoint refused the record.";
        for (int attempt = 1; attempt <= attempts; attempt++) {
            try {
                int status = post(body, record);
                if (status >= 200 && status < 300) {
                    sent.incrementAndGet();
                    metrics.sink("webhook", "sent");
                    return;
                }
                error = "The webhook endpoint answered HTTP " + status + ".";
            } catch (Exception exception) {
                error = "The webhook call failed: " + exception.getClass().getSimpleName();
                LOG.debug("Webhook delivery attempt {} failed", attempt, exception);
            }
            if (attempt < attempts) {
                try {
                    Thread.sleep(RETRY_BACKOFF_MS * attempt);
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        failed.incrementAndGet();
        metrics.sink("webhook", "failed");
        error(error);
    }

    private int post(String body, SinkRecord record) throws Exception {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        HttpURLConnection connection = (HttpURLConnection) URI.create(settings.webhookUrl())
                .toURL().openConnection();
        try {
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(settings.webhookTimeoutMs());
            connection.setReadTimeout(settings.webhookTimeoutMs());
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(bytes.length);
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            connection.setRequestProperty("X-AJM-Event", "audit");
            connection.setRequestProperty("X-AJM-Signature", "sha256=" + signature(bytes));
            if (record.requestId() != null && !record.requestId().isBlank()) {
                connection.setRequestProperty("X-AJM-Request-Id", record.requestId());
            }
            try (OutputStream out = connection.getOutputStream()) {
                out.write(bytes);
            }
            return connection.getResponseCode();
        } finally {
            connection.disconnect();
        }
    }

    private String signature(byte[] body) throws Exception {
        String secret = secret();
        if (secret == null) {
            throw new IllegalStateException("No HMAC secret configured");
        }
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] digest = mac.doFinal(body);
        StringBuilder hex = new StringBuilder(digest.length * 2);
        for (byte value : digest) {
            hex.append(String.format(java.util.Locale.ROOT, "%02x", value));
        }
        return hex.toString();
    }

    /** Never logged, never returned in health: presence only. */
    private String secret() {
        try {
            BundleContext context = bundleContext;
            Object framework = context == null ? null : context.getProperty("ajm.webhook.secret");
            if (framework instanceof String value && !value.isBlank()) {
                return value.trim();
            }
            String env = System.getenv("AJM_WEBHOOK_SECRET");
            if (env != null && !env.isBlank()) {
                return env.trim();
            }
            String property = System.getProperty("ajm.webhook.secret");
            return property == null || property.isBlank() ? null : property.trim();
        } catch (RuntimeException exception) {
            return null;
        }
    }

    private void error(String message) {
        lastError = message;
        lastErrorAt = System.currentTimeMillis();
        LOG.debug("Webhook sink: {}", message);
    }

    /**
     * P6-15: the health row keeps only {@code scheme://host:port}. Slack/Teams-style webhook URLs
     * carry the credential in the path, so echoing the path back to an admin (or into a log) leaked
     * a usable secret. The path is elided, not hashed: a hash is still a stable identifier an
     * attacker can match against a known URL.
     */
    static String redactUrl(String url) {
        if (url == null || url.isBlank()) {
            return "";
        }
        try {
            URI uri = URI.create(url);
            String scheme = uri.getScheme() == null ? "" : uri.getScheme() + "://";
            String host = uri.getHost() == null ? "" : uri.getHost();
            String port = uri.getPort() < 0 ? "" : ":" + uri.getPort();
            String elided = uri.getRawPath() != null && !uri.getRawPath().isEmpty()
                    || uri.getRawQuery() != null ? "/…" : "";
            return scheme + host + port + elided;
        } catch (RuntimeException exception) {
            return "[unparseable url]";
        }
    }
}

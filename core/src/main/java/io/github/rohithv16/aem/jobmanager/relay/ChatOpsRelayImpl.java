package io.github.rohithv16.aem.jobmanager.relay;

import com.day.cq.mailer.MessageGateway;
import com.day.cq.mailer.MessageGatewayService;
import io.github.rohithv16.aem.jobmanager.api.support.ChatOpsRelay;
import io.github.rohithv16.aem.jobmanager.audit.AuditEvent;
import io.github.rohithv16.aem.jobmanager.audit.AuditService;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.util.JobMapper;
import io.github.rohithv16.aem.jobmanager.util.Json;
import org.apache.commons.mail.SimpleEmail;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * F8.11: the reference relay. Outbound only - this class registers no servlet, reads no request
 * and has no command parser, which is why "no inbound endpoint is added to AEM" is a property of
 * the wiring rather than a promise.
 *
 * <p>Delivery runs on one daemon thread behind a bounded queue. A chat or SMTP endpoint that is
 * down or slow can never stretch or fail a write that has already been applied and audited; the
 * write thread only builds the redacted payload and offers it to the queue.</p>
 *
 * <p>Each summary is attempted on every configured transport independently. Slack receives
 * {@code {"text": "..."}}; Teams receives the Workflows adaptive-card envelope; email goes through
 * the Day CQ Mail Service's {@link MessageGatewayService}, so the From address and SMTP connection
 * are the mail service's configuration, not this bundle's.</p>
 */
@Component(service = ChatOpsRelay.class, immediate = true)
public class ChatOpsRelayImpl implements ChatOpsRelay {

    private static final Logger LOG = LoggerFactory.getLogger(ChatOpsRelayImpl.class);

    private static final int MAX_ITEMS = 10;

    @Reference
    private JobManagerSettings settings;

    @Reference
    private AuditService audit;

    /** Optional so the write path still works on an instance without the mail service. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL)
    private MessageGatewayService mailer;

    private volatile ThreadPoolExecutor executor;

    private final AtomicLong posted = new AtomicLong();
    private final AtomicLong refused = new AtomicLong();
    private final AtomicLong failed = new AtomicLong();
    private final AtomicLong sentSlack = new AtomicLong();
    private final AtomicLong sentTeams = new AtomicLong();
    private final AtomicLong sentEmail = new AtomicLong();
    /** Timestamps of accepted summaries inside the current interval; the cap is a hard refusal. */
    private final Deque<Long> stamps = new ArrayDeque<>();
    private volatile String lastOutcome;
    private volatile String lastError;
    private volatile long lastErrorAt;

    /**
     * Explicit test-only hook. Production configuration must never set this: it permits loopback
     * HTTP and private webhook hosts so the transport tests can use a local HTTP server.
     */
    private volatile boolean allowPrivateHostsForTests;

    void allowPrivateHostsForTests(boolean allow) {
        this.allowPrivateHostsForTests = allow;
    }

    @Activate
    void activate() {
        int queueSize = Math.max(1, settings.relayQueueSize());
        this.executor = new ThreadPoolExecutor(1, 1, 30L, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(queueSize), runnable -> {
                    Thread thread = new Thread(runnable, "aem-job-manager-relay");
                    thread.setDaemon(true);
                    return thread;
                }, new ThreadPoolExecutor.AbortPolicy());
        this.executor.allowCoreThreadTimeOut(true);
    }

    @Deactivate
    void deactivate() {
        ThreadPoolExecutor current = executor;
        executor = null;
        if (current != null) {
            current.shutdownNow();
        }
    }

    @Override
    public Delivery afterAction(String action, String actor, String role, String reason,
                                JobDtos.ActionResponse response, String consoleUrl) {
        try {
            return enqueue(notification(action, actor, role, reason, response, consoleUrl));
        } catch (RuntimeException exception) {
            return failure("The notification could not be built.", exception);
        }
    }

    @Override
    public Delivery afterOperation(String action, String actor, String role, String reason,
                                   String summary, List<Item> items, String consoleUrl) {
        try {
            return enqueue(new Notification(action, actor, role, reason, summary, items, consoleUrl));
        } catch (RuntimeException exception) {
            return failure("The notification could not be built.", exception);
        }
    }

    private Notification notification(String action, String actor, String role, String reason,
                                      JobDtos.ActionResponse response, String consoleUrl) {
        List<Item> items = new ArrayList<>();
        if (response != null && response.results() != null) {
            for (JobDtos.ActionOutcome outcome : response.results()) {
                if (items.size() >= MAX_ITEMS) {
                    break;
                }
                items.add(new Item(outcome.jobId(), null, outcome.outcome(), outcome.message()));
            }
        }
        String summary;
        if (response == null) {
            summary = "No result was returned.";
        } else if (response.summary() != null) {
            summary = response.summary().applied() + " applied, " + response.summary().skipped()
                    + " skipped, " + response.summary().failed() + " failed.";
            if (response.message() != null && !response.message().isBlank()) {
                summary = summary + " " + response.message();
            }
        } else {
            summary = response.message();
        }
        return new Notification(action, actor, role, reason, summary, items, consoleUrl);
    }

    private Delivery enqueue(Notification notification) {
        if (!settings.relayEnabled()) {
            return finish(Outcome.DISABLED, "Outbound notifications are disabled.", notification, false);
        }
        Targets targets = targets();
        if (targets.none()) {
            return finish(Outcome.NOT_CONFIGURED,
                    "No notification transport is configured (no Slack URL, no Teams URL, and no "
                            + "email recipients).",
                    notification, true);
        }
        int remaining = reserveSlot();
        if (remaining < 0) {
            return finish(Outcome.CAP_REACHED, "The notification cap of "
                    + settings.relayMaxPerInterval() + " per interval is exhausted; nothing was queued.",
                    notification, true);
        }
        Task task;
        try {
            task = task(notification, targets);
        } catch (RuntimeException exception) {
            return failure("The notification payload could not be built.", exception);
        }
        posted.incrementAndGet();
        ThreadPoolExecutor current = executor;
        if (current == null) {
            // A unit test that did not run @Activate still exercises the transports directly.
            deliver(task);
            return new Delivery(Outcome.QUEUED, "Delivered without a queue.", remaining());
        }
        lastOutcome = Outcome.QUEUED.name();
        try {
            current.execute(() -> deliver(task));
        } catch (RejectedExecutionException exception) {
            posted.decrementAndGet();
            return finish(Outcome.QUEUE_FULL,
                    "The notification queue is full; the summary was dropped.", notification, true);
        }
        return new Delivery(Outcome.QUEUED, "Queued for " + targets.describe() + ".", remaining());
    }

    private Delivery failure(String detail, RuntimeException exception) {
        lastError = detail + " (" + exception.getClass().getSimpleName() + ")";
        lastErrorAt = System.currentTimeMillis();
        LOG.debug("Chat-ops relay failed", exception);
        return new Delivery(Outcome.FAILED, lastError, remaining());
    }

    /** Builds every transport payload now, so delivery never touches request state. */
    private Task task(Notification notification, Targets targets) {
        String text = text(notification);
        String slack = write(Map.of("text", text));
        String teams = write(teamsEnvelope(text));
        return new Task(notification, targets, text, slack, teams);
    }

    private static String text(Notification notification) {
        StringBuilder text = new StringBuilder();
        text.append("AEM Job Manager · write applied\n");
        text.append("Action: ").append(redact(notification.action())).append('\n');
        text.append("Actor: ").append(redact(notification.actor()));
        if (notification.role() != null && !notification.role().isBlank()) {
            text.append(" (").append(redact(notification.role())).append(')');
        }
        text.append('\n');
        if (notification.reason() != null && !notification.reason().isBlank()) {
            text.append("Reason: ").append(redact(notification.reason())).append('\n');
        }
        if (notification.summary() != null && !notification.summary().isBlank()) {
            text.append("Result: ").append(redact(notification.summary())).append('\n');
        }
        if (!notification.items().isEmpty()) {
            text.append("Jobs:\n");
            int count = 0;
            for (Item item : notification.items()) {
                if (count++ >= MAX_ITEMS) {
                    break;
                }
                text.append("- ");
                if (item.jobId() != null && !item.jobId().isBlank()) {
                    text.append(redact(item.jobId())).append(" · ");
                }
                text.append(redact(item.outcome()));
                if (item.message() != null && !item.message().isBlank()) {
                    text.append(" — ").append(redact(item.message()));
                }
                text.append('\n');
            }
        }
        if (notification.consoleUrl() != null && !notification.consoleUrl().isBlank()) {
            String link = safeConsoleUrl(notification.consoleUrl());
            if (link != null) {
                text.append("Open: ").append(redact(link)).append('\n');
            }
        }
        return text.toString();
    }

    /** An absolute HTTP(S) console link with no credentials or control characters, or null. */
    private static String safeConsoleUrl(String value) {
        String trimmed = value == null ? "" : value.trim();
        if (trimmed.isEmpty() || trimmed.length() > 2048) {
            return null;
        }
        for (int index = 0; index < trimmed.length(); index++) {
            char character = trimmed.charAt(index);
            if (character < 0x20 || character == 0x7f || Character.isWhitespace(character)) {
                return null;
            }
        }
        try {
            URI uri = URI.create(trimmed);
            String scheme = uri.getScheme();
            if (!"https".equalsIgnoreCase(scheme) && !"http".equalsIgnoreCase(scheme)) {
                return null;
            }
            if (uri.getHost() == null || uri.getHost().isBlank() || uri.getUserInfo() != null) {
                return null;
            }
            return trimmed;
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    /**
     * Teams Workflows accepts the message envelope with an adaptive card. The card is plain text:
     * Workflows does not render interactive buttons reliably, so the console link is a line of text.
     */
    private static Map<String, Object> teamsEnvelope(String text) {
        Map<String, Object> card = new LinkedHashMap<>();
        card.put("$schema", "http://adaptivecards.io/schemas/adaptive-card.json");
        card.put("type", "AdaptiveCard");
        card.put("version", "1.4");
        card.put("body", List.of(Map.of("type", "TextBlock", "text", text, "wrap", true)));
        Map<String, Object> attachment = new LinkedHashMap<>();
        attachment.put("contentType", "application/vnd.microsoft.card.adaptive");
        attachment.put("contentUrl", null);
        attachment.put("content", card);
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("type", "message");
        envelope.put("attachments", List.of(attachment));
        return envelope;
    }

    private static String write(Object value) {
        try {
            return Json.MAPPER.writeValueAsString(value);
        } catch (Exception exception) {
            throw new IllegalStateException("Unable to serialise a notification", exception);
        }
    }

    /** Runs on the delivery thread. Every transport is independent; one failure never cancels another. */
    private void deliver(Task task) {
        boolean anySent = false;
        boolean anyAttempted = false;
        if (task.targets().slackUrl() != null) {
            anyAttempted = true;
            anySent |= sendWebhook("slack", task.targets().slackUrl(), task.slack(), task.notification());
        }
        if (task.targets().teamsUrl() != null) {
            anyAttempted = true;
            anySent |= sendWebhook("teams", task.targets().teamsUrl(), task.teams(), task.notification());
        }
        if (!task.targets().emailRecipients().isEmpty()) {
            anyAttempted = true;
            anySent |= sendEmail(task);
        }
        if (!anyAttempted) {
            lastOutcome = Outcome.NOT_CONFIGURED.name();
            return;
        }
        lastOutcome = anySent ? "SENT" : "FAILED";
        if (!anySent) {
            failed.incrementAndGet();
        }
    }

    private boolean sendWebhook(String transport, String url, String body, Notification notification) {
        try {
            int status = post(url, body);
            if (status >= 200 && status < 300) {
                increment(transport);
                audit(notification, transport, true, "Posted to " + transport + " (HTTP " + status + ").");
                return true;
            }
            audit(notification, transport, false,
                    "The " + transport + " endpoint answered HTTP " + status + ".");
            noteError("The " + transport + " endpoint answered HTTP " + status + ".");
            return false;
        } catch (Exception exception) {
            audit(notification, transport, false,
                    "The " + transport + " call failed (" + exception.getClass().getSimpleName() + ").");
            noteError("The " + transport + " call failed (" + exception.getClass().getSimpleName() + ").");
            return false;
        }
    }

    private boolean sendEmail(Task task) {
        MessageGatewayService service = mailer;
        if (service == null) {
            audit(task.notification(), "email", false,
                    "The Day CQ Mail Service is not available; the email was not sent.");
            noteError("The Day CQ Mail Service is not available.");
            return false;
        }
        try {
            SimpleEmail email = new SimpleEmail();
            email.setSubject("[AEM Job Manager] " + redact(task.notification().action())
                    + " by " + redact(task.notification().actor()));
            email.setMsg(task.text());
            for (String recipient : task.targets().emailRecipients()) {
                email.addTo(recipient);
            }
            MessageGateway<SimpleEmail> gateway = service.getGateway(SimpleEmail.class);
            if (gateway == null) {
                audit(task.notification(), "email", false,
                        "The Day CQ Mail Service returned no email gateway; the email was not sent.");
                noteError("The Day CQ Mail Service returned no email gateway.");
                return false;
            }
            gateway.send(email);
            sentEmail.incrementAndGet();
            audit(task.notification(), "email", true, "Email accepted by the Day CQ Mail Service.");
            return true;
        } catch (Exception exception) {
            audit(task.notification(), "email", false,
                    "The email call failed (" + exception.getClass().getSimpleName() + ").");
            noteError("The email call failed (" + exception.getClass().getSimpleName() + ").");
            return false;
        }
    }

    private void increment(String transport) {
        switch (transport) {
            case "slack" -> sentSlack.incrementAndGet();
            case "teams" -> sentTeams.incrementAndGet();
            case "email" -> sentEmail.incrementAndGet();
            default -> { }
        }
    }

    private void noteError(String detail) {
        lastError = detail;
        lastErrorAt = System.currentTimeMillis();
        LOG.debug("Notification transport failed: {}", detail);
    }

    private int post(String url, String body) throws Exception {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        URI uri = URI.create(url);
        // Re-check right before the socket is opened, with unresolvable hosts failing closed.
        if (!permittedWebhookUri(uri, true)) {
            throw new IllegalArgumentException("The webhook URL host is not permitted.");
        }
        HttpURLConnection connection = (HttpURLConnection) uri.toURL().openConnection();
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(settings.relayTimeoutMs());
            connection.setReadTimeout(settings.relayTimeoutMs());
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(bytes.length);
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            try (OutputStream out = connection.getOutputStream()) {
                out.write(bytes);
            }
            return connection.getResponseCode();
        } finally {
            connection.disconnect();
        }
    }

    /** Resolves the configured transports. Webhook URLs must be HTTPS; loopback HTTP is test-only. */
    private Targets targets() {
        return new Targets(webhook(settings.relaySlackWebhookUrl(), "Slack"),
                webhook(settings.relayTeamsWebhookUrl(), "Teams"),
                settings.relayEmailRecipients());
    }

    /** A configured URL, or null when it is empty, an unresolved placeholder, or not HTTPS. */
    private String webhook(String url, String name) {
        return webhook(url, name, true);
    }

    private String webhook(String url, String name, boolean warn) {
        String value = url == null ? "" : url.trim();
        if (value.isEmpty() || value.startsWith("$[")) {
            // An unresolved $[secret:NAME] is not a URL, and posting to the literal placeholder
            // would leak the secret's name to an arbitrary host.
            return null;
        }
        try {
            URI uri = URI.create(value);
            if (permittedWebhookUri(uri, false)) {
                return value;
            }
        } catch (IllegalArgumentException exception) {
            // Fall through to the warning.
        }
        // status() probes the configuration on every meta read; only a write path is worth a
        // warning, or an operator would see one per console load.
        if (warn) {
            LOG.warn("AEM Job Manager: the {} webhook URL must be HTTPS and must not target a "
                    + "loopback, private, link-local or otherwise non-public host; the transport is disabled.",
                    name);
        } else {
            LOG.debug("AEM Job Manager: the {} webhook URL is not permitted.", name);
        }
        return null;
    }

    /**
     * A webhook URL is permitted only when it is HTTPS to a public host. The explicit test hook
     * permits the local HTTP server the transport tests use; production never enables it.
     */
    private boolean permittedWebhookUri(URI uri, boolean rejectUnresolvable) {
        String scheme = uri.getScheme();
        String host = normaliseHost(uri.getHost());
        if (scheme == null || host == null || host.isEmpty() || uri.getUserInfo() != null) {
            return false;
        }
        if (!"https".equalsIgnoreCase(scheme)) {
            return "http".equalsIgnoreCase(scheme)
                    && allowPrivateHostsForTests
                    && isLoopbackHost(host);
        }
        if (allowPrivateHostsForTests) {
            return true;
        }
        return isPublicHost(host, rejectUnresolvable);
    }

    private static String normaliseHost(String host) {
        if (host == null) {
            return null;
        }
        String value = host.trim().toLowerCase(java.util.Locale.ROOT);
        if (value.startsWith("[") && value.endsWith("]") && value.length() > 2) {
            value = value.substring(1, value.length() - 1);
        }
        while (value.endsWith(".") && value.length() > 1) {
            value = value.substring(0, value.length() - 1);
        }
        return value;
    }

    private static boolean isLoopbackHost(String host) {
        if ("localhost".equals(host) || "::1".equals(host)) {
            return true;
        }
        try {
            return InetAddress.getByName(host).isLoopbackAddress();
        } catch (UnknownHostException | SecurityException exception) {
            return false;
        }
    }

    private static boolean isPublicHost(String host, boolean rejectUnresolvable) {
        if ("localhost".equals(host) || host.endsWith(".localhost")
                || host.endsWith(".local") || host.endsWith(".internal")
                || host.endsWith(".home.arpa")) {
            return false;
        }
        try {
            InetAddress[] addresses = InetAddress.getAllByName(host);
            if (addresses == null || addresses.length == 0) {
                return false;
            }
            for (InetAddress address : addresses) {
                if (isBlockedAddress(address)) {
                    return false;
                }
            }
            return true;
        } catch (UnknownHostException | SecurityException exception) {
            // At configuration time an unresolvable name is not yet known to be public; the
            // connection path re-checks and refuses it before any socket is opened.
            return !rejectUnresolvable;
        }
    }

    private static boolean isBlockedAddress(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress()
                || address.isLinkLocalAddress() || address.isSiteLocalAddress()
                || address.isMulticastAddress()) {
            return true;
        }
        byte[] bytes = address.getAddress();
        if (address instanceof Inet4Address && bytes.length == 4) {
            return isBlockedIpv4(bytes);
        }
        if (bytes.length == 16) {
            int first = bytes[0] & 0xff;
            // Unique local IPv6 (fc00::/7) and deprecated site-local (fec0::/10) are not public.
            if ((first & 0xfe) == 0xfc || (first == 0xfe && (bytes[1] & 0xc0) == 0xc0)) {
                return true;
            }
            boolean ipv4Mapped = true;
            for (int index = 0; index < 10; index++) {
                if (bytes[index] != 0) {
                    ipv4Mapped = false;
                    break;
                }
            }
            if (ipv4Mapped && (bytes[10] & 0xff) == 0xff && (bytes[11] & 0xff) == 0xff) {
                return isBlockedIpv4(new byte[] {bytes[12], bytes[13], bytes[14], bytes[15]});
            }
        }
        return false;
    }

    private static boolean isBlockedIpv4(byte[] bytes) {
        int first = bytes[0] & 0xff;
        int second = bytes[1] & 0xff;
        int third = bytes[2] & 0xff;
        if (first == 0 || first == 10 || first == 127) {
            return true;
        }
        if (first == 100 && second >= 64 && second <= 127) {
            return true;
        }
        if (first == 169 && second == 254) {
            return true;
        }
        if (first == 172 && second >= 16 && second <= 31) {
            return true;
        }
        if (first == 192 && second == 168) {
            return true;
        }
        if (first == 192 && second == 0 && third == 0) {
            return true;
        }
        if (first == 198 && (second == 18 || second == 19)) {
            return true;
        }
        return first >= 224;
    }

    /**
     * Reserves one slot inside the rolling interval. Returns the remaining allowance, or -1 when the
     * cap is exhausted. Synchronised on the deque: two concurrent writes must not both take the
     * last slot.
     */
    private int reserveSlot() {
        long now = System.currentTimeMillis();
        long windowMs = Math.max(5, settings.relayIntervalSeconds()) * 1000L;
        int cap = Math.max(1, settings.relayMaxPerInterval());
        synchronized (stamps) {
            while (!stamps.isEmpty() && now - stamps.peekFirst() >= windowMs) {
                stamps.pollFirst();
            }
            if (stamps.size() >= cap) {
                return -1;
            }
            stamps.addLast(now);
            return cap - stamps.size();
        }
    }

    private int remaining() {
        long now = System.currentTimeMillis();
        long windowMs = Math.max(5, settings.relayIntervalSeconds()) * 1000L;
        int cap = Math.max(1, settings.relayMaxPerInterval());
        synchronized (stamps) {
            while (!stamps.isEmpty() && now - stamps.peekFirst() >= windowMs) {
                stamps.pollFirst();
            }
            return cap - stamps.size();
        }
    }

    private Delivery finish(Outcome outcome, String detail, Notification notification, boolean auditIt) {
        lastOutcome = outcome.name();
        if (outcome == Outcome.CAP_REACHED || outcome == Outcome.QUEUE_FULL) {
            refused.incrementAndGet();
        }
        // DISABLED is an explicit operator choice: auditing "relay is off" after every write would
        // fill the audit trail with noise that says nothing about the write. Every other outcome is
        // audited.
        if (auditIt) {
            auditCode(notification, "all", "RELAY_" + outcome.name(), detail);
        }
        return new Delivery(outcome, detail, remaining());
    }

    private void audit(Notification notification, String transport, boolean sent, String detail) {
        auditCode(notification, transport, sent ? "RELAY_SENT" : "RELAY_FAILED", detail);
    }

    private void auditCode(Notification notification, String transport, String code, String detail) {
        try {
            Map<String, String> metadata = new LinkedHashMap<>();
            metadata.put("action", notification.action() == null ? "" : notification.action());
            metadata.put("transport", transport);
            audit.append(new AuditEvent("RELAY", notification.actor(), notification.role(), null, null,
                    code, detail, null, null, 0, metadata, System.currentTimeMillis()));
        } catch (RuntimeException exception) {
            LOG.debug("Unable to audit relay outcome", exception);
        }
    }

    private static String redact(String value) {
        return JobMapper.redactText(value == null ? "" : value);
    }

    @Override
    public Map<String, Object> status() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("enabled", settings.relayEnabled());
        row.put("slackConfigured", webhook(settings.relaySlackWebhookUrl(), "Slack", false) != null);
        row.put("teamsConfigured", webhook(settings.relayTeamsWebhookUrl(), "Teams", false) != null);
        row.put("emailConfigured", !settings.relayEmailRecipients().isEmpty());
        row.put("emailDefault", true);
        row.put("emailRecipients", settings.relayEmailRecipients().size());
        row.put("posted", posted.get());
        row.put("refused", refused.get());
        row.put("failed", failed.get());
        row.put("sentSlack", sentSlack.get());
        row.put("sentTeams", sentTeams.get());
        row.put("sentEmail", sentEmail.get());
        row.put("queued", executor == null ? 0 : executor.getQueue().size());
        row.put("cap", settings.relayMaxPerInterval());
        row.put("remaining", remaining());
        row.put("lastOutcome", lastOutcome);
        row.put("lastError", lastError);
        row.put("lastErrorAt", lastErrorAt == 0 ? null : lastErrorAt);
        // No URL is echoed, even elided: the path carries the webhook token.
        return row;
    }

    /** One built summary: the transport payloads are fixed before the request thread returns. */
    private record Task(Notification notification, Targets targets, String text, String slack,
                        String teams) {
    }

    private record Targets(String slackUrl, String teamsUrl, List<String> emailRecipients) {

        boolean none() {
            return slackUrl == null && teamsUrl == null && (emailRecipients == null || emailRecipients.isEmpty());
        }

        String describe() {
            List<String> names = new ArrayList<>();
            if (slackUrl != null) {
                names.add("Slack");
            }
            if (teamsUrl != null) {
                names.add("Teams");
            }
            if (emailRecipients != null && !emailRecipients.isEmpty()) {
                names.add("email");
            }
            return String.join(", ", names);
        }
    }
}

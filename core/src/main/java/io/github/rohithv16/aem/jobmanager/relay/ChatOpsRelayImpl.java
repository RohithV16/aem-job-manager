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
import org.apache.commons.mail.MultiPartEmail;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;
import org.osgi.service.component.annotations.ReferencePolicy;
import org.osgi.service.component.annotations.ReferencePolicyOption;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.activation.DataSource;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.SNIHostName;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.Collection;

/**
 * The reference relay. Outbound only - this class registers no servlet, reads no request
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
    private static final int INLINE_LOG_LINES = 10;
    private static final int MAX_ATTACHMENT_BYTES = 256 * 1024;
    private static final String DEFAULT_DASHBOARD_PATH = "/apps/aem-job-manager/content/dashboard.html";
    private static final String JOB_ID_LABEL = "Job id";
    private static final String RESULT_LABEL = "Result: ";
    private static final String FAILURE_LABEL = "failure";
    private static final String EMAIL_LABEL = "email";
    private static final String SLACK_LABEL = "Slack";
    private static final String TEAMS_LABEL = "Teams";

    @Reference
    private JobManagerSettings settings;

    @Reference
    private AuditService audit;

    /** Optional so the write path still works on an instance without the mail service. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL,
            policy = ReferencePolicy.DYNAMIC, policyOption = ReferencePolicyOption.GREEDY)
    private volatile MessageGatewayService mailer;

    private static final java.util.regex.Pattern CN_PATTERN = java.util.regex.Pattern
            .compile("(?:^|,)CN=([^,]+)", java.util.regex.Pattern.CASE_INSENSITIVE);

    /** injectable DNS resolution so pinning and blocklist tests need no real DNS. */
    @FunctionalInterface
    interface DnsLookup {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    private volatile DnsLookup dnsResolver = InetAddress::getAllByName;

    /** short-TTL cache of validated webhook URIs/DNS so /meta does not block on DNS. */
    private static final long WEBHOOK_CACHE_MS = 30_000L;
    private final AtomicReference<WebhookCache> webhookCache = new AtomicReference<>();

    /** SMTP runs on its own small pool so a stalled gateway cannot starve webhooks. */
    private final AtomicReference<ThreadPoolExecutor> emailExecutor = new AtomicReference<>();

    private final AtomicReference<ThreadPoolExecutor> executor = new AtomicReference<>();
    private volatile boolean deactivated;

    private final AtomicLong posted = new AtomicLong();
    private final AtomicLong refused = new AtomicLong();
    private final AtomicLong failed = new AtomicLong();
    private final AtomicLong sentSlack = new AtomicLong();
    private final AtomicLong sentTeams = new AtomicLong();
    private final AtomicLong sentEmail = new AtomicLong();
    /** Timestamps of accepted operation/success summaries inside the current interval. */
    private final Deque<Long> stamps = new ArrayDeque<>();
    /** Failures have their own budget so a success/operation burst can never suppress an alert. */
    private final Deque<Long> failureStamps = new ArrayDeque<>();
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
        this.webhookCache.set(null);
    }

    void dnsResolver(DnsLookup resolver) {
        this.dnsResolver = resolver == null ? InetAddress::getAllByName : resolver;
        this.webhookCache.set(null);
    }

    private record WebhookCache(String rawSlack, String rawTeams, boolean allowPrivate,
                                long checkedAt, String slackUrl, String teamsUrl) {
        boolean matches(String slack, String teams, boolean allow) {
            return java.util.Objects.equals(rawSlack, slack)
                    && java.util.Objects.equals(rawTeams, teams)
                    && allowPrivate == allow;
        }
    }

    @Activate
    void activate() {
        this.deactivated = false;
        int queueSize = Math.max(1, settings.relayQueueSize());
        ThreadPoolExecutor activatedExecutor = new ThreadPoolExecutor(1, 1, 30L, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(queueSize), runnable -> {
                    Thread thread = new Thread(runnable, "aem-job-manager-relay");
                    thread.setDaemon(true);
                    return thread;
                }, new ThreadPoolExecutor.AbortPolicy());
        activatedExecutor.allowCoreThreadTimeOut(true);
        this.executor.set(activatedExecutor);
        ThreadPoolExecutor mails = new ThreadPoolExecutor(2, 2, 30L, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(8), runnable -> {
                    Thread thread = new Thread(runnable, "aem-job-manager-relay-email");
                    thread.setDaemon(true);
                    return thread;
                }, new ThreadPoolExecutor.AbortPolicy());
        mails.allowCoreThreadTimeOut(true);
        this.emailExecutor.set(mails);
    }

    @Deactivate
    void deactivate() {
        this.deactivated = true;
        // Detach both executors before draining so a racing send cannot enqueue or fall back
        // to an unbounded synchronous SMTP call while shutdown is in progress.
        ThreadPoolExecutor mails = emailExecutor.getAndSet(null);
        ThreadPoolExecutor current = executor.getAndSet(null);
        drainExecutor(mails);
        drainExecutor(current);
        webhookCache.set(null);
    }

    private static void drainExecutor(ThreadPoolExecutor pool) {
        if (pool == null) {
            return;
        }
        pool.shutdown();
        try {
            if (!pool.awaitTermination(2, TimeUnit.SECONDS)) {
                pool.shutdownNow();
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            pool.shutdownNow();
        }
    }

    @Override
    public Delivery afterAction(String action, String user, String role, String reason,
                                JobDtos.ActionResponse response, String consoleUrl,
                                String requestId) {
        try {
            return enqueue(notification(action, user, role, reason, response, consoleUrl, requestId));
        } catch (RuntimeException exception) {
            return failure("The notification could not be built.", exception);
        }
    }

    @Override
    public Delivery afterOperation(OperationParameters parameters) {
        java.util.Objects.requireNonNull(parameters, "parameters");
        try {
            String user = parameters.user();
            String role = parameters.role();
            String requestId = parameters.requestId();
            Map<String, String> details = new LinkedHashMap<>();
            if (user != null && !user.isBlank()) {
                details.put("User id", user);
            }
            if (role != null && !role.isBlank()) {
                details.put("Role", role);
            }
            if (requestId != null && !requestId.isBlank()) {
                details.put("Request id", requestId);
            }
            return enqueue(new Notification(parameters.action(), user, role, parameters.reason(),
                    parameters.summary(), parameters.items(), parameters.consoleUrl(),
                    Category.OPERATION, details, List.of()));
        } catch (RuntimeException exception) {
            return failure("The notification could not be built.", exception);
        }
    }

    @Override
    public Delivery afterJobFailure(JobDtos.QuarantineRecord auditRecord, String consoleUrl) {
        try {
            if (auditRecord == null) {
                return new Delivery(Outcome.FAILED, "The failure record was missing.", remaining(null));
            }
            String jobId = auditRecord.jobId() == null ? "unknown" : auditRecord.jobId();
            String topic = auditRecord.topic() == null ? "" : auditRecord.topic();
            String state = auditRecord.state() == null ? "FAILED" : auditRecord.state();
            String message = redact(auditRecord.resultMessage() == null ? "Job failed." : auditRecord.resultMessage());
            Map<String, String> details = jobFailureDetails(auditRecord, jobId, topic, state);
            List<LogAttachment> attachments = List.of(new LogAttachment(
                    "job-" + safeFilePart(jobId) + ".txt", failureLog(auditRecord)));
            List<Item> items = List.of(new Item(jobId, topic, state, auditRecord.resultMessage()));
            Notification notification = new Notification("JOB_FAILED", "system", null, null, message,
                    items, consoleUrl == null || consoleUrl.isBlank() ? settings.environmentAuthorDomain() : consoleUrl,
                    Category.FAILURE, details, attachments);
            return enqueue(notification);
        } catch (RuntimeException exception) {
            return failure("The failure notification could not be built.", exception);
        }
    }

    private static Map<String, String> jobFailureDetails(JobDtos.QuarantineRecord auditRecord,
                                                         String jobId, String topic, String state) {
        Map<String, String> details = new LinkedHashMap<>();
        details.put(JOB_ID_LABEL, jobId);
        if (!topic.isBlank()) {
            details.put("Topic", topic);
            if (auditRecord.topicLabel() != null && !auditRecord.topicLabel().isBlank()) {
                details.put("Topic label", auditRecord.topicLabel());
            }
        }
        if (auditRecord.queue() != null && !auditRecord.queue().isBlank()) {
            details.put("Queue", auditRecord.queue());
        }
        details.put("State", state + (auditRecord.slingState() == null ? "" : " (" + auditRecord.slingState() + ")"));
        if (auditRecord.capturedAt() != null) {
            details.put("Captured", auditRecord.capturedAt());
        }
        details.put("Quarantine id", auditRecord.id());
        if (auditRecord.createdInstance() != null && !auditRecord.createdInstance().isBlank()) {
            details.put("Created instance", auditRecord.createdInstance());
        }
        if (auditRecord.targetInstance() != null && !auditRecord.targetInstance().isBlank()) {
            details.put("Target instance", auditRecord.targetInstance());
        }
        return details;
    }

    @Override
    public Delivery afterSuccessDigest(List<Item> items, String consoleUrl) {
        try {
            List<Item> copy = items == null ? List.of() : List.copyOf(items);
            if (copy.isEmpty()) {
                return new Delivery(Outcome.FILTERED, "No successful jobs to report.", remaining(null));
            }
            String summary = copy.size() + " succeeded job" + (copy.size() == 1 ? "" : "s") + ".";
            String url = consoleUrl == null || consoleUrl.isBlank() ? settings.environmentAuthorDomain() : consoleUrl;
            return enqueue(new Notification("SUCCESS_DIGEST", "system", null, null, summary, copy,
                    url, Category.SUCCESS, Map.of(), List.of()));
        } catch (RuntimeException exception) {
            return failure("The success digest could not be built.", exception);
        }
    }

    private Notification notification(String action, String user, String role, String reason,
                                      JobDtos.ActionResponse response, String consoleUrl,
                                      String requestId) {
        List<Item> items = actionItems(response);
        Map<String, String> details = actionDetails(user, role, requestId, response);
        String summary = actionSummary(response);
        Category category = actionCategory(response);
        List<LogAttachment> attachments = actionAttachments(action, user, role, reason, requestId,
                summary, response);
        return new Notification(action, user, role, reason, summary, items, consoleUrl,
                category, details, attachments);
    }

    private static List<Item> actionItems(JobDtos.ActionResponse response) {
        List<Item> items = new ArrayList<>();
        if (response != null && response.results() != null) {
            for (JobDtos.ActionOutcome outcome : response.results()) {
                if (items.size() < MAX_ITEMS) {
                    items.add(new Item(outcome.jobId(), null, outcome.outcome(), outcome.message()));
                }
            }
        }
        return items;
    }

    private static Map<String, String> actionDetails(String user, String role, String requestId,
                                                     JobDtos.ActionResponse response) {
        Map<String, String> details = new LinkedHashMap<>();
        if (user != null && !user.isBlank()) {
            details.put("User id", user);
        }
        if (role != null && !role.isBlank()) {
            details.put("Role", role);
        }
        if (requestId != null && !requestId.isBlank()) {
            details.put("Request id", requestId);
        }
        if (response != null && response.results() != null) {
            for (JobDtos.ActionOutcome outcome : response.results()) {
                if (details.isEmpty() || !details.containsKey(JOB_ID_LABEL)) {
                    addActionOutcomeDetails(details, outcome);
                }
            }
        }
        return details;
    }

    private static void addActionOutcomeDetails(Map<String, String> details,
                                                JobDtos.ActionOutcome outcome) {
        if (outcome.jobId() != null && !outcome.jobId().isBlank()) {
            details.put(JOB_ID_LABEL, outcome.jobId());
        }
        if (outcome.previousState() != null && !outcome.previousState().isBlank()) {
            details.put("Previous state", outcome.previousState());
        }
        if (outcome.observedState() != null && !outcome.observedState().isBlank()) {
            details.put("Observed state", outcome.observedState());
        }
        if (outcome.newJobId() != null && !outcome.newJobId().isBlank()) {
            details.put("New job id", outcome.newJobId());
        }
        if (outcome.reason() != null && !outcome.reason().isBlank()) {
            details.put("Reason code", outcome.reason());
        }
    }

    private static String actionSummary(JobDtos.ActionResponse response) {
        if (response == null) {
            return "No result was returned.";
        }
        if (response.summary() == null) {
            return response.message();
        }
        String summary = response.summary().applied() + " applied, " + response.summary().skipped()
                + " skipped, " + response.summary().failed() + " failed.";
        if (response.message() != null && !response.message().isBlank()) {
            return summary + " " + response.message();
        }
        return summary;
    }

    private static Category actionCategory(JobDtos.ActionResponse response) {
        return response != null && response.summary() != null
                && response.summary().failed() > 0 ? Category.FAILURE : Category.OPERATION;
    }

    private List<LogAttachment> actionAttachments(String action, String user, String role, String reason,
                                                   String requestId, String summary,
                                                   JobDtos.ActionResponse response) {
        if (actionCategory(response) == Category.FAILURE) {
            return List.of(new LogAttachment(actionFailureFileName(response),
                    actionFailureLog(action, user, role, reason, requestId, summary, response)));
        }
        return List.of();
    }

    private static String actionFailureFileName(JobDtos.ActionResponse response) {
        if (response != null && response.results() != null) {
            for (JobDtos.ActionOutcome outcome : response.results()) {
                if (outcome != null && outcome.jobId() != null && !outcome.jobId().isBlank()) {
                    return "job-" + safeFilePart(outcome.jobId()) + ".txt";
                }
            }
        }
        return "failure-batch.txt";
    }

    /** Builds the redacted `.txt` evidence for a failed action batch (no quarantine snapshot). */
    private String actionFailureLog(String action, String user, String role, String reason,
                                    String requestId, String summary,
                                    JobDtos.ActionResponse response) {
        StringBuilder log = new StringBuilder();
        appendActionFailureHeader(log, action, user, role, reason, requestId, summary);
        appendActionOutcomes(log, response);
        return truncate(redact(log.toString()), MAX_ATTACHMENT_BYTES);
    }

    private void appendActionFailureHeader(StringBuilder log, String action, String user, String role,
                                           String reason, String requestId, String summary) {
        log.append("AEM Job Manager - failure log\n");
        log.append("Generated: ").append(Instant.now()).append('\n');
        log.append("Action: ").append(redact(action)).append('\n');
        log.append("User: ").append(redact(user));
        if (role != null && !role.isBlank()) {
            log.append(" (").append(redact(role)).append(')');
        }
        log.append('\n');
        if (requestId != null && !requestId.isBlank()) {
            log.append("Request id: ").append(redact(requestId)).append('\n');
        }
        if (reason != null && !reason.isBlank()) {
            log.append("Reason: ").append(redact(reason)).append('\n');
        }
        log.append(RESULT_LABEL).append(redact(summary)).append('\n');
        log.append("\n--- Action outcomes ---\n");
    }

    private void appendActionOutcomes(StringBuilder log, JobDtos.ActionResponse response) {
        if (response == null || response.results() == null || response.results().isEmpty()) {
            log.append("(none)\n");
        } else {
            for (JobDtos.ActionOutcome outcome : response.results()) {
                appendActionOutcome(log, outcome);
            }
        }
    }

    private void appendActionOutcome(StringBuilder log, JobDtos.ActionOutcome outcome) {
        if (outcome == null) {
            return;
        }
        log.append("- Job id: ").append(redact(outcome.jobId())).append('\n');
        log.append("  Action: ").append(redact(outcome.action())).append('\n');
        log.append("  Outcome: ").append(redact(outcome.outcome())).append('\n');
        if (outcome.previousState() != null && !outcome.previousState().isBlank()) {
            log.append("  Previous state: ").append(redact(outcome.previousState())).append('\n');
        }
        if (outcome.observedState() != null && !outcome.observedState().isBlank()) {
            log.append("  Observed state: ").append(redact(outcome.observedState())).append('\n');
        }
        if (outcome.newJobId() != null && !outcome.newJobId().isBlank()) {
            log.append("  New job id: ").append(redact(outcome.newJobId())).append('\n');
        }
        if (outcome.reason() != null && !outcome.reason().isBlank()) {
            log.append("  Reason code: ").append(redact(outcome.reason())).append('\n');
        }
        if (outcome.message() != null && !outcome.message().isBlank()) {
            log.append("  Message: ").append(redact(outcome.message())).append('\n');
        }
    }

    /** Builds the redacted `.txt` evidence attached to failure emails. */
    private String failureLog(JobDtos.QuarantineRecord auditRecord) {
        StringBuilder log = new StringBuilder();
        log.append("AEM Job Manager - failure log\n");
        log.append("Generated: ").append(Instant.now()).append('\n');
        log.append("Job id: ").append(redact(auditRecord.jobId())).append('\n');
        log.append("Quarantine id: ").append(redact(auditRecord.id())).append('\n');
        log.append("Topic: ").append(redact(auditRecord.topic())).append('\n');
        if (auditRecord.topicLabel() != null && !auditRecord.topicLabel().isBlank()) {
            log.append("Topic label: ").append(redact(auditRecord.topicLabel())).append('\n');
        }
        log.append("Queue: ").append(redact(auditRecord.queue())).append('\n');
        log.append("State: ").append(redact(auditRecord.state())).append(" (")
                .append(redact(auditRecord.slingState())).append(")\n");
        log.append("Captured: ").append(redact(auditRecord.capturedAt())).append('\n');
        log.append("Created instance: ").append(redact(auditRecord.createdInstance())).append('\n');
        log.append("Target instance: ").append(redact(auditRecord.targetInstance())).append('\n');
        log.append(RESULT_LABEL).append(redact(auditRecord.resultMessage())).append('\n');
        log.append("\n--- Stack trace ---\n");
        log.append(redact(auditRecord.stack() == null || auditRecord.stack().isBlank() ? "(none)" : auditRecord.stack()))
                .append('\n');
        log.append("\n--- Log tail ---\n");
        log.append(redact(auditRecord.logTail() == null || auditRecord.logTail().isBlank() ? "(none)" : auditRecord.logTail()))
                .append('\n');
        log.append("\n--- Properties ---\n");
        Map<String, Object> properties = auditRecord.properties();
        if (properties == null || properties.isEmpty()) {
            log.append("(none)\n");
        } else {
            for (Map.Entry<String, Object> entry : properties.entrySet()) {
                boolean sensitive = JobMapper.isSensitiveName(entry.getKey(),
                        settings == null ? null : settings.redactPropertyPatterns());
                log.append(redact(entry.getKey())).append(" = ")
                        .append(sensitive ? JobMapper.REDACTED
                                : redact(String.valueOf(entry.getValue()))).append('\n');
            }
        }
        return truncate(redact(log.toString()), MAX_ATTACHMENT_BYTES);
    }

    private static String safeFilePart(String value) {
        String cleaned = value == null ? FAILURE_LABEL : value.replaceAll("[^A-Za-z0-9_.-]", "_");
        if (cleaned.length() > 80) {
            cleaned = cleaned.substring(cleaned.length() - 80);
        }
        return cleaned.isBlank() ? FAILURE_LABEL : cleaned;
    }

    /** Byte-capped text, ending with an explicit marker when cut. */
    private static String truncate(String value, int maxBytes) {
        if (value == null) {
            return "";
        }
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= maxBytes) {
            return value;
        }
        String marker = "\n...[truncated]\n";
        int budget = Math.max(0, maxBytes - marker.getBytes(StandardCharsets.UTF_8).length);
        String cut = new String(bytes, 0, budget, StandardCharsets.UTF_8);
        int replacement = cut.length();
        while (replacement > 0 && cut.charAt(replacement - 1) == '\uFFFD') {
            replacement--;
        }
        return cut.substring(0, replacement) + marker;
    }

    private Delivery enqueue(Notification notification) {
        if (deactivated) {
            return finish(Outcome.FAILED, "Notification relay is shutting down.",
                    notification, false);
        }
        if (!settings.relayEnabled()) {
            return finish(Outcome.DISABLED, "Outbound notifications are disabled.", notification, false);
        }
        if (!categoryEnabled(notification.category())) {
            return finish(Outcome.FILTERED, "Notifications for " + notification.category().name()
                    + " events are disabled.", notification, false);
        }
        Targets targets = targets();
        if (targets.none()) {
            return finish(Outcome.NOT_CONFIGURED,
                    "No notification transport is configured (no valid Slack URL, no valid Teams "
                            + "URL, and no email recipients).",
                    notification, true);
        }
        long enqueuedAt = System.currentTimeMillis();
        Task task;
        try {
            task = task(notification, targets, enqueuedAt);
        } catch (RuntimeException exception) {
            // Building the payload before reserving ensures a build failure consumes no slot.
            return failure("The notification payload could not be built.", exception);
        }
        Long reservation = reserveSlot(notification.category());
        if (reservation == null) {
            return finish(Outcome.CAP_REACHED, "The notification cap of "
                    + settings.relayMaxPerInterval() + " per interval is exhausted; nothing was queued.",
                    notification, true, enqueuedAt);
        }
        posted.incrementAndGet();
        ThreadPoolExecutor current = executor.get();
        if (deactivated) {
            posted.decrementAndGet();
            releaseSlot(notification.category(), reservation);
            return finish(Outcome.FAILED, "Notification relay is shutting down.",
                    notification, false, enqueuedAt);
        }
        if (current == null) {
            // A unit test that did not run @Activate still exercises the transports directly.
            deliver(task);
            return new Delivery(Outcome.QUEUED, "Delivered without a queue.", remaining(notification.category()));
        }
        lastOutcome = Outcome.QUEUED.name();
        try {
            current.execute(() -> deliver(task));
        } catch (RejectedExecutionException exception) {
            posted.decrementAndGet();
            // Refund the exact reserved slot token instead of popping another thread's stamp.
            releaseSlot(notification.category(), reservation);
            if (deactivated) {
                return finish(Outcome.FAILED, "Notification relay is shutting down.",
                        notification, false, enqueuedAt);
            }
            return finish(Outcome.QUEUE_FULL,
                    "The notification queue is full; the summary was dropped.", notification, true,
                    enqueuedAt);
        }
        return new Delivery(Outcome.QUEUED, "Queued for " + targets.describe() + ".",
                remaining(notification.category()));
    }

    private boolean categoryEnabled(Category category) {
        if (category == null) {
            return settings.relayNotifyOperations();
        }
        return switch (category) {
            case FAILURE -> settings.relayNotifyFailures();
            case OPERATION -> settings.relayNotifyOperations();
            case SUCCESS -> settings.relayNotifySuccesses();
        };
    }

    private Delivery failure(String detail, RuntimeException exception) {
        lastError = detail + " (" + exception.getClass().getSimpleName() + ")";
        lastErrorAt = System.currentTimeMillis();
        LOG.debug("Chat-ops relay failed", exception);
        return new Delivery(Outcome.FAILED, lastError, remaining());
    }

    /** Builds every transport payload now, so delivery never touches request state. */
    private Task task(Notification notification, Targets targets, long enqueuedAt) {
        String text = text(notification);
        String slack = write(Map.of("text", text));
        String teams = write(teamsEnvelope(text));
        return new Task(notification, targets, text, slack, teams, enqueuedAt);
    }

    private String text(Notification notification) {
        StringBuilder text = new StringBuilder();
        String header = switch (notification.category()) {
            case FAILURE -> FAILURE_LABEL;
            case SUCCESS -> "success digest";
            default -> "write applied";
        };
        text.append("AEM Job Manager · ").append(header).append('\n');
        appendTextContext(text, notification);
        appendTextItems(text, notification);
        appendTextFailureExcerpt(text, notification);
        appendTextConsoleLink(text, notification);
        return truncate(text.toString(), 64 * 1024);
    }

    private void appendTextContext(StringBuilder text, Notification notification) {
        text.append("Action: ").append(redact(notification.action())).append('\n');
        text.append("User: ").append(redact(notification.user()));
        if (notification.role() != null && !notification.role().isBlank()) {
            text.append(" (").append(redact(notification.role())).append(')');
        }
        text.append('\n');
        if (notification.reason() != null && !notification.reason().isBlank()) {
            text.append("Reason: ").append(redact(notification.reason())).append('\n');
        }
        for (Map.Entry<String, String> entry : notification.details().entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null && !entry.getValue().isBlank()) {
                boolean sensitive = JobMapper.isSensitiveName(entry.getKey(),
                        settings == null ? null : settings.redactPropertyPatterns());
                text.append(redact(entry.getKey())).append(": ")
                        .append(sensitive ? JobMapper.REDACTED : redact(entry.getValue()))
                        .append('\n');
            }
        }
        if (notification.summary() != null && !notification.summary().isBlank()) {
            text.append(RESULT_LABEL).append(redact(notification.summary())).append('\n');
        }
    }

    private void appendTextItems(StringBuilder text, Notification notification) {
        if (notification.items().isEmpty()) {
            return;
        }
        text.append("Jobs:\n");
        int itemCount = Math.min(notification.items().size(), MAX_ITEMS);
        for (int index = 0; index < itemCount; index++) {
            appendTextItem(text, notification.items().get(index));
        }
        if (notification.items().size() > MAX_ITEMS) {
            text.append("- … ").append(notification.items().size() - MAX_ITEMS)
                    .append(" more (see the console)\n");
        }
    }

    private void appendTextItem(StringBuilder text, Item item) {
        text.append("- ");
        if (item.jobId() != null && !item.jobId().isBlank()) {
            text.append(redact(item.jobId())).append(" · ");
        }
        text.append(redact(item.outcome()));
        if (item.topic() != null && !item.topic().isBlank()) {
            text.append(" · ").append(redact(item.topic()));
        }
        if (item.message() != null && !item.message().isBlank()) {
            text.append(" — ").append(redact(item.message()));
        }
        text.append('\n');
    }

    private void appendTextFailureExcerpt(StringBuilder text, Notification notification) {
        if (notification.category() == Category.FAILURE
                && !notification.attachments().isEmpty()) {
            String excerpt = inlineExcerpt(notification.attachments().get(0).content(), INLINE_LOG_LINES);
            if (!excerpt.isBlank()) {
                text.append("Log excerpt (redacted):\n").append(excerpt).append('\n');
            }
        }
    }

    private void appendTextConsoleLink(StringBuilder text, Notification notification) {
        if (notification.consoleUrl() != null && !notification.consoleUrl().isBlank()) {
            String link = safeConsoleUrl(notification.consoleUrl());
            if (link != null) {
                text.append("Open: ").append(redact(link)).append('\n');
            }
        }
    }

    private static String inlineExcerpt(String content, int maxLines) {
        if (content == null || content.isBlank() || maxLines <= 0) {
            return "";
        }
        // Skip the metadata preamble: the chat excerpt is for the stack/log evidence, not the
        // same job id/topic lines already shown in the summary above it.
        String body = content;
        int stackStart = content.indexOf("--- Stack trace ---");
        if (stackStart >= 0) {
            body = content.substring(stackStart + "--- Stack trace ---".length());
        }
        String[] lines = body.split("\\r?\\n");
        StringBuilder excerpt = new StringBuilder();
        int count = 0;
        for (String line : lines) {
            if (count >= maxLines) {
                break;
            }
            if (!line.isBlank() && !line.startsWith("---")) {
                excerpt.append(line).append('\n');
                count++;
            }
        }
        return excerpt.toString().stripTrailing();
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
            String path = uri.getRawPath();
            boolean bareOrigin = (path == null || path.isEmpty() || "/".equals(path))
                    && uri.getRawQuery() == null && uri.getRawFragment() == null;
            if (bareOrigin) {
                String base = trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
                return base + DEFAULT_DASHBOARD_PATH;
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
            anySent |= sendWebhook("slack", task.targets().slackUrl(), task.slack(),
                    task.notification(), task.enqueuedAt());
        }
        if (task.targets().teamsUrl() != null) {
            anyAttempted = true;
            anySent |= sendWebhook("teams", task.targets().teamsUrl(), task.teams(),
                    task.notification(), task.enqueuedAt());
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

    private boolean sendWebhook(String transport, String url, String body, Notification notification,
                                long enqueuedAt) {
        try {
            int status = post(url, body);
            if (status >= 200 && status < 300) {
                increment(transport);
                audit(notification, transport, true,
                        "Posted to " + transport + " (HTTP " + status + ").", enqueuedAt);
                return true;
            }
            audit(notification, transport, false,
                    "The " + transport + " endpoint answered HTTP " + status + ".", enqueuedAt);
            noteError("The " + transport + " endpoint answered HTTP " + status + ".");
            return false;
        } catch (Exception exception) {
            audit(notification, transport, false,
                    "The " + transport + " call failed (" + exception.getClass().getSimpleName() + ").",
                    enqueuedAt);
            noteError("The " + transport + " call failed (" + exception.getClass().getSimpleName() + ").");
            return false;
        }
    }

    private static final class AttachmentDataSource implements DataSource {
        private final byte[] bytes;
        private final String contentType;
        private ByteArrayOutputStream outputStream;

        private AttachmentDataSource(String content, String contentType) {
            this.bytes = content.getBytes(StandardCharsets.UTF_8);
            this.contentType = contentType;
        }

        @Override
        public String getContentType() {
            return contentType;
        }

        @Override
        public InputStream getInputStream() {
            byte[] result = outputStream == null ? bytes : outputStream.toByteArray();
            return new ByteArrayInputStream(result);
        }

        @Override
        public OutputStream getOutputStream() {
            outputStream = new ByteArrayOutputStream();
            return outputStream;
        }

        @Override
        public String getName() {
            return "";
        }
    }

    private boolean sendEmail(Task task) {
        MessageGatewayService service = mailer;
        if (service == null) {
            audit(task.notification(), EMAIL_LABEL, false,
                    "The Day CQ Mail Service is not available; the email was not sent.",
                    task.enqueuedAt());
            noteError("The Day CQ Mail Service is not available.");
            return false;
        }
        try {
            MultiPartEmail email = new MultiPartEmail();
            email.setSubject(subject(task.notification()));
            email.setMsg(task.text());
            for (String recipient : task.targets().emailRecipients()) {
                email.addTo(recipient);
            }
            if (task.notification().category() == Category.FAILURE) {
                for (LogAttachment attachment : task.notification().attachments()) {
                    if (attachment == null || attachment.fileName() == null
                            || attachment.content() == null) {
                        continue;
                    }
                    AttachmentDataSource data = new AttachmentDataSource(
                            attachment.content(), "text/plain; charset=UTF-8");
                    email.attach(data, attachment.fileName(),
                            "Redacted failure log for " + redact(task.notification().action()));
                }
            }
            MessageGateway<MultiPartEmail> gateway = service.getGateway(MultiPartEmail.class);
            if (gateway == null) {
                audit(task.notification(), EMAIL_LABEL, false,
                        "The Day CQ Mail Service returned no email gateway; the email was not sent.",
                        task.enqueuedAt());
                noteError("The Day CQ Mail Service returned no email gateway.");
                return false;
            }
            // bound the SMTP call on a separate small executor so a stalled gateway cannot
            // starve the single webhook delivery thread or fill the relay queue.
            int timeout = Math.max(100, settings.relayTimeoutMs());
            ThreadPoolExecutor mails = emailExecutor.get();
            if (mails == null) {
                if (deactivated) {
                    audit(task.notification(), EMAIL_LABEL, false,
                            "The notification relay is shutting down; the email was not sent.",
                            task.enqueuedAt());
                    noteError("The notification relay is shutting down.");
                    return false;
                }
                // Unit tests that did not run @Activate exercise the gateway directly.
                gateway.send(email);
            } else {
                CompletableFuture<Void> pending =
                        CompletableFuture.runAsync(() -> gateway.send(email), mails);
                try {
                    pending.get(timeout, TimeUnit.MILLISECONDS);
                } catch (TimeoutException exception) {
                    pending.cancel(true);
                    audit(task.notification(), EMAIL_LABEL, false,
                            "The email call timed out after " + timeout + " ms.", task.enqueuedAt());
                    noteError("The email call timed out after " + timeout + " ms.");
                    return false;
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    pending.cancel(true);
                    audit(task.notification(), EMAIL_LABEL, false,
                            "The email call was interrupted.", task.enqueuedAt());
                    noteError("The email call was interrupted.");
                    return false;
                } catch (ExecutionException exception) {
                    throw exception.getCause() instanceof RuntimeException cause
                            ? cause : new IllegalStateException(exception.getCause());
                }
            }
            sentEmail.incrementAndGet();
            audit(task.notification(), EMAIL_LABEL, true,
                    "Email accepted by the Day CQ Mail Service.", task.enqueuedAt());
            return true;
        } catch (Exception exception) {
            audit(task.notification(), EMAIL_LABEL, false,
                    "The email call failed (" + exception.getClass().getSimpleName() + ").",
                    task.enqueuedAt());
            noteError("The email call failed (" + exception.getClass().getSimpleName() + ").");
            return false;
        }
    }

    private static String subject(Notification notification) {
        if (notification.category() == Category.SUCCESS) {
            return "[AEM Job Manager] SUCCESS digest (" + notification.items().size() + " jobs)";
        }
        String prefix = notification.category() == Category.FAILURE ? "FAILURE " : "";
        return "[AEM Job Manager] " + prefix + redact(notification.action())
                + " by " + redact(notification.user());
    }

    private void increment(String transport) {
        switch (transport) {
            case "slack" -> sentSlack.incrementAndGet();
            case "teams" -> sentTeams.incrementAndGet();
            case EMAIL_LABEL -> sentEmail.incrementAndGet();
            default -> { /* no-op: unknown transport values are ignored */ }
        }
    }

    private void noteError(String detail) {
        lastError = detail;
        lastErrorAt = System.currentTimeMillis();
        LOG.debug("Notification transport failed: {}", detail);
    }

    /**
     * resolve the webhook host once, validate every resolved address against the
     * blocklist, and connect the socket directly to the validated IP. No second DNS resolution
     * happens at connect time (closing the rebinding TOCTOU window), HTTPS uses SNI plus JDK
     * endpoint identification against the original hostname, and raw sockets bypass JVM proxy
     * system properties entirely (equivalent to {@code Proxy.NO_PROXY}).
     */
    private int post(String url, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        URI uri = URI.create(url);
        // Re-check right before the socket is opened, with unresolvable hosts failing closed.
        if (!permittedWebhookUri(uri, true)) {
            throw new IllegalArgumentException("The webhook URL host is blocked or not permitted.");
        }
        String host = normaliseHost(uri.getHost());
        boolean https = "https".equalsIgnoreCase(uri.getScheme());
        int port = uri.getPort() > 0 ? uri.getPort() : (https ? 443 : 80);
        InetAddress[] addresses = resolve(host);
        if (addresses == null || addresses.length == 0) {
            throw new UnknownHostException(host);
        }
        InetAddress pinned = null;
        for (InetAddress address : addresses) {
            if (address == null || (!allowPrivateHostsForTests && isBlockedAddress(address))) {
                throw new IllegalArgumentException("The webhook URL resolved to a blocked address.");
            }
            if (pinned == null) {
                pinned = address;
            }
        }
        int timeout = Math.max(100, settings.relayTimeoutMs());
        Socket socket;
        if (https) {
            SSLSocket ssl = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault()).createSocket();
            if (!isIpLiteral(host)) {
                SSLParameters params = ssl.getSSLParameters();
                params.setServerNames(List.of(new SNIHostName(host)));
                ssl.setSSLParameters(params);
            }
            socket = ssl;
        } else {
            socket = new Socket();
        }
        try {
            // Connecting to the validated InetAddress makes a second DNS resolution impossible.
            socket.connect(new InetSocketAddress(pinned, port), timeout);
            socket.setSoTimeout(timeout);
            if (socket instanceof SSLSocket verified) {
                // The socket's peer host is the IP literal, so JDK hostname identification cannot
                // check the webhook's certificate against the original host; do it explicitly.
                verified.startHandshake();
                java.security.cert.Certificate[] chain = verified.getSession().getPeerCertificates();
                if (chain == null || chain.length == 0
                        || !(chain[0] instanceof X509Certificate certificate)
                        || !certificateMatchesHost(certificate, host)) {
                    throw new IOException("TLS certificate does not match webhook host " + host);
                }
            }
            String path = uri.getRawPath() == null || uri.getRawPath().isEmpty() ? "/" : uri.getRawPath();
            if (uri.getRawQuery() != null) {
                path += "?" + uri.getRawQuery();
            }
            String hostValue = host.contains(":") && !host.startsWith("[") ? "[" + host + "]" : host;
            String hostHeader = hostValue + (port == 80 || port == 443 ? "" : ":" + port);
            String request = "POST " + path + " HTTP/1.1\r\n"
                    + "Host: " + hostHeader + "\r\n"
                    + "Content-Type: application/json; charset=utf-8\r\n"
                    + "Content-Length: " + bytes.length + "\r\n"
                    + "Connection: close\r\n\r\n";
            OutputStream out = socket.getOutputStream();
            out.write(request.getBytes(StandardCharsets.ISO_8859_1));
                out.write(bytes);
            out.flush();
            BufferedReader reader = new BufferedReader(new InputStreamReader(
                    socket.getInputStream(), StandardCharsets.ISO_8859_1));
            String statusLine = reader.readLine();
            if (statusLine == null) {
                throw new IOException("No HTTP response from " + host);
            }
            String[] parts = statusLine.split(" ");
            if (parts.length < 2) {
                throw new IOException("Malformed HTTP status line from " + host);
            }
            try {
                return Integer.parseInt(parts[1]);
            } catch (NumberFormatException exception) {
                throw new IOException("Malformed HTTP status code from " + host, exception);
            }
        } finally {
            try {
                socket.close();
            } catch (IOException ignored) {
        // Closing a socket after a failed response must not mask the original failure.
        }
        }
    }

    /** RFC 6125-style hostname/IP check on the TLS certificate of the pinned connection. */
    private static boolean certificateMatchesHost(X509Certificate certificate, String host) {
        String lowerHost = host.toLowerCase(java.util.Locale.ROOT);
        InetAddress literalIp = parseIpLiteral(lowerHost);
        Collection<List<?>> sans = null;
        try {
            sans = certificate.getSubjectAlternativeNames();
        } catch (java.security.cert.CertificateParsingException ignored) {
            // Fall back to the CN below for DNS names only.
        }
        if (literalIp != null) {
            if (sans == null) {
                return false;
            }
            for (List<?> entry : sans) {
                if (entry.size() >= 2 && entry.get(0) instanceof Integer type && type == 7
                        && entry.get(1) instanceof String ip) {
                    InetAddress sanIp = parseIpLiteral(ip);
                    if (sanIp != null && sanIp.equals(literalIp)) {
                        return true;
                    }
                }
            }
            return false;
        }
        if (sans != null) {
            boolean sawDns = false;
            for (List<?> entry : sans) {
                if (entry.size() >= 2 && entry.get(0) instanceof Integer type && type == 2
                        && entry.get(1) instanceof String name) {
                    sawDns = true;
                    if (dnsNameMatches(name.toLowerCase(java.util.Locale.ROOT), lowerHost)) {
                        return true;
                    }
                }
            }
            if (sawDns) {
                return false;
            }
        }
        String subject = certificate.getSubjectX500Principal().getName();
        java.util.regex.Matcher cn = CN_PATTERN.matcher(subject);
        return cn.find() && dnsNameMatches(cn.group(1).trim().toLowerCase(java.util.Locale.ROOT),
                lowerHost);
    }

    /** Parses an IPv4/IPv6 literal without triggering DNS resolution. */
    private static InetAddress parseIpLiteral(String host) {
        if (host == null || host.isBlank()) {
            return null;
        }
        String cleaned = host.startsWith("[") && host.endsWith("]")
                ? host.substring(1, host.length() - 1)
                : host;
        if (cleaned.isEmpty()) {
            return null;
        }
        byte[] bytes = cleaned.indexOf(':') >= 0 ? parseIpv6(cleaned) : parseIpv4(cleaned);
        if (bytes == null) {
            return null;
        }
        try {
            return InetAddress.getByAddress(bytes);
        } catch (UnknownHostException ignored) {
            return null;
        }
    }

    private static byte[] parseIpv4(String text) {
        String[] parts = text.split("\\.", -1);
        if (parts.length != 4) {
            return null;
        }
        byte[] bytes = new byte[4];
        for (int index = 0; index < parts.length; index++) {
            String part = parts[index];
            if (part.isEmpty() || part.length() > 3
                    || (part.length() > 1 && part.charAt(0) == '0')) {
                return null;
            }
            int value = 0;
            for (int offset = 0; offset < part.length(); offset++) {
                char ch = part.charAt(offset);
                if (ch < '0' || ch > '9') {
                    return null;
                }
                value = value * 10 + (ch - '0');
            }
            if (value > 255) {
                return null;
            }
            bytes[index] = (byte) value;
        }
        return bytes;
    }

    private static byte[] parseIpv6(String text) {
        if (text.isEmpty() || text.length() > 45) {
            return null;
        }
        int compression = text.indexOf("::");
        if (compression >= 0 && text.indexOf("::", compression + 1) >= 0) {
            return null;
        }
        String left = compression >= 0 ? text.substring(0, compression) : text;
        String right = compression >= 0 ? text.substring(compression + 2) : "";
        List<Integer> leftGroups = parseIpv6Groups(left, compression < 0);
        List<Integer> rightGroups = compression >= 0 ? parseIpv6Groups(right, true) : List.of();
        if (leftGroups == null || rightGroups == null) {
            return null;
        }
        List<Integer> groups = new ArrayList<>(leftGroups);
        if (compression >= 0) {
            int zeros = 8 - leftGroups.size() - rightGroups.size();
            if (zeros < 1) {
                return null;
            }
            for (int index = 0; index < zeros; index++) {
                groups.add(0);
            }
        }
        groups.addAll(rightGroups);
        if (groups.size() != 8) {
            return null;
        }
        byte[] bytes = new byte[16];
        for (int index = 0; index < groups.size(); index++) {
            int value = groups.get(index);
            bytes[index * 2] = (byte) (value >>> 8);
            bytes[index * 2 + 1] = (byte) value;
        }
        return bytes;
    }

    private static List<Integer> parseIpv6Groups(String side, boolean allowIpv4Tail) {
        List<Integer> groups = new ArrayList<>();
        if (side.isEmpty()) {
            return groups;
        }
        String[] tokens = side.split(":", -1);
        for (int index = 0; index < tokens.length; index++) {
            String token = tokens[index];
            if (token.isEmpty()) {
                return null;
            }
            if (allowIpv4Tail && index == tokens.length - 1 && token.indexOf('.') >= 0) {
                byte[] ipv4 = parseIpv4(token);
                if (ipv4 == null) {
                    return null;
                }
                groups.add(((ipv4[0] & 0xff) << 8) | (ipv4[1] & 0xff));
                groups.add(((ipv4[2] & 0xff) << 8) | (ipv4[3] & 0xff));
                continue;
            }
            if (token.length() > 4) {
                return null;
            }
            int value = 0;
            for (int offset = 0; offset < token.length(); offset++) {
                int digit = hexDigit(token.charAt(offset));
                if (digit < 0) {
                    return null;
                }
                value = (value << 4) | digit;
            }
            groups.add(value);
        }
        return groups;
    }

    private static int hexDigit(char ch) {
        if (ch >= '0' && ch <= '9') {
            return ch - '0';
        }
        if (ch >= 'a' && ch <= 'f') {
            return ch - 'a' + 10;
        }
        if (ch >= 'A' && ch <= 'F') {
            return ch - 'A' + 10;
        }
        return -1;
    }

    private static boolean dnsNameMatches(String pattern, String host) {
        if (pattern.startsWith("*.")) {
            String suffix = pattern.substring(1);
            int dot = host.indexOf('.');
            return dot > 0 && host.substring(dot).equals(suffix);
        }
        return pattern.equals(host);
    }

    /** Resolves the configured transports. Webhook URLs must be HTTPS; loopback HTTP is test-only. */
    private Targets targets() {
        String rawSlack = settings.relaySlackWebhookUrl();
        String rawTeams = settings.relayTeamsWebhookUrl();
        WebhookCache cached = effectiveWebhooks(rawSlack, rawTeams, false);
        List<String> recipients = settings.relayEmailRecipients();
        return new Targets(cached.slackUrl(), cached.teamsUrl(),
                recipients == null ? List.of() : recipients);
    }

    /**
     * validates configured webhook URLs and their DNS at most once per short TTL. The
     * {@code /meta} status read can therefore report effective transports without blocking on DNS
     * for every console load; setter hooks invalidate the cache immediately.
     */
    private WebhookCache effectiveWebhooks(String rawSlack, String rawTeams, boolean warn) {
        boolean allowPrivate = allowPrivateHostsForTests;
        WebhookCache cached = webhookCache.get();
        if (cached != null && cached.matches(rawSlack, rawTeams, allowPrivate)
                && System.currentTimeMillis() - cached.checkedAt() < WEBHOOK_CACHE_MS) {
            return cached;
        }
        WebhookCache fresh = new WebhookCache(rawSlack, rawTeams, allowPrivate,
                System.currentTimeMillis(), webhook(rawSlack, SLACK_LABEL, warn),
                webhook(rawTeams, TEAMS_LABEL, warn));
        webhookCache.set(fresh);
        return fresh;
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
        if (containsControlChar(uri.getRawPath()) || containsControlChar(uri.getRawQuery())) {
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

    private static boolean containsControlChar(String value) {
        if (value == null) {
            return false;
        }
        for (int index = 0; index < value.length(); index++) {
            char ch = value.charAt(index);
            if (ch < 0x20 || ch == 0x7f) {
                return true;
            }
        }
        return false;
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

    private boolean isLoopbackHost(String host) {
        if ("localhost".equals(host) || "::1".equals(host)) {
            return true;
        }
        try {
            InetAddress[] addresses = resolve(host);
            if (addresses == null || addresses.length == 0) {
                return false;
            }
            for (InetAddress address : addresses) {
                if (address != null && !address.isLoopbackAddress()) {
                    return false;
                }
            }
            return true;
        } catch (UnknownHostException | SecurityException exception) {
            return false;
        }
    }

    private InetAddress[] resolve(String host) throws UnknownHostException {
        DnsLookup resolver = dnsResolver;
        DnsLookup effective = resolver == null ? InetAddress::getAllByName : resolver;
        return effective.resolve(host);
    }

    private boolean isPublicHost(String host, boolean rejectUnresolvable) {
        if ("localhost".equals(host) || host.endsWith(".localhost")
                || host.endsWith(".local") || host.endsWith(".internal")
                || host.endsWith(".home.arpa")) {
            return false;
        }
        try {
            InetAddress[] addresses = resolve(host);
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

    private static boolean isIpLiteral(String host) {
        return parseIpLiteral(host) != null;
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
        return isBlockedIpv6(bytes);
    }

    private static boolean isBlockedIpv6(byte[] bytes) {
        if (bytes.length != 16) {
            return false;
        }
        int first = bytes[0] & 0xff;
        int second = bytes[1] & 0xff;
        // Unique local IPv6 (fc00::/7) and deprecated site-local (fec0::/10) are not public.
        if ((first & 0xfe) == 0xfc || (first == 0xfe && (bytes[1] & 0xc0) == 0xc0)) {
            return true;
        }
        if (isIpv4MappedIpv6(bytes)) {
            return isBlockedIpv4(new byte[] {bytes[12], bytes[13], bytes[14], bytes[15]});
        }
        // IPv4-compatible (::/96) and the unspecified/loopback range.
        boolean leadingZero = true;
        for (int index = 0; index < 12; index++) {
            if (bytes[index] != 0) {
                leadingZero = false;
                break;
            }
        }
        if (leadingZero) {
            return true;
        }
        // 6to4 (2002::/16) and Teredo (2001::/32) embed IPv4 or tunnel addresses.
        if (first == 0x20 && second == 0x02) {
            return true;
        }
        if (first == 0x20 && second == 0x01 && bytes[2] == 0 && bytes[3] == 0) {
            return true;
        }
                // IANA documentation range 2001:db8::/32.
        if (first == 0x20 && second == 0x01 && (bytes[2] & 0xff) == 0x0d
                && (bytes[3] & 0xff) == 0xb8) {
            return true;
        }
        // NAT64 well-known prefix (64:ff9b::/96) and local-use NAT64 (64:ff9b:1::/48).
        if (first == 0x00 && second == 0x64 && (bytes[2] & 0xff) == 0xff && (bytes[3] & 0xff) == 0x9b) {
            return true;
        }
        return false;
    }

    private static boolean isIpv4MappedIpv6(byte[] bytes) {
        for (int index = 0; index < 10; index++) {
            if (bytes[index] != 0) {
                return false;
            }
        }
        return (bytes[10] & 0xff) == 0xff && (bytes[11] & 0xff) == 0xff;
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
        // IANA documentation ranges 192.0.2/24, 198.51.100/24, 203.0.113/24 and the
            // deprecated 192.88.99/24 6to4 relay anycast range.
        if (first == 192 && second == 0 && third == 2) {
            return true;
        }
        if (first == 192 && second == 88 && third == 99) {
            return true;
        }
        if (first == 198 && (second == 18 || second == 19
                || (second == 51 && third == 100))) {
            return true;
        }
        if (first == 203 && second == 0 && third == 113) {
            return true;
        }
        return first >= 224;
    }

    /**
     * Reserves one slot inside the rolling interval. Returns the reservation token for
     * {@link #releaseSlot}, or null when the cap is exhausted. Synchronised on the deque: two
     * concurrent writes must not both take the last slot.
     */
    private Long reserveSlot(Category category) {
        Deque<Long> categoryStamps = category == Category.FAILURE ? failureStamps : this.stamps;
        long now = System.nanoTime();
        long windowNanos = Math.max(5, settings.relayIntervalSeconds()) * 1_000_000_000L;
        int cap = Math.max(1, settings.relayMaxPerInterval());
        synchronized (categoryStamps) {
            while (!categoryStamps.isEmpty() && now - categoryStamps.peekFirst() >= windowNanos) {
                categoryStamps.pollFirst();
            }
            if (categoryStamps.size() >= cap) {
                return null;
            }
            Long previous = categoryStamps.peekLast();
            long tokenValue = previous != null && now <= previous ? previous + 1L : now;
            Long token = Long.valueOf(tokenValue);
            categoryStamps.addLast(token);
            return token;
        }
    }

    /** Refund the exact slot token reserved by the caller on QUEUE_FULL or shutdown. */
    private void releaseSlot(Category category, Long token) {
        if (token == null) {
            return;
        }
        Deque<Long> categoryStamps = category == Category.FAILURE ? failureStamps : this.stamps;
        synchronized (categoryStamps) {
            categoryStamps.removeLastOccurrence(token);
        }
    }

    private int remaining() {
        return remaining(null);
    }

    private int remaining(Category category) {
        Deque<Long> categoryStamps = category == Category.FAILURE ? failureStamps : this.stamps;
        long now = System.nanoTime();
        long windowNanos = Math.max(5, settings.relayIntervalSeconds()) * 1_000_000_000L;
        int cap = Math.max(1, settings.relayMaxPerInterval());
        synchronized (categoryStamps) {
            while (!categoryStamps.isEmpty() && now - categoryStamps.peekFirst() >= windowNanos) {
                categoryStamps.pollFirst();
            }
            return cap - categoryStamps.size();
        }
    }

    private Delivery finish(Outcome outcome, String detail, Notification notification, boolean auditIt) {
        return finish(outcome, detail, notification, auditIt, System.currentTimeMillis());
    }

    private Delivery finish(Outcome outcome, String detail, Notification notification, boolean auditIt,
                            long created) {
        lastOutcome = outcome.name();
        if (outcome == Outcome.CAP_REACHED || outcome == Outcome.QUEUE_FULL) {
            refused.incrementAndGet();
        }
        // DISABLED/FILTERED are explicit operator choices: auditing "relay is off" after every
        // write would fill the audit trail with noise that says nothing about the write. Every
        // other outcome is audited.
        if (auditIt) {
            auditCode(notification, "all", "RELAY_" + outcome.name(), detail, created);
        }
        return new Delivery(outcome, detail, remaining(notification == null ? null : notification.category()));
    }

    private void audit(Notification notification, String transport, boolean sent, String detail,
                       long created) {
        auditCode(notification, transport, sent ? "RELAY_SENT" : "RELAY_FAILED", detail, created);
    }

    private void auditCode(Notification notification, String transport, String code, String detail) {
        auditCode(notification, transport, code, detail, System.currentTimeMillis());
    }

                           /** stamps RELAY audit rows with the original enqueue timestamp, not delivery time. */
    private void auditCode(Notification notification, String transport, String code, String detail,
                           long created) {
        try {
            Map<String, String> metadata = new LinkedHashMap<>();
            metadata.put("action", notification.action() == null ? "" : notification.action());
            metadata.put("category", notification.category() == null ? "" : notification.category().name());
            metadata.put("transport", transport);
            audit.append(new AuditEvent("RELAY", notification.user(), notification.role(), null, null,
                    code, detail, null, null, 0, metadata, created));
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
        WebhookCache effective = effectiveWebhooks(
                settings.relaySlackWebhookUrl(), settings.relayTeamsWebhookUrl(), false);
        boolean slackEffective = effective.slackUrl() != null;
        boolean teamsEffective = effective.teamsUrl() != null;
        boolean emailEffective = !settings.relayEmailRecipients().isEmpty();
        row.put("slackConfigured", slackEffective);
        row.put("teamsConfigured", teamsEffective);
        row.put("emailConfigured", emailEffective);
        row.put("emailDefault", true);
        row.put("emailRecipients", settings.relayEmailRecipients().size());
        row.put("notifyFailures", settings.relayNotifyFailures());
        row.put("notifyOperations", settings.relayNotifyOperations());
        row.put("notifySuccesses", settings.relayNotifySuccesses());
        row.put("successCron", settings.relaySuccessCron());
        row.put("successCronValid", settings.relaySuccessCronValid());
        row.put("posted", posted.get());
        row.put("refused", refused.get());
        row.put("failed", failed.get());
        row.put("sentSlack", sentSlack.get());
        row.put("sentTeams", sentTeams.get());
        row.put("sentEmail", sentEmail.get());
        ThreadPoolExecutor currentExecutor = executor.get();
        row.put("queued", currentExecutor == null ? 0 : currentExecutor.getQueue().size());
        row.put("cap", settings.relayMaxPerInterval());
        row.put("remaining", remaining());
        row.put("failureRemaining", remaining(Category.FAILURE));
        row.put("lastOutcome", lastOutcome);
        row.put("lastError", lastError);
        row.put("lastErrorAt", lastErrorAt == 0 ? null : lastErrorAt);
        // No URL is echoed, even elided: the path carries the webhook token.
        return row;
    }

    /** One built summary: the transport payloads are fixed before the request thread returns. */
    private record Task(Notification notification, Targets targets, String text, String slack,
                        String teams, long enqueuedAt) {
    }

    private record Targets(String slackUrl, String teamsUrl, List<String> emailRecipients) {

        boolean none() {
            return slackUrl == null && teamsUrl == null && (emailRecipients == null || emailRecipients.isEmpty());
        }

        String describe() {
            List<String> names = new ArrayList<>();
            if (slackUrl != null) {
                names.add(SLACK_LABEL);
            }
            if (teamsUrl != null) {
                names.add(TEAMS_LABEL);
            }
            if (emailRecipients != null && !emailRecipients.isEmpty()) {
                names.add(EMAIL_LABEL);
            }
            return String.join(", ", names);
        }
    }
}

package io.github.rohithv16.aem.jobmanager.relay;

import com.day.cq.mailer.MessageGateway;
import com.day.cq.mailer.MessageGatewayService;
import com.sun.net.httpserver.HttpServer;
import io.github.rohithv16.aem.jobmanager.api.support.ChatOpsRelay;
import io.github.rohithv16.aem.jobmanager.audit.AuditEvent;
import io.github.rohithv16.aem.jobmanager.audit.AuditService;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import org.apache.commons.mail.MultiPartEmail;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import javax.mail.Part;
import javax.mail.internet.MimeMessage;
import javax.mail.internet.MimeMultipart;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * F8.11: the relay delivers to each configured transport once, refuses over the cap and redacts the
 * payload. Notifications are on by default and email is the default channel; Slack and Teams are
 * opt-in by setting their webhook URL in OSGi.
 *
 * <p>The webhooks are real local HTTP servers, so the assertions are about bytes that actually
 * left the JVM. Email goes through a mocked Day CQ Mail Service gateway, which is the only seam
 * that keeps the test from needing an SMTP server.</p>
 */
class ChatOpsRelayImplTest {

    private final List<String> bodies = Collections.synchronizedList(new ArrayList<>());
    private final List<AuditEvent> audited = new ArrayList<>();
    private final List<MultiPartEmail> emails = new ArrayList<>();
    private HttpServer webhook;
    private ChatOpsRelayImpl relay;
    private JobManagerSettings settings;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() throws Exception {
        webhook = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        webhook.createContext("/hook", exchange -> {
            try (InputStream in = exchange.getRequestBody()) {
                bodies.add(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            }
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        webhook.start();
        String url = "http://127.0.0.1:" + webhook.getAddress().getPort() + "/hook";

        settings = mock(JobManagerSettings.class);
        when(settings.relayEnabled()).thenReturn(true);
        when(settings.relaySlackWebhookUrl()).thenReturn(url);
        when(settings.relayTeamsWebhookUrl()).thenReturn(url);
        when(settings.relayEmailRecipients()).thenReturn(List.of());
        when(settings.relayTimeoutMs()).thenReturn(2000);
        when(settings.relayMaxPerInterval()).thenReturn(1);
        when(settings.relayIntervalSeconds()).thenReturn(3600);
        when(settings.relayQueueSize()).thenReturn(10);
        when(settings.relayEmailEnabled()).thenReturn(true);
        when(settings.relaySlackEnabled()).thenReturn(true);
        when(settings.relayTeamsEnabled()).thenReturn(true);
        when(settings.relayNotifyFailures()).thenReturn(true);
        when(settings.relayNotifyOperations()).thenReturn(true);
        when(settings.relayNotifySuccesses()).thenReturn(true);
        when(settings.relaySuccessCron()).thenReturn("0 0 8 * * ?");
        when(settings.relaySuccessCronValid()).thenReturn(true);
        when(settings.relayEmailAttachLogs()).thenReturn(true);
        when(settings.relayChatInlineLogLines()).thenReturn(10);

        AuditService audit = mock(AuditService.class);
        when(audit.append(any())).thenAnswer(invocation -> {
            audited.add(invocation.getArgument(0));
            return true;
        });

        when(settings.relayEmailRecipients()).thenReturn(List.of());

        relay = new ChatOpsRelayImpl();
        relay.allowPrivateHostsForTests(true);
        set("settings", settings);
        set("audit", audit);

        MessageGatewayService service = mock(MessageGatewayService.class);
        MessageGateway<MultiPartEmail> gateway = mock(MessageGateway.class);
        org.mockito.Mockito.doAnswer(invocation -> {
            emails.add(invocation.getArgument(0));
            return null;
        }).when(gateway).send(any());
        when(service.getGateway(MultiPartEmail.class)).thenReturn(gateway);
        set("mailer", service);
    }

    @AfterEach
    void tearDown() {
        webhook.stop(0);
    }

    private void set(String field, Object value) {
        try {
            java.lang.reflect.Field target = ChatOpsRelayImpl.class.getDeclaredField(field);
            target.setAccessible(true);
            target.set(relay, value);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static JobDtos.ActionResponse batch() {
        JobDtos.ActionOutcome outcome = new JobDtos.ActionOutcome("job-1", "STOP", "STOPPED",
                "Stopped by the operator; upstream said token=abcdef123", null, true, true,
                "OK", "ACTIVE", "STOPPED", false);
        return new JobDtos.ActionResponse(List.of(outcome), true,
                "1 job updated, retrying with password=hunter2", new JobDtos.ActionSummary(1, 0, 0),
                false);
    }

    @Test
    void postsToEveryConfiguredTransportThenRefusesOverTheCap() {
        ChatOpsRelay.Delivery first = relay.afterAction("STOP", "ana", "operator",
                "incident-42 secret=topsecret", batch(), "https://console.example/dashboard.html");
        ChatOpsRelay.Delivery second = relay.afterAction("STOP", "ana", "operator",
                "incident-42", batch(), "https://console.example/dashboard.html");

        assertEquals(ChatOpsRelay.Outcome.QUEUED, first.outcome());
        assertEquals(2, bodies.size(), "one Slack and one Teams payload reached the webhooks");

        assertEquals(ChatOpsRelay.Outcome.CAP_REACHED, second.outcome());
        assertEquals(2, bodies.size(), "the over-cap post must not reach the webhook");

        Map<String, Object> status = relay.status();
        assertEquals(1L, status.get("posted"));
        assertEquals(1L, status.get("refused"));
        assertEquals(0, status.get("remaining"));

        assertTrue(audited.stream().anyMatch(event -> "RELAY_SENT".equals(event.outcome())));
        assertTrue(audited.stream().anyMatch(event -> "RELAY_CAP_REACHED".equals(event.outcome())),
                "an over-cap refusal is audited");
    }

    @Test
    void thePayloadIsRedactedWithTheJobDetailRedactor() {
        relay.afterAction("STOP", "ana", "operator", "incident-42 secret=topsecret", batch(),
                "https://console.example/dashboard.html");

        for (String body : bodies) {
            assertFalse(body.contains("topsecret"), "the reason must be redacted: " + body);
            assertFalse(body.contains("hunter2"), "the summary must be redacted: " + body);
            assertFalse(body.contains("abcdef123"), "a per-item message must be redacted: " + body);
            assertTrue(body.contains("secret=[redacted]"), body);
            assertTrue(body.contains("password=[redacted]"), body);
            assertTrue(body.contains("token=[redacted]"), body);
        }
    }

    @Test
    void slackGetsPlainTextAndTeamsGetsAnAdaptiveCard() {
        relay.afterAction("STOP", "ana", "operator", "incident-42", batch(),
                "https://console.example/dashboard.html");

        assertTrue(bodies.get(0).contains("\"text\""), "Slack uses the text envelope");
        assertTrue(bodies.get(0).contains("AEM Job Manager"));
        assertTrue(bodies.get(1).contains("application/vnd.microsoft.card.adaptive"),
                "Teams uses a Workflows adaptive card");
        assertTrue(bodies.get(1).contains("\"type\":\"AdaptiveCard\""));
        assertTrue(bodies.get(1).contains("https://console.example/dashboard.html"),
                "the console link is plain text, never a button");
    }

    @Test
    void emailUsesTheConfiguredRecipientsAndTheMailService() {
        when(settings.relayEmailRecipients()).thenReturn(List.of("ops@example.com", "dev@example.com"));

        ChatOpsRelay.Delivery delivery = relay.afterAction("STOP", "ana", "operator", "r", batch(),
                "https://console.example/dashboard.html");

        assertEquals(ChatOpsRelay.Outcome.QUEUED, delivery.outcome());
        assertEquals(1, emails.size());
        assertEquals(2, emails.get(0).getToAddresses().size());
        assertTrue(emails.get(0).getSubject().contains("STOP"));
    }

    @Test
    void aMissingMailServiceDoesNotFailTheOtherTransports() {
        set("mailer", null);
        when(settings.relayEmailRecipients()).thenReturn(List.of("ops@example.com"));

        ChatOpsRelay.Delivery delivery = relay.afterAction("STOP", "ana", "operator", "r", batch(),
                "https://console.example/dashboard.html");

        assertEquals(ChatOpsRelay.Outcome.QUEUED, delivery.outcome());
        assertEquals(2, bodies.size(), "Slack and Teams still delivered");
        assertTrue(emails.isEmpty());
        assertTrue(audited.stream().anyMatch(event -> "RELAY_FAILED".equals(event.outcome())
                && "email".equals(event.metadata().get("transport"))));
    }

    @Test
    void disabledRelayPostsNothingAndAuditsNothing() {
        when(settings.relayEnabled()).thenReturn(false);

        ChatOpsRelay.Delivery delivery = relay.afterAction("STOP", "ana", "operator", "r", batch(),
                "https://console.example/dashboard.html");

        assertEquals(ChatOpsRelay.Outcome.DISABLED, delivery.outcome());
        assertTrue(bodies.isEmpty());
        assertTrue(audited.isEmpty(), "the shipped default must not add audit noise");
    }

    @Test
    void anUnresolvedWebhookLeavesTheOtherTransportWorking() {
        when(settings.relayTeamsWebhookUrl()).thenReturn("$[secret:JM_TEAMS_WEBHOOK]");

        ChatOpsRelay.Delivery delivery = relay.afterOperation("STOP", "ana", "operator", "r",
                "One job stopped.", List.of(), "https://console.example/dashboard.html");

        assertEquals(ChatOpsRelay.Outcome.QUEUED, delivery.outcome());
        assertEquals(1, bodies.size(), "only Slack is configured");
        assertEquals(false, relay.status().get("teamsConfigured"));
        assertEquals(true, relay.status().get("slackConfigured"));
    }

    @Test
    void noTransportAtAllIsNotConfiguredRatherThanASilentSuccess() {
        when(settings.relaySlackWebhookUrl()).thenReturn("");
        when(settings.relayTeamsWebhookUrl()).thenReturn("");

        ChatOpsRelay.Delivery delivery = relay.afterOperation("STOP", "ana", "operator", "r",
                "One job stopped.", List.of(), null);

        assertEquals(ChatOpsRelay.Outcome.NOT_CONFIGURED, delivery.outcome());
        assertTrue(bodies.isEmpty());
    }

    @Test
    void loopbackPrivateAndLinkLocalWebhookHostsAreRefusedWithoutTheTestHook() {
        relay.allowPrivateHostsForTests(false);
        when(settings.relayTeamsWebhookUrl()).thenReturn("");
        for (String host : List.of("127.0.0.1", "localhost", "10.0.0.1", "172.16.0.1",
                "192.168.1.1", "169.254.169.254", "[::1]", "[fe80::1]", "[fc00::1]")) {
            when(settings.relaySlackWebhookUrl()).thenReturn("https://" + host + "/hook");
            assertEquals(Boolean.FALSE, relay.status().get("slackConfigured"), host);
        }
        when(settings.relaySlackWebhookUrl()).thenReturn("https://127.0.0.1/hook");
        ChatOpsRelay.Delivery delivery = relay.afterOperation("STOP", "ana", "operator", "r",
                "One job stopped.", List.of(), null);
        assertEquals(ChatOpsRelay.Outcome.NOT_CONFIGURED, delivery.outcome());
        assertTrue(bodies.isEmpty());
    }

    @Test
    void webhookRedirectsAreNotFollowed() throws Exception {
        java.util.concurrent.atomic.AtomicInteger hits = new java.util.concurrent.atomic.AtomicInteger();
        HttpServer redirector = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        redirector.createContext("/redirect", exchange -> {
            hits.incrementAndGet();
            exchange.getResponseHeaders().add("Location", "http://127.0.0.1:"
                    + webhook.getAddress().getPort() + "/hook");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        redirector.start();
        try {
            String url = "http://127.0.0.1:" + redirector.getAddress().getPort() + "/redirect";
            when(settings.relaySlackWebhookUrl()).thenReturn(url);
            when(settings.relayTeamsWebhookUrl()).thenReturn("");
            when(settings.relayMaxPerInterval()).thenReturn(5);
            bodies.clear();

            relay.afterOperation("STOP", "ana", "operator", "r", "One job stopped.", List.of(),
                    null);

            assertEquals(1, hits.get());
            assertTrue(bodies.isEmpty(), "the redirect target must not be followed");
        } finally {
            redirector.stop(0);
        }
    }

    @Test
    void consoleUrlIsValidatedAndRedactedBeforeAppending() {
        when(settings.relaySlackWebhookUrl()).thenReturn(
                "http://127.0.0.1:" + webhook.getAddress().getPort() + "/hook");
        when(settings.relayTeamsWebhookUrl()).thenReturn("");
        when(settings.relayMaxPerInterval()).thenReturn(5);

        relay.afterOperation("STOP", "ana", "operator", "r", "One job stopped.", List.of(),
                "javascript:alert(1)");
        assertFalse(bodies.get(0).contains("javascript"), bodies.get(0));

        relay.afterOperation("STOP", "ana", "operator", "r", "One job stopped.", List.of(),
                "https://console.example/dashboard?token=topsecret123");
        String body = bodies.get(1);
        assertFalse(body.contains("topsecret123"), body);
        assertTrue(body.contains("token=[redacted]"), body);
    }

    @Test
    void plainHttpBeyondLoopbackIsRefused() {
        when(settings.relaySlackWebhookUrl()).thenReturn("http://chat.example.com/hook");
        when(settings.relayTeamsWebhookUrl()).thenReturn("");
        when(settings.relayMaxPerInterval()).thenReturn(5);

        ChatOpsRelay.Delivery delivery = relay.afterOperation("STOP", "ana", "operator", "r",
                "One job stopped.", List.of(), null);

        assertEquals(ChatOpsRelay.Outcome.NOT_CONFIGURED, delivery.outcome(),
                "a non-loopback HTTP webhook must never be used");
        assertTrue(bodies.isEmpty());
    }

    @Test
    void slackIsOffWhenNoUrlIsConfigured() {
        when(settings.relayEnabled()).thenReturn(true);
        when(settings.relaySlackWebhookUrl()).thenReturn("");
        when(settings.relayTeamsWebhookUrl()).thenReturn("");
        when(settings.relayEmailRecipients()).thenReturn(List.of());

        ChatOpsRelay.Delivery delivery = relay.afterOperation("STOP", "alice", "operator", "INC-1",
                "1 applied.", List.of(), null);

        assertEquals(ChatOpsRelay.Outcome.NOT_CONFIGURED, delivery.outcome());
        assertTrue(delivery.detail().contains("email recipients"),
                "the message must name email, the default channel");
    }

    @Test
    void plainHttpSlackUrlIsIgnored() {
        when(settings.relayEnabled()).thenReturn(true);
        when(settings.relaySlackWebhookUrl()).thenReturn("http://slack.example.com/services/x");
        when(settings.relayEmailRecipients()).thenReturn(List.of("ops@example.com"));

        assertEquals(false, relay.status().get("slackConfigured"));
        assertEquals(true, relay.status().get("emailConfigured"));
    }

    @Test
    void theStatusNeverEchoesTheWebhookUrl() {
        relay.afterAction("STOP", "ana", "operator", "r", batch(),
                "https://console.example/dashboard.html");

        String rendered = String.valueOf(relay.status());
        assertFalse(rendered.contains("/hook"),
                "the webhook path carries the token and must not be reported: " + rendered);
        assertEquals(true, relay.status().get("slackConfigured"));
        assertEquals(true, relay.status().get("teamsConfigured"));
        assertEquals(false, relay.status().get("emailConfigured"));
    }

    @Test
    void categorySwitchesFilterWithoutAuditingOrPosting() {
        when(settings.relayNotifyOperations()).thenReturn(false);
        ChatOpsRelay.Delivery delivery = relay.afterAction("STOP", "ana", "operator", "r", batch(),
                null);
        assertEquals(ChatOpsRelay.Outcome.FILTERED, delivery.outcome());
        assertTrue(bodies.isEmpty());
        assertTrue(audited.isEmpty(), "a filtered event must not add audit noise");

        when(settings.relayNotifyOperations()).thenReturn(true);
        when(settings.relayNotifyFailures()).thenReturn(false);
        ChatOpsRelay.Delivery failure = relay.afterJobFailure(failureRecord(), null);
        assertEquals(ChatOpsRelay.Outcome.FILTERED, failure.outcome());
        assertTrue(bodies.isEmpty());
    }

    @Test
    void channelCheckboxesTurnTransportsOffWithoutClearingTheirConfiguration() {
        when(settings.relayEmailEnabled()).thenReturn(false);
        when(settings.relaySlackEnabled()).thenReturn(false);
        when(settings.relayEmailRecipients()).thenReturn(List.of("ops@example.com"));

        ChatOpsRelay.Delivery delivery = relay.afterAction("STOP", "ana", "operator", "r", batch(),
                null);

        assertEquals(ChatOpsRelay.Outcome.QUEUED, delivery.outcome());
        assertEquals(1, bodies.size(), "only Teams remains enabled");
        assertTrue(emails.isEmpty(), "email checkbox is off");
        assertEquals(Boolean.FALSE, relay.status().get("emailConfigured"));
        assertEquals(Boolean.FALSE, relay.status().get("slackConfigured"));
        assertEquals(Boolean.TRUE, relay.status().get("teamsConfigured"));
    }

    @Test
    void aFailureNotificationCarriesDetailsAndAttachesARedactedLogFile() {
        when(settings.relayEmailRecipients()).thenReturn(List.of("ops@example.com", "dev@example.com"));

        ChatOpsRelay.Delivery delivery = relay.afterJobFailure(failureRecord(),
                "https://console.example/dashboard.html");

        assertEquals(ChatOpsRelay.Outcome.QUEUED, delivery.outcome());
        assertEquals(3, bodies.size() + emails.size());
        assertEquals(1, emails.size());
        MultiPartEmail email = emails.get(0);
        assertTrue(email.getSubject().contains("FAILURE"), email.getSubject());
        assertTrue(email.getSubject().contains("JOB_FAILED"), email.getSubject());
        assertTrue(email.isBoolHasAttachments(), "failure emails attach the .txt log");
        assertEquals(2, email.getToAddresses().size(), "every recipient receives the attachment");
        assertTrue(email.getSubject().length() > 0);
        assertTrue(bodies.stream().allMatch(body -> body.contains("User id") || body.contains("system")),
                "failure notifications name the actor");
        assertTrue(bodies.get(0).contains("Job id: job-1") || bodies.get(0).contains("Job id"),
                bodies.get(0));
        assertFalse(bodies.get(0).contains("topsecret"), "log excerpt is redacted: " + bodies.get(0));
        assertFalse(String.valueOf(bodies).contains("hunter2"));
        assertTrue(bodies.get(0).contains("Log excerpt"), bodies.get(0));
        assertTrue(bodies.get(0).contains("java.lang.IllegalStateException: boom"),
                "the excerpt must show the stack, not just the metadata preamble: " + bodies.get(0));
        assertTrue(bodies.get(0).contains("line 2 boom"),
                "the excerpt must include the log tail after the stack: " + bodies.get(0));
    }

    @Test
    void theMimeAttachmentCarriesTheRedactedFailureLog() throws Exception {
        when(settings.relayEmailRecipients()).thenReturn(List.of("ops@example.com"));
        relay.afterJobFailure(failureRecord(), null);
        assertEquals(1, emails.size());

        MultiPartEmail email = emails.get(0);
        email.setHostName("localhost");
        email.setFrom("aem@example.com");
        email.buildMimeMessage();
        MimeMessage message = email.getMimeMessage();
        Object content = message.getContent();
        assertTrue(content instanceof MimeMultipart, "failure email must be multipart");
        MimeMultipart multipart = (MimeMultipart) content;
        String attachment = null;
        for (int index = 0; index < multipart.getCount(); index++) {
            Part part = multipart.getBodyPart(index);
            if (part.getFileName() != null && part.getFileName().endsWith(".txt")) {
                try (InputStream in = part.getInputStream()) {
                    attachment = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                }
                assertTrue(part.getFileName().startsWith("job-"), part.getFileName());
            }
        }
        assertTrue(attachment != null, "a .txt attachment part must be present");
        assertTrue(attachment.contains("--- Stack trace ---"), attachment);
        assertTrue(attachment.contains("IllegalStateException: boom"), attachment);
        assertTrue(attachment.contains("line 2 boom"), attachment);
        assertFalse(attachment.contains("topsecret"), "attachment must be redacted: " + attachment);
        assertFalse(attachment.contains("hunter2"), "attachment must be redacted: " + attachment);
    }

    @Test
    void attachingLogsToFailureEmailsCanBeTurnedOff() {
        when(settings.relayEmailAttachLogs()).thenReturn(false);
        when(settings.relayEmailRecipients()).thenReturn(List.of("ops@example.com"));

        relay.afterJobFailure(failureRecord(), null);

        assertEquals(1, emails.size());
        assertFalse(emails.get(0).isBoolHasAttachments(), "relayEmailAttachLogs=false disables the file");
    }

    @Test
    void failureBudgetIsIndependentFromOperationBudget() {
        ChatOpsRelay.Delivery operation = relay.afterAction("STOP", "ana", "operator", "r", batch(), null);
        assertEquals(ChatOpsRelay.Outcome.QUEUED, operation.outcome());
        // cap is 1 in this test; the operation has spent its own allowance, not the failure one.
        ChatOpsRelay.Delivery failure = relay.afterJobFailure(failureRecord(), null);
        assertEquals(ChatOpsRelay.Outcome.QUEUED, failure.outcome(),
                "a failure alert must not be refused because an operation used the cap");
    }

    @Test
    void aSuccessDigestIsOneNotificationWithABatchSubject() {
        when(settings.relayEmailRecipients()).thenReturn(List.of("ops@example.com"));
        List<ChatOpsRelay.Item> items = List.of(
                new ChatOpsRelay.Item("job-1", "com/acme/import", "SUCCEEDED", "finished — ok"),
                new ChatOpsRelay.Item("job-2", "com/acme/import", "SUCCEEDED", "finished — ok"));
        ChatOpsRelay.Delivery delivery = relay.afterSuccessDigest(items,
                "https://console.example/dashboard.html");

        assertEquals(ChatOpsRelay.Outcome.QUEUED, delivery.outcome());
        assertEquals(1, emails.size());
        assertTrue(emails.get(0).getSubject().contains("SUCCESS digest (2 jobs)"),
                emails.get(0).getSubject());
        assertEquals(2, bodies.size(), "one Slack and one Teams payload for the whole batch");
        assertTrue(bodies.get(0).contains("job-1") && bodies.get(0).contains("job-2"));
    }

    private static JobDtos.QuarantineRecord failureRecord() {
        return new JobDtos.QuarantineRecord("fp/job-1", "job-1", "fp", "com/acme/import", "Import",
                "default", "FAILED", "ERROR", "boom with token=topsecret", Map.of("password", "hunter2"),
                false, "java.lang.IllegalStateException: boom\n  at Acme.run(Acme.java:1)",
                "line 1 password=hunter2\nline 2 boom", false, false,
                "2026-12-17T08:00:00Z", "author-1", "author-1", 512L, null, null);
    }

    @Test
    void writeOperationDetailsNameUserRoleRequestAndStates() {
        relay.afterAction("STOP", "ana", "operator", "INC-7", batch(),
                "https://console.example/dashboard.html", "req-123");

        String slack = bodies.get(0);
        assertTrue(slack.contains("User id: ana"), slack);
        assertTrue(slack.contains("Role: operator"), slack);
        assertTrue(slack.contains("Request id: req-123"), slack);
        assertTrue(slack.contains("Previous state: ACTIVE"), slack);
        assertTrue(slack.contains("Observed state: STOPPED"), slack);
        assertTrue(slack.contains("Reason: INC-7"), slack);
    }

    @Test
    void aBatchWithAFailedItemIsClassifiedAsAFailure() {
        JobDtos.ActionOutcome failed = new JobDtos.ActionOutcome("job-1", "STOP", "FAILED",
                "boom", null, false, true, "STATE_NOT_STOPPABLE", "FAILED", "FAILED", false);
        JobDtos.ActionResponse response = new JobDtos.ActionResponse(List.of(failed), false,
                "1 job failed", new JobDtos.ActionSummary(0, 0, 1), false);

        when(settings.relayNotifyFailures()).thenReturn(false);
        ChatOpsRelay.Delivery filtered = relay.afterAction("STOP", "ana", "operator", "r", response,
                null, "req-9");
        assertEquals(ChatOpsRelay.Outcome.FILTERED, filtered.outcome(),
                "a failed batch obeys the failure switch, not the operation switch");

        when(settings.relayNotifyFailures()).thenReturn(true);
        when(settings.relayEmailRecipients()).thenReturn(List.of("ops@example.com"));
        ChatOpsRelay.Delivery sent = relay.afterAction("STOP", "ana", "operator", "r", response,
                null, "req-9");
        assertEquals(ChatOpsRelay.Outcome.QUEUED, sent.outcome());
        assertEquals(1, emails.size());
        assertTrue(emails.get(0).getSubject().contains("FAILURE"), emails.get(0).getSubject());
        assertTrue(emails.get(0).isBoolHasAttachments(),
                "failed action-batch emails attach the promised .txt log");
    }

    @Test
    void writeOperationDetailsKeepTheirInsertionOrder() {
        relay.afterAction("STOP", "ana", "operator", "INC-7", batch(),
                "https://console.example/dashboard.html", "req-123");

        String slack = bodies.get(0);
        int user = slack.indexOf("User id: ana");
        int role = slack.indexOf("Role: operator");
        int request = slack.indexOf("Request id: req-123");
        int job = slack.indexOf("Job id: job-1");
        int previous = slack.indexOf("Previous state: ACTIVE");
        int observed = slack.indexOf("Observed state: STOPPED");
        assertTrue(user >= 0 && user < role && role < request && request < job
                        && job < previous && previous < observed,
                "details must render in insertion order: " + slack);
    }

    @Test
    void theSuccessCategoryObeysItsOwnSwitch() {
        when(settings.relayNotifySuccesses()).thenReturn(false);
        ChatOpsRelay.Delivery delivery = relay.afterSuccessDigest(
                List.of(new ChatOpsRelay.Item("job-1", "com/acme/import", "SUCCEEDED", "ok")), null);
        assertEquals(ChatOpsRelay.Outcome.FILTERED, delivery.outcome());
        assertTrue(bodies.isEmpty());

        when(settings.relayNotifySuccesses()).thenReturn(true);
        assertEquals(ChatOpsRelay.Outcome.QUEUED, relay.afterSuccessDigest(
                List.of(new ChatOpsRelay.Item("job-1", "com/acme/import", "SUCCEEDED", "ok")), null)
                .outcome());
    }

    @Test
    void aNullFailureRecordIsAFailedDeliveryRatherThanAnException() {
        ChatOpsRelay.Delivery delivery = relay.afterJobFailure(null, null);
        assertEquals(ChatOpsRelay.Outcome.FAILED, delivery.outcome());
        assertTrue(bodies.isEmpty());
    }

    @Test
    void inlineLogExcerptCanBeDisabled() {
        when(settings.relayChatInlineLogLines()).thenReturn(0);
        relay.afterJobFailure(failureRecord(), null);
        assertFalse(bodies.get(0).contains("Log excerpt"), bodies.get(0));
        assertFalse(bodies.get(0).contains("hunter2"));
    }

    @Test
    void statusReportsAllNewRoutingFieldsWithoutEchoingSecrets() {
        Map<String, Object> status = relay.status();
        assertEquals(Boolean.TRUE, status.get("notifyFailures"));
        assertEquals(Boolean.TRUE, status.get("notifyOperations"));
        assertEquals(Boolean.TRUE, status.get("notifySuccesses"));
        assertEquals("0 0 8 * * ?", status.get("successCron"));
        assertEquals(Boolean.TRUE, status.get("successCronValid"));
        assertEquals(Boolean.TRUE, status.get("emailAttachLogs"));
        assertEquals(10, status.get("chatInlineLogLines"));
        assertEquals(Boolean.TRUE, status.get("emailEnabled"));
        assertEquals(Boolean.TRUE, status.get("slackEnabled"));
        assertEquals(Boolean.TRUE, status.get("teamsEnabled"));
        assertFalse(String.valueOf(status).contains("/hook"));
    }

    @Test
    void operationWithRequestIdOverloadCarriesDetails() {
        relay.afterOperation("AUDIT_PURGE", "ana", "admin", "r", "Purged.",
                List.of(), null, "req-op-1");
        assertTrue(bodies.get(0).contains("User id: ana"), bodies.get(0));
        assertTrue(bodies.get(0).contains("Request id: req-op-1"), bodies.get(0));
    }
}

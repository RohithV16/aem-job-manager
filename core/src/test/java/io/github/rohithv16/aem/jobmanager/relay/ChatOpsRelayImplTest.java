package io.github.rohithv16.aem.jobmanager.relay;

import com.day.cq.mailer.MessageGateway;
import com.day.cq.mailer.MessageGatewayService;
import com.sun.net.httpserver.HttpServer;
import io.github.rohithv16.aem.jobmanager.api.support.ChatOpsRelay;
import io.github.rohithv16.aem.jobmanager.audit.AuditEvent;
import io.github.rohithv16.aem.jobmanager.audit.AuditService;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import org.apache.commons.mail.SimpleEmail;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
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
    private final List<SimpleEmail> emails = new ArrayList<>();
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
        MessageGateway<SimpleEmail> gateway = mock(MessageGateway.class);
        org.mockito.Mockito.doAnswer(invocation -> {
            emails.add(invocation.getArgument(0));
            return null;
        }).when(gateway).send(any());
        when(service.getGateway(SimpleEmail.class)).thenReturn(gateway);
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
}

# Notifications

**What this answers**: which outbound transports the console has, where their configuration lives,
what is sent, what happens when a transport fails, and why there is exactly one pipeline.

![Notification pipeline](../diagrams/02-notifications.png)

*Editable source: [diagrams/02-notifications.drawio](../diagrams/02-notifications.drawio) — the PNG and SVG beside it are exports of that file.*

## One pipeline

`ChatOpsRelay` (`core/…/relay/ChatOpsRelayImpl.java`) is the only outbound path. After a write has
been applied **and audited**, the writing thread builds a redacted summary, offers it to a bounded
queue, and returns. A single daemon thread delivers it.

```mermaid
flowchart LR
    Write["Applied + audited write"] --> Build["Build redacted summary<br/>(request thread)"]
    Build --> Cap{"Within rolling cap?<br/>relayMaxPerInterval 30 / hour"}
    Cap -- no --> CapRefused["CAP_REACHED (audited)"]
    Cap -- yes --> Queue["Bounded queue<br/>relayQueueSize 100"]
    Queue -- full --> QueueDrop["QUEUE_FULL (audited)"]
    Queue --> Worker["Single daemon thread"]
    Worker --> Slack["Slack webhook"]
    Worker --> Teams["Teams Workflows webhook"]
    Worker --> Email["Email via Day CQ Mail Service<br/>(default channel)"]
    Slack --> Outcome["RELAY_SENT / RELAY_FAILED<br/>per transport, audited"]
    Teams --> Outcome
    Email --> Outcome
```

Three properties follow from that shape, and each is load-bearing:

| Property | Why |
| --- | --- |
| The write never waits for a transport | A dead Slack workspace must not fail a `stop` that already happened |
| Each transport is attempted independently | Slack answering 500 does not cancel the email |
| The payload is built on the request thread | Delivery never touches request state or a `ResourceResolver` |

There is no inbound path. Nothing reads a chat message, and there is no command vocabulary: a
notification may carry a console link, and acting on that link is an ordinary authenticated console
session.

## Transports and configuration

All of it is OSGi configuration on the **AEM Job Manager** factory configuration (author tier only —
`ui.config/.../osgiconfig/config.author/…JobManagerConfig.cfg.json`):

| Property | Default | Meaning |
| --- | --- | --- |
| `relayEnabled` | `true` | Notifications are on out of the box |
| `relayEmailRecipients` | `[]` | **The default channel.** Any non-empty list enables email |
| `relaySlackWebhookUrl` | `""` | Slack incoming-webhook URL; empty disables Slack |
| `relayTeamsWebhookUrl` | `""` | Teams Workflows (Power Automate) URL; empty disables Teams |
| `relayConsoleUrl` | `""` | Absolute console URL used in the "Open:" line; when blank the link is omitted from notifications and the readiness report shows a `WARN` |

Email needs no webhook and no extra service: it goes through the platform's Day CQ Mail Service
(`MessageGatewayService`), so the From address and SMTP connection are that service's configuration,
not this bundle's. That is the reason it is the default channel — the only setup it needs is a
recipient list.

Webhook URLs are credentials: the path of a Slack hook *is* the secret. Put them in OSGi config as a
`$[secret:NAME]` placeholder rather than a literal, and never in the content package that ships to
customers. The shipped `.cfg.json` leaves both blank on purpose.

### Internal tuning (not exposed)

Fixed defaults in `JobManagerSettings`, deliberately not customer configuration:

| Setting | Value | Effect |
| --- | --- | --- |
| `relayMaxPerInterval` | 30 | Hard cap per rolling interval; the excess is refused **and audited** |
| `relayIntervalSeconds` | 3600 | The rolling window for that cap |
| `relayQueueSize` | 100 | Bounded queue; a full queue drops the summary (audited) |
| `relayTimeoutMs` | 3000 | Connect and read timeout per HTTP call |

## What is sent

`ChatOpsRelayImpl.text(...)` builds one plain-text summary; every string passes `JobMapper.redactText`
first, so a secret-looking value in a reason or a result message does not leak to chat:

```
AEM Job Manager · write applied
Action: STOP
Actor: alice (operator)
Reason: INC-1234 draining the import queue
Result: 3 applied, 0 skipped, 0 failed.
Jobs:
- 2026/12/13/13-01-34_153 · STOPPED
Open: https://author.example.com/apps/aem-job-manager/content/dashboard.html
```

At most **10** job lines are included (`MAX_ITEMS`), whatever the batch size.

- **Slack** receives `{"text": "…"}`.
- **Teams** receives the Workflows message envelope with an adaptive card whose body is one wrapped
  `TextBlock`. Workflows does not render interactive buttons reliably, so the console link is a line
  of text, not an action.
- **Email** is a `SimpleEmail` with subject `[AEM Job Manager] <action> by <actor>` and the same text
  as the body.

## Outcomes

`ChatOpsRelay.Delivery.outcome()` is the stable answer for callers and tests:

| Outcome | When | Audited |
| --- | --- | --- |
| `QUEUED` | Accepted for asynchronous delivery | on delivery, per transport |
| `DISABLED` | `relayEnabled` is off | **no** — auditing "relay is off" after every write would fill the trail with noise |
| `NOT_CONFIGURED` | No Slack URL, no Teams URL and no recipients | yes |
| `CAP_REACHED` | The 30-per-hour cap is spent; nothing queued | yes |
| `QUEUE_FULL` | The bounded queue rejected the summary | yes |
| `FAILED` | The summary could not be built | yes |

Per-transport delivery writes `RELAY_SENT` or `RELAY_FAILED` with the action and transport in the
audit metadata, so "did the email go out for INC-1234" is answerable from the audit trail.

## Health and status

`ChatOpsRelay.status()` contributes to the meta/health payload:

```json
{ "enabled": true, "slackConfigured": false, "teamsConfigured": true,
  "emailConfigured": true, "emailRecipients": 2, "emailDefault": true,
  "posted": 12, "refused": 0, "failed": 1,
  "sentSlack": 0, "sentTeams": 11, "sentEmail": 12,
  "queued": 0, "cap": 30, "remaining": 18,
  "lastOutcome": "SENT", "lastError": null, "lastErrorAt": null }
```

**No URL is ever echoed**, not even elided: the path carries the token. `slackConfigured` and
`teamsConfigured` are booleans derived from the same validation the delivery path uses, which means a
non-HTTPS URL reports `false` rather than "configured but broken".

## Validation rules

- Only **HTTPS** URLs are delivered. `http://127.0.0.1` and `http://localhost` are accepted for local
  testing; anything else logs one warning and disables that transport.
- A value that still looks like an unresolved placeholder (`$[…`) counts as **not configured** — the
  relay never posts to a literal placeholder.
- An empty recipient list is not an error: it just means email is off, and `NOT_CONFIGURED` names all
  three transports when nothing at all is set.

## What was removed, and why

| Removed | Reason |
| --- | --- |
| `WebhookAuditSink` + `AJM_WEBHOOK_SECRET` | A second async HTTP pipeline with its own HMAC signing, retries and queue. Enterprises alert from their SIEM/APM, which already receives the log stream — one generic webhook was not worth the surface |
| `AJM_RELAY_SLACK_WEBHOOK` / `AJM_RELAY_TEAMS_WEBHOOK` env indirection | Invisible in the OSGi console, and untestable from the config UI. The URLs are configuration, so they live in configuration |

SIEM forwarding is `LoggerAuditSink` (NDJSON) plus the platform's log forwarder. See
[audit-trail.md](../security/audit-trail.md).

## Failure modes worth knowing

| Symptom | Cause | Where to look |
| --- | --- | --- |
| `slackConfigured: false` with a URL set | Not HTTPS, or an unresolved `$[secret:…]` | Author log, one warning per write path |
| `lastOutcome: FAILED`, `sentEmail: 0` | Day CQ Mail Service missing or misconfigured | The mail service's own config; the relay audits "The Day CQ Mail Service is not available" |
| Notifications stop after ~30 writes in an hour | `CAP_REACHED` — the rolling cap | `remaining` in the status row; counts reset as the window slides |
| Nothing at all, `enabled: false` | `relayEnabled` was turned off | OSGi config |

## Testing it

`ChatOpsRelayImplTest` and `ChatOpsRelayImplBranchesTest` cover: disabled, not configured, cap
reached, queue full, per-transport success and failure, HTTPS validation, and the "no URL echoed in
status" rule. The tests drive the transports directly — a relay that never ran `@Activate` delivers
without a queue, which is what makes the cap and validation testable without a thread pool.

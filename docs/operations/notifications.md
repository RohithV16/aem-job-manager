# Notifications

Which events are sent where, how failures carry redacted `.txt` logs, how successful jobs are
batched on a cron schedule, where configuration lives, and what happens when a transport fails.

![Notification pipeline](../diagrams/02-notifications.png)

*Editable source: [diagrams/02-notifications.drawio](../diagrams/02-notifications.drawio) — the PNG
and SVG beside it are exports of that file.*

## One pipeline, three event classes

`ChatOpsRelay` (`core/…/relay/ChatOpsRelayImpl.java`) is the only outbound path. It is outbound
only: nothing reads a chat message, and there is no command vocabulary.

| Class | Events | Delivery | Routing switch | What it carries |
| --- | --- | --- | --- | --- |
| **Failures** | Background job failures (`JOB_FAILED`, captured into quarantine), action batches with at least one failed item | **Immediate** | `relayNotifyFailures` (default `true`) | Job id, topic, queue, state, result message, quarantine id, stack/log excerpt; email attaches a redacted `.txt` log for **every** recipient |
| **Write operations** | Applied/skipped actions (`STOP`, `RETRY`, …), schedule cancel, elevation grant/revoke, quarantine redrive/redact, audit purge | **Immediate** | `relayNotifyOperations` (default `true`) | Actor user id, role, reason, previous/observed state, job id, outcome details, console link |
| **Successes** | Newly succeeded jobs since the last cursor | **Batched cron digest** | `relayNotifySuccesses` (default `false`) | One grouped message per run with job id, topic, finished time, result message; counts as one notification |

```mermaid
flowchart LR
    Failure["Quarantine capture<br/>(job failed)"] --> Relay["ChatOpsRelay"]
    Write["Applied + audited write"] --> Relay
    Cron["Success digest cron<br/>relaySuccessCron"] --> Relay
    Relay --> Cap{"Within cap?<br/>relayMaxPerInterval / hour"}
    Cap -- no --> CapRefused["CAP_REACHED (audited)"]
    Cap -- yes --> Queue["Bounded queue<br/>relayQueueSize 100"]
    Queue --> Worker["Single daemon thread"]
    Worker --> Slack["Slack webhook"]
    Worker --> Teams["Teams Workflows webhook"]
    Worker --> Email["Email via Day CQ Mail Service<br/>MultiPartEmail + .txt attachment"]
    Slack --> Outcome["RELAY_SENT / RELAY_FAILED<br/>per transport, audited"]
    Teams --> Outcome
    Email --> Outcome
```

Properties that follow from that shape, each load-bearing:

| Property | Why |
| --- | --- |
| The write never waits for a transport | A dead Slack workspace must not fail a `stop` that already happened |
| Each transport is attempted independently | Slack answering 500 does not cancel the email |
| The payload is built on the request thread (or scheduler tick) | Delivery never touches request state or a `ResourceResolver` |
| Failure budget is separate from operation/success budget | A busy day of successful digests can never suppress a failure alert |

## Transports and configuration

All of it is OSGi configuration on the single **AEM Job Manager** configuration PID
(`io.github.rohithv16.aem.jobmanager.config.JobManagerConfig`, author tier only:
`ui.config/.../osgiconfig/config.author/…JobManagerConfig.cfg.json`). The full key reference is
[configuration.md](../getting-started/configuration.md#outbound-notifications).

| Property | Default | Meaning |
| --- | --- | --- |
| `relayEnabled` | `true` | Master switch |
| `relayEmailEnabled` | `true` | Checkbox: send email; needs recipients and a working Day CQ Mail Service |
| `relaySlackEnabled` | `true` | Checkbox: send Slack when a valid webhook URL is configured |
| `relayTeamsEnabled` | `true` | Checkbox: send Teams when a valid webhook URL is configured |
| `relayEmailRecipients` | `[]` | Recipients for every class; failure emails attach the `.txt` log to all of them |
| `relaySlackWebhookUrl` | `""` | Slack incoming-webhook URL; empty disables Slack |
| `relayTeamsWebhookUrl` | `""` | Teams Workflows (Power Automate) URL; empty disables Teams |
| `relayConsoleUrl` | `""` | Absolute console URL used in the "Open:" line; when blank the link is omitted from notifications and readiness shows a `WARN` |
| `relayNotifyFailures` | `true` | Immediate failure notifications |
| `relayNotifyOperations` | `true` | Immediate write-operation notifications |
| `relayNotifySuccesses` | `false` | Enable the cron success digest |
| `relaySuccessCron` | `""` | Quartz/Sling cron for the digest (6 or 7 fields, instance timezone). Empty means no schedule; the digest is only scheduled when this is set and valid |
| `relayEmailAttachLogs` | `true` | Attach the redacted `.txt` log to failure emails |
| `relayChatInlineLogLines` | `10` | Inline redacted log lines in Slack/Teams failure messages (`0` disables) |

Email needs no webhook: it goes through the platform's Day CQ Mail Service
(`MessageGatewayService`, `MultiPartEmail` gateway), so the From address and SMTP connection are
that service's configuration. If the mail service is absent, email fails independently and the
other transports still deliver.

Webhook URLs are credentials: the path of a Slack hook *is* the secret. Put them in OSGi config as
a `$[secret:NAME]` placeholder rather than a literal. The shipped `.cfg.json` leaves both blank.

### Internal tuning (not exposed)

Fixed defaults in `JobManagerSettings`, deliberately not customer configuration:

| Setting | Value | Effect |
| --- | --- | --- |
| `relayMaxPerInterval` | 30 | Hard cap per rolling interval per budget (failure and operation/success); excess is refused **and audited** |
| `relayIntervalSeconds` | 3600 | The rolling window for that cap |
| `relayQueueSize` | 100 | Bounded queue; a full queue drops the summary (audited) |
| `relayTimeoutMs` | 3000 | Connect and read timeout per HTTP call |

## Failure `.txt` attachments

When a failure is captured into quarantine (`QuarantineSamplerTask` → `QuarantineService.capture`),
the relay sends an immediate failure notification. `ChatOpsRelayImpl` builds a redacted
`job-<id>.txt` containing:

- job id, quarantine id, topic/label, queue, state, captured time, instances;
- result message;
- stack trace and log tail;
- allowlisted properties.

A failed action batch (one or more failed outcomes in `POST /api/action`) also sends a failure
email, with a redacted `job-<id>.txt` (or `failure-batch.txt`) summarising the action, actor,
request id, reason and each job outcome's states and messages. Hidden topics and topics outside the
console's operable scope do not generate failure notifications.

Every value is redacted with `JobMapper.redactText` and capped (256 KB with an explicit
`...[truncated]` marker). `relayEmailAttachLogs=true` attaches the file to **all** email
recipients. Slack/Teams webhooks cannot upload files, so chat receives a short redacted inline
excerpt (`relayChatInlineLogLines`) and the console link. Slack file upload would require a bot
token transport and is not part of the webhook path.

## Success digest (cron)

`SuccessDigestScheduler` (`service/SuccessDigestScheduler.java`) follows the AEM archetype pattern:
a dedicated scheduler component creates a Sling JobManager scheduled job with
`jobManager.createJob(topic).schedule().cron(relaySuccessCron).add()`, and a separate
`SuccessDigestJobConsumer` (`service/SuccessDigestJobConsumer.java`) implements `JobConsumer` on
the same topic to process each run. The schedule is created only when `relayEnabled` and
`relayNotifySuccesses` are true and `relaySuccessCron` is non-blank and valid; an OSGi configuration
change unschedules and reschedules it (`@Modified`). Each run:

1. Reads the cursor from `/var/aem-job-manager/notify/success-cursor`; the first run without a
   cursor looks back 24 hours.
2. Queries recent `SUCCEEDED` jobs with an adaptive limit (100 up to a 5,001-job probe),
   excludes the digest's own Sling job topic, filters those finished after the cursor and up to the
   query start, and builds one batch. If more than 5,000 jobs succeeded since the cursor, the
   newest 5,000 are reported, a WARN is logged naming the omitted older jobs, and the cursor
   advances; use a more frequent cron to avoid hitting the ceiling. The message lists up to 10 job
   lines and reports how many more are in the batch.
3. Offers one `SUCCESS_DIGEST` notification to the relay. The cursor advances when the relay
   accepted the batch (`QUEUED`), so a cap/queue/config refusal is retried on the next run.

A blank or invalid `relaySuccessCron` (or enabling `relayNotifySuccesses` without one) means the
digest is not scheduled and readiness reports `FAIL` on `relaySuccessCron`. `/var` is per-pod and
author pods recycle; the demo cursor is best-effort. The Sling JobManager executes one job per
scheduled firing; existing schedules for the digest topic are replaced when the configuration
changes.

## What is sent

`ChatOpsRelayImpl.text(...)` builds one redacted plain-text summary. Example failure:

```
AEM Job Manager · failure
Action: JOB_FAILED
Actor: system
Job id: 2026/12/17/13-01-34_153
Topic: com/acme/import
Queue: default
State: FAILED (ERROR)
Captured: 2026-12-17T08:00:00Z
Quarantine id: 3f2a…/job-1
Result: boom
Jobs:
- 2026/12/17/13-01-34_153 · FAILED — boom
Log excerpt (redacted):
java.lang.IllegalStateException: boom
  at Acme.run(Acme.java:1)
Open: https://author.example.com/apps/aem-job-manager/content/dashboard.html
```

- At most **10** job lines are included (`MAX_ITEMS`); larger batches end with `… N more`.
- **Slack** receives `{"text": "…"}`.
- **Teams** receives the Workflows adaptive-card envelope with one wrapped `TextBlock`.
- **Email** is a `MultiPartEmail` with subject `[AEM Job Manager] <action> by <actor>` (failures are
  prefixed `FAILURE`, success digests `SUCCESS digest (N jobs)`) and the same text as the body plus
  the `.txt` attachment for failures.

## Outcomes

`ChatOpsRelay.Delivery.outcome()` is the stable answer for callers and tests:

| Outcome | When | Audited |
| --- | --- | --- |
| `QUEUED` | Accepted for asynchronous delivery | on delivery, per transport |
| `DISABLED` | `relayEnabled` is off | **no** |
| `FILTERED` | The event class switch (`relayNotifyFailures` / `relayNotifyOperations` / `relayNotifySuccesses`) is off | **no** |
| `NOT_CONFIGURED` | No enabled transport is configured for this event | yes |
| `CAP_REACHED` | The per-budget 30-per-hour cap is spent; nothing queued | yes |
| `QUEUE_FULL` | The bounded queue rejected the summary | yes |
| `FAILED` | The summary could not be built | yes |

Per-transport delivery writes `RELAY_SENT` or `RELAY_FAILED` with the action, category and
transport in the audit metadata.

## Health and status

`ChatOpsRelay.status()` contributes to the meta/health payload:

```json
{ "enabled": true, "slackConfigured": false, "teamsConfigured": true,
  "emailConfigured": true, "emailDefault": true, "emailRecipients": 2,
  "slackEnabled": true, "teamsEnabled": true, "emailEnabled": true,
  "notifyFailures": true, "notifyOperations": true, "notifySuccesses": false,
  "successCron": "0 0 8 * * ?", "successCronValid": true,
  "emailAttachLogs": true, "chatInlineLogLines": 10,
  "posted": 12, "refused": 0, "failed": 1,
  "sentSlack": 0, "sentTeams": 11, "sentEmail": 12,
  "queued": 0, "cap": 30, "remaining": 18, "failureRemaining": 29,
  "lastOutcome": "SENT", "lastError": null, "lastErrorAt": null }
```

**No URL is ever echoed**, not even elided: the path carries the token.

## Validation rules

- Only **HTTPS** URLs are delivered. `http://127.0.0.1` and `http://localhost` are accepted for local
  testing; anything else logs one warning and disables that transport.
- A value that still looks like an unresolved placeholder (`$[…`) counts as **not configured**.
- A channel checkbox off disables that transport even when its URL/recipients are configured.
- An empty recipient list is not an error: it just means email is off.
- `relaySuccessCron` must be non-blank and a valid 6 or 7 field cron for the digest to be
  scheduled; blank or invalid fails closed and readiness reports `FAIL` when the digest is enabled.

## Failure modes worth knowing

| Symptom | Cause | Where to look |
| --- | --- | --- |
| `slackConfigured: false` with a URL set | Not HTTPS, unresolved `$[secret:…]`, or `relaySlackEnabled` off | Author log, one warning per write path |
| `lastOutcome: FAILED`, `sentEmail: 0` | Day CQ Mail Service missing or misconfigured | The mail service's own config; the relay audits "The Day CQ Mail Service is not available" |
| Notifications stop for operations after ~30/hour | `CAP_REACHED` — the rolling cap; failures have their own budget (`failureRemaining`) | `remaining` in the status row |
| No success digest | `relayNotifySuccesses` false, invalid cron (readiness `FAIL`), no new succeeded jobs, or cursor not advanced because the batch was not queued | Status row and author log |
| Nothing at all, `enabled: false` | `relayEnabled` was turned off | OSGi config |

SIEM forwarding is `LoggerAuditSink` (NDJSON) plus the platform's log forwarder. See
[audit-trail.md](../security/audit-trail.md).

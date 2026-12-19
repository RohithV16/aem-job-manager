---
title: "Notifications"
description: "Outbound failure, operation and success-digest notifications across email, Slack and Teams."
category: "Operations"
order: 2
landing:
  - group: prove
    order: 2
    title: "Failure alerts with redacted logs"
    blurb: "Failure emails attach a redacted .txt log; Slack and Teams get a fixed 10-line excerpt."
  - group: prove
    order: 3
    title: "One pipeline, three event classes"
    blurb: "Immediate failure and write alerts plus an optional cron success digest share one capped, audited relay across Slack, Teams and email."
---
# Notifications

Which events are sent where, how failures carry redacted `.txt` logs, how successful jobs are
batched on a cron schedule, where configuration lives, and what happens when a transport fails.

![Notification pipeline: failures, write operations and the scheduled success digest pass through ChatOpsRelay's capped, bounded queue to Slack, Teams and email](../diagrams/02-notifications.png)

*Editable source: [diagrams/02-notifications.drawio](../diagrams/02-notifications.drawio) — the PNG
and SVG beside it are exports of that file.*

## One pipeline, three event classes

`ChatOpsRelay` (`core/…/relay/ChatOpsRelayImpl.java`) is the only outbound path. It is outbound
only: nothing reads a chat message, and there is no command vocabulary.

| Class | Events | Delivery | Routing switch | What it carries |
| --- | --- | --- | --- | --- |
| **Failures** | Background job failures (`JOB_FAILED`, captured into quarantine), action batches with at least one failed item | **Immediate** | `relayNotifyFailures` (default `true`) | Background failures: job id, topic, queue, state, result message, quarantine id, stack/log excerpt. Failed action batches: action summary and per-item outcomes. Email attaches a redacted `.txt` log for **every** recipient |
| **Write operations** | Applied/skipped actions (`STOP`, `RETRY`, …), job trigger, elevation grant/revoke, quarantine redrive/redact, audit purge | **Immediate** | `relayNotifyOperations` (default `true`) | Actor user id, role, reason, previous/observed state, job id, outcome details, console link |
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

Key properties of this design:

| Property | Why |
| --- | --- |
| The write never waits for a transport | A dead Slack workspace must not fail a `stop` that already happened |
| Each transport is attempted independently | Slack answering 500 does not cancel the email |
| The payload is built on the request thread (or scheduler tick) | Delivery never touches request state or a `ResourceResolver` |
| Failure budget is separate from operation/success budget | A busy day of successful digests can never suppress a failure alert |

## Transports and configuration

All of it is OSGi configuration on the single **AEM Job Manager** configuration PID
(`io.github.rohithv16.aem.jobmanager.config.JobManagerConfig`). `ui.config` is author-tier only;
no `JobManagerConfig.cfg.json` ships, so unset keys use the component defaults. The full key
reference is [configuration.md](../getting-started/configuration.md#outbound-notifications).

| Property | Default | Meaning |
| --- | --- | --- |
| `relayEnabled` | `true` | Master switch |
| `relayEmailRecipients` | `[]` | Recipients for every class; any non-empty list enables email and failure emails attach the `.txt` log to all of them |
| `relaySlackWebhookUrl` | `""` | Slack incoming-webhook URL; a valid non-empty URL enables Slack |
| `relayTeamsWebhookUrl` | `""` | Teams Workflows (Power Automate) URL; a valid non-empty URL enables Teams |
| `relayConsoleUrl` | `""` | Absolute console URL used in the "Open:" line; when blank the link is omitted from notifications and readiness shows a `WARN` |
| `relayNotifyFailures` | `true` | Immediate failure notifications |
| `relayNotifyOperations` | `true` | Immediate write-operation notifications |
| `relayNotifySuccesses` | `false` | Enable the cron success digest |
| `relaySuccessCron` | `""` | Quartz/Sling cron for the digest (6 or 7 fields, instance timezone). Empty means no schedule; the digest is only scheduled when this is set and valid |

There are no channel checkboxes: setting recipients or a valid webhook URL enables that transport,
and empty configuration disables it. Email needs no webhook: it goes through the platform's Day CQ Mail Service
(`MessageGatewayService`, `MultiPartEmail` gateway), so the From address and SMTP connection are
that service's configuration. If the mail service is absent, email fails independently and the
other transports still deliver.

Webhook URLs are credentials: the path of a Slack hook *is* the secret. Put them in OSGi config as
a `$[secret:NAME]` placeholder rather than a literal. Both default to blank.

### Internal tuning (not exposed)

Fixed defaults in `JobManagerSettings`, deliberately not customer configuration:

| Setting | Value | Effect |
| --- | --- | --- |
| `relayMaxPerInterval` | 30 | Hard cap per rolling interval per budget (failures; operations and successes share one); excess is refused **and audited** |
| `relayIntervalSeconds` | 3600 | The rolling window for that cap |
| `relayQueueSize` | 100 | Bounded queue; a full queue drops the summary (audited) |
| `relayTimeoutMs` | 3000 | Connect and read timeout per HTTP call |

## Failure `.txt` attachments

When a failure is captured into quarantine (`QuarantineJobChangeListener` →
`QuarantineService.capture`),
the relay sends an immediate failure notification. `ChatOpsRelayImpl` builds a redacted
`job-<id>.txt` containing:

- job id, quarantine id, topic/label, queue, state, captured time, instances;
- result message;
- stack trace and log tail;
- redacted, capped job properties.

A failed action batch (one or more failed outcomes in `POST /api/action`) also sends a failure
notification, with a redacted `job-<id>.txt` (or `failure-batch.txt`) attachment for email
summarising the action, actor, request id, reason and each job outcome's states and messages.
Background failure notifications are suppressed for hidden topics and topics outside the console's
operable scope.

Attachment content is redacted with `JobMapper.redactText` and capped at 256 KB with an explicit
`...[truncated]` marker; the notification text is capped at 64 KB. Failure notifications always
attach the file to **all** email recipients; write-operation and success-digest emails never carry
an attachment. Slack/Teams webhooks cannot upload files, so chat receives a fixed 10-line redacted
inline log excerpt and the console link when `relayConsoleUrl` is set. Slack file upload would
require a bot token transport and is not part of the webhook path.

## Success digest (cron)

`SuccessDigestScheduler` (`service/SuccessDigestScheduler.java`) uses the AEM scheduler/consumer
pattern: a dedicated scheduler component creates a Sling JobManager scheduled job with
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
   newest 5,000 are reported, a WARN logs that the oldest successes were omitted, and the cursor
   advances; use a more frequent cron to avoid hitting the ceiling. The message lists up to 10 job
   lines and reports how many more are in the batch.
3. Offers one `SUCCESS_DIGEST` notification to the relay. The cursor advances when the relay
   accepted the batch (`QUEUED`), so a cap/queue/config refusal is retried on the next run.

A blank or invalid `relaySuccessCron` (or enabling `relayNotifySuccesses` without one) means the
digest is not scheduled; when `relayEnabled` and `relayNotifySuccesses` are on, readiness reports
`FAIL` on `relaySuccessCron`. `/var` is per-pod and author pods recycle; the stored cursor is
best-effort. The Sling JobManager executes one job per scheduled firing; existing schedules for the
digest topic are replaced when the configuration changes.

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

- At most **10** job lines are included (`MAX_ITEMS`); larger batches end with
  `… N more (see the console)`.
- **Slack** receives `{"text": "…"}`.
- **Teams** receives the Workflows adaptive-card envelope with one wrapped `TextBlock`.
- **Email** is a `MultiPartEmail` with subject `[AEM Job Manager] <action> by <actor>` (failures
  insert `FAILURE ` before the action; success digests use
  `[AEM Job Manager] SUCCESS digest (N jobs)`) and the same text as the body plus the `.txt`
  attachment for failures.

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
| `FAILED` | The summary could not be built | no (returns before enqueue; `lastError` is set) |

Per-transport delivery writes `RELAY_SENT` or `RELAY_FAILED` with the action, category and
transport in the audit metadata.

## Health and status

`ChatOpsRelay.status()` returns the full status map; `/meta` exposes a subset under `relay`:

```json
{ "enabled": true, "slackConfigured": false, "teamsConfigured": true,
  "emailConfigured": true, "emailDefault": true, "emailRecipients": 2,
  "notifyFailures": true, "notifyOperations": true, "notifySuccesses": false,
  "successCron": "0 0 8 * * ?", "successCronValid": true,
  "posted": 12, "refused": 0, "failed": 1,
  "sentSlack": 0, "sentTeams": 11, "sentEmail": 12,
  "queued": 0, "cap": 30, "remaining": 18, "failureRemaining": 29,
  "lastOutcome": "SENT", "lastError": null, "lastErrorAt": null }
```

**No URL is ever echoed**, not even elided: the path carries the token.

## Validation rules

- Only **HTTPS** URLs to public hosts are delivered; loopback, private, link-local and otherwise
  non-public hosts are rejected. The transport tests use a test-only hook that permits loopback HTTP
  (`http://127.0.0.1`, `http://localhost`); production configuration has no such switch.
- A value that still looks like an unresolved placeholder (`$[…`) counts as **not configured**.
- An invalid URL logs one warning on the write path and disables that transport; `status()` probes
  log only at DEBUG.
- Setting recipients or a valid webhook URL enables that transport; an empty value disables it. An
  empty recipient list is not an error — it just leaves email off.
- `relaySuccessCron` must be non-blank and a valid 6 or 7 field cron for the digest to be scheduled.
  When `relayEnabled` and `relayNotifySuccesses` are on, a blank or invalid value fails closed and
  readiness reports `FAIL` on `relaySuccessCron`.

## Failure modes worth knowing

| Symptom | Cause | Where to look |
| --- | --- | --- |
| `slackConfigured: false` with a URL set | Not HTTPS, non-public host, unresolved `$[secret:…]`, or empty/invalid URL | Author log (one warning per write path for a rejected URL; placeholders are silent) |
| `lastOutcome: FAILED`, `sentEmail: 0` | Day CQ Mail Service missing or misconfigured, or the send failed | The mail service's own config; the relay audits "The Day CQ Mail Service is not available" or the send failure |
| Operation/success notifications stop after ~30/hour | `CAP_REACHED` — the rolling cap; operations and successes share one budget, failures have their own (`failureRemaining`) | `remaining` in the status row |
| No success digest | `relayEnabled`/`relayNotifySuccesses` false, missing or invalid cron (readiness `FAIL`), no new succeeded jobs, or cursor not advanced because the batch was not queued | Status row and author log |
| Nothing at all, `enabled: false` | `relayEnabled` was turned off | OSGi config |

SIEM forwarding is `LoggerAuditSink` (NDJSON) plus the platform's log forwarder. See
[audit-trail.md](../security/audit-trail.md).

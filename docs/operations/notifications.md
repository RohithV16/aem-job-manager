---
title: "Notifications"
description: "Outbound failure, operation and success-digest notifications across email, Slack and Teams."
category: "Configuration and operations"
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

Configure immediate failure and write-operation alerts, an optional cron digest for newly succeeded
jobs, and the redacted evidence attached to failure emails.

## What AEM Job Manager sends you

One outbound path sends three classes of notification: failures, write operations, and an optional
success digest.

| Class | Events | Delivery | Routing switch | What it carries |
| --- | --- | --- | --- | --- |
| **Failures** | Background job failures (`JOB_FAILED`, captured into quarantine), action batches with at least one failed item | **Immediate** | `relayNotifyFailures` (default `true`) | Background failures: job id, topic, queue, state, result message, quarantine id, stack/log excerpt. Failed action batches: action summary and per-item outcomes. Email attaches a redacted `.txt` log for **every** recipient |
| **Write operations** | Applied/skipped actions (`STOP`, `RETRY`, …), job trigger, elevation grant/revoke, quarantine redrive/redact | **Immediate** | `relayNotifyOperations` (default `true`) | User id, role, reason, previous/observed state, job id, outcome details, console link |
| **Successes** | Newly succeeded jobs since the last cursor | **Batched cron digest** | `relayNotifySuccesses` (default `false`) | One grouped message per run with job id, topic, finished time, result message; counts as one notification |

### Example failure notification

An anonymized failure message looks like this:

```text
AEM Job Manager · failure
Action: JOB_FAILED
User: system
Job id: 2026/12/17/13-01-34_153
Topic: com/acme/import
Queue: default
State: FAILED (ERROR)
Captured: 2026-12-17T08:00:00Z
Quarantine id: 3f2a…/job-1
Result: boom
Jobs:
- 2026/12/17/13-01-34_153 · FAILED · com/acme/import — boom
Log excerpt (redacted):
java.lang.IllegalStateException: boom
  at Acme.run(Acme.java:1)
Open: https://author.example.com/apps/aem-job-manager/content/dashboard.html
```

- At most **10** job lines are included; larger batches end with `- … N more (see the console)`.
- **Slack** receives `{"text": "…"}`.
- **Teams** receives the Workflows adaptive-card envelope with one wrapped `TextBlock`.
- **Email** is a multipart email with subject `[AEM Job Manager] <action> by <user>` (failures
  insert `FAILURE ` before the action; success digests use
  `[AEM Job Manager] SUCCESS digest (N jobs)`) and the same text as the body plus the `.txt`
  attachment for failures.
- Failure notifications attach a redacted `.txt` log to **all** email recipients:
  `job-<sanitised-job-id>.txt` (characters outside `[A-Za-z0-9_.-]` become `_`, truncated to the
  last 80 characters; falls back to `failure` if blank) for background failures and failed action
  batches that carry a job id, or `failure-batch.txt` when no job id is present. Write-operation and
  success-digest emails never carry an attachment.
- Attachment content is redacted and capped at 256 KB with an explicit `...[truncated]` marker; the
  notification text is capped at 64 KB. Slack and Teams cannot upload files, so chat receives a
  fixed 10-line redacted excerpt and the console link when `environmentAuthorDomain` is set.
- Background failure notifications are suppressed for hidden topics and topics outside the
  console's operable scope. A failed action batch is notified with its action summary and per-job
  outcomes.

## Setup: email, Slack, and Teams

All notification settings live on the single **AEM Job Manager** OSGi configuration PID
(`io.github.rohithv16.aem.jobmanager.config.JobManagerConfig`). `ui.config` carries a shared `config`
tree (repoinit, topic mapping and queue configuration for author **and** publish) plus `config.author`
(the author-only logger configuration), and ships no `JobManagerConfig.cfg.json`; unset keys use the
defaults below. The full key reference is
[configuration.md](../getting-started/configuration.md#outbound-notifications).

Copy this minimum configuration under `config.author` (or set the same keys in the Web Console):

```json
{
  "relayEnabled": true,
  "relayEmailRecipients": ["ops@example.com"],
  "relaySlackWebhookUrl": "",
  "relayTeamsWebhookUrl": "",
  "environmentAuthorDomain": "https://author-p12345.adobeaemcloud.com",
  "relayNotifyFailures": true,
  "relayNotifyOperations": true,
  "relayNotifySuccesses": false,
  "relaySuccessCron": ""
}
```

| Property | Default | Meaning |
| --- | --- | --- |
| `relayEnabled` | `true` | Master switch |
| `relayEmailRecipients` | `[]` | Recipients for every class; any non-empty list enables email and failure emails attach the `.txt` log to all of them |
| `relaySlackWebhookUrl` | `""` | Slack incoming-webhook URL; a valid non-empty URL enables Slack |
| `relayTeamsWebhookUrl` | `""` | Teams Workflows (Power Automate) URL; a valid non-empty URL enables Teams |
| `environmentAuthorDomain` | `""` | Author domain/origin (e.g. `https://author-p12345.adobeaemcloud.com`) or full console URL used in the "Open:" line; a bare origin automatically gets `/apps/aem-job-manager/content/dashboard.html` appended. When blank the link is omitted from notifications and readiness shows a `WARN` (when notifications are enabled) |
| `relayNotifyFailures` | `true` | Immediate failure notifications |
| `relayNotifyOperations` | `true` | Immediate write-operation notifications |
| `relayNotifySuccesses` | `false` | Enable the cron success digest |
| `relaySuccessCron` | `""` | Quartz/Sling cron for the digest (6 or 7 fields, instance timezone). Empty means no schedule; the digest is only scheduled when this is set and valid |

There are no channel checkboxes: setting recipients or a valid webhook URL enables that transport,
and an empty value disables it. Email needs no webhook: it goes through the platform's Day CQ
Mail Service (`MessageGatewayService`, `MultiPartEmail` gateway), so the From address and SMTP
connection are that service's configuration. If the mail service is absent, email fails
independently and the other transports still deliver.

Webhook URLs are credentials: the path of a Slack hook *is* the secret. Put them in OSGi config as
a `$[secret:NAME]` placeholder rather than a literal; the URLs default to blank. A placeholder that
is not resolved at runtime counts as not configured, so configure the secret in your deployment
before enabling that transport.

## Success digest (optional)

To receive one grouped summary of newly succeeded jobs on a schedule, set both keys:

```json
{
  "relayNotifySuccesses": true,
  "relaySuccessCron": "0 0 8 * * ?"
}
```

Use a valid 6- or 7-field Quartz/Sling cron expression in the instance timezone. When
`relayEnabled` and `relayNotifySuccesses` are on without a valid cron, the digest is not scheduled
and readiness reports `FAIL` on `relaySuccessCron`.

<details>
<summary>How the digest cursor works</summary>

The success digest is a Sling JobManager scheduled job; an OSGi configuration change unschedules
and reschedules it. Each run:

1. Reads the cursor from `/var/aem-job-manager/notify/success-cursor`; the first run without a
   cursor looks back 24 hours.
2. Queries recent `SUCCEEDED` jobs with an adaptive limit (100 up to a 5,001-job probe), excludes
   the digest's own Sling job topic, the audit-retention job topic, and jobs on hidden topics or
   outside the configured `topicPrefixes`/`topicMappings` scope, filters those finished after the
   cursor and up to the query start, and builds one batch. If more than 5,000 jobs match after
   filtering, the newest 5,000 are reported, a warning logs that the oldest successes were omitted,
   and the cursor advances; use a more frequent cron to avoid hitting the ceiling. The 5,001-row
   probe is filled before filtering (with no WARN logged when out-of-scope platform jobs saturate
   it), so a very busy window can silently exhaust it and advance the cursor without reporting older
   in-scope successes.
3. Offers one `SUCCESS_DIGEST` notification to the relay. Empty runs also advance the cursor to
   the query start. The cursor advances when the relay accepts the batch (`QUEUED`), so a cap, queue
   or configuration refusal is retried on the next run. Failed HTTP or SMTP deliveries are audited
   and not retried.

The success-digest cursor is stored in JCR at `/var/aem-job-manager/notify/success-cursor` by the
write service user, so it is shared across the cluster and survives pod restarts. If the repository
read/write fails, `SuccessDigestJobExecutor` falls back to its per-JVM `memoryCursor` until the
repository is writable again. The Sling JobManager executes one job per scheduled firing; existing
schedules for the digest topic are replaced when the configuration changes.

</details>

## Troubleshooting

| Symptom | Cause | Where to look |
| --- | --- | --- |
| Slack is not configured even though a URL is set | Not HTTPS, non-public host, unresolved `$[secret:…]`, or empty/invalid URL | Author log (a warning on each notification attempt for a rejected URL; placeholders are silent) |
| Email fails with no messages sent | Day CQ Mail Service missing or misconfigured, SMTP TLS handshake exceeded `relayTimeoutMs` (3000 ms), or the 2-thread / 8-slot `emailExecutor` pool saturated (`RejectedExecutionException` / `RELAY_FAILED`) | The mail service's own configuration; the relay audits "The Day CQ Mail Service is not available" or the send/timeout failure |
| Operation and success notifications stop after 30 per rolling hour | The rolling cap is reached; operations and successes share one budget, failures have their own (`failureRemaining`) | `remaining` in the status row |
| No success digest arrives | `relayEnabled` or `relayNotifySuccesses` is false, the cron is missing or invalid (readiness `FAIL` when the digest is enabled), no new jobs succeeded, or the cursor did not advance because the batch was not queued | Status row and author log |
| Nothing arrives at all and status reports `enabled: false` | `relayEnabled` was turned off | OSGi configuration |

## Built-in limits

`ChatOpsRelay` (`core/…/relay/ChatOpsRelayImpl.java`) is the only outbound path. It is outbound
only: nothing reads a chat message, and there is no command vocabulary. The payload is built on the
request thread or scheduler tick, then delivered asynchronously by a single daemon worker for HTTP
webhooks (SMTP runs on a separate `emailExecutor` pool of 2 threads with a queue capacity of 8).

![Notification pipeline: failures, write operations and the scheduled success digest pass through ChatOpsRelay's capped, bounded queue to Slack, Teams and email](../diagrams/02-notifications.png)

*Editable source: [diagrams/02-notifications.drawio](../diagrams/02-notifications.drawio) — the PNG
and SVG beside it are exports generated by `docs/diagrams/build_diagrams.py`; edit the generator
rather than hand-editing the `.drawio` if you will re-run it.*

Key properties of this design:

| Property | Why |
| --- | --- |
| The write never waits for a transport | A dead Slack workspace must not fail a `stop` that already happened |
| Each transport is attempted independently | Slack answering 500 does not cancel the email |
| The payload is built on the request thread (or scheduler tick) | Delivery never touches request state or a `ResourceResolver` |
| Failure budget is separate from operation/success budget | A busy day of successful digests can never suppress a failure alert |

Fixed defaults in `JobManagerSettings`, deliberately not customer configuration:

| Setting | Value | Effect |
| --- | --- | --- |
| `relayMaxPerInterval` | 30 | Hard cap per rolling interval per budget (failures; operations and successes share one); excess is refused **and audited** |
| `relayIntervalSeconds` | 3600 | The rolling window for that cap |
| `relayQueueSize` | 100 | Bounded queue; a full queue drops the summary (audited) |
| `relayTimeoutMs` | 3000 | Connect and read timeout per HTTP call, and the `CompletableFuture.get(...)` wait bound for SMTP sends |

<details>
<summary>Internal details, status JSON, and validation rules</summary>

### Delivery outcomes

`ChatOpsRelay.Delivery.outcome()` is the stable answer for callers and tests:

| Outcome | When | Audited |
| --- | --- | --- |
| `QUEUED` | Accepted for asynchronous delivery | on delivery, per transport |
| `DISABLED` | `relayEnabled` is off | **no** |
| `FILTERED` | The event class switch (`relayNotifyFailures` / `relayNotifyOperations` / `relayNotifySuccesses`) is off | **no** |
| `NOT_CONFIGURED` | No enabled transport is configured for this event | yes (`RELAY_NOT_CONFIGURED`) |
| `CAP_REACHED` | The per-budget 30-per-hour cap is spent; nothing queued | yes (`RELAY_CAP_REACHED`) |
| `QUEUE_FULL` | The bounded queue rejected the summary | yes (`RELAY_QUEUE_FULL`) |
| `FAILED` | The summary could not be built | no (returns before enqueue; `lastError` is set on exceptions) |

Per-transport delivery writes `RELAY_SENT` or `RELAY_FAILED` with the action, category and
transport in the audit metadata.

### Alert delivery status

`/meta.relay` exposes the configured channels, event switches, counters and last delivery facts;
it uses boolean channel flags `slack`, `teams` and `email`, plus `emailDefault` as a boolean flag
marking email as the default channel an operator should configure first, and never includes
recipient addresses:

```json
{ "enabled": true, "slack": false, "teams": true,
  "email": true, "emailDefault": true,
  "notifyFailures": true, "notifyOperations": true, "notifySuccesses": false,
  "successCron": "0 0 8 * * ?", "successCronValid": true,
  "posted": 12, "refused": 0, "failed": 1,
  "sentSlack": 0, "sentTeams": 11, "sentEmail": 12,
  "queued": 0, "cap": 30, "remaining": 18, "failureRemaining": 29,
  "lastOutcome": "SENT", "lastError": null, "lastErrorAt": null }
```

`posted` counts accepted notification summaries, while `sent*` counts successful per-transport
deliveries, so the `sent*` values can add up to more than `posted`.

**No URL is ever echoed**, not even elided: the path carries the token.

### Validation rules

- Only **HTTPS** URLs to public hosts are delivered; loopback, private, link-local and otherwise
  non-public hosts are rejected. Webhook calls open direct raw `Socket`/`SSLSocket` connections to
  the pinned public IP (preventing DNS-rebinding TOCTOU) and **bypass JVM HTTP proxy settings**
  (`http.proxyHost`/`https.proxyHost`), so direct outbound egress is required. The transport tests
  use a test-only hook that permits loopback HTTP (`http://127.0.0.1`, `http://localhost`);
  production configuration has no such switch.
- A value that still looks like an unresolved placeholder (`$[…`) counts as **not configured**.
- An invalid URL logs a warning on each notification attempt and disables that transport; `status()`
  probes log only at DEBUG. Embedded credentials (`user:pass@host`) are rejected and HTTP redirects
  are not followed.
- Setting recipients or a valid webhook URL enables that transport; an empty value disables it. An
  empty recipient list is not an error — it just leaves email off.
- `relaySuccessCron` must be non-blank and a valid 6 or 7 field cron for the digest to be scheduled.
  When `relayEnabled` and `relayNotifySuccesses` are on, a blank or invalid value fails closed and
  readiness reports `FAIL` on `relaySuccessCron`.

</details>

## Related pages

- [Configuration — Outbound notifications](../getting-started/configuration.md#outbound-notifications)
- [Audit trail](../security/audit-trail.md)
- [Operations — Logs](operations.md#logs)

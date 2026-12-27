---
title: "Configuration"
description: "Every AEM Job Manager OSGi key, its shipped default, and when to change it."
category: "Start here"
order: 2
landing:
  - group: safety
    order: 1
    title: "Read-only by default"
    blurb: "Writes stay off until you deliberately allow them or open a per-user break-glass window."
---
# Configuration

Every key the **AEM Job Manager** OSGi configuration accepts, its shipped default, and when to change
it. The configuration PID is `io.github.rohithv16.aem.jobmanager.config.JobManagerConfig` (a single
configuration, not a factory one).

Configure it in **Web Console → OSGi → Configuration**, through the Cloud Manager config pipeline,
or by adding `io.github.rohithv16.aem.jobmanager.config.JobManagerConfig.cfg.json` under
`ui.config/src/main/content/jcr_root/apps/aem-job-manager/osgiconfig/config.author/`. The repository
ships no `JobManagerConfig` PID file, so every key starts at the annotation default below.

## Minimal setup

Set at least `viewerGroups` and `topicPrefixes` for a usable non-admin console:

```json
{
  "viewerGroups": ["acme-jobs-viewers"],
  "topicPrefixes": ["com/acme/"]
}
```

Without `viewerGroups`, the `admin` user and members of configured `operatorGroups` or
`adminGroups` can still read data; when all three role lists are empty, only `admin` can read. See
[Groups](#groups-start-here) and [Scope and topics](#scope-and-topics) below.

> The package ships no console groups or user-facing principals (repoinit creates only its internal
> service users). Roles come only from the group lists below; the console shell is readable by
> everyone, the API is not. See [access-control.md](../security/access-control.md) for the full model.

## Groups (start here)

| Key | Type | Default | What it grants / when to change |
| --- | --- | --- | --- |
| `viewerGroups` | `String[]` | `[]` | Grants the read-only Viewer role (console access, job listing and job details). Operator and administrator groups also grant read access, so leaving this empty does not block them. |
| `operatorGroups` | `String[]` | `[]` | Viewer access plus stop, retry and requeue. |
| `adminGroups` | `String[]` | `[]` | Operator access plus remove history, read/export audit, manage shared views and open/close break-glass elevation. |
| `topicOperatorGroups` | `String[]` | `[]` | Scopes non-admin roles by topic prefix: one entry per prefix, `prefix\|group1,group2`. Once at least one non-blank entry is configured, operators may act only on matching topics, and reads (lists, details, exports) are scoped to the caller's prefixes for non-admins. Administrators are unrestricted. Empty keeps global behavior. |

Readiness behavior for groups:
- All three role lists empty → `FAIL` on author (`SKIP` on publish).
- `viewerGroups` empty while `operatorGroups` or `adminGroups` is configured → `WARN` naming `viewerGroups`.
- Configured group missing in AEM → `FAIL`.
- Malformed `topicOperatorGroups` entry → ignored at runtime and reported as `FAIL`; if no valid rule remains (all malformed, or none match the caller), every non-admin topic is denied.

Group names are whatever your organization already uses; membership is resolved recursively.
Platform `administrators` membership does not grant a console role.

```json
{
  "viewerGroups": ["acme-jobs-viewers"],
  "operatorGroups": ["acme-jobs-operators"],
  "adminGroups": ["acme-jobs-admins"]
}
```

## Scope and topics

| Key | Type | Default | What it does / when to change |
| --- | --- | --- | --- |
| `topicPrefixes` | `String[]` | `[]` | Topics starting with a prefix are application jobs (`scope=custom`). Empty means no rows when no `topicMappings` populate the scope (and the application scope says why: `NO_TOPICS_CONFIGURED`); mappings alone still populate `scope=custom`. `scope=all` scans platform topics too (still subject to `hiddenTopics` and topic scope). **Set this to your namespace.** |
| `topicMappings` | `String[]` | `[]` | Per-topic entries (`topic\|Label`); use when a prefix is too broad or you want a friendly label. Malformed entries (more than one `\|`, or a blank topic part such as `\|Label`) are ignored at runtime with an activation WARN and reported as a readiness `topicMappings` WARN naming the raw entry and the `topic\|Label` fix hint; fully blank entries are ignored silently and hidden topics stay excluded. |
| `hiddenTopics` | `String[]` | `[]` | Topics that are never listed or operable, even when discovered. |
| `enableDynamicDiscovery` | `Boolean` | `true` | Adds registered `JobConsumer`/`JobExecutor` topics that match `topicPrefixes` to the catalog. Turn off to keep only explicitly configured `topicMappings`. |

When the PID does not set `topicPrefixes`, activation logs a WARN and the readiness doctor names the
key. A missing `allowOotbOperations` logs INFO and keeps the `false` default.

## Safety and write policy

| Key | Type | Default | What it does / when to change |
| --- | --- | --- | --- |
| `readOnlyMode` | `Boolean` | `true` | Disables every write action regardless of role. Leave on except during an approved change window; administrators can still open a time-boxed, per-user break-glass window. Turn back on for change freezes (no restart needed); for a hard freeze, also revoke live grants and follow the freeze procedure in [operations.md](../operations/operations.md) (the built-in `admin` user is always an administrator and can still open a window while `readOnlyMode` is true). |
| `elevationTicketPattern` | `String` | `""` | Optional regex an elevation ticket must match (for example `^(INC\|CHG)-[0-9]+$`). Empty disables the check. An invalid regex fails closed. |
| `allowOotbOperations` | `Boolean` | `false` | When false, stop/retry/remove/requeue are restricted to custom topics (`topicPrefixes` or `topicMappings`). Set true only if support explicitly owns Adobe platform jobs. |
| `allowRerun` | `Boolean` | `false` | When false, requeueing a `SUCCEEDED` job is refused with `RERUN_NOT_ALLOWED`. |

Elevation grants are per user, bounded (5 minutes minimum, 120-minute ceiling in this build) and
audited. Grant and revoke are recorded; lapsed and revoked records are refused on read and cleared by
the nightly retention task, which writes one `EXPIRED` row per lapsed holder. The grant id is stamped
on every write made while it is live. See
[break-glass-elevation.md](../security/break-glass-elevation.md).

## Environment identity

| Key | Type | Default | What it does / when to change |
| --- | --- | --- | --- |
| `environmentLabel` | `String` | `""` | Human-readable label (for example `Production EU`) shown in `/meta`, `/health`, every audit row and the audit/job CSV header. Supports the AEM `$[env:NAME]` placeholder. Set per environment via the config pipeline. |

A literal `$[env:…]` still present at runtime is reported: one WARN at activation,
`environment.unresolved=true` in `/meta` and `/health`, a banner on About, and a readiness FAIL. The
literal placeholder is not used as a console display name, audit row label, CSV cell or download
file name.

## Audit, retention and credential handling

| Key | Type | Default | What it does / when to change |
| --- | --- | --- | --- |
| `auditRetentionDays` | `Integer` | `90` | Nightly retention deletes audit day buckets older than this. Clamped to 7–3650 days. |
| `auditRetentionCron` | `String` | `0 30 3 * * ?` | Quartz/Sling cron for the nightly retention job (audit purge, request cleanup, elevation expiry, quarantine eviction). Default 03:30 daily in the instance timezone. Invalid or blank values fail closed (nothing scheduled) and readiness reports FAIL. |
| `auditReadOperations` | `Boolean` | `false` | Records a `LIST`/`VIEW` audit event for every successful job-list and job-detail JSON read (not CSV exports or other reads). Leave off unless you need read auditing: with many operators those rows bury the writes, and at the 5 s active-job polling interval a single open tab generates ~720+ synchronous JCR audit commits per hour. |
| `auditSinks` | `String[]` | `["jcr"]` | Audit sinks: `jcr` (durable store) and `logger` (one NDJSON line per record on `io.github.rohithv16.aem.jobmanager.audit.sink`, for SIEM forwarding). Omitting `jcr` leaves no durable store; sink-only writes are accepted only while at least one configured sink acknowledges. Set `["jcr","logger"]` to forward to your log platform. Readiness FAILs when no configured sink could accept a record, WARNs on unregistered ids and on sink-only setups. |
| `redactPropertyPatterns` | `String[]` | `["*token*","*secret*","*password*","*passwd*","*auth*token*","*authorization*","*credential*","*apikey*","*api_key*","*private*"]` | Case-insensitive whole-name globs (`*` only) matched against top-level property names **and recursively against nested map keys**; matching values are replaced with `[REDACTED]` before values are formatted for job detail/JSON, trigger templates and quarantine captures (CSV exports do not carry a properties map). Setting this key **replaces** the list; the built-in credential floor always applies and cannot be disabled. |
| `quarantineRetentionDays` | `Integer` | `14` | Captured terminal failures older than this are evicted (oldest first). Minimum 1; effective values are clamped to 1–3650 days and shown in diagnostics. Eviction runs after capture batches and in the nightly `AuditRetentionJobExecutor` sweep, so TTL is enforced even on quiet instances. |

Quarantine (`/var/aem-job-manager/quarantine`), action/trigger idempotency records
(`/var/aem-job-manager/requests`) and quarantine redrive idempotency records
(`/var/aem-job-manager/redrive-requests`) use fixed JCR paths created and granted to the write
service user by the shipped repoinit; they are not OSGi settings.

The audit store and the NDJSON sink are covered in [audit-trail.md](../security/audit-trail.md).
Retention and the nightly task are in [operations.md](../operations/operations.md).

## Impersonation

There is no OSGi key. A request carrying the `sling.sudo` cookie (or an `x-ims-impersonator` header
naming a different principal) is treated as an impersonated session and is always read-only: reads
succeed, writes answer `403 IMPERSONATED_WRITE_BLOCKED`. Impersonation is always recorded: when the
header names the impersonator, audit rows carry `authenticatedAs`, `effectiveUser` and `user`
`<impersonator> as <effectiveUser>`; when only `sling.sudo` is set, metadata marks
`impersonating: "true"` while `authenticatedAs` equals `effectiveUser`.

## Outbound notifications

| Key | Type | Default | What it does / when to change |
| --- | --- | --- | --- |
| `relayEnabled` | `Boolean` | `true` | Master switch for outbound notifications. No emails or webhooks are sent until `relayEmailRecipients` or a webhook URL is configured. |
| `relayEmailRecipients` | `String[]` | `[]` | **Email is the default channel.** Any non-empty list enables email through the platform Day CQ Mail Service. |
| `relaySlackWebhookUrl` | `String` | `""` | Slack incoming-webhook URL; a valid, public HTTPS URL enables Slack. Supports `$[secret:NAME]` — never commit the URL. |
| `relayTeamsWebhookUrl` | `String` | `""` | Teams Workflows (Power Automate) URL; a valid, public HTTPS URL enables Teams. Supports `$[secret:NAME]`. |
| `environmentAuthorDomain` | `String` | `""` | Author domain/origin (e.g. `https://author-p12345.adobeaemcloud.com`) or full console URL used in the notification "Open:" line. When only a bare origin is set, `/apps/aem-job-manager/content/dashboard.html` is appended automatically; full URLs with a path are used verbatim. When notifications are enabled and this is empty the link is omitted and readiness reports a `WARN` (readiness only checks blankness, not URL validity). |
| `relayNotifyFailures` | `Boolean` | `true` | Immediate failure notifications: background job failures (from quarantine capture) and failed action batches. Failure emails attach a redacted `.txt` log (up to 256 KB); Slack, Teams and the email body also include a fixed 10-line redacted excerpt. |
| `relayNotifyOperations` | `Boolean` | `true` | Immediate write-operation notifications (actions, job trigger, elevation grant/revoke, redrive, redact) including user id, role, state and job details. |
| `relayNotifySuccesses` | `Boolean` | `false` | Enables the batched cron digest of newly succeeded jobs. |
| `relaySuccessCron` | `String` | `""` | Quartz/Sling 6 or 7 field cron for the success digest (instance timezone). Empty means the digest is not scheduled; it is only scheduled when `relayEnabled` and `relayNotifySuccesses` are on and this cron is present and valid. With the digest enabled, a blank or invalid expression fails closed and readiness reports `FAIL`. |

There are no channel checkboxes: a transport is configured by setting its recipients/webhook URL,
and empty configuration disables it. Webhook URLs must be HTTPS to a public host (loopback, private
and link-local hosts are rejected); an unresolved placeholder counts as not configured. Caps,
outcomes and failure modes: [notifications.md](../operations/notifications.md).

## Tuning and storage limits

| Key | Type | Default | What it does / when to change |
| --- | --- | --- | --- |
| `maxQueryLimit` | `Integer` | `1000` | Upper bound for one Sling query **per topic and per Sling job state** (so `scope=all` multiplies across states/topics). Clamped to 1–10,000. |
| `maxExportRows` | `Integer` | `5000` | Upper bound for the job-list and audit CSV exports. The job CSV reports `X-Jobs-Returned`/`X-Jobs-Available` and `X-Jobs-Truncated` (`true` for scan-window or row-cap truncation); the audit CSV sets `X-Audit-Truncated`. Clamped to 1–100,000. |
| `quarantineMaxMegabytes` | `Integer` | `64` | Quarantine store size ceiling in megabytes; oldest records are evicted first by capture-time cleanup and the nightly `AuditRetentionJobExecutor` sweep. Minimum 1; effective values are clamped to 1–1024 MB and shown in diagnostics with current usage. |
| `queueWaitSloMs` | `Long` | `300000` | created→started wait target per queue for the board, About, CSV and console health. Clamped to 1,000 ms–1 day; tune for long batch queues or stricter latency. |
| `queueBoardStaleAfterSeconds` | `Integer` | `180` | How long a sampled queue board is reused before a fresh sample. Clamped to 30 s–1 day; lower it for faster stall detection. |

## Fixed defaults (not OSGi settings)

These values live in `JobManagerSettings` in the bundle (the inline chat log excerpt constant lives
in `ChatOpsRelayImpl`). Changing them requires a code change; they are deliberately not customer
configuration in this build.

| Setting | Value | Meaning |
| --- | --- | --- |
| `defaultLimit` / `maxLimit` | `100` / `500` | Page size bounds |
| `queryCacheSeconds` | `3` | In-bundle list-query memoization |
| `requestRetentionHours` | `24` | Idempotency record TTL, swept by the nightly retention task |
| `maxElevationMinutes` | `120` | Elevation ceiling |
| `requireReason` / `minReasonLength` | `true` / `3` | Every write needs a reason |
| `allowStop` / `allowRetry` / `allowRemove` / `allowRequeue` | `true` | Per-action switches (role and write-mode still apply) |
| `auditExports` | `true` | CSV exports (`list.csv`, `audit.csv`, `queue.csv`) are audited as `EXPORT` |
| `auditSinkTimeoutMs` | `2000` | Per-sink delivery budget |
| `relayMaxPerInterval` / `relayIntervalSeconds` | `30` / `3600` | Notification cap (30/hr for failures; separate 30/hr cap shared by operations and success digests) |
| `relayQueueSize` / `relayTimeoutMs` | `100` / `3000` | Notification queue and HTTP timeout |
| `impersonatorHeader` | `"x-ims-impersonator"` | Request header carrying the impersonator identity |
| Chat inline log excerpt | `10` | Fixed redacted excerpt length in Slack/Teams failure messages and email body |
| `topologyOverride` | `""` | Reserved/unwired diagnostic override; hard-coded empty in this build and not configurable |

## Related

- [install.md](./install.md) — install and first-run checklist
- [access-control.md](../security/access-control.md) — roles, groups, impersonation
- [topic-scoped-permissions.md](../security/topic-scoped-permissions.md) — topic prefixes and scope
- [break-glass-elevation.md](../security/break-glass-elevation.md) — per-user write windows
- [audit-trail.md](../security/audit-trail.md) — audit store, sinks and retention
- [property-redaction.md](../security/property-redaction.md) — property redaction rules and limits
- [notifications.md](../operations/notifications.md) — outbound transports
- [operations.md](../operations/operations.md) — logs, health, freeze procedure

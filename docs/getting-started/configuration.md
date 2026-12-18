# Configuration

Every key the **AEM Job Manager** OSGi configuration accepts, its shipped default, and when to change
it. The configuration PID is `io.github.rohithv16.aem.jobmanager.config.JobManagerConfig` (a single
configuration, not a factory one).

Edit it in
`ui.config/src/main/content/jcr_root/apps/aem-job-manager/osgiconfig/config.author/io.github.rohithv16.aem.jobmanager.config.JobManagerConfig.cfg.json`,
through the Cloud Manager config pipeline, or in **Web Console → OSGi → Configuration**. The shipped
`config.author` file sets two keys — `topicPrefixes: ["com/rohithaem/"]` and
`blockWritesWhileImpersonating: true`; everything else falls back to the component default below.
Replace `com/rohithaem/` with your own application namespace.

> The package creates **no groups** and ships **no principals**. Roles come only from the group lists
> below; the console shell is readable by everyone, the API is not. See
> [access-control.md](../security/access-control.md) for the full model.

## Groups (start here)

| Key | Default | What it grants / when to change |
| --- | --- | --- |
| `viewerGroups` | `[]` | Opens the console, lists jobs, reads details. **Required to read anything.** While empty, only the `admin` user and members of configured `adminGroups` can read; everyone else gets `403 FORBIDDEN`, and the readiness doctor FAILs naming this key. |
| `operatorGroups` | `[]` | Adds stop, retry and requeue. |
| `adminGroups` | `[]` | Adds remove history, read/export/purge audit, manage shared views, open/close break-glass elevation. |
| `topicOperatorGroups` | `[]` | Scopes operators by topic prefix: one entry per prefix, `prefix\|group1,group2`. When at least one entry parses, operators may act only on matching topics and lists/exports are scoped to the caller's prefixes. Administrators are unrestricted. Empty keeps global behaviour. A malformed entry is ignored; a typo fails closed (the operator sees nothing). |

Group names are whatever your organisation already uses; membership is resolved recursively.
Platform `administrators` membership does not grant a console role.

```json
{
  "viewerGroups": ["acme-jobs-viewers"],
  "operatorGroups": ["acme-jobs-operators"],
  "adminGroups": ["acme-jobs-admins"]
}
```

## Scope and topics

| Key | Default | What it does / when to change |
| --- | --- | --- |
| `topicPrefixes` | `[]` (annotation); shipped `config.author` sets `["com/rohithaem/"]` | Topics starting with a prefix are application jobs (`scope=custom`). Empty means the application scope returns no rows and says why (`NO_TOPICS_CONFIGURED`) instead of listing every platform topic; `scope=all` still lists everything. **Set this to your namespace.** |
| `topicMappings` | `[]` | Per-topic overrides: `topic\|Label\|vendorId` (vendorId optional). Use when a prefix is too broad or you want a friendly label. |
| `hiddenTopics` | `[]` | Topics that are never listed or operable, even when discovered. |
| `enableDynamicDiscovery` | `true` | Adds topics from registered `JobConsumer`/`JobExecutor` services to the catalog. Turn off to show only configured/discovered-by-classpath topics. |

An upgrade whose PID does not set `topicPrefixes` logs a WARN and the readiness doctor names the key;
the same applies to `allowOotbOperations`.

## Safety and write policy

| Key | Default | What it does / when to change |
| --- | --- | --- |
| `readOnlyMode` | `true` | Disables every write action regardless of role. Leave on except during an approved change window; prefer per-user elevation. Turn back on for change freezes (no restart needed). |
| `allowElevation` | `true` | Whether an administrator can open a time-boxed break-glass write window while `readOnlyMode` is on. `false` makes read-only a hard lock (`403 ELEVATION_DISABLED`). |
| `elevationTicketPattern` | `""` | Optional regex an elevation ticket must match (for example `^(INC\|CHG)-[0-9]+$`). Empty disables the check. An invalid regex fails closed. |
| `allowOotbOperations` | `false` | When false, stop/retry/remove/requeue are restricted to custom topics (`topicPrefixes` or `topicMappings`). Set true only if support explicitly owns Adobe platform jobs. |
| `allowRerun` | `false` | When false, requeueing a `SUCCEEDED` job is refused with `RERUN_NOT_ALLOWED`. |

Elevation grants are per user, bounded (5 minutes minimum, 120-minute ceiling in this build) and
audited. Grant, revoke and expiry are recorded; the grant id is stamped on every write made while it
is live. See [access-control.md](../security/access-control.md#break-glass-elevation).

## Environment identity

| Key | Default | What it does / when to change |
| --- | --- | --- |
| `environmentId` | `""` | Stable id shown in `/meta`, every audit row and the audit CSV header. Supports the AEM `$[env:NAME]` placeholder. Set per environment via the config pipeline. |
| `regionId` | `""` | Region or data-centre id shown next to the environment id. |
| `environmentLabel` | `""` | Human-readable label; falls back to `environmentId`. |

A literal `$[env:…]` still present at runtime is reported: one WARN at activation,
`environment.unresolved=true` in `/meta` and `/health`, a banner on About, and a readiness FAIL. It is
never printed as a name and never used as a download file name.

## Audit, retention and credential handling

| Key | Default | What it does / when to change |
| --- | --- | --- |
| `auditRetentionDays` | `90` | Nightly retention deletes audit day buckets older than this. Minimum 7; lower values are clamped to 7. |
| `auditReadOperations` | `false` | Records a `LIST`/`VIEW` audit event for every successful read. Leave off: successful reads appear in `metrics.prom` without one JCR write per view. |
| `auditSinks` | `["jcr"]` | Audit sinks: `jcr` (durable store, gates writes by default) and `logger` (one NDJSON line per record on `io.github.rohithv16.aem.jobmanager.audit.sink`, for SIEM forwarding). Set `["jcr","logger"]` to forward to your log platform. |
| `redactPropertyPatterns` | `["*token*","*secret*","*password*","*passwd*","*auth*token*","*authorization*","*credential*","*apikey*","*api_key*","*private*"]` | Case-insensitive globs (`*` only) matched against top-level property names; matching values are replaced with `[REDACTED]` in detail, JSON and CSV exports, and in quarantine captures. Setting the key **replaces** the list; the built-in credential floor always applies and cannot be switched off. |
| `quarantineRetentionDays` | `14` | Captured terminal failures older than this are evicted (oldest first). Minimum 1. |
| `quarantinePath` | `/var/aem-job-manager/quarantine` | Absolute JCR store path for quarantine. Needs matching repoinit ACEs for the write service user if moved. |
| `idempotencyPath` | `/var/aem-job-manager/requests` | Absolute JCR store path for action idempotency records. Needs matching repoinit ACEs if moved. |

The audit store and the NDJSON sink are covered in [audit-trail.md](../security/audit-trail.md).
Retention and the nightly task are in [operations.md](../operations/operations.md).

## IMS and impersonation

| Key | Default | What it does / when to change |
| --- | --- | --- |
| `allowedImsOrg` | `""` | When set, a request whose `x-ims-org` claim does not match answers `403 IMS_ORG_DENIED`; a missing claim answers `403 IMS_CLAIM_MISSING`. Empty (shipped) means not enforced. Only enable behind an edge that strips client-supplied `x-ims-*` headers. |
| `allowedEmailDomains` | `[]` | Optional allowlist of `x-ims-email` domains (for example `acme.com`). |
| `blockWritesWhileImpersonating` | `false` (annotation); shipped `config.author` sets `true` | When true, an impersonated session may read but no write runs. Impersonation is always recorded: audit rows carry `authenticatedAs`, `effectiveUser` and `actor` `<impersonator> as <effectiveUser>`. |

## Outbound notifications

| Key | Default | What it does / when to change |
| --- | --- | --- |
| `relayEnabled` | `true` | Master switch for outbound notifications. |
| `relayEmailRecipients` | `[]` | **The default channel.** Any non-empty list sends email through the platform Day CQ Mail Service. |
| `relaySlackWebhookUrl` | `""` | Slack incoming-webhook URL; empty disables Slack. Supports `$[secret:NAME]` — never commit the URL. |
| `relayTeamsWebhookUrl` | `""` | Teams Workflows (Power Automate) URL; empty disables Teams. Supports `$[secret:NAME]`. |
| `relayConsoleUrl` | `""` | Absolute console URL used in the notification "Open:" line; derived from the request when empty (readiness WARNs while blank). |
| `relayEmailEnabled` | `true` | Checkbox: send email when recipients and the Day CQ Mail Service are available. |
| `relaySlackEnabled` | `true` | Checkbox: send Slack when a valid Slack webhook URL is configured. |
| `relayTeamsEnabled` | `true` | Checkbox: send Teams when a valid Teams webhook URL is configured. |
| `relayNotifyFailures` | `true` | Immediate failure notifications: background job failures (from quarantine capture) and failed action batches. Failure emails attach a redacted `.txt` log to **every** recipient. |
| `relayNotifyOperations` | `true` | Immediate write-operation notifications (actions, schedule cancel, elevation, redrive, redact, audit purge) including actor user id, role, state and job details. |
| `relayNotifySuccesses` | `false` | Enables the batched cron digest of newly succeeded jobs. |
| `relaySuccessCron` | `""` | Quartz/Sling 6 or 7 field cron for the success digest (instance timezone). Empty means the digest is not scheduled; it is only scheduled when both `relayNotifySuccesses` is on and this cron is present and valid. Invalid expressions fail closed and readiness reports `FAIL`. |
| `relayEmailAttachLogs` | `true` | Attach the redacted `.txt` stack/log/properties file to failure emails. |
| `relayChatInlineLogLines` | `10` | Redacted log excerpt lines included inline in Slack/Teams failure messages; webhooks cannot upload files. `0` disables. |

Only HTTPS URLs are delivered (localhost HTTP is accepted for local testing); an unresolved
placeholder counts as not configured. Caps, outcomes and failure modes:
[notifications.md](../operations/notifications.md).

## Fixed defaults (not OSGi settings)

These values live in `JobManagerSettings` in the bundle. Changing them requires a code change; they
are deliberately not customer configuration in this build.

| Setting | Value | Meaning |
| --- | --- | --- |
| `defaultLimit` / `maxLimit` / `maxQueryLimit` | `100` / `500` / `1000` | Page size and query bounds |
| `queryCacheSeconds` | `3` | In-bundle list-query memoisation |
| `maxExportRows` | `5000` | Audit/list export cap (`X-Audit-Truncated` when hit) |
| `queueWaitSloMs` / `queueBoardStaleAfterSeconds` | `300000` / `180` | Queue wait SLO and sampler staleness |
| `scheduleHorizonDays` | `30` | Scheduled-job lookahead |
| `requestRetentionHours` | `24` | Idempotency record TTL |
| `quarantineMaxMegabytes` | `64` | Quarantine store ceiling |
| `maxElevationMinutes` | `120` | Elevation ceiling |
| `requireReason` / `minReasonLength` | `true` / `3` | Every write needs a reason |
| `allowStop` / `allowRetry` / `allowRemove` / `allowRequeue` / `allowSchedule` | `true` | Per-action switches (role and write-mode still apply) |
| `auditExports` | `true` | CSV/JSON exports are audited |
| `metricsEnabled` / `metricsIntervalSeconds` / `metricsRetentionHours` | `true` / `60` / `168` | Metrics sampler |
| `auditSinkTimeoutMs` | `2000` | Per-sink delivery budget |
| `relayMaxPerInterval` / `relayIntervalSeconds` | `30` / `3600` | Notification cap |
| `relayQueueSize` / `relayTimeoutMs` | `100` / `3000` | Notification queue and HTTP timeout |
| `allowImsBypass` | `false` | No bypass switch |
| `managedGroups` | `false` | Legacy field kept only so an old PID deserializes; it changes nothing |
| `topologyOverride` | `""` | Diagnostics only; not an OSGi key |
| `vendorEnabled`, `vendorId`, `vendorName`, `vendorTopicPatterns`, `vendorOwner`, `vendorContact`, `vendorSlaMinutes` | disabled / empty / `0` | No OSGi keys exist for these in this build; vendor mapping is inactive |

## Related

- [install.md](./install.md) — install and first-run checklist
- [access-control.md](../security/access-control.md) — roles, topic scope, elevation
- [audit-trail.md](../security/audit-trail.md) — audit store, sinks, retention, redaction
- [notifications.md](../operations/notifications.md) — outbound transports
- [operations.md](../operations/operations.md) — logs, metrics, health, freeze procedure

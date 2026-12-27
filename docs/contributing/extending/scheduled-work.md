---
title: "Add scheduled work"
description: "Choose a Sling JobManager scheduled job or a repository change listener, and keep it idempotent."
category: "Contributing"
order: 7
---
# Add scheduled work

Pick the mechanism from the trigger: cluster-wide cron expressions and configuration-driven scheduled
jobs use Sling JobManager scheduled jobs, and repository state changes use a
`ResourceChangeListener`. Repository writes stay idempotent because there is no leader election. The
shipped schedulers do not use the raw `Scheduler`/`Runnable` API; keep repo-owned scheduled work on
the Sling JobManager pattern.

## Shipped scheduled work

Shipped scheduled work is deliberately small: `AuditRetentionScheduler` + `AuditRetentionJobExecutor` (the
nightly retention job on `auditRetentionCron`, default `0 30 3 * * ?`) and the opt-in `SuccessDigestScheduler` +
`SuccessDigestJobExecutor` (a Sling JobManager scheduled job created only when configured). The
shipped configuration creates zero successful-digest schedules. Do not add a metrics sampler or
heartbeat task; queue health samples on demand.

## Scheduled jobs through Sling JobManager

### Lifecycle and scheduling

- A dedicated scheduler component reacts to `@Activate` (and `@Modified` when its schedule is
  configuration-driven), creating or replacing the scheduled job with
  `jobManager.createJob(topic).schedule().cron(cron).add()`. Clear stale schedules through
  `jobManager.getScheduledJobs(topic, ...)` before adding a replacement. On `@Deactivate`,
  `SuccessDigestScheduler` clears the schedule when the digest is disabled or its cron is invalid;
  `AuditRetentionScheduler` always leaves the cluster-wide schedule in place (it replaces or clears
  it on `@Activate`/`@Modified`).
- `AuditRetentionScheduler` schedules the nightly cron from `auditRetentionCron` (default
  `0 30 3 * * ?`, instance timezone) and reschedules on configuration change; an invalid or blank
  expression fails closed (no schedule) and readiness reports `FAIL`. The success digest's shipped
  default creates no schedule: only schedule when `relayEnabled` and `relayNotifySuccesses` are both
  on, the cron is non-blank, and it is a valid 6- or 7-field expression. When the digest is enabled,
  a blank or invalid expression fails closed and readiness reports `FAIL` on `relaySuccessCron`.

### Execution and idempotency

- A separate handler on the same topic runs one pass; it never schedules or reschedules itself.
  Both `AuditRetentionJobExecutor` and `SuccessDigestJobExecutor` implement `JobExecutor` and run
  one pass. Repo-owned topics are routed to the dedicated `AEM Job Manager` `ORDERED` queue by
  `ui.config/src/main/content/jcr_root/apps/aem-job-manager/osgiconfig/config/org.apache.sling.event.jobs.QueueConfiguration~aem-job-manager.cfg.json`
  (single segment under `io/github/rohithv16/aem/jobmanager/`). Because that queue is `ORDERED`,
  a slow or stalled sweep blocks unrelated scheduled jobs behind it — bound each pass's runtime
  against its cron interval, or give heavy new sweeps their own queue configuration. Topics must use slash-separated
  `[A-Za-z0-9_-]` segments — enforced by `ArchitectureRulesTest.job_topics_are_legal_event_topics`.
  Quartz/Sling cron expressions require 6 or 7 fields with `?` in exactly one of day-of-month or
  day-of-week.
- Programmatic components: `@Activate` must never throw; catch `RuntimeException` around scheduling
  and unscheduling operations and log so a scheduler problem cannot take the bundle down.
  `AuditRetentionScheduler` keeps its cluster-wide schedule across `@Deactivate` so a rolling restart
  cannot remove it; `SuccessDigestScheduler` clears its schedule when configuration disables or
  invalidates the digest.
- There is no leader election. The Sling JobManager scheduled job is cluster-wide, so one scheduled
  job is dispatched; correctness still comes from making the write idempotent in the **service**, not
  from a lock in the task. `AuditService.purge(int)` deletes whole day buckets and reports
  per-bucket failures; `AuditRetentionJobExecutor` also calls `ActionRequestStore.purgeOlderThan`,
  `ElevationService.lapsed()` / `clearLapsed(state)` / `clearRevoked()` and `QuarantineService.evict()`
  in isolated sweeps (`clearLapsed(state)` only after its `EXPIRED` audit row is stored;
  `clearRevoked()` removes revoked records without an expiry row); `QuarantineService.capture()` names
  the record after the job id, so concurrent pods write one record (and a duplicate create is treated
  as already captured).
- The task reads settings from `JobManagerSettings` at run time; it does **not** get its own
  `@ObjectClassDefinition`. The scheduler/consumer split keeps the logic constructible in a unit
  test without OSGi.

## Change listeners

When the trigger is repository state rather than a period (`QuarantineJobChangeListener`), implement
`ResourceChangeListener` and declare the `ResourceChangeListener.PATHS` (`resource.paths`) and
`ResourceChangeListener.CHANGES` (`resource.change.types`) properties, e.g.
`resource.paths=/var/eventing/jobs/cancelled` and `resource.change.types=ADDED`. Keep the observation
callback to parsing and a bounded queue; do the repository work on a daemon worker started in
`@Activate` and stopped in `@Deactivate`. If the listener can miss changes (bundle stopped, queue
overflow, unresolved job, unexpected exception), run a one-shot reconciliation sweep at activation
and on the missed event instead of adding a timer. Bound the sweep (the listener's is capped per
failure state because `JobManager.findJobs` has no offset query) and check the `@Deactivate`
cancellation flag between queue items and before the sweep/eviction.

## Uninstall cleanup

The audit-retention schedule survives deactivation, and the success-digest schedule survives while
the digest stays enabled and valid; both are deliberately left in place so a rolling restart cannot
remove them. That means uninstalling the package does not clear them:
`io/github/rohithv16/aem/jobmanager/audit-retention` and
`io/github/rohithv16/aem/jobmanager/success-digest` can remain as `event.job.topic` values under
`/var/eventing/scheduled-jobs` with no `JobExecutor` left to consume them. On uninstall, after the
package is removed, list and remove only those topics with `scripts/cleanup-scheduled-jobs.sh` (note: this script speaks plain HTTP only, so avoid sending
`.netrc` credentials over cleartext links to non-localhost targets; dry-run by default; `--delete`
asks for confirmation, or `--delete --yes` for automation), or remove
the matching nodes manually through CRX/DE after checking `event.job.topic`. Re-run the dry-run list
to confirm both are absent. When adding a new persistent scheduled job topic, add it to both
`target_topics` sets in `scripts/cleanup-scheduled-jobs.sh`. Never do this during a rolling restart,
and leave the schedulers' deactivation behavior unchanged.

---
title: "Add scheduled work"
description: "Choose a Sling JobManager scheduled job or a repository change listener, and keep it idempotent."
category: "Contributing"
order: 7
---
# Add scheduled work

Pick the mechanism from the trigger: cluster-wide cron expressions and configuration-driven scheduled
jobs use Sling JobManager scheduled jobs, and repository state changes use a
`ResourceChangeListener`. Database writes stay idempotent because there is no leader election.

Shipped scheduled work is deliberately small: `AuditRetentionScheduler` + `AuditRetentionJobExecutor` (the
nightly retention job on `auditRetentionCron`, default `0 30 3 * * ?`) and the opt-in `SuccessDigestScheduler` +
`SuccessDigestJobExecutor` (a Sling JobManager scheduled job created only when configured). The
shipped configuration creates zero successful-digest schedules. Do not add a metrics sampler or
heartbeat task; queue health samples on demand.

**Scheduled job through Sling JobManager** (`AuditRetentionScheduler` / `SuccessDigestScheduler`):

- A dedicated scheduler component (never `Runnable`) reacts to `@Activate` (and `@Modified` when
  its schedule is configuration-driven), creating or replacing the scheduled job with
  `jobManager.createJob(topic).schedule().cron(cron).add()`. Clear stale schedules through
  `jobManager.getScheduledJobs(topic, ...)` before adding a replacement. On `@Deactivate`, a
  configuration-driven scheduler clears the schedule only when configuration disables or
  invalidates it; a fixed always-on schedule stays in Sling's scheduled-job store.
- `AuditRetentionScheduler` schedules the nightly cron from `auditRetentionCron` (default
  `0 30 3 * * ?`) and reschedules on configuration change; an invalid or blank expression fails
  closed (no schedule) and readiness reports `FAIL`. The success
  digest's shipped default creates no schedule: only schedule when the feature switch, a non-blank
  cron and a valid 6- or 7-field cron expression all agree; an invalid expression fails closed and
  readiness reports `FAIL`.
- A separate handler on the same topic runs one pass; it never schedules or reschedules itself.
  Both `AuditRetentionJobExecutor` and `SuccessDigestJobExecutor` implement `JobExecutor` and run
  one pass. Repo-owned topics are routed to the dedicated `AEM Job Manager` `ORDERED` queue by
  `ui.config/…/osgiconfig/config/org.apache.sling.event.jobs.QueueConfiguration~aem-job-manager.cfg.json`.

If you need a periodic in-process task whose period comes from configuration, use `Scheduler`
directly (`scheduler.schedule(this, scheduler.NOW(-1, PERIOD_SECONDS).name(JOB_NAME)
.canRunConcurrently(false))`). Wrap `@Activate` in `try { … } catch (RuntimeException)` and log, and
unschedule in `@Deactivate`.

**Event-driven, when the trigger is repository state rather than a period**
(`QuarantineJobChangeListener`): implement `ResourceChangeListener` and declare the
`ResourceChangeListener.PATHS` (`resource.paths`) and `ResourceChangeListener.CHANGES`
(`resource.change.types`) properties, e.g. `resource.paths=/var/eventing/jobs/cancelled` and
`resource.change.types=ADDED`. Keep the observation callback to parsing and a bounded queue; do the
repository work on a daemon worker started in `@Activate` and stopped in `@Deactivate`. If the
listener can miss changes (bundle stopped, queue overflow, unresolved job, unexpected exception),
run a one-shot reconciliation sweep at activation and on the missed event instead of adding a timer.
Bound the sweep (the listener's is capped per failure state because `JobManager.findJobs` has no
offset query) and check the `@Deactivate` cancellation flag between queue items and before the
sweep/eviction.

- Programmatic components: `@Activate` must never throw, and activation is wrapped in
  `try { … } catch (RuntimeException)` and logs so a scheduler problem cannot take the bundle down.
  A fixed always-on scheduled job must keep its cluster-wide schedule across `@Deactivate` so a
  rolling restart cannot remove it; a configuration-driven scheduler clears the schedule only when
  configuration disables or invalidates it.
- There is no leader election. The Sling JobManager scheduled job is cluster-wide, so one scheduled
  job is dispatched; correctness still comes from making the write idempotent in the **service**, not
  from a lock in the task. `AuditService.purge(int)` deletes whole day buckets and reports
  per-bucket failures; `AuditRetentionJobExecutor` also calls `ActionRequestStore.purgeOlderThan`,
  `ElevationService.lapsed()` / `clearLapsed(state)` / `clearRevoked()` and `QuarantineService.evict()`
  in isolated sweeps (clearing only after the `EXPIRED` audit row is stored); `QuarantineService.capture()` names the record
  after the job id, so concurrent pods write one record (and a duplicate create is treated as already
  captured).
- The task reads settings from `JobManagerSettings` at run time; it does **not** get its own
  `@ObjectClassDefinition`. The scheduler/consumer split keeps the logic constructible in a unit
  test without OSGi.

## Uninstall cleanup

The audit-retention schedule survives deactivation while its cron is valid, and the success-digest
schedule survives while the digest stays enabled and valid; both are deliberately left in place so a
rolling restart cannot remove them. That means uninstalling the package does not clear them:
`io/github/rohithv16/aem/jobmanager/audit-retention` and
`io/github/rohithv16/aem/jobmanager/success-digest` can remain as `event.job.topic` values under
`/var/eventing/scheduled-jobs` with no `JobExecutor` left to consume them. On uninstall, after the
package is removed, list and remove only those topics with `scripts/cleanup-scheduled-jobs.sh`
(dry-run by default; `--delete` asks for confirmation, or `--delete --yes` for automation), or remove
the matching nodes manually through CRX/DE after checking `event.job.topic`. Re-run the dry-run list
to confirm both are absent. Never do this during a rolling restart, and leave the schedulers'
deactivation behavior unchanged.

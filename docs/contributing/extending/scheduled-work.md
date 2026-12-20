---
title: "Add scheduled work"
description: "Choose programmatic scheduling, a whiteboard cron task or a repository change listener, and keep it idempotent."
category: "Contributing"
order: 7
---
# Add scheduled work

Pick the mechanism from the trigger: configuration-driven periods use the programmatic
`Scheduler`, cron expressions use the whiteboard, and repository state changes use a
`ResourceChangeListener`. Database writes stay idempotent because there is no leader election.

Two scheduling mechanisms (programmatic and whiteboard), plus an event-driven listener when
repository state is the trigger.

**Programmatic, when the period comes from configuration** (`MetricsSamplerTaskImpl`,
`ElevationExpiryTaskImpl`):

```java
@Component(service = MetricsSamplerTask.class, immediate = true)
public class MetricsSamplerTaskImpl implements MetricsSamplerTask {
    @Reference private Scheduler scheduler;

    @Activate
    public void activate() {
        try {
            scheduler.schedule(this, scheduler.NOW(-1, PERIOD_SECONDS)
                    .name(JOB_NAME)
                    .canRunConcurrently(false));
        } catch (RuntimeException exception) {
            LOG.warn("Metrics sampler could not be scheduled", exception);
        }
    }
}
```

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

**Whiteboard, when the schedule is a cron expression** (`AuditRetentionTask`):

```java
@Component(service = Runnable.class, property = {
        "scheduler.expression=0 30 3 * * ?",
        // MUST carry the :Boolean type hint: DS otherwise hands the whiteboard a String, which it
        // rejects and the task is silently never scheduled.
        "scheduler.concurrent:Boolean=false",
        "scheduler.runOn=SINGLE",
        "scheduler.description=AEM Job Manager audit retention"
})
public class AuditRetentionTask implements Runnable {
```

- `@Activate` must never throw and `@Deactivate` must unschedule. A scheduler problem may not take
  the bundle down: activation is wrapped in `try { … } catch (RuntimeException)` and logs.
- There is no leader election. The task fires on every pod; correctness comes from making the write
  idempotent in the **service**, not from a lock in the task. `MetricsServiceImpl.recordIfDue` uses
  the interval bucket as both the in-JVM compare-and-set key and the repository node name;
  `QuarantineService.capture()` names the record after the job id, so concurrent pods write one
  record (and a duplicate create is treated as already captured).
- The task interface carries the schedule constants and lifecycle so a test can assert both. A task
  reads settings from `JobManagerSettings` at run time; it does **not** get its own
  `@ObjectClassDefinition`. The `-Impl` split exists so the logic is constructible in a unit test
  without OSGi.


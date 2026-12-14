# Orphaned jobs

**What this answers**: why a job can show `ACTIVE` on an instance that no longer exists, what the
console does about it, and why the flag is an observation rather than an action.

## The AEMaaCS reality

Author pods recycle on deployment and scale in and out. A Sling job that was executing on a pod when
it went away stays `ACTIVE` in the job manager until the topology notices, the job is reassigned, or
the retry policy gives up. For that window the console shows work "in progress" that will never
finish on that instance — the classic mid-deployment confusion.

Nothing in the console can fix that: reassignment is the platform's job. What the console *can* do is
say which instance the job belongs to and whether that instance is still reporting.

## The data

`Job` exposes two instance facts (`org.apache.sling.event.jobs.Job`):

| Accessor | Meaning |
| --- | --- |
| `getCreatedInstance()` | The pod that created the job |
| `getTargetInstance()` | The pod the job is pinned to, when it has one; `null` otherwise |

The console already maintains a heartbeat: `InstanceRegistrationImpl` upserts
`/var/aem-job-manager/instances/<slingId>` with `version`, `tier` and `lastSeen` every 15 minutes.
`ReadinessService.activeInstances(withinMillis)` reads those children and returns the ids whose
`lastSeen` is inside the window. The list and detail paths read it once per response — never once per
row — and a read that fails is passed down as `null`, not as an empty set.

## The flag

Each job row carries three instance fields. `createdInstance` and `targetInstance` already existed
(F2.2); this change adds `orphaned` and the read that makes it meaningful:

| Field | Meaning |
| --- | --- |
| `createdInstance` | The creating `slingId` |
| `targetInstance` | The pinned `slingId`, or `null` |
| `orphaned` | `true` when the job is **non-terminal** and its executing instance is not in the active set |

The executing instance is `targetInstance` when the job is pinned. An **unpinned** job is not judged:
the only other fact `Job` carries is `createdInstance`, and that is the pod that *enqueued* it — which
may have scaled down while another pod is running the job perfectly well. Judging the creator produced
false positives, so an unpinned job is never flagged.

## Why `null` means "unknown, never flag"

`activeInstances` is `null` when the registry cannot be read (fresh install, missing path, resolver
failure). In that state `orphaned` is `false` for every job. The alternative — treating "no known
instances" as "every instance is dead" — would paint the whole table red on a bad read, which is
exactly the kind of lying dashboard this console avoids.

## Limits

- The registry only knows instances **running this bundle**. A job created by another product on the
  same instance has a `slingId` that never registered, so it can look orphaned. The pill's tooltip
  says "not in the instance registry", not "instance is dead".
- A 15-minute heartbeat means a pod that died 3 minutes ago is still "active". The window is 30
  minutes in the check, so the flag appears after two missed beats.
- This is a read-side observation. There is no automatic requeue, no automatic stop, and no change to
  the job. Acting on an orphaned job is an ordinary operator decision with the ordinary policy gates.

## In the console

`JobTable` renders an `ORPHAN` pill for `orphaned: true`; the tooltip names the instance id.
`JobDetailPage` shows both ids next to the state, so "which pod is this on" is answerable without
reading the topology.

## Failure modes

| Symptom | Cause |
| --- | --- |
| Everything is flagged | The instance registry was deleted; the heartbeat repopulates within 15 minutes per instance, and the flag clears on the next read |
| Nothing is ever flagged | `activeInstances` is null (the registry is unreadable), or the jobs are all terminal |
| A job stopped by a deployment is not flagged | It was reassigned before the read; the flag is a snapshot, not history |

## Testing it

`JobMapperOrphanTest` pins the three cases: an active job whose instance is unknown is orphaned, a
terminal job is never orphaned, and a null topology snapshot flags nothing.

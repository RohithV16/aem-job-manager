# Bulk recovery

**What this answers**: how to recover hundreds of failed jobs when the interactive limit is 25, what
the server actually does with the batch, how progress and cancellation work, and what happens if the
pod dies mid-batch.

![Bulk recovery](diagrams/06-bulk-recovery.png)

*Editable source: [diagrams/06-bulk-recovery.drawio](diagrams/06-bulk-recovery.drawio) — the PNG and SVG beside it are exports of that file.*

## The problem

`maxBulkActions` is 25 for a reason: an HTTP write holds a servlet thread while it stops, retries or
clones each job, and `stop` polls up to 500 ms per job before it reports. That is the right trade for
an interactive click and the wrong shape for an incident where a downstream service failed and left
800 jobs in `FAILED`.

Raising the interactive limit would make every browser request slower and risk the request timeout.
The answer is a second path: one request that starts a background batch and returns immediately.

## Endpoint

```
POST /apps/aem-job-manager/content/dashboard/jcr:content/api/bulk
{
  "action": "RETRY",
  "jobIds": ["2026/12/13/…", "…"],
  "reason": "INC-1234 downstream recovered",
  "requestId": "recover-INC-1234-1"
}
```

`202 Accepted` with the initial status:

```json
{ "id": "1765670400000-a1b2c3", "action": "RETRY", "status": "QUEUED",
  "total": 412, "processed": 0, "applied": 0, "skipped": 0, "failed": 0,
  "createdBy": "alice", "createdAt": 1765670400000, "finishedAt": null, "message": null }
```

- `GET …/api/bulk?id=<id>` returns the same shape with live counts.
- `DELETE …/api/bulk?id=<id>` requests cancellation; only the creator or an administrator may cancel.
- No `id` on `GET` is `400 BULK_ID_REQUIRED`; an unknown id is `404`.

## What the server does

```
claim the record  →  for each chunk of maxBulkActions (25):
                        JobControlService.execute(chunk, callerCapabilities, auditContext)
                        accumulate applied / skipped / failed
                        pause bulkRecoveryPauseMs (250)
                        if cancelled: mark CANCELLED and stop
                     mark DONE
```

Four properties matter:

1. **The caller's capabilities are captured at request time.** The batch cannot do anything the caller
   could not do interactively — including topic scope and role.
2. **Every job is re-authorized.** `JobControlService.execute` calls `JobActionPolicy` per job, so a
   job that changed state between the request and its chunk is skipped with its own reason code
   rather than forced.
3. **One runner per instance.** A single-threaded daemon executor, so two recoveries cannot interleave
   and double the load on the job manager.
4. **Progress is durable.** The record lives under `/var/aem-job-manager/bulk/<id>`, written by the
   same service user as the request store, so a status read on another pod answers.

## Bounds

| Bound | Value | Behaviour over the bound |
| --- | --- | --- |
| `bulkRecoveryMaxJobs` | 2000 | `400 BULK_TOO_LARGE` before anything is claimed |
| chunk size | `maxBulkActions` (25) | fixed by the interactive limit |
| `bulkRecoveryPauseMs` | 250 | pause between chunks |
| role | operator | `403` for a viewer |
| tier | author | the tier gate applies exactly as it does to `/api/action` |

The 2000 cap is a claim about what one operator may start, not a claim about how many jobs a
platform can have failed. Above it, split the recovery by topic or state.

## Cancellation

Cooperative, checked **between** chunks. The chunk in flight finishes — its jobs are already being
stopped or retried one by one, and tearing that off mid-chunk would leave the caller unable to tell
which of the 25 landed. `status` becomes `CANCELLED` with the count reached.

## What happens on a pod recycle

The runner is in memory. A pod that dies mid-batch leaves a record in `RUNNING` state; nothing resumes
it and nothing retries it automatically. `processed` is the honest count of what was applied, so the
operator starts a new batch for the remainder (the failed-state filter makes that a two-click job).

This is deliberate: automatic resume would need a lease, a fencing token and a decision about
at-most-once versus at-least-once for each action. The plan does not promise it, and the doc should
not imply it.

## Auditing

| Row | When |
| --- | --- |
| `BULK_START` / `INTENT` | Before the record is claimed, with action and count |
| `BULK_START` / `OK` | After the record is claimed, with the batch id |
| `BULK_DONE` | When the last chunk finishes — applied / skipped / failed |
| `BULK_CANCEL` | Cancellation accepted |

Each chunk's own `JobControlService` rows carry the per-job INTENT and outcome, with the batch id in
the request-id metadata, so a job's history shows which batch touched it.

## In the console

When the selection exceeds `meta.limits.maxBulkActions`, the primary button becomes **Recover in
background**. A progress strip shows `processed / total` and a Cancel button, polling the status every
2 seconds while the batch is `QUEUED` or `RUNNING`. The strip is dismissible after the batch leaves a
running state.

## Failure modes

| Symptom | Cause |
| --- | --- |
| `400 BULK_TOO_LARGE` | More ids than `bulkRecoveryMaxJobs` |
| `403` | The caller is below operator |
| Status stuck at `QUEUED` | The instance restarted between claim and start, or the runner thread died — start a new batch |
| `applied` lower than expected | Per-job re-authorization refused some ids; read the per-job audit rows for the reason codes |
| `409` on a second identical request | A batch with the same `requestId` is already running |

## Testing it

`BulkRecoveryServiceImplTest` pins chunk arithmetic (`ceil(n / maxBulkActions)` calls with the right
slice sizes), cancellation after the first chunk, and the cap. `BulkRecoveryServletAemContextTest`
covers viewer `403`, operator `202`, unknown id `404` and cross-user cancel `403`.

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

An id must match the shape the service mints (`^[0-9]+-[0-9a-f]{6}$`). Anything else is treated as
unknown before a repository path is built, so `?id=../elevation/<hash>` cannot walk into a sibling tree
the write service user can also write.

`action` is `STOP`, `RETRY`, `REQUEUE` or `REMOVE`. `SCHEDULE` is refused with
`400 BULK_ACTION_UNSUPPORTED`: it needs a per-job timestamp that a batch does not carry. When the
console requires a reason (`requireReason`), a `POST` without one of the configured minimum length is
`400`, exactly as the interactive endpoint refuses it — and the reason is stamped on every chunk's
audit rows.

## What the server does

```
claim the record  →  for each chunk of maxBulkActions (25):
                        JobControlService.execute(chunk, callerCapabilities, auditContext)
                        accumulate applied / skipped / failed
                        pause bulkRecoveryPauseMs (250)
                        if cancelled: mark CANCELLED and stop
                     mark DONE
```

Each chunk is submitted with **no per-chunk idempotency key** (`ActionRequest.requestId` stays null):
`JobControlService` validates that field as a UUID for its replay store, so a synthetic
`<batchId>-<offset>` value would be refused. The batch id travels in the `AuditContext` request id
instead (`<batchId>-<offset>`), which is what ties a chunk's rows back to the batch.

`SCHEDULE` is refused with `BULK_ACTION_UNSUPPORTED` — a batch has no single timestamp to schedule at.

Four properties matter:

1. **The caller's capabilities are captured at request time.** The batch cannot do anything the caller
   could not do interactively — including topic scope and role — and the one part that can change
   while it runs is re-checked: before each chunk, read-only mode plus the caller's own elevation must
   still permit writing. If writes were switched off mid-batch, the remaining chunks do not run and
   the batch ends `CANCELLED` with "writes were disabled".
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
A `QUEUED` or `RUNNING` record older than two hours is marked `ABANDONED` by the hourly retention
sweep (`status()` keeps returning the persisted `RUNNING` until that sweep runs), with a message that
the pod recycled and the remaining jobs were not attempted, and becomes eligible for retention;
submitting to a rejected/deactivated executor marks the record `FAILED` instead of leaving it
`QUEUED`.

This is deliberate: automatic resume would need a lease, a fencing token and a decision about
at-most-once versus at-least-once for each action. The plan does not promise it, and the doc should
not imply it.

## Auditing

| Row | When |
| --- | --- |
| `BULK_START` / `INTENT` | Before the record is claimed, with action and count |
| `BULK_START` / `OK` | After the record is claimed, with the batch id |
| `BULK_DONE` | When the last chunk finishes — applied / skipped / failed |
| `BULK_CANCEL` | Cancellation accepted, written by the endpoint that accepted it |

The `POST` and `DELETE` rows are written by the endpoint, so they carry the caller's identity and
remote address. `BULK_DONE` is written by the runner itself, on its own thread, because that is when
the batch actually settles — a client that navigated away must still leave a row.

Each chunk's own `JobControlService` rows carry the per-job INTENT and outcome. The batch id travels
as the prefix of each row's request id (`<batchId>-<offset>`) and the caller's own `requestId` as
`metadata.idempotencyKey` (the server's correlation id stays `metadata.requestId`), so a job's
history shows which batch touched it without conflating the two ids.

## Retention

Batch records are swept hourly by `RequestRetentionTask` (the same singleton that purges the
idempotency store): finished records (`DONE`/`CANCELLED`/`FAILED`) once they are older than the
retention window, and records left `QUEUED`/`RUNNING` once they have been stale for more than two
hours (marked `ABANDONED` first) and are older than the retention window. A fresh `QUEUED`/`RUNNING`
record is kept as the evidence of what the batch is doing.

## In the console

When the selection exceeds `meta.limits.maxBulkActions`, the selection bar offers **Recover in
background** beside the interactive actions. The interactive buttons still work and still chunk the
selection client-side; the background button is the choice that does not hold the tab. It posts the
ids the policy would let this caller retry, asks for the reason the console requires, and then a
progress strip shows `processed / total` and a Cancel button, polling the status every 2 seconds while
the batch is `QUEUED` or `RUNNING`. The strip is dismissible after the batch leaves a running state.

The button is offered only when the caller may retry and the eligible selection is wider than one
request: a control the endpoint would refuse is not rendered.

## Failure modes

| Symptom | Cause |
| --- | --- |
| `400 BULK_TOO_LARGE` | More ids than `bulkRecoveryMaxJobs` |
| `403` | The caller is below operator |
| Status stuck at `QUEUED` | The instance restarted between claim and start, or the runner thread died — start a new batch |
| `applied` lower than expected | Per-job re-authorization refused some ids; read the per-job audit rows for the reason codes |
| A second identical request starts a second batch | `requestId` is a correlation key, not an idempotency key. Check the first batch's progress before starting another; the per-job policy still refuses anything no longer actionable |

## Testing it

`BulkRecoveryServiceImplTest` pins chunk arithmetic (`ceil(n / maxBulkActions)` calls with the right
slice sizes), cancellation after the first chunk, and the cap. `BulkRecoveryServletAemContextTest`
covers viewer `403`, operator `202`, unknown id `404` and cross-user cancel `403`.

---
title: "Break-glass elevation"
description: "Time-boxed, per-user write windows with a reason and optional ticket pattern."
category: "Architecture and security"
order: 7
landing:
  - group: safety
    order: 2
    title: "Break-glass elevation"
    blurb: "Time-boxed, per-user write windows with a reason and optional ticket pattern."
---
# Break-glass elevation

Break-glass elevation lets an **administrator** temporarily lift `readOnlyMode` for their own
account (5–120 minutes in this build) with a reason and optional ticket — without changing OSGi
configuration or enabling writes for anyone else.

Watch the write-mode and preferences walkthrough from the console guide:

<video class="ajm-demo__video" width="1280" height="720" controls muted loop playsinline preload="metadata" poster="../website-assets/console/console-writes-preferences-poster.webp" aria-label="Enable writes and preferences demo: request time-boxed write access with a reason and ticket, show the amber writes-on status and its Disable control, switch to dark theme, UTC time zone and 10-second auto-refresh, and apply the shared Commerce failures view">
  <source src="../website-assets/console/console-writes-preferences.mp4" type="video/mp4" />
</video>

<figure class="ajm-shot">
  <img src="../website-assets/console/console-elevation.webp" alt="Enable writes dialog over a read-only Jobs page with a reason, ticket CHG-42, a 30 minute window and Cancel and Enable writes buttons." width="1440" height="900" loading="lazy" decoding="async" />
  <figcaption><b>The break-glass dialog.</b> A reason is required; the ticket is optional unless <code>elevationTicketPattern</code> is configured; the window is bounded per user.</figcaption>
</figure>

![Per-user elevation lifecycle](../diagrams/04-elevation.png)

*Editable source: [diagrams/04-elevation.drawio](../diagrams/04-elevation.drawio) — the PNG and SVG
beside it are exports of that file.*

## Why elevation is per user

`readOnlyMode` ships as `true` and is meant to be changed deliberately. A config change is not
attributable, time-boxed or tied to a change window, so elevation makes the highest-risk transition
(writes becoming possible) an auditable, expiring act instead. Grants are keyed by user id:
enabling writes for an incident never enables writes for every operator.

| Action | Endpoint | Who |
| --- | --- | --- |
| Enable writes for yourself | `POST …/api/elevation` with `{reason, ticket, minutes}` (`ticket` optional unless `elevationTicketPattern` is set; `minutes` defaults to `30` and must be an integer) | Administrator |
| Disable your own grant early | `DELETE …/api/elevation` | Grant holder (any console role: viewer, operator or admin) |
| Disable another user's grant | `DELETE …/api/elevation?user=<id>` | Administrator |

Impersonated sessions cannot grant or revoke elevation: both `POST` and `DELETE` return
`403 IMPERSONATED_WRITE_BLOCKED`.

`POST` requires the administrator role (the built-in `admin` user or a member of a configured
administrator group). `DELETE` defaults to the caller's own grant, so a grant holder can always end
their own window; `?user=<id>` for another user requires an administrator. Elevation is the one
write path allowed **while read-only mode is on**, so these endpoints are gated by role, CSRF and
the write tier, not by `writable`. There is no separate global elevation switch: eligibility is the
administrator role alone.

## The record

One node per user:

```
/var/aem-job-manager/elevation/<first 40 hex chars of sha256(userId)>
    userId     alice               (the real id; the node name is hashed)
    id         1797184800000       (epoch millis of the grant, stored as a string)
    reason     INC-1234 draining…
    ticket     INC-1234
    grantedAt  2026-12-13T18:00:00Z
    expiresAt  2026-12-13T18:30:00Z
    minutes    30
```

The node name is hashed because a user id may contain `/`, `@` or spaces. `readState` compares the
stored `userId` with the requested one, so a collision cannot hand one user another's grant. The
node is **never deleted**: the write service user has no `jcr:removeNode` or `jcr:removeChildNodes`
on `/var/aem-job-manager/elevation` (the audit tree is separately denied), so records are cleared in
place. Lapsed and revoked records are refused on read immediately, and cross-pod revocation or
expiry is visible immediately: `active()` re-reads the repository on every gate whenever a cached
answer is active, so the 2-second cache TTL applies only to known-negative (absent, revoked or
lapsed) answers. The nightly `AuditRetentionJobExecutor` lists lapsed records
with `ElevationService.lapsed()`, audits each holder, and only then clears its properties with
`clearLapsed(state)`; revoked records are cleared by `clearRevoked()` without an `EXPIRED` row. A
later grant for the same user reuses the slot and clears `revokedAt`. A record with no `expiresAt`
or a different `userId` is no grant. A record written before the `id` property existed is still read
as active, but its id is empty and a write under it carries no `metadata.elevation` attribution;
re-grant the user to restore attribution. `ElevationService` caches each user's known-negative
snapshot for at most 2 seconds; grant and revoke update the handling pod's cache immediately.

## Bounds and the ticket pattern

- `MIN_MINUTES` is 5 and `MAX_MINUTES` 240; this build's ceiling is `maxElevationMinutes` = 120
  minutes in `JobManagerSettings` (not an OSGi setting). Requests are clamped to 5–120 minutes, not
  rejected.
- `elevationTicketPattern` (optional regex, for example `^(INC|CHG)-[0-9]+$`); empty disables the
  check. A non-matching ticket is `400 TICKET_INVALID` before the elevation record is written; the
  server uses Java's full-string `Matcher.matches()` semantics and the console dialog anchors the
  configured pattern the same way. An invalid regex fails closed (matches nothing); readiness
  check `ticketPattern` reports an invalid regex as `FAIL` (and `SKIP` when empty). `/meta` reports the
  effective pattern as `elevation.ticketPattern`; the server remains authoritative.
- `requireReason` / `minReasonLength` (fixed defaults in `JobManagerSettings`: `true` and `3`, not
  OSGi settings) apply to a grant request, as to other operator writes.
- A publish-tier instance (`topology.tier: publish`) is tier-read-only: the console does not offer
  **Enable writes**, and both `POST …/api/elevation` and `DELETE …/api/elevation` answer
  `403 TIER_READ_ONLY`.

## What it does not do

| Expectation | Reality |
| --- | --- |
| "Elevation makes me an operator" | No. Elevation is administrator-only and only lifts the read-only switch; if a grant holder is later demoted, their existing grant stops taking effect immediately |
| "Elevation grants topic scope to operators" | No. Only administrators can elevate, and administrators are already unrestricted by `topicOperatorGroups` |
| "Elevation survives a restart as a flag" | The record is in the repository, so it survives pod restarts; a lapsed grant is refused immediately on every pod, and a revoke is visible on other pods immediately (only known-negative cache entries have a 2-second TTL) |
| "Elevation is permanent until revoked" | It expires on its own; every read refuses a lapsed or revoked record. The nightly `AuditRetentionJobExecutor` audits one `EXPIRED` row per lapsed holder before clearing that record; revoked records are cleared without an `EXPIRED` row |

## Expiry, revocation and auditing

Expiry is time-boxed: `active(userId)` returns the stored grant only while `expiresAt` is in the
future and `revokedAt` is absent, so the write gate refuses a lapsed or revoked record immediately.
A new grant for a user whose previous grant already lapsed audits an `ELEVATION` / `EXPIRED` row for
that older window before overwriting the record; if that audit cannot be recorded the grant is
refused with `503 AUDIT_UNAVAILABLE` and the lapsed record stays for the nightly sweep. The nightly
`AuditRetentionJobExecutor` (scheduled by `AuditRetentionScheduler` on `auditRetentionCron`, default `0 30 3 * * ?`)
calls `ElevationService.lapsed()` for a read-only snapshot, writes one `ELEVATION` / `EXPIRED` row
per lapsed holder, and only after an audit row is stored calls `clearLapsed(state)` to empty the
record's properties (keeping the node). If the audit fails or returns false the record is left
intact so the next run retries instead of losing the lapse. Active elevations are untouched;
revoked records are cleared by `clearRevoked()` without an `EXPIRED` row. Revoking early writes
`revokedAt` (the revoking principal is named in the audit row) and invalidates the cache; the record
is cleared on the next nightly retention run and is not reported as an `EXPIRED` lapse.

| Code | When |
| --- | --- |
| `ELEVATION` / `INTENT` | Before a grant or early revoke; a grant carries requested `minutes` and, when supplied, `ticket` in metadata |
| `ELEVATION` / `OK` | After the grant record is written (naming expiry) or after an early revoke (naming target user, even when `changed: false`); a revoke that fails to write returns `503 ELEVATION_UNAVAILABLE` |
| `ELEVATION` / `ERROR` | After `INTENT` when a grant or revoke fails; carries `metadata.errorCode` |
| `ELEVATION` / `EXPIRED` | Re-grant over a lapsed record, or the nightly retention task before clearing the audited record |

There is no separate `ELEVATION_REVOKE` audit action: the revoke row is `ELEVATION` with outcome
`OK`. `ELEVATION_REVOKE` is only the notification-relay event name. The grant id is stamped as
`metadata.elevation` (with `metadata.elevationUser`) on every write made while it was live.

| Symptom | Cause |
| --- | --- |
| `403` FORBIDDEN "Enabling writes requires the administrator role." | Caller lacks the administrator role (`admin` or a configured admin group) |
| `403` FORBIDDEN on `DELETE ?user=<id>` | A non-administrator tried to revoke another user's grant |
| `503 ELEVATION_UNAVAILABLE` | On grant: the record could not be written, so writes stay disabled. On revoke: the revocation could not be recorded, so the grant remains live until expiry or a successful retry |
| Writes still refused after a grant | The job is OOTB-protected (`allowOotbOperations` is `false`), in a hidden topic, in a non-actionable state, blocked by an action toggle (e.g. `allowRerun` is `false`), or you are impersonating another user — check `blockedReasons` |
| Another operator is not elevated | The grant belongs to the user who requested it; grants are not shared |

See [Access control](./access-control.md) for roles and the write gate.

# Break-glass elevation

**What this answers**: how an administrator turns writes on for a short window, why that grant
belongs to one person, what the record looks like in the repository, and what it does *not* do.

![Per-user elevation lifecycle](diagrams/04-elevation.png)

*Editable source: [diagrams/04-elevation.drawio](diagrams/04-elevation.drawio) — the PNG and SVG beside it are exports of that file.*

## Why elevation exists

`readOnlyMode` ships as `true` and is meant to be changed deliberately. A config change is not
attributable, not time-boxed and not tied to a change window — so the highest-risk transition the
product has (writes becoming possible) is modelled as an auditable, expiring act instead.

## Why it is per user

The first implementation stored one record at `/var/aem-job-manager/elevation`. One administrator
enabling writes for an incident silently enabled writes **for every operator on the instance**: an
act with an owner and a reason turned into a global, unattributed window. That is the defect this
design removes. A grant is keyed by the acting user id, and `active(userId)` answers for that user
only.

## Who may do what

| Action | Endpoint | Who |
| --- | --- | --- |
| Enable writes for yourself | `POST …/api/elevation` with `{reason, ticket, minutes}` | Administrator |
| Disable early | `DELETE …/api/elevation` | The grant holder |
| Disable another user's grant | `DELETE …/api/elevation?user=<id>` | Administrator |

The endpoint is the one write that must work **while read-only mode is on** — turning writes on is
exactly what it replaces — so it is gated by role, CSRF (`RequestGuard.requirePost` /
`requireWrite`) and the write tier, not by `writable`.

`allowElevation=false` is a hard ceiling: the endpoint answers `403 ELEVATION_DISABLED` and
`capabilities.writable` stays false no matter what a record says.

## The record

One node per user under the elevation folder:

```
/var/aem-job-manager/elevation/<first 40 hex chars of sha256(userId)>
    userId     alice               (the real id; the node name is hashed)
    id         1765670400000       (epoch millis of the grant)
    reason     INC-1234 draining…
    ticket     INC-1234
    grantedAt  2026-12-13T18:00:00Z
    expiresAt  2026-12-13T18:30:00Z
    minutes    30
```

The node name is a hash because a user id may contain `/`, `@` or spaces, none of which are legal in
a JCR child name. `readState` compares the stored `userId` with the requested one, so a hash
collision cannot hand one user another's grant.

The node is **never deleted**. The write service user deliberately has no `jcr:removeChildNodes` on
`/var/aem-job-manager` (that would be the right to delete the audit tree too), so expiry and revoke
clear the properties instead. A record with no `expiresAt` is "no grant".

Caching: a `ConcurrentHashMap<String, Snapshot>` keyed by user id, 2 seconds. The console reads
capabilities on every request; a repository read per request is wasteful, and a grant cannot be
missed for two seconds in a way that matters.

## Bounds and the ticket pattern

- `MIN_MINUTES = 5`, `MAX_MINUTES = 240`, and the build fixes the ceiling at 120 minutes
  (`maxElevationMinutes` is a constant in `JobManagerSettings`, not an OSGi setting). A request
  above the ceiling is clamped, not rejected, so an operator asking for 90 minutes during a declared
  incident still gets the capped maximum rather than an error.
- `elevationTicketPattern` (optional) is a regular expression the ticket must match, for example
  `^(INC|CHG)-[0-9]+$`. Empty means "not enforced". A non-matching ticket is
  `400 TICKET_INVALID` before anything is written. `/api/meta` reports the pattern as
  `elevation.ticketPattern`, so the dialog can state the rule and refuse an obviously invalid ticket
  before the round trip — the server still validates and is the authority.
- `requireReason` / `minReasonLength` apply to elevation exactly as they do to every other write.

## What it does not do

| Expectation | Reality |
| --- | --- |
| "Elevation makes me an operator" | No. It only lifts the read-only switch for your own capabilities. A viewer remains a viewer |
| "Elevation lets me act outside my topic scope" | No. `TopicPolicy` still applies (see [topic-permissions.md](topic-permissions.md)) |
| "Elevation survives a restart as a flag" | The record is in the repository, so it survives a pod restart and every pod agrees on it. That is why it is stored there and not in a field |
| "Elevation is permanent until revoked" | It expires on its own. `ElevationExpiryTask` runs the scheduled sweep |

## Expiry and revocation

`expireIfDue()` iterates the elevation folder, clears every record whose `expiresAt` has passed or
which carries `revokedAt`, and returns the states it cleared so the scheduled task can audit each
one. The task is scheduled `onSingleInstanceOnly`, so one pod performs the sweep and a lapse is
audited once rather than once per pod. Revoking early writes only `revokedAt` (no `revokedBy`
property — the revoking principal is named in the audit row), clears the cache, and the next sweep
removes the properties.

Both paths write an audit row: elevation is a write-mode change, and "who could write at 03:14" is
exactly the question an audit trail has to answer.

## Auditing

| Code | When |
| --- | --- |
| `ELEVATION` / `INTENT` | Before a grant or an early revoke is attempted; a grant carries the requested minutes and ticket in metadata |
| `ELEVATION` / `OK` | After the grant record is written (naming the expiry) or after an early revoke (naming the target user) |
| `ELEVATION` / `EXPIRED` | The scheduled sweep cleared a lapsed record |

There is no separate `ELEVATION_REVOKE` audit action: the revoke row is `ELEVATION` with outcome `OK`
(and actor the caller). `ELEVATION_REVOKE` is only the notification-relay event name for the same
operation.

The grant id is stamped into the audit metadata of every write made while it was live, so a write
can be attributed to the break-glass request that permitted it.

## Failure modes

| Symptom | Cause |
| --- | --- |
| `403 ELEVATION_DISABLED` | `allowElevation=false` |
| `403` "Enabling writes requires the administrator role" | The caller is not in `adminGroups` |
| `503 ELEVATION_UNAVAILABLE` | The record could not be written — writes stay disabled (fail closed) |
| Writes still refused after a grant | The caller is elevated but the action needs a higher role, is disabled in config, or is outside their topic scope — check `blockedReasons` on the job |
| Another operator is not elevated | By design: the grant is theirs, not yours |

## Testing it

`ElevationServiceImplTest` pins the three cases that matter: a grant for one user does not elevate
another, a user id with illegal node characters is stored safely and reads back, and a ticket that
does not match the pattern is refused. `RoleResolverTest` asserts `capabilitiesFor` reports
`writable=true` only for the holder.

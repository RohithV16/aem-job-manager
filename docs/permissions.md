# Permissions and roles

## Model

Roles are derived from AEM group membership on the **request** resource resolver. There is no
impersonation and no service-resolver shortcut for user-facing reads or writes.

| Capability | Viewer | Operator | Administrator |
| --- | --- | --- | --- |
| Open console, read `/meta`, the list/detail exporters, `/stats`, `/vendors` | yes | yes | yes |
| See job detail and phases | yes | yes | yes |
| Stop a job | no | yes | yes |
| Retry a failed job | no | yes | yes |
| Requeue a job (clone) | no | yes | yes |
| Remove a history entry | no | no | yes |
| Read the audit trail | no | no | yes |
| Export audit CSV | no | no | yes |
| Purge audit buckets | no | no | yes |
| Edit vendor/OAG configuration | no | no | yes (via OSGi console) |

Capabilities are returned by `/meta` as `canStop`, `canRetry`, `canRemove`, `canRequeue`,
`canViewAudit`, `canPurgeAudit`, `canViewVendors`, `canManageVendors` and `readOnlyMode`. The UI
uses them to hide controls; the servlet re-checks each one before acting.

## Default groups

| Group | Default role |
| --- | --- |
| `aem-job-manager-viewers` | Viewer |
| `aem-job-manager-operators` | Operator |
| `aem-job-manager-admins` | Administrator |
| `administrators` (AEM built-in) | Administrator |
| `admin` (local bootstrap only) | Administrator |

Group names are configurable in **AEM Job Manager** (`viewerGroups`, `operatorGroups`,
`adminGroups`). Nested group membership is resolved recursively, so a user in a team group that is
a member of `aem-job-manager-operators` gets the operator role. If you rename groups, update the
repoinit ACLs at the same time or the console page will not be readable.

## Repoinit

`ui.config` ships a repoinit script that creates:

- service user `aem-job-manager-service` at `/home/users/system/aem-job-manager`
- groups `aem-job-manager-viewers`, `aem-job-manager-operators`, `aem-job-manager-admins`
- `/var/aem-job-manager`, `/var/aem-job-manager/audit`, `/var/aem-job-manager/metrics`
- read access to `/apps/aem-job-manager` for the three groups
- read/write access to `/var/aem-job-manager` for the service user, including
  `jcr:nodeTypeManagement` needed to create day buckets
- read access to `/var/aem-job-manager` for administrators

The script is idempotent. It does **not** grant `jcr:read` on the repository root or on `/apps/cq`;
the console opens because the Granite shell can be read by authenticated users and the dashboard
page is under the readable `/apps/aem-job-manager` tree.

## Service user

The service-user mapping is:

```
io.github.rohithv16.aem-job-manager.core:aem-job-manager-service=[aem-job-manager-service]
```

The bundle-based syntax is used instead of the deprecated user-id syntax. The service user has no
access to job data beyond what the servlet already authorized; it is used only by `AuditService` and
`MetricsService` to obtain a writer resolver.

## Read-only mode

Set **Read-only mode** to `true` during a change freeze. Every write capability becomes `false`,
regardless of role, and `JobControlService` refuses the action even if a caller crafts the HTTP
request. Audit reads remain available to administrators; the audit record for a rejected action is
still written when possible.

## Out-of-the-box topic protection

`allowOotbOperations` defaults to `false`. Custom topics (matched by `topicMappings`,
`topicPrefixes` or a vendor pattern) can be stopped/retried/removed; Adobe platform topics such as
`com/day/cq/replication/job/*` cannot. Turn it on only when support owns those platform jobs.

## Adding users

In AEM:

1. **Tools → Security → Users** (or Groups).
2. Add the user to the appropriate group.
3. Ask them to reload the console. Role resolution is per request, so no restart is required.

On AEM as a Cloud Service, use the Cloud Manager config pipeline or a repoinit script in your own
project to create the membership. Do not ship user membership in this package.

## Threat model notes

- A viewer can read job payloads through the detail exporter. Do not put secrets in job properties.
- The audit trail records `actor`, `role`, `remoteIp` and `userAgent`; it is not a substitute for
  SIEM retention. Export it to your log pipeline if you need long-term evidence.
- Audit CSV exports neutralise spreadsheet formulas and line breaks; they are still evidence files,
  not a signed ledger.
- Purging audit records is floored at `auditRetentionDays`; an administrator cannot erase the recent
  window through the console.
- OAG credentials stay in environment variables. The API exposes only
  `credentialsConfigured: true|false`.
- `CSRF-Token` is required for every POST, including audit purge. Granite's CSRF filter is the
  enforcing control; `RequestGuard` rejects requests that omit the header and adds content-type,
  origin and body-size constraints. Do not exclude these servlet paths from the CSRF filter.

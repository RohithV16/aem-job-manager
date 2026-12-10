# Changelog

## 1.0.0 — unreleased

First enterprise release of AEM Job Manager.

### Added

- React 19 console with a full-width job table, detail drawer, KPI band, 24-hour trends and
  adaptive auto-refresh.
- Sling job actions: stop, retry, remove history and requeue, with per-job outcomes and verification.
- Viewer / operator / administrator roles derived from AEM groups, plus a global read-only freeze.
- CSRF, JSON content-type, same-origin and body-size guards on every write.
- Append-only audit trail under `/var/aem-job-manager/audit`, filtered reads, CSV export and a
  daily retention task.
- Vendor/OAG factory configuration with topic mapping, ownership, SLA and cached health probes.
- Metrics snapshots and per-topic statistics.
- Repoinit for the service user, role groups and `/var` ACLs.
- A single `all` content package plus GitHub Releases and Maven Central release paths.
- Frontend unit tests, Maven-integrated type checking and a GitHub Actions build.

### Security

- OAG credentials are read from environment variables at call time and never exposed by the API.
- The service user is used only for audit/metric write access; user-facing reads and writes run on
  the request resolver.
- Out-of-the-box platform jobs are read-only unless `allowOotbOperations` is explicitly enabled.

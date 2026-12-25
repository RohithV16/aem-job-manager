---
title: "Roadmap ideas"
description: "Idea catalog and remaining backlog; nothing here is a commitment."
category: "Contributing"
order: 6
---
# Roadmap ideas

An idea catalog, not a commitment. Shipped work is recorded in [`CHANGELOG.md`](../../CHANGELOG.md)
and the guides; the themed lists below are unimplemented backlog, grouped by theme, one entry each.
The final rules and anti-ideas constrain them.

## Job control

- **Two-person approval** — require an approver for destructive actions, with approval state stored
  in JCR so it survives restarts and multi-pod author instances.

## Multi-tenant and platform

- **Tenant and site profiles via CA-Config** — extend the shipped site ownership profiles under
  `/conf/aem-job-manager/ownership/<site>` with tenant-scoped groups and SLAs resolved from
  `/conf/aem-job-manager/tenants/<id>`, falling back to the global OSGi config (tenant profiles were
  cut before 1.0.0, so this is a reconsideration).
- **Publish distribution profile** — runtime publish-tier read-only detection already ships (every
  write answers `403 TIER_READ_ONLY`); shipping a `config.publish` tree would only be considered if
  the author-only deployment decision is reversed.
- **Read-only federation** — fan out bounded, cached list/stats reads to peer environments for
  cross-tier triage; never proxy actions (reconsideration of work cut before 1.0.0).
- **Outcome ledger** — append terminal-job facts per day under `/var/aem-job-manager/ledger` and
  compact older days into daily rollups as a substrate for trend reporting.
- **Extension SPI** — versioned OSGi interfaces for customer actions, columns and links, dispatched
  through the existing view/role, impersonation read-only, tier, CSRF/RequestGuard, effective write
  mode, action/topic-policy and audit gates (reconsideration of work cut before 1.0.0).

## Security, compliance and audit

- **Tamper-evident audit** — a hash chain/seal or receipt mechanism only if anchored outside the
  repository; the current design claims only append-only JCR storage plus an opt-in NDJSON `logger`
  sink forwarded off-instance.
- **Legal hold and purge receipts** — block retention while a hold exists and write an append-only
  (or externally anchored) purge receipt before a purge; per-record erasure/redaction for audit
  records in privacy requests (quarantine redaction already ships).
- **Scheduled access attestation** — deliver the existing point-in-time access attestation export
  on a recurring schedule instead of only on demand.
- **Anonymous-reachability probe** — an external CI or synthetic check that the dispatcher denies
  the API; the console itself cannot test its public URL.

## Observability and integrations

- **Webhooks, ticketing and automation policies** — general-purpose outbound hooks and ticket
  creation/update beyond the built-in relay, plus policy-driven auto-retry, all with
  `$[secret:NAME]` credentials.
- **Chat-ops through a signed relay** — interactive Slack/Teams actions via a customer-hosted relay
  that maps the chat user to an AEM principal and calls the action endpoint with audit attribution.
- **CLI and OpenAPI** — a generated API description and a thin CLI for scripted support workflows.

## UX and accessibility

- **Stalled-work lens** — add a stalled/queue-SLO lens preset to the shipped Jobs triage views
  (queue-level stalled/SLO signals already ship); the console deliberately opens unfiltered with no
  default triage preset above the table.
- **i18n and white-labeling** — externalized strings and configurable product naming.

## Business value and operational scale

- **Retry tax and SLA rollups** — extend the shipped ownership-profile per-topic `slaMinutes`
  annotations with retry-cost rollups and heatmaps over the outcome ledger.
- **Incident evidence packet** — an incident-scoped evidence bundle and failure digest delivered
  through the existing notification relay (the cron success digest already ships).
- **Load and soak profile** — a seeded large-job fixture and a repeatable performance baseline.
- **Containerized SDK end-to-end suite** — Playwright against a real AEM SDK in CI, complementing
  the hermetic mock suite.

## Rules every idea must respect

1. **No path-bound servlets (`sling.servlet.paths` / `@SlingServletPaths`).** Everything binds to a resource type under the existing API tree.
2. **One JSON contract.** Rename fields in place and update the console in the same change; there is no compatibility window.
3. **Writes stay gated end to end** — view/role, impersonation read-only, publish tier,
   CSRF/RequestGuard, effective write mode/elevation, then action/topic policy — and write an
   `INTENT` audit row first.
4. **No secrets in packages.** Cloud Manager `$[secret:NAME]` or repoignored config only.
5. **No blobs in JCR.** Hard byte caps, oldest-first eviction and a documented ceiling per store.
6. **JCR content is not WORM or a compliance record.** `/var/aem-job-manager` is shared cluster content, so never present it as tamper-proof audit evidence; forward records to an external SIEM for tamper evidence.
7. **Motion is CSS/WAAPI only**, behind `prefers-reduced-motion`.
8. **No unbounded output** — logs and responses stay bounded; never dump job payloads or secrets.
9. **Every new endpoint needs a permission and a retention story.**

## Anti-ideas (do not build)

- An inbound Slack/Teams callback servlet on the publish/public tier — invert the flow through a
  customer relay.
- Storing audit or quarantine payloads in the content package — packages are deploy artifacts.
- Reimplementing queue suspend/resume — use the platform Sling Event/queue tooling.
- Row exit animations in a virtualized table.
- A motion library or CSS-in-JS runtime in a CDN-served clientlib.
- Reintroducing bulk selection/actions, especially an "all matching" expansion to thousands of ids
  in one POST (actions are single-job only and reject multiple ids with `BULK_NOT_SUPPORTED`).
- Proxying writes across federated peers — it defeats each instance's CSRF, RBAC and audit trail.
- AI with tool access or repository writes — read-only, cited and audited only.
- In-JVM scheduling for customer-facing digests — author pods hibernate and recycle.
- Chasing 100% coverage — ratchet the risky packages and exclude DTOs/OSGi wiring.

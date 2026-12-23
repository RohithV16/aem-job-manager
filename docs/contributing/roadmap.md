---
title: "Roadmap ideas"
description: "Idea catalog and remaining backlog; nothing here is a commitment."
category: "Contributing"
order: 6
---
# Roadmap ideas

An idea catalog, not a commitment. Shipped work is recorded in `CHANGELOG.md` and the guides;
everything below is unimplemented backlog, grouped by theme, one entry each.

## Job control

- **Two-person approval** — require an approver for destructive actions, with approval state stored
  in JCR so it survives restarts and multi-pod authors.

## Multi-tenant and platform

- **Tenant and site profiles via CA-Config** — resolve topics, groups and SLA per tenant from
  `/conf/aem-job-manager/tenants/<id>`, falling back to the global OSGi config.
- **Publish-tier profile** — ship a `config.publish` tree and a capability descriptor so the console
  can run read-only where publish consumer jobs live.
- **Read-only federation** — fan out bounded, cached list/stats reads to peer environments for
  cross-tier triage; never proxy actions.
- **Outcome ledger** — append terminal-job facts per day under `/var/aem-job-manager/ledger` and
  compact older days into daily rollups as a substrate for trend reporting.
- **Extension SPI** — versioned OSGi interfaces for customer actions, columns and links, dispatched
  through the existing role, CSRF, size, write-tier and audit gates.

## Security, compliance and audit

- **Tamper-evident audit** — a hash chain/seal or receipt mechanism only if anchored outside the
  repository; the current design deliberately claims only append-only storage plus an external
  NDJSON log stream.
- **Legal hold and purge receipts** — block retention while a hold exists and write an immutable
  receipt before a purge; per-record erasure redaction for privacy requests.
- **Scheduled access attestation** — deliver the existing point-in-time access attestation export
  on a recurring schedule instead of only on demand.
- **Anonymous-reachability probe** — an external CI or synthetic check that the dispatcher denies
  the API; the console itself cannot test its public URL.

## Observability and integrations

- **Webhooks, ticketing and automation policies** — general-purpose outbound hooks and ticket
  creation/update beyond the built-in relay, plus policy-driven auto-retry, all with `$[secret:…]`
  credentials.
- **Chat-ops through a signed relay** — interactive Slack/Teams actions via a customer-hosted relay
  that maps the chat user to an AEM principal and calls the action endpoint with audit attribution.
- **CLI and OpenAPI** — a generated API description and a thin CLI for scripted support workflows.

## UX and accessibility

- **Triage lane** — a default "what is broken now" surface (failed, retries exhausted, stalled,
  queued past a threshold) above the full table.
- **i18n and white-labeling** — externalized strings and configurable product naming.

## Business value and operational scale

- **SLA register and retry tax** — per-topic SLAs, retry-cost rollups and heatmaps over the ledger.
- **Incident packet and digest** — one-click evidence bundle for an incident and a scheduled
  incident summary delivered through the existing notification relay.
- **Load and soak profile** — a seeded large-job fixture and a repeatable performance baseline.
- **Containerized SDK end-to-end suite** — Playwright against a real AEM SDK in CI, complementing
  the hermetic mock suite.

## Rules every idea must respect

1. **No path-bound servlets (`sling.servlet.paths` / `@SlingServletPaths`).** Everything binds to a resource type under the existing API tree.
2. **One JSON contract.** Rename fields in place and update the console in the same change; there is no compatibility window.
3. **Writes stay gated four ways** — role, CSRF, effective write mode and action policy — and write
   an `INTENT` audit row first.
4. **No secrets in packages.** Cloud Manager `$[secret:…]` or repoignored config only.
5. **No blobs in JCR.** Hard byte caps, oldest-first eviction and a documented ceiling per store.
6. **JCR content is not WORM or a compliance record.** `/var/aem-job-manager` is shared cluster content, so never present it as tamper-proof audit evidence; forward records to an external SIEM for tamper evidence.
7. **Motion is CSS/WAAPI only**, behind `prefers-reduced-motion`.
8. **No unbounded output** — logs and responses stay bounded; never dump job payloads or secrets.
9. **Every new endpoint needs a permission and a retention story.**

## Anti-ideas (do not build)

- A publish callback servlet for Slack/Teams — invert the flow through a customer relay.
- Storing audit or quarantine payloads in the content package — packages are deploy artifacts.
- Reimplementing queue suspend/resume — link to the platform tooling.
- Row exit animations in a virtualized table.
- A motion library or CSS-in-JS runtime in a CDN-served clientlib.
- An "all matching" bulk selection expanding to thousands of ids in one POST.
- Proxying writes across federated peers — it defeats each instance's CSRF, RBAC and audit trail.
- AI with tool access or repository writes — read-only, cited and audited only.
- In-JVM scheduling for customer-facing digests — author pods hibernate and recycle.
- Chasing 100% coverage — ratchet the risky packages and exclude DTOs/OSGi wiring.

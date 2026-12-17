# Roadmap ideas

An idea catalogue, not a commitment. Many items are already shipped (the policy matrix, keyset
cursors, quarantine, elevation, split service users, diagnostics, structured logs, health checks,
the queue board, saved views, the DTO contract and the coverage ratchet). What follows is the
remaining backlog, grouped by theme, at one entry each.

## Job control

- **Preserve the real Sling state** — surface `ERROR`, `GIVEN_UP` and `DROPPED` next to the
  normalised `FAILED` bucket so operators can tell a consumer exception from an exhausted retry
  budget or a dropped job.
- **Requeue lineage** — record `requeuedFrom`/`requeuedBy`/`requeuedAt` on the created job and
  refuse silent duplicate requeues.
- **Plan → intent → apply** — a dry-run preflight that re-resolves every id, evaluates policy per
  item and returns per-item outcomes (207 for mixed batches), with idempotent submission.
- **Query-type targeting** — map state filters to the narrowest Sling `QueryType` set instead of
  scanning `ALL`+`HISTORY` then filtering.
- **Explain a waiting job** — show queue suspension, missing consumers and instance pinning so
  operators do not retry work that cannot run.
- **Failure clustering** — fingerprint `topic` + exception class + normalised result message and
  render one incident row with a member list.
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
  through the existing role/CSRF/size/audit gates.

## Security, compliance and audit

- **Tamper-evident audit** — a hash chain/seal or receipt mechanism only if anchored outside the
  repository; the current design deliberately claims append-only plus an external NDJSON copy.
- **Legal hold and purge receipts** — block retention while a hold exists and write an immutable
  receipt before a purge; per-record erasure redaction for privacy requests.
- **Permission explainer and attestation** — admin diagnostics showing the transitive group path
  behind a role, plus a scheduled monthly access attestation export.
- **Anonymous-reachability probe** — an external check that the dispatcher denies the API; the
  console itself cannot test its public URL.

## Observability and integrations

- **Self-instrumentation** — Micrometer counters/timers for console API latency and outcomes, with a
  bounded label allowlist.
- **More audit/metrics sinks** — an `AuditSink` SPI with a signed HTTP webhook alongside the JCR and
  logger sinks.
- **Webhooks, ticketing and automation policies** — outbound hooks for job failures, ticket
  creation/update and policy-driven auto-retry, all with `$[secret:…]` credentials.
- **Chat-ops through a signed relay** — interactive Slack/Teams actions via a customer-hosted relay
  that maps the chat user to an AEM principal and calls the action endpoint with audit attribution.
- **CLI and OpenAPI** — a generated API description and a thin CLI for scripted support workflows.

## UX and accessibility

- **Command palette (⌘K)** — ranked local job search plus static commands, portalled inside the
  shell's token scope.
- **Triage lane** — a default "what is broken now" surface (failed, retries exhausted, stalled,
  queued past a threshold) above the full table.
- **Table keyboard model** — roving tabindex, arrow navigation, `aria-rowindex`/`aria-selected`,
  `aria-sort` on sortable headers and a skip link.
- **Honest bulk selection** — distinguish explicit ids from "all matching", keep orphaned ids
  visible, announce count changes and chunk large submits.
- **Live regions and focus repair** — split assertive errors from polite updates, announce job-state
  changes with throttling, and restore focus when returning from detail.
- **Reflow and column control** — container-query layout below ~900 px, `rem` type ramp, persisted
  column chooser and `forced-colors` support.
- **Motion polish** — a small duration/easing token set, row-flash on poll changes, forward-only
  progress animation, overlay enter/exit, KPI deltas, log-tail following without scroll hijack and
  reduced-motion fallbacks; CSS/WAAPI only, no motion library.
- **i18n and white-labelling** — externalised strings and configurable product naming.

## Business value and operational scale

- **SLA register and retry tax** — per-topic SLAs, retry-cost rollups and heatmaps over the ledger.
- **Incident packet and digest** — one-click evidence bundle for an incident and a scheduled summary
  delivered through the existing notification relay.
- **Load and soak profile** — a seeded large-job fixture and a repeatable performance baseline.
- **Containerised SDK end-to-end suite** — Playwright against a real AEM SDK in CI, complementing
  the hermetic mock suite.

## Rules every idea must respect

1. **No `sling.servlet.paths`.** Everything binds to a resource type under the existing API tree.
2. **Additive JSON only.** New fields appear; renames keep a compatibility window.
3. **Writes stay gated four ways** — role, CSRF, effective write mode and action policy — and write
   an `INTENT` audit row first.
4. **No secrets in packages.** Cloud Manager `$[secret:…]` or repoignored config only.
5. **No blobs in JCR.** Hard byte caps, oldest-first eviction and a documented ceiling per store.
6. **`/var` is per-pod and not replicated.** Never present it as shared or as a compliance record.
7. **Motion is CSS/WAAPI only**, behind `prefers-reduced-motion`.
8. **Cardinality discipline** — never tag metrics by topic, path or job id without an allowlist.
9. **Every new endpoint needs a permission and a retention story.**

## Anti-ideas (do not build)

- A publish callback servlet for Slack/Teams — invert the flow through a customer relay.
- Storing audit or quarantine payloads in the content package — packages are deploy artefacts.
- Reimplementing queue suspend/resume — link to the platform tooling.
- Row exit animations in a virtualized table.
- A motion library or CSS-in-JS runtime in a CDN-served clientlib.
- An "all matching" bulk selection expanding to thousands of ids in one POST.
- Proxying writes across federated peers — it defeats each instance's CSRF, RBAC and audit trail.
- AI with tool access or repository writes — read-only, cited and audited only.
- In-JVM scheduling for customer-facing digests — author pods hibernate and recycle.
- Chasing 100 % coverage — ratchet the risky packages and exclude DTOs/OSGi wiring.

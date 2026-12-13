# Release readiness

A **dated snapshot** of one full gate run on a quiet tree, kept as evidence rather than as a live
dashboard: the counts below are from that run, not from today. Current figures come from the
badges in the README and from `mvn -o -B -ntp clean verify` / `npm run test:coverage`. Every number
below comes from a command that was actually executed; every limitation is one that was observed or
could not be exercised in this environment.

## Status

| | |
| --- | --- |
| Features | **54 of 57** across 8 phases — federation (F8.10), the extension SPI (F8.9) and tenant profiles (F5.5) were removed before release (`docs/plans/`) |
| Core tests | **876**, 0 failures, 0 errors (`mvn -o -B -ntp -pl core clean verify`) |
| Frontend tests | **427** across 35 files, `tsc --noEmit` clean (`vitest run --coverage`) |
| Coverage | Java **90.1%** lines (8,194/9,095); frontend **90.2%** lines / 88.1% statements / 80.5% branches. The enforced JaCoCo floors are in `core/pom.xml` (not in `coverage-baseline.properties`, which is the written record); vitest thresholds are in `vitest.config.ts`. |
| Architecture | `ArchitectureRulesTest` 4/4 in **0.2 s** — source scans: no `sling.servlet.paths`, servlets declare resource types, resolver access confined, layer-dependency allowlist |
| Contract | `DtoContractTest` + `dtoContract.test.ts` agree on every field pair in `contract/dto-contract.json` (the test asserts per-DTO equality, so the file is the count) |
| Working tree | **Uncommitted, by design.** Nothing was committed at any point in this work. |

## Review trail

Six review documents, each written by a fresh adversarial reviewer against finished code, and each
Critical/High either fixed and re-verified or explicitly accepted:

| File | Severity mix | Outcome |
| --- | --- | --- |
| `docs/reviews/code-review.md` | 1C · 7H · 10M · 11L | All C/H/M fixed; `docs/reviews/fix-verification.md` re-checked 26/28 |
| `docs/reviews/fix-verification.md` | 26 VERIFIED · 2 PARTIAL | Both PARTIALs fixed by the orchestrator (C1 marker retention, M1 truncation) |
| `docs/reviews/phase-3-review.md` | 1C · 3H · 10M · 8L | All fixed; the Critical (`canRedrive`) moved to the server payload |
| `docs/reviews/phase-5-review.md` | 2C · 4H · 7M · 5L | All fixed; the cross-caller topology cache was the worst finding of the project |
| `docs/reviews/phase-6-review.md` | 4H · 7M · 9L | All fixed; `docs/reviews/phase-6-fix-verification.md` 20/20 VERIFIED |
| `docs/reviews/phase-6-fix-verification.md` | 20 VERIFIED | Three out-of-scope defects fed into Phase 8 |

The recurring defect class was **a control claiming a capability the server would refuse**. It
appeared five times (Redrive, `/meta.features`, topology links, `installPermitted` in a shared cache,
read-only badge wording). The durable fix was structural in each case: derive the affordance from
the same object that makes the decision.

## Proven live, against a running SDK

| Area | Evidence |
| --- | --- |
| Gate chain | JSON POST without CSRF → `403 FORBIDDEN`; with CSRF in read-only → `403 READ_ONLY` with the configured reason |
| Audit durability | JCR commit alone satisfies the gate; a sink acknowledgement cannot (unit-tested both directions) |
| Audit chain | mutated middle row → `BROKEN` at the right index; legacy bucket → `UNCHAINED_ONLY`; seal → `SEALED_PREFIX`; unverifiable seal → `UNVERIFIABLE` |
| Legal hold | three scheduled purges blocked, `removedBuckets:0`; after release `removedBuckets:1` with a receipt hash |
| Service users | 4 subservices, 15/15 permission probes (`read` denied audit, `audit` denied remove, `retention` allowed remove) |
| Idempotency | identical `requestId` replays the stored response with one INTENT/OK pair; a store outage returns `503` and executes nothing |
| Bulk stop | 25 ids in 0.56 s, one observation budget (was 500 ms per job) |
| Pagination | `nextCursorToken` paging with `hasMore:true, truncated:false` reachable; `cursorExpired` resets to page 1 |
| Command palette | a query returns a job outside the loaded page and outside the current scope; stale answers never replace a newer one |
| Readiness | agent PASS/FAIL/SKIP per check; a deliberately broken group name reads as a FAIL row, not a 403 |
| Observability | `metrics.prom` with bounded series; queue board reports SLO only above 20 samples; a stopped sampler yields `stale:true`, not a sample |
| Diagnostics | admin 200, anonymous 401, allowlisted keys only |

## Proven only by unit test or package inspection

These are stated as limits, not glossed:

- **Publish tier.** Not shipped: `ui.config` carries no `config.publish`, and the container is
  author-only. The descriptor's publish branch is unit-tested and the gate is provable live with
  `topologyOverride=publish` (`403 TIER_READ_ONLY` on every write, reads still 200). No publish
  instance has run it.
- **Playwright E2E, axe and visual snapshots.** Real passes (4 specs, 4 axe surfaces, 4 visual
  baselines) but deliberately outside `mvn verify`; they need a running instance and a browser.
- **Notification delivery.** Slack and Teams payloads are proven against local HTTP servers and email against a mocked Day CQ Mail Service gateway. No real Slack, Teams or SMTP endpoint was available.
- **Group membership grants.** This SDK cannot add group membership over HTTP, so the viewer read
  path was proven with a temporary `viewerGroups=everyone`; the membership grant itself is unproven.
- **Suspension / handler-less topics.** No suspended queue or handler-less topic exists locally.

## Product decisions taken after the first review round

- **Audit records writes and refusals, not successful reads.** `auditReadOperations=false` by
  default; read successes stay visible in `metrics.prom`. The Audit tab is admin-only.
- **Groups come from configuration; the add-on ships no principals.** `managedGroups=false`, no
  `aem-job-manager-*` groups, no group ACLs; permission comes from the customer's
  `adminGroups`/`operatorGroups`/`viewerGroups`, as in aem-groovy-console. The shell is readable by
  `everyone` so the SPA can load and name the keys; data stays gated in Java.
- **`scope=custom` with nothing configured is empty, not everything** — `NO_TOPICS_CONFIGURED` with
  a link to All topics, never a silent full scan.
- **A count that excludes rows says so** — scheduled, parked and job lists carry `filteredOut` and
  the UI prints it instead of subtracting silently.

## Limits of the design, in the product's own words

- The audit chain is **tamper-evident, not tamper-proof**: a principal who can write
  `/var/aem-job-manager/audit` can recompute it. The seal or an external copy is what makes forgery
  infeasible.
- IMS claims are read from headers; the edge must strip client-supplied copies.
- Quarantine lives in the dedicated `/var/aem-job-manager/quarantine` subtree, created and granted
  by repoinit. A store moved to a new path needs the matching repoinit ACE, or the write user
  cannot create under it.
- A bundle restart is required for `metricsEnabled` to take effect.

## Before the first commit

1. `git status` — expect a large, intentional working tree and no `.env`/credential files.
2. `mvn -o -B -ntp clean verify` and `(cd ui.frontend && npx tsc --noEmit && npx vitest run --coverage)`.
3. `cd ui.frontend && npm run e2e` against a running author instance.
4. Confirm `readOnlyMode=true`, no active elevation, `allowOotbOperations=false`,
   `auditSinks=["jcr"]`, `managedGroups=false`, empty `viewerGroups`/`operatorGroups`/`adminGroups`, `auditReadOperations=false`, `relayEnabled=false`.
5. Delete the local verification leftovers if any remain under `/var/aem-job-manager`.

## What I would not ship without a second pair of eyes

1. **Notification URL handling.** A Slack or Teams URL from a deployment variable is a server-side
   POST primitive. Confirm the HTTPS-only guard and the deployment-variable ACLs before enabling it.
2. **Seal key management.** `auditKeySecret` comes from an environment variable; rotating it makes
   earlier seals `UNVERIFIABLE` by design. The rotation runbook needs a human decision.
3. **The `everyone` carve-out in the `/apps` deny.** It exists so the clientlib renders; confirm it
   exposes nothing else on a publish dispatcher.

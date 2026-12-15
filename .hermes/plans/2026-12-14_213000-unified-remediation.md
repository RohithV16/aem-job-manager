# Unified remediation plan (2026-12-14)

Inputs:
1. `.hermes/plans/2026-12-13_224536-enterprise-hardening.md` — **already implemented** in this tree
   (`AuditChain`, `LegalHold`, `PurgeReceipt`, `MOTION_LEVELS`, `WebhookAuditSink`, `EdgeProbe` are
   all absent; `TopicPolicy`, `SharedViewStore`, `BulkRecoveryService`, `ChatOpsRelay` exist;
   `docs/` has the phase-12 document set). No work remains from this plan.
2. `.hermes/plans/2026-12-14_135406-enterprise-audit-remediation.md` — verified against the code;
   its §2 (P0) and §3 (P1) tasks are pending and accepted.
3. `.dev/docs/goldfish_review_report.md` — round-1 Goldfish review (60 findings). Only findings that
   re-verified against current `main` are accepted; duplicates of the audit plan are merged.

## Decisions (best option)

- **Implement** every verified bug/security/contract fix that is bounded and testable:
  audit-plan tasks 1.1–1.3, 2.1–2.5, 3.1–3.12 plus the fresh-review code findings (see work split).
- **Docs instead of new config** for `backend_core-1-8` / `security-1-5`: this project deliberately
  keeps `JobManagerConfig` minimal; document fixed defaults rather than exposing constants.
- **Merge** `api_contract-1-3` + `security-1-3` (INTENT fail-closed: both redrive and schedule
  cancel), and `frontend_ui-1-1` with audit-plan BUG-01.
- **Deferred (not a bug / needs a new subsystem):** `security-1-7` rate limiting (plan lists SEC-11
  as hardening, no remediation task; deferred as follow-up). `backend_core-1-5` stale claim race:
  attempt an atomic repository-side claim only if it can be tested on the existing mocks; otherwise
  record as accepted residual risk.
- **Never** `git add`/`git commit`. Preserve the existing uncommitted changes (servlet methods
  registration split, rail CSS, CHANGELOG entries, etc.).

## Work split (three disjoint file domains, run in parallel)

### A. Frontend (`ui.frontend`, frontend docs)
Audit plan: BUG-01 batch UUID (1.1), BUG-02 session expiry (1.2), BUG-03 poll timeout (1.3),
SEC-06 dev-only mock (2.3), FE-01 ConfirmDialog busy Escape (3.7), FE-02 guarded storage (3.8),
FE-09 local datetime min (3.9), FE-15 user menu + sign out (3.10).
Review: `frontend_ui-1-1` (merged), `-1-2`, `-1-3`, `-1-4`, `-1-5` (merged), `-1-6`, `-1-7` (merged),
`-1-8`, `-1-9`, `-1-10`, `-1-11`, `-1-12` (merged with 1.3), `-1-13`, `-1-14`, `-1-15`.
Docs owned: `docs/frontend.md`, `docs/console-state.md`.
Gates: typecheck, Vitest, build (clientlib in sync).

### B. Backend (`core` main/test, `ui.config` author config, `contract` if needed)
Audit plan: SEC-01 (2.1), SEC-02 (2.2), SEC-07 (2.4), SEC-08 INTENT + abandoned-batch reaper (2.5),
SEC-03 header hygiene + shipped impersonation block (3.1), SEC-04 readiness ticket pattern (3.2),
SEC-13 redacted search (3.3), SEC-10 audit fail-closed (3.4), SEC-12 UTC buckets (3.5),
SEC-16 drop Host fallback (3.6).
Review: `api_contract-1-1`, `-1-2`, `-1-4`, `-1-5`, `-1-7`, `-1-8`, `-1-9`, `-1-11`, `-1-12`, `-1-13`,
`-1-14`; `security-1-1`, `-1-2` (merged with SEC-01), `-1-4`, `-1-8`, `-1-9` (code side only);
`backend_core-1-1`, `-1-2`, `-1-3`, `-1-4`, `-1-5` (best-effort), `-1-6`, `-1-7`, `-1-10`.
Gates: `mvn -B -ntp -o -pl core test` (JAVA_HOME=/opt/homebrew/opt/openjdk@21).

### C. Docs / CI / scripts (`docs/**`, `README.md`, `SECURITY.md`, `CONTRIBUTING.md`, `scripts/`,
`.github/workflows/`, `dispatcher/`)
Audit plan: BLD-01 pin release actions (3.11), BLD-02 dependabot + npm audit (3.12).
Review: `api_contract-1-6` (endpoint catalogue, merged with backend-1-12/build-1-4), `-1-10` (TS side
checked by A), `backend_core-1-8`, `-1-9`, `-1-11`, `-1-12` (merged), `security-1-5` (doc side),
`-1-6` (dispatcher filters), `-1-9` (merged with build-1-2), `build_docs_release-1-1`, `-1-2`, `-1-3`,
`-1-5`, `-1-6`, `-1-7`, `-1-8`, `-1-9`, `-1-10`, `-1-12`, `-1-13`, `-1-14`.
Gates: `bash -n scripts/release-gate.sh`, grep checks, no Mermaid in docs.

## Final gates (parent)

```bash
export JAVA_HOME=/opt/homebrew/opt/openjdk@21 PATH="/opt/homebrew/opt/openjdk@21/bin:/opt/homebrew/opt/node@22/bin:$PATH"
mvn -B -ntp -o clean install
npm --prefix ui.frontend run typecheck
npm --prefix ui.frontend run test
```

Then run a focused Goldfish review over the resulting diff before reporting.

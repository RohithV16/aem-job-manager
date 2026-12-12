# Phase 7 — Audit and access hardening

**Goal:** the audit trail can be proven unaltered, access can be explained to a reviewer in one page, and the write path holds the smallest possible privilege.
**Depends on:** Phase 6 (F6.6 sinks consume the same records), Phase 1 (F1.6 elevation is an audited write).
**Exit criteria:** chain verification passes over a seeded range and fails over a tampered node; access attestation export produced; service-user split proven by a denied write.

| # | Feature | Idea | Effort | Status |
|---|---|---|---|---|
| F7.1 | Read/write/audit service-user split | #19 | M | DONE |
| F7.2 | Tamper-evident audit chain | #18 | M | DONE |
| F7.3 | Legal hold, purge receipts, redaction | #21 | M | DONE |
| F7.4 | Permission explainer + attestation | #22 | M | DONE |
| F7.5 | IMS org binding + impersonation | #23 | M | DONE |

---

## F7.1 — Split the service user
**Steps:** three sub-services (`...:read`, `...:write`, `...:audit`) via `ServiceUserMapperImpl.amended`, each with its own resolver used only by the matching code path; repoinit ACLs: `:read` no `/var` access, `:write` no audit-tree access, `:audit` append-only (allow add-child/nodeTypeManagement; deny remove/modify except day-bucket creation).
**Acceptance:** a forced write attempt through the read resolver is denied and logged; audit writes still work; metrics writes still work; the audit endpoint cannot delete records even as admin through the API (only the retention task with `:audit`).
**Risk:** a wrong mapping silently resolves to the system user — assert `ServiceUserMapped` and fail the bundle activation loudly if unresolved.

## F7.2 — Tamper-evident chain
**Steps:** `prevHash`/`recordHash` (SHA-256 over the canonical field set) chained per day bucket; daily `seal` node with head hash, count and HMAC-SHA256 using `$[secret:JM_AUDIT_KEY]`; `keyId` per record; admin "Verify chain" action over a range reporting the first break; chain status + truncated head hash on the dashboard and in CSV exports.
**Acceptance:** editing a record by hand makes verification fail at that record with the expected/actual hash; a clean range verifies; a missing key degrades to `UNVERIFIABLE` rather than `OK`.
**Dev note:** local SDK has no Cloud secret — use a generated dev key marked non-production and log it once.

## F7.3 — Legal hold, receipts, redaction
**Steps:** `hold` node per topic/date-range (reason, expiry) checked by the retention task before any delete (skip + audit `HOLD_BLOCKED`); immutable `PURGE_RECEIPT` (range, count, head hash, requester, approver, timestamp) in a never-purged bucket, surfaced in the Audit tab; redaction action nulling `remoteIp`/`userAgent`/free text, audited as `REDACTED`.
**Acceptance:** purge is refused while a hold is active; a completed purge leaves a receipt that survives retention; a redacted record keeps action/actor/timestamp.

## F7.4 — Permission explainer and attestation
**Steps:** admin-only explainer for a user (transitive group walk with the membership path per role, principal source, product-profile sync note, resulting capabilities); monthly attestation export (members of the three groups, IMS email, last activity from audit, config hash).
**Acceptance:** the explainer names the exact group and nesting path that grants ADMIN; a user with no path shows `none`; the export is a signed-ready CSV/JSON with the config hash.

## F7.5 — IMS binding and impersonation
**Steps:** `allowedImsOrg` (+ optional `allowedEmailDomains`) enforced with fail-closed behaviour; dev bypass flag that logs loudly; impersonation detection (`USER_IMPERSONATOR`) recording `actor` + `effectiveUser` in every record, a persistent banner, optional write block while impersonating.
**Acceptance:** an IMS user from a non-allowed org is denied with a clear message; impersonated writes carry both identities; the banner is visible for the whole session.
